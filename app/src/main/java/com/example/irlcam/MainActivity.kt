package com.example.irlcam

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Rect
import com.pedro.encoder.input.video.facedetector.Face
import com.pedro.common.VideoCodec
import com.pedro.encoder.input.audio.CustomAudioEffect
import com.pedro.encoder.input.video.facedetector.FaceDetectorCallback
import android.graphics.drawable.GradientDrawable
import android.net.*
import android.hardware.camera2.CameraCharacteristics as CC
import android.hardware.camera2.CameraManager
import android.os.*
import android.provider.MediaStore
import android.text.InputType
import android.view.*
import android.widget.*
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.library.base.recording.RecordController
import com.pedro.library.generic.GenericStream
import com.pedro.library.util.BitrateAdapter
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread

private val DARK = Color.argb(150, 20, 20, 24)
private val RED = Color.rgb(229, 57, 53)
private val ACCENT = Color.rgb(255, 145, 0)

class MainActivity : Activity(), ConnectChecker {
    private lateinit var camera: Camera2Source
    private val mic = MicrophoneSource()
    private var stream: GenericStream? = null
    private lateinit var preview: SurfaceView
    private lateinit var status: TextView
    private lateinit var timer: Chronometer
    private lateinit var live: Button
    private lateinit var rec: Button
    private lateinit var zoomBar: LinearLayout
    private val prefs by lazy { getPreferences(0) }
    private val bitrateAdapter = BitrateAdapter { stream?.setVideoBitrateOnFly(it) }
    private var recording: File? = null
    private val faceFilter = FaceFilter()
    private var faceMode = 0
    private lateinit var meter: MeterView
    private lateinit var battery: BatteryView
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            battery.set(i.getIntExtra("level", 0) * 100 / i.getIntExtra("scale", 100), i.getIntExtra("plugged", 0) != 0)
        }
    }
    private var srtla: Srtla? = null
    private val callbacks = mutableListOf<ConnectivityManager.NetworkCallback>()
    private data class Lens(val id: String, val physical: String? = null)
    private var lens = Lens("0")
    private var mainId = "0"
    private var zoom = 1f
    private var minZoom = 1f
    private var maxZoom = 1f

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun pill(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(26).toFloat() }
    private fun mark(b: View, on: Boolean) { b.background = pill(if (on) ACCENT else DARK) }
    private fun control(label: String, color: Int = DARK, action: (Button) -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 13f; setTextColor(Color.WHITE)
        background = pill(color); stateListAnimator = null; setPadding(0, 0, 0, 0)
        setOnClickListener { action(this) }
    }
    private fun LinearLayout.add(v: View, w: Int) =
        addView(v, LinearLayout.LayoutParams(dp(w), dp(46)).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
    private fun at(gravity: Int) = FrameLayout.LayoutParams(-2, -2, gravity).apply { setMargins(dp(12), dp(8), dp(12), dp(8)) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        preview = SurfaceView(this)
        status = TextView(this).apply { text = "Sẵn sàng"; setTextColor(Color.WHITE); maxWidth = dp(420) }
        timer = Chronometer(this).apply { setTextColor(Color.WHITE); visibility = View.GONE; setPadding(dp(10), 0, 0, 0) }
        val top = LinearLayout(this).apply {
            background = pill(DARK); setPadding(dp(14), dp(7), dp(14), dp(7)); addView(status); addView(timer)
        }
        live = control("LIVE", RED) { toggle() }
        rec = control("● Ghi") { record() }
        val grid = GridLayout(this).apply { columnCount = 2 }
        fun icon(btn: Button) {
            btn.textSize = 18f
            grid.addView(btn, GridLayout.LayoutParams().apply {
                width = dp(48); height = dp(48); setMargins(dp(4), dp(4), dp(4), dp(4))
            })
        }
        rec.text = "⏺"
        icon(control("⚙️") { settings() }); icon(control("🔦") { torch(it) })
        icon(control("🎤") { mute(it) }); icon(control("🔄") { flip() })
        icon(rec); icon(control("🙂") { face(it) })
        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = pill(Color.argb(90, 0, 0, 0))
            addView(grid); add(live, 104)
        }
        meter = MeterView(this)
        battery = BatteryView(this)
        val corner = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(meter, LinearLayout.LayoutParams(dp(110), dp(12)).apply { marginEnd = dp(10) })
            addView(battery, LinearLayout.LayoutParams(dp(64), dp(26)))
        }
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        mic.setAudioEffect(object : CustomAudioEffect() {
            override fun process(pcmBuffer: ByteArray) = pcmBuffer.also { meter.feed(it, it.size) }
        })
        zoomBar = LinearLayout(this)
        setContentView(FrameLayout(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(Color.BLACK)
            addView(preview, FrameLayout.LayoutParams(-1, -1))
            addView(top, at(Gravity.TOP or Gravity.START))
            addView(side, at(Gravity.END or Gravity.BOTTOM))
            addView(corner, at(Gravity.TOP or Gravity.END))
            addView(zoomBar, at(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        })
        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                if (stream == null) return false
                val min = if (lens == Lens(mainId)) minZoom else 1f
                setZoom(lens, (zoom * d.scaleFactor).coerceIn(min, maxZoom))
                return true
            }
        })
        preview.setOnTouchListener { _, e -> pinch.onTouchEvent(e) }
        val needed = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (needed.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) setup()
        else requestPermissions(needed, 1)
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, results: IntArray) {
        if (results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) setup()
        else status.text = "Cần quyền camera và micro"
    }

    private fun videoBitrate() = prefs.getInt("kbps", 3000) * 1000

    private fun setup() {
        camera = Camera2Source(this)
        val s = GenericStream(this, this, camera, mic)
        val (w, h) = listOf(1280 to 720, 1920 to 1080, 854 to 480)[prefs.getInt("res", 0)]
        val want60 = prefs.getInt("fps", 0) == 1
        val can60 = info("0")?.get(CC.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.any { it.upper >= 60 } == true
        val fps = if (want60 && can60) 60 else 30
        if (prefs.getBoolean("h265", false)) s.setVideoCodec(VideoCodec.H265)
        if (!s.prepareVideo(w, h, videoBitrate(), fps) || !s.prepareAudio(48000, true, 128_000)) {
            status.text = "Máy không hỗ trợ cấu hình này, hãy đổi trong Cài đặt"
            return
        }
        s.getStreamClient().resizeCache(600)
        s.getGlInterface().forceFpsLimit(fps)
        s.startPreview(preview, true)
        if (want60 && !can60) status.text = "Camera chỉ cho app ngoài 30 FPS, đang chạy 30"
        stream = s
        addZoomButtons()
    }

    private fun manager() = getSystemService(CAMERA_SERVICE) as CameraManager
    private fun info(id: String) = runCatching { manager().getCameraCharacteristics(id) }.getOrNull()
    // Dò cả ID không được liệt kê, phòng khi hãng ẩn camera phụ
    private fun cameraIds() = (manager().cameraIdList.toList() + (0..63).map { it.toString() })
        .distinct().filter { info(it) != null }
    private fun zoomRange(c: CC) = if (Build.VERSION.SDK_INT >= 30) c.get(CC.CONTROL_ZOOM_RATIO_RANGE) else null
    private fun physicalIds(c: CC): Set<String> = if (Build.VERSION.SDK_INT >= 28) c.physicalCameraIds else emptySet()
    private fun focal(id: String): Float? {
        val c = info(id) ?: return null
        val f = c.get(CC.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
        val w = c.get(CC.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: return null
        return f / w
    }

    private fun addZoomButtons() {
        mainId = manager().cameraIdList.firstOrNull { info(it)?.get(CC.LENS_FACING) == CC.LENS_FACING_BACK } ?: return
        lens = Lens(mainId)
        val main = info(mainId) ?: return
        val range = zoomRange(main)
        minZoom = range?.lower ?: 1f
        maxZoom = range?.upper ?: main.get(CC.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
        if (minZoom < 1f) addButton(minZoom) { setZoom(Lens(mainId), minZoom) }
        else findWide()?.let { (wide, ratio) -> addButton(ratio) { setZoom(wide, 1f) } }
        listOf(0.8f, 1f, 2f, 4f).filter { it >= minZoom }.filter { it <= maxZoom }.forEach { z -> addButton(z) { setZoom(Lens(mainId), z) } }
    }

    private fun findWide(): Pair<Lens, Float>? {
        val base = focal(mainId) ?: return null
        val inside = info(mainId)?.let { physicalIds(it) }.orEmpty().map { Lens(mainId, it) }
        val separate = cameraIds().filter { it != mainId && info(it)?.get(CC.LENS_FACING) == CC.LENS_FACING_BACK }
            .map { Lens(it) }
        return (inside + separate).mapNotNull { l -> focal(l.physical ?: l.id)?.let { l to it / base } }
            .filter { it.second < 0.8f }.minByOrNull { it.second }
    }

    private fun showInfo() {
        val listed = manager().cameraIdList.toSet()
        val report = "${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n" + cameraIds().joinToString("\n") { id ->
            val c = info(id)!!
            "ID $id${if (id in listed) "" else " (ẩn)"}: hướng=${c.get(CC.LENS_FACING)} " +
                "f=${c.get(CC.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString()} " +
                "cảm biến=${c.get(CC.SENSOR_INFO_PHYSICAL_SIZE)} zoom=${zoomRange(c)} vật lý=${physicalIds(c)}"
        }
        AlertDialog.Builder(this).setTitle("Camera").setMessage(report)
            .setPositiveButton("Sao chép") { _, _ ->
                (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("camera", report))
            }
            .setNegativeButton("Đóng", null).show()
    }

    private fun addButton(value: Float, action: () -> Unit) {
        zoomBar.add(control(String.format(Locale.US, "%.1fx", value)) { b ->
            action()
            for (i in 0 until zoomBar.childCount) mark(zoomBar.getChildAt(i), zoomBar.getChildAt(i) == b)
        }, 56)
    }

    private fun setZoom(target: Lens, level: Float) {
        if (target != lens) {
            if (lens.physical != null) camera.openPhysicalCamera(null)
            if (target.id != lens.id) camera.openCameraId(target.id)
            if (target.physical != null) camera.openPhysicalCamera(target.physical)
            lens = target
            if (faceMode > 0) detectFaces()
        }
        zoom = level
        camera.setZoom(level)
    }

    private fun torch(b: Button) {
        if (stream == null) return
        if (camera.isLanternEnabled()) camera.disableLantern() else runCatching { camera.enableLantern() }
        mark(b, camera.isLanternEnabled())
    }

    private fun mute(b: Button) {
        if (mic.isMuted()) mic.unMute() else mic.mute()
        b.text = if (mic.isMuted()) "🔇" else "🎤"
        mark(b, mic.isMuted())
    }

    private fun flip() {
        if (stream == null) return
        val front = cameraIds().firstOrNull { info(it)?.get(CC.LENS_FACING) == CC.LENS_FACING_FRONT } ?: return
        setZoom(if (lens.id == front) Lens(mainId) else Lens(front), 1f)
        for (i in 0 until zoomBar.childCount) mark(zoomBar.getChildAt(i), false)
    }

    private fun record() {
        val s = stream ?: return
        if (s.isRecording) {
            s.stopRecord()
            rec.text = "⏺"; mark(rec, false)
            if (!s.isStreaming) meter.listen()
            recording?.let { saveToGallery(it) }
        } else {
            val file = File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), "irl_${System.currentTimeMillis()}.mp4")
            meter.release()
            runCatching { s.startRecord(file.path, listener = RecordController.Listener { }) }
                .onSuccess { recording = file; rec.text = "⏹"; mark(rec, true) }
                .onFailure { status.text = "Không ghi được: ${it.message}" }
        }
    }

    private fun saveToGallery(file: File) {
        if (Build.VERSION.SDK_INT < 29) return
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/IRLCam")
        }
        thread {
            runCatching {
                val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
                contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
                file.delete()
            }
        }
    }

    private fun settings() {
        if (stream?.let { it.isStreaming || it.isRecording } == true) {
            Toast.makeText(this, "Dừng live và ghi hình trước", Toast.LENGTH_SHORT).show()
            return
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), 0, dp(22), 0) }
        fun title(t: String) = box.addView(TextView(this).apply { text = t; setTextColor(ACCENT); setPadding(0, dp(10), 0, 0) })
        fun field(t: String, value: String, type: Int): EditText {
            title(t)
            return EditText(this).apply { setSingleLine(); inputType = type; setText(value) }.also { box.addView(it) }
        }
        fun choice(t: String, options: List<String>, key: String): Spinner {
            title(t)
            return Spinner(this).apply {
                adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, options)
                setSelection(prefs.getInt(key, 0))
            }.also { box.addView(it) }
        }
        fun check(t: String, key: String) =
            CheckBox(this).apply { text = t; isChecked = prefs.getBoolean(key, key != "h265") }.also { box.addView(it) }
        val text = InputType.TYPE_CLASS_TEXT
        val url = field("Máy chủ (srt://, srtla://, rtmp://)", prefs.getString("url", "")!!, text or InputType.TYPE_TEXT_VARIATION_URI)
        val key = field("Streamid / stream key (để trống nếu link đã có)", prefs.getString("key", "")!!, text or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val latency = field("SRT latency (ms)", prefs.getInt("latency", 2000).toString(), InputType.TYPE_CLASS_NUMBER)
        val pass = field("SRT passphrase (nếu có)", prefs.getString("pass", "")!!, text or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val kbps = field("Bitrate video (kbps)", prefs.getInt("kbps", 3000).toString(), InputType.TYPE_CLASS_NUMBER)
        val res = choice("Độ phân giải", listOf("720p", "1080p", "480p"), "res")
        val fps = choice("FPS", listOf("30", "60"), "fps")
        val h265 = check("Nén H.265 (nhẹ mạng hơn, máy chủ phải hỗ trợ)", "h265")
        val retry = check("Tự kết nối lại", "retry")
        val abr = check("Tự giảm bitrate khi mạng yếu", "abr")
        AlertDialog.Builder(this).setTitle("Cài đặt").setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Lưu") { _, _ ->
                prefs.edit()
                    .putString("url", url.text.toString().trim()).putString("key", key.text.toString().trim())
                    .putInt("kbps", (kbps.text.toString().toIntOrNull() ?: 3000).coerceIn(300, 20000))
                    .putInt("latency", (latency.text.toString().toIntOrNull() ?: 2000).coerceIn(120, 15000))
                    .putString("pass", pass.text.toString())
                    .putInt("res", res.selectedItemPosition).putInt("fps", fps.selectedItemPosition)
                    .putBoolean("h265", h265.isChecked).putBoolean("retry", retry.isChecked).putBoolean("abr", abr.isChecked).apply()
                recreate()
            }
            .setNegativeButton("Huỷ", null)
            .setNeutralButton("Thông tin camera") { _, _ -> showInfo() }
            .show()
    }

    private fun target(server: String, key: String): String {
        if (!server.startsWith("srt")) return if (key.isEmpty()) server else server.trimEnd('/') + "/" + key
        var url = server
        fun param(name: String, value: String) {
            if (value.isNotEmpty() && "$name=" !in url) url += (if ('?' in url) "&" else "?") + "$name=$value"
        }
        param("streamid", key)
        // Thư viện bắt buộc có streamid, máy chủ không cần thì sẽ bỏ qua
        if (Uri.parse(server).path.orEmpty().trim('/').isEmpty()) param("streamid", "live")
        param("latency", prefs.getInt("latency", 2000).toString())
        param("passphrase", prefs.getString("pass", "")!!)
        if (!url.startsWith("srtla://")) return url
        val uri = Uri.parse(url)
        require(uri.port > 0)
        val relay = Srtla(uri.host!!, uri.port)
        srtla = relay
        val manager = getSystemService(ConnectivityManager::class.java)
        listOf("WiFi" to NetworkCapabilities.TRANSPORT_WIFI, "4G/5G" to NetworkCapabilities.TRANSPORT_CELLULAR)
            .forEach { (name, transport) ->
                val request = NetworkRequest.Builder().addTransportType(transport)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        runCatching { relay.addLink(name) { network.bindSocket(it) } }
                    }
                    override fun onLost(network: Network) { relay.removeLink(name) }
                }
                manager.requestNetwork(request, callback)
                callbacks.add(callback)
            }
        return "srt://127.0.0.1:${relay.localPort()}${uri.encodedPath.orEmpty()}?${uri.encodedQuery}"
    }

    private fun closeSrtla() {
        srtla?.close(); srtla = null
        val manager = getSystemService(ConnectivityManager::class.java)
        callbacks.forEach { runCatching { manager.unregisterNetworkCallback(it) } }
        callbacks.clear()
    }

    private fun toggle() {
        val s = stream ?: return
        if (s.isStreaming) return stop("Đã dừng")
        val server = prefs.getString("url", "")!!
        val key = prefs.getString("key", "")!!
        if (listOf("rtmp://", "rtmps://", "srt://", "srtla://").none { server.startsWith(it) }) return settings()
        bitrateAdapter.setMaxBitrate(videoBitrate())
        bitrateAdapter.reset()
        s.getStreamClient().setReTries(if (prefs.getBoolean("retry", true)) 10 else 0)
        meter.release()
        s.startStream(runCatching { target(server, key) }.getOrElse { return stop("Link sai, cần dạng srtla://host:port") })
        live.text = "DỪNG"
    }

    private fun stop(message: String) {
        stream?.stopStream()
        closeSrtla()
        if (stream?.isRecording != true) meter.listen()
        live.text = "LIVE"
        timer.stop(); timer.visibility = View.GONE
        status.text = message
    }

    private fun ui(block: () -> Unit) = runOnUiThread { block() }
    override fun onConnectionStarted(url: String) = ui { status.text = "Đang kết nối..." }
    override fun onConnectionSuccess() = ui {
        status.text = "● LIVE"
        timer.base = SystemClock.elapsedRealtime(); timer.visibility = View.VISIBLE; timer.start()
    }
    override fun onConnectionFailed(reason: String) = ui {
        val s = stream
        if (s != null && s.isStreaming) {
            if (s.getStreamClient().reTry(5000, reason)) status.text = "Thử kết nối lại: $reason"
            else stop("Lỗi: $reason")
        }
    }
    override fun onNewBitrate(bitrate: Long) = ui {
        if (prefs.getBoolean("abr", true)) bitrateAdapter.adaptBitrate(bitrate, stream?.getStreamClient()?.hasCongestion() == true)
        status.text = "● LIVE ${bitrate / 1000} kbps" + (srtla?.stats() ?: "")
    }
    // Thư viện gọi hàm này cả khi app tự dừng, nên không ghi đè thông báo lỗi
    override fun onDisconnect() {}
    override fun onAuthError() = ui { stop("Sai tài khoản hoặc mật khẩu") }
    override fun onAuthSuccess() {}

    private fun detectFaces() = camera.enableFaceDetection(object : FaceDetectorCallback {
        override fun onGetFaces(faces: Array<Face>, scaleSensor: Rect?, sensorOrientation: Int) {
            scaleSensor?.let { faceFilter.update(faces, it) }
        }
    })

    private fun face(b: Button) {
        val s = stream ?: return
        val next = (faceMode + 1) % 5
        faceFilter.setMode(next == 2 || next == 4, next >= 3)
        if (next == 0) {
            s.getGlInterface().clearFilters()
            camera.disableFaceDetection()
        } else if (faceMode == 0) {
            if (!detectFaces()) { status.text = "Camera này không hỗ trợ dò mặt"; return }
            s.getGlInterface().setFilter(faceFilter)
        }
        faceMode = next
        status.text = listOf("Đã tắt che", "Làm mờ mặt", "Pixel mặt", "Mờ nền, chừa mặt", "Pixel nền, chừa mặt")[next]
        mark(b, next > 0)
    }

    override fun onResume() {
        super.onResume()
        if (stream?.let { !it.isStreaming && !it.isRecording } == true) meter.listen()
    }

    override fun onPause() {
        meter.release()
        super.onPause()
    }

    override fun onDestroy() {
        unregisterReceiver(batteryReceiver)
        stream?.release()
        closeSrtla()
        super.onDestroy()
    }
}
