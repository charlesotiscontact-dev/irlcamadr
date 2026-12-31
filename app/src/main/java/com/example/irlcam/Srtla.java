package com.example.irlcam;

import java.io.IOException;
import java.net.*;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.*;

/** Phía gửi của SRTLA (theo BELABOX srtla_send): nhận gói SRT ở 127.0.0.1 rồi chia ra nhiều đường mạng. */
public class Srtla {
    public interface Binder { void bind(DatagramSocket socket) throws IOException; }

    private static class Link {
        String name;
        DatagramSocket socket;
        final LinkedHashSet<Integer> inflight = new LinkedHashSet<>();
        int window = 20000;
        long lastRx, bytes;
    }

    private final DatagramSocket local;
    private final List<Link> links = new ArrayList<>();
    private final ArrayDeque<byte[]> pending = new ArrayDeque<>();
    private volatile SocketAddress remote, client;
    private volatile boolean running = true;
    private byte[] id = newId();
    private boolean haveGroup;
    private long lastReg1, statsTime = System.currentTimeMillis();
    private int attempt;

    public Srtla(String host, int port) throws IOException {
        local = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
        local.setSoTimeout(100);
        local.setReceiveBufferSize(4_000_000); // khung hình lớn ở 60 FPS đến theo cụm
        start(() -> {
            remote = new InetSocketAddress(host, port); // phân giải DNS ngoài luồng giao diện
            byte[] b = new byte[2048];
            long lastTick = 0;
            while (running) {
                try {
                    DatagramPacket p = new DatagramPacket(b, b.length);
                    local.receive(p);
                    client = p.getSocketAddress();
                    forward(Arrays.copyOf(b, p.getLength()));
                } catch (IOException ignored) { }
                if (System.currentTimeMillis() - lastTick > 500) {
                    lastTick = System.currentTimeMillis();
                    tick();
                }
            }
        });
    }

    public int localPort() { return local.getLocalPort(); }

    public synchronized void addLink(String name, Binder binder) throws IOException {
        removeLink(name);
        Link l = new Link();
        l.name = name;
        l.socket = new DatagramSocket();
        l.socket.setSendBufferSize(4_000_000);
        binder.bind(l.socket);
        links.add(l);
        start(() -> {
            byte[] b = new byte[2048];
            while (running && !l.socket.isClosed()) {
                try {
                    DatagramPacket p = new DatagramPacket(b, b.length);
                    l.socket.receive(p);
                    onPacket(l, b, p.getLength());
                } catch (IOException e) {
                    try { Thread.sleep(100); } catch (InterruptedException x) { return; }
                }
            }
        });
    }

    public synchronized void removeLink(String name) {
        for (Iterator<Link> i = links.iterator(); i.hasNext(); ) {
            Link l = i.next();
            if (l.name.equals(name)) { l.socket.close(); i.remove(); }
        }
    }

    /** Tốc độ gửi từng đường kể từ lần gọi trước, tính bằng kbps. */
    public synchronized String stats() {
        long now = System.currentTimeMillis(), ms = Math.max(1, now - statsTime);
        statsTime = now;
        StringBuilder s = new StringBuilder();
        for (Link l : links) {
            s.append(" · ").append(l.name).append(' ').append(alive(l) ? String.valueOf(l.bytes * 8 / ms) : "mất");
            l.bytes = 0;
        }
        return s.toString();
    }

    public synchronized void close() {
        running = false;
        local.close();
        for (Link l : links) l.socket.close();
    }

    private static void start(Runnable r) {
        Thread t = new Thread(r);
        t.setDaemon(true);
        t.start();
    }

    private static byte[] newId() {
        byte[] b = new byte[256];
        new SecureRandom().nextBytes(b);
        return b;
    }

    private boolean alive(Link l) { return System.currentTimeMillis() - l.lastRx < 4000; }

    private void send(Link l, byte[] data) {
        if (remote == null) return;
        try {
            l.socket.send(new DatagramPacket(data, data.length, remote));
            l.bytes += data.length;
        } catch (IOException ignored) { }
    }

    private byte[] reg2() {
        return ByteBuffer.allocate(258).putShort((short) 0x9201).put(id).array();
    }

    private synchronized void tick() {
        if (links.isEmpty()) return;
        if (!haveGroup) {
            if (System.currentTimeMillis() - lastReg1 > 4000) {
                lastReg1 = System.currentTimeMillis();
                send(links.get(attempt++ % links.size()),
                        ByteBuffer.allocate(258).putShort((short) 0x9200).put(id).array());
            }
            return;
        }
        for (Link l : links) send(l, alive(l) ? new byte[]{(byte) 0x90, 0} : reg2());
    }

    private synchronized void forward(byte[] data) {
        Link best = null;
        long score = -1;
        for (Link l : links) {
            long s = l.window / (l.inflight.size() + 1);
            if (alive(l) && s > score) { best = l; score = s; }
        }
        if (best == null) { // giữ lại gói bắt tay cho tới khi đăng ký xong
            pending.add(data);
            if (pending.size() > 20) pending.poll();
            return;
        }
        if (data.length >= 16 && data[0] >= 0) {
            best.inflight.add(ByteBuffer.wrap(data).getInt());
            if (best.inflight.size() > 500) best.inflight.remove(best.inflight.iterator().next());
        }
        send(best, data);
    }

    private synchronized void onPacket(Link l, byte[] b, int n) throws IOException {
        if (n < 2) return;
        int type = ((b[0] & 255) << 8) | (b[1] & 255);
        ByteBuffer buf = ByteBuffer.wrap(b, 0, n);
        if (type == 0x9201) {
            if (!haveGroup && n == 258 && ByteBuffer.wrap(b, 2, 128).equals(ByteBuffer.wrap(id, 0, 128))) {
                id = Arrays.copyOfRange(b, 2, 258);
                haveGroup = true;
                for (Link x : links) send(x, reg2());
            }
            return;
        }
        if (type == 0x9211) { haveGroup = false; id = newId(); return; }
        if (type == 0x9210 || type == 0x9212) return;
        l.lastRx = System.currentTimeMillis();
        while (!pending.isEmpty()) forward(pending.poll());
        if (type == 0x9100) {
            for (int i = 4; i + 4 <= n; i += 4) {
                Integer sn = buf.getInt(i);
                for (Link x : links) {
                    if (x.inflight.remove(sn) && x.inflight.size() * 1000 > x.window) x.window += 29;
                    if (alive(x)) x.window = Math.min(60000, x.window + 1);
                }
            }
            return;
        }
        if ((type & 0xF000) == 0x9000) return;
        if (type == 0x8002 && n >= 20) {
            int ack = buf.getInt(16);
            for (Link x : links) x.inflight.removeIf(s -> s != ack && ((ack - s) & 0x7fffffff) < 0x40000000);
        }
        if (type == 0x8003) {
            for (int i = 16; i + 4 <= n; i += 4) {
                Integer sn = buf.getInt(i) & 0x7fffffff;
                for (Link x : links) if (x.inflight.remove(sn)) x.window = Math.max(1000, x.window - 100);
            }
        }
        if (client != null) local.send(new DatagramPacket(b, n, client));
    }
}
