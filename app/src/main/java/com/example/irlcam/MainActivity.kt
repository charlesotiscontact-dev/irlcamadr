package com.example.irlcam

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.camera2.CameraCharacteristics as CC
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Bundle
import android.view.*
import android.widget.*
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.library.generic.GenericStream
import java.util.Locale

class MainActivity : Activity(), ConnectChecker {
    private lateinit var camera: Camera2Source
    private var stream: GenericStream? = null
    private lateinit var preview: SurfaceView
    private lateinit var status: TextView
    private lateinit var button: Button
    private lateinit var zoomBar: LinearLayout
    private var mainId = "0"
    private data class Lens(val id: String, val physical: String? = null)
    private var lens = Lens("0")
    private var zoom = 1f
    private var minZoom = 1f
    private var maxZoom = 1f

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        preview = SurfaceView(this)
        status = TextView(this).apply { setTextColor(Color.WHITE); text = "Sẵn sàng" }
        val url = EditText(this).apply {
            hint = "rtmp://server/app/key hoặc srt://host:port"
            setText(getPreferences(0).getString("url", ""))
            setSingleLine(); setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
        }
        button = Button(this).apply { text = "Phát"; setOnClickListener { toggle(url.text.toString().trim()) } }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(context).apply {
                addView(url, LinearLayout.LayoutParams(0, -2, 1f)); addView(button)
            })
            addView(status)
        }
        zoomBar = LinearLayout(this)
        setContentView(FrameLayout(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(Color.BLACK)
            addView(preview, FrameLayout.LayoutParams(-1, -1))
            addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            addView(zoomBar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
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

    private fun setup() {
        camera = Camera2Source(this)
        val s = GenericStream(this, this, camera, MicrophoneSource())
        if (!s.prepareVideo(1280, 720, 3_000_000) || !s.prepareAudio(48000, true, 128_000)) {
            status.text = "Máy không hỗ trợ cấu hình 720p"
            return
        }
        s.startPreview(preview, true)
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
        zoomBar.addView(Button(this).apply { text = "Info"; setOnClickListener { showInfo() } })
        mainId = manager().cameraIdList.firstOrNull { info(it)?.get(CC.LENS_FACING) == CC.LENS_FACING_BACK } ?: return
        lens = Lens(mainId)
        val main = info(mainId) ?: return
        val range = zoomRange(main)
        minZoom = range?.lower ?: 1f
        maxZoom = range?.upper ?: main.get(CC.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
        if (minZoom < 1f) addButton(minZoom) { setZoom(Lens(mainId), minZoom) }
        else findWide()?.let { (wide, ratio) -> addButton(ratio) { setZoom(wide, 1f) } }
        listOf(1f, 2f, 4f).filter { it <= maxZoom }.forEach { z -> addButton(z) { setZoom(Lens(mainId), z) } }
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
        zoomBar.addView(Button(this).apply {
            text = String.format(Locale.US, "%.1fx", value)
            setOnClickListener { action() }
        })
    }

    private fun setZoom(target: Lens, level: Float) {
        if (target != lens) {
            if (lens.physical != null) camera.openPhysicalCamera(null)
            if (target.id != lens.id) camera.openCameraId(target.id)
            if (target.physical != null) camera.openPhysicalCamera(target.physical)
            lens = target
        }
        zoom = level
        camera.setZoom(level)
    }

    private fun toggle(url: String) {
        val s = stream ?: return
        if (s.isStreaming) return stop("Đã dừng")
        if (listOf("rtmp://", "rtmps://", "srt://").none { url.startsWith(it) }) {
            status.text = "Nhập địa chỉ rtmp://, rtmps:// hoặc srt://"
            return
        }
        getPreferences(0).edit().putString("url", url).apply()
        s.startStream(url)
        button.text = "Dừng"
    }

    private fun stop(message: String) {
        stream?.stopStream()
        button.text = "Phát"
        status.text = message
    }

    private fun show(message: String) = runOnUiThread { status.text = message }
    override fun onConnectionStarted(url: String) { show("Đang kết nối...") }
    override fun onConnectionSuccess() { show("LIVE") }
    override fun onConnectionFailed(reason: String) { runOnUiThread { stop("Lỗi: $reason") } }
    override fun onNewBitrate(bitrate: Long) { show("LIVE ${bitrate / 1000} kbps") }
    override fun onDisconnect() { show("Đã ngắt kết nối") }
    override fun onAuthError() { runOnUiThread { stop("Sai tài khoản hoặc mật khẩu") } }
    override fun onAuthSuccess() { show("Xác thực xong") }

    override fun onDestroy() {
        stream?.release()
        super.onDestroy()
    }
}
