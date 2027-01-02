package com.example.irlcam

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.location.*
import com.pedro.encoder.input.gl.render.filters.`object`.ImageObjectFilterRender
import com.pedro.common.VideoCodec
import com.pedro.encoder.input.audio.CustomAudioEffect
import android.graphics.drawable.GradientDrawable
import android.net.*
import android.hardware.camera2.CameraCharacteristics as CC
import android.hardware.camera2.CameraManager
import android.os.*
import android.provider.MediaStore
import android.text.InputType
import android.view.*
import android.widget.*
import android.webkit.WebView
import android.webkit.WebViewClient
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
private val ACCENT = Color.rgb(108, 77, 255)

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
    private lateinit var blurBar: LinearLayout
    private lateinit var vpnButton: Button
    private val overlay = ImageObjectFilterRender()
    private var overlayOn = false
    private var brb = false
    private var userMuted = false
    private var speed = 0
    private var sentBytes = 0L
    private var targetFps = 30
    private var frontMin = 1f
    private var zoomAnim: android.animation.ValueAnimator? = null
    private var vpnShown = false
    private var remote: View? = null
    private var askedExtra = false
    private lateinit var sunBar: LinearLayout
    private lateinit var sun: SeekBar
    private var cooling = false
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { drawOverlay(); val vpn = vpnOn(); if (vpn != vpnShown) { vpnShown = vpn; mark(vpnButton, vpn) }; handler.postDelayed(this, 1000) }
    }
    private val gps = object : LocationListener {
        override fun onLocationChanged(l: Location) { speed = (l.speed * 3.6f).toInt() }
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) { speed = 0 }
    }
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
    private fun pill(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(16).toFloat(); setStroke(dp(1), Color.argb(55, 255, 255, 255)) }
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
        val grid = GridLayout(this).apply { columnCount = 3 }
        fun icon(btn: Button, res: Int) {
            btn.text = ""; btn.foreground = getDrawable(res); btn.foregroundGravity = Gravity.CENTER
            grid.addView(btn, GridLayout.LayoutParams().apply {
                width = dp(50); height = dp(48); setMargins(dp(4), dp(4), dp(4), dp(4))
            })
        }
        icon(control("") { settings() }, R.drawable.ic_settings); icon(control("") { torch(it) }, R.drawable.ic_torch)
        icon(control("") { mute(it) }, R.drawable.ic_mic); icon(control("") { flip() }, R.drawable.ic_flip)
        icon(rec, R.drawable.ic_record); icon(control("") { face(it) }, R.drawable.ic_face)
        icon(control("") { pause(it) }, R.drawable.ic_brb); icon(control("") { lock() }, R.drawable.ic_lock)
        icon(control("") { snapshot() }, R.drawable.ic_photo)
        icon(control("") { exposure(it) }, R.drawable.ic_sun); icon(control("") { openRemote() }, R.drawable.ic_remote)
        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = pill(Color.argb(90, 0, 0, 0))
            addView(grid)
            vpnButton = control("") { tailscale() }.apply {
                foreground = getDrawable(R.drawable.ic_vpn); foregroundGravity = Gravity.CENTER
            }
            addView(LinearLayout(context).apply { add(vpnButton, 50); add(live, 108) })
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
        sun = SeekBar(this)
        sun.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) camera.setExposure(value + (info(lens.id)?.get(CC.CONTROL_AE_COMPENSATION_RANGE)?.lower ?: 0))
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
        sunBar = LinearLayout(this).apply {
            background = pill(DARK); gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE
            setPadding(dp(14), dp(2), dp(6), dp(2))
            addView(TextView(context).apply { text = "Sáng"; setTextColor(Color.WHITE) })
            addView(sun, LinearLayout.LayoutParams(dp(200), dp(36)))
        }
        faceFilter.strength = prefs.getInt("blur", 60) / 100f
        blurBar = LinearLayout(this).apply {
            background = pill(DARK); gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE
            setPadding(dp(14), dp(2), dp(6), dp(2))
            addView(TextView(context).apply { text = "Độ mờ"; setTextColor(Color.WHITE) })
            addView(SeekBar(context).apply {
                max = 100; progress = prefs.getInt("blur", 60)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                        faceFilter.strength = value / 100f
                        prefs.edit().putInt("blur", value).apply()
                    }
                    override fun onStartTrackingTouch(bar: SeekBar) {}
                    override fun onStopTrackingTouch(bar: SeekBar) {}
                })
            }, LinearLayout.LayoutParams(dp(200), dp(36)))
        }
        setContentView(FrameLayout(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(Color.BLACK)
            addView(preview, FrameLayout.LayoutParams(-1, -1))
            addView(top, at(Gravity.TOP or Gravity.START))
            addView(side, at(Gravity.END or Gravity.BOTTOM))
            addView(corner, at(Gravity.TOP or Gravity.END))
            addView(zoomBar, at(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            addView(blurBar, at(Gravity.BOTTOM or Gravity.START).apply { bottomMargin = dp(64) })
            addView(sunBar, at(Gravity.BOTTOM or Gravity.START).apply { bottomMargin = dp(112) })
            if (prefs.getBoolean("grid", false)) addView(object : View(context) {
                private val line = Paint().apply { color = 0x66FFFFFF; strokeWidth = 2f }
                override fun onDraw(canvas: Canvas) {
                    for (i in 1..2) {
                        canvas.drawLine(width * i / 3f, 0f, width * i / 3f, height.toFloat(), line)
                        canvas.drawLine(0f, height * i / 3f, width.toFloat(), height * i / 3f, line)
                    }
                }
            }, 1, FrameLayout.LayoutParams(-1, -1))
        })
        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                if (stream == null) return false
                val min = if (lens == Lens(mainId)) minZoom else frontMin
                setZoom(lens, (zoom * d.scaleFactor).coerceIn(min, maxZoom))
                return true
            }
        })
        preview.setOnTouchListener { v, e ->
            pinch.onTouchEvent(e)
            // chạm nhanh một ngón để lấy nét
            if (e.action == MotionEvent.ACTION_UP && e.eventTime - e.downTime < 200 && stream != null) camera.tapToFocus(v, e)
            true
        }
        val needed = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (needed.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) setup()
        else requestPermissions(needed, 1)
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, results: IntArray) {
        if (code == 2) {
            if (results.any { it == PackageManager.PERMISSION_GRANTED }) startGps()
            return
        }
        if (results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) setup()
        else status.text = "Cần quyền camera và micro"
    }

    private fun videoBitrate() = prefs.getInt("kbps", 3000).let { if (travel()) minOf(it, 2500) else it } * 1000
    private fun travel() = prefs.getBoolean("travel", false)

    private fun setup() {
        camera = Camera2Source(this)
        val s = GenericStream(this, this, camera, mic)
        val (w, h) = listOf(1280 to 720, 1920 to 1080, 854 to 480)[if (travel()) 0 else prefs.getInt("res", 0)]
        val want60 = !travel() && prefs.getInt("fps", 0) == 1
        val can60 = info("0")?.get(CC.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.any { it.upper >= 60 } == true
        val fps = if (want60 && can60) 60 else 30
        targetFps = fps
        if (prefs.getBoolean("h265", false)) s.setVideoCodec(VideoCodec.H265)
        if (!s.prepareVideo(w, h, videoBitrate(), fps, listOf(2, 1, 4)[prefs.getInt("gop", 0)]) || !s.prepareAudio(48000, true, listOf(128_000, 96_000, 192_000)[prefs.getInt("abit", 0)])) {
            status.text = "Máy không hỗ trợ cấu hình này, hãy đổi trong Cài đặt"
            return
        }
        s.getStreamClient().resizeCache(600)
        s.getGlInterface().forceFpsLimit(fps)
        s.startPreview(preview, true)
        if (want60 && !can60) status.text = "Camera chỉ cho app ngoài 30 FPS, đang chạy 30"
        stream = s
        addZoomButtons()
        updateOverlay()
        handler.post(tick)
        startGps()
        stabilize()
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(netWatcher)
    }

    // Camera phải mở xong mới bật chống rung được
    private fun stabilize() {
        if (prefs.getBoolean("stab", true)) handler.postDelayed({ camera.enableOpticalVideoStabilization(); camera.enableVideoStabilization() }, 1200)
    }

    private var lastNetwork: Network? = null
    private val netWatcher = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val changed = lastNetwork != null && lastNetwork != network
            lastNetwork = network
            // SRTLA tự quản lý đường mạng, còn lại thì nối lại ngay khi đổi mạng
            if (changed) runOnUiThread {
                val s = stream
                if (s != null && s.isStreaming && srtla == null) s.getStreamClient().reTry(500, "Đổi mạng")
            }
        }
    }

    private fun keepAlive() {
        val intent = Intent(this, LiveService::class.java)
        if (stream?.let { it.isStreaming || it.isRecording } == true) runCatching { startService(intent) }
        else stopService(intent)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (remote != null) closeRemote() else if (stream?.isStreaming == true) moveTaskToBack(true) else super.onBackPressed()
    }

    private fun manager() = getSystemService(CAMERA_SERVICE) as CameraManager
    // Nhớ lại thông số camera, dò lại mỗi lần lật cam sẽ làm khựng màn hình
    private val infoCache = HashMap<String, CC?>()
    private fun info(id: String) = infoCache.getOrPut(id) { runCatching { manager().getCameraCharacteristics(id) }.getOrNull() }
    // Dò cả ID không được liệt kê, phòng khi hãng ẩn camera phụ
    private fun cameraIds() = allIds
    private val allIds by lazy {
        (manager().cameraIdList.toList() + (0..63).map { it.toString() }).distinct().filter { info(it) != null }
    }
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
        if (minZoom < 1f) addButton(minZoom) { smoothZoom(Lens(mainId), minZoom) }
        else findWide()?.let { (wide, ratio) -> addButton(ratio) { smoothZoom(wide, 1f) } }
        listOf(0.8f, 1f, 2f, 4f).filter { it >= minZoom }.filter { it <= maxZoom }.forEach { z -> addButton(z) { smoothZoom(Lens(mainId), z) } }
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

    // Chuyển mức zoom trượt dần thay vì nhảy cái một
    private fun smoothZoom(target: Lens, level: Float) {
        zoomAnim?.cancel()
        if (target != lens) return setZoom(target, level)
        zoomAnim = android.animation.ValueAnimator.ofFloat(zoom, level).apply {
            duration = 350
            addUpdateListener { setZoom(target, it.animatedValue as Float) }
            start()
        }
    }

    private fun setZoom(target: Lens, level: Float) {
        if (target != lens) {
            if (lens.physical != null) camera.openPhysicalCamera(null)
            if (target.id != lens.id) camera.openCameraId(target.id)
            if (target.physical != null) camera.openPhysicalCamera(target.physical)
            lens = target
            stabilize()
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
        userMuted = mic.isMuted()
        b.foreground = getDrawable(if (mic.isMuted()) R.drawable.ic_mic_off else R.drawable.ic_mic)
        mark(b, mic.isMuted())
    }

    private fun flip() {
        if (stream == null) return
        val front = cameraIds().firstOrNull { info(it)?.get(CC.LENS_FACING) == CC.LENS_FACING_FRONT } ?: return
        val toBack = lens.id == front
        zoomBar.removeAllViews()
        if (toBack) { smoothZoom(Lens(mainId), 1f); addZoomButtons() } else addFrontButtons(front)
    }

    private fun addFrontButtons(front: String) {
        val low = info(front)?.let { zoomRange(it) }?.lower ?: 1f
        // Máy không cho xuống dưới 1.0 thì 1.0 đã là góc rộng nhất, app camera gốc thường ghi là 0.8x
        val scale = if (low < 1f) 1f else 1.25f
        frontMin = low
        setZoom(Lens(front), low)
        listOf(if (low < 1f) low else 0.8f, 1f, 2f).forEach { v -> addButton(v) { smoothZoom(Lens(front), v * scale) } }
    }

    private fun record() {
        val s = stream ?: return
        if (s.isRecording) {
            s.stopRecord()
            rec.foreground = getDrawable(R.drawable.ic_record); mark(rec, false)
            if (!s.isStreaming) meter.listen()
            recording?.let { saveToGallery(it) }
            keepAlive()
        } else {
            val file = File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), "irl_${System.currentTimeMillis()}.mp4")
            meter.release()
            runCatching { s.startRecord(file.path, listener = RecordController.Listener { }) }
                .onSuccess { recording = file; rec.foreground = getDrawable(R.drawable.ic_stop); mark(rec, true); keepAlive() }
                .onFailure { status.text = "Không ghi được: ${it.message}" }
        }
    }

    private fun saveToGallery(file: File) {
        if (Build.VERSION.SDK_INT < 29) return
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/PhosDroid")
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
            CheckBox(this).apply { text = t; isChecked = prefs.getBoolean(key, key !in listOf("h265", "hud", "travel", "backup", "grid")) }.also { box.addView(it) }
        val text = InputType.TYPE_CLASS_TEXT
        val slot = choice("Hồ sơ máy chủ", listOf("Máy chủ 1", "Máy chủ 2", "Máy chủ 3"), "profile")
        val url = field("Máy chủ (srt://, srtla://, rtmp://)", prefs.getString("url", "")!!, text or InputType.TYPE_TEXT_VARIATION_URI)
        val key = field("Streamid / stream key (để trống nếu link đã có)", prefs.getString("key", "")!!, text or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val latency = field("SRT latency (ms)", prefs.getInt("latency", 2000).toString(), InputType.TYPE_CLASS_NUMBER)
        val pass = field("SRT passphrase (nếu có)", prefs.getString("pass", "")!!, text or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        slot.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            var last = prefs.getInt("profile", 0)
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, i: Int, id: Long) {
                if (i == last) return
                last = i
                // hồ sơ đang dùng mà chưa lưu riêng thì lấy giá trị hiện tại, khỏi bị xóa trắng
                fun saved(name: String) =
                    prefs.getString("$name$i", if (i == prefs.getInt("profile", 0)) prefs.getString(name, "") else "") ?: ""
                url.setText(saved("url")); key.setText(saved("key")); pass.setText(saved("pass"))
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        val kbps = field("Bitrate video (kbps)", prefs.getInt("kbps", 3000).toString(), InputType.TYPE_CLASS_NUMBER)
        val res = choice("Độ phân giải", listOf("720p", "1080p", "480p"), "res")
        val fps = choice("FPS", listOf("30", "60"), "fps")
        val h265 = check("Nén H.265 (nhẹ mạng hơn, máy chủ phải hỗ trợ)", "h265")
        val hud = check("Hiện giờ và tốc độ GPS trên stream", "hud")
        val caption = field("Chữ hiện trên stream (tên, kênh...)", prefs.getString("title", "")!!, text)
        val away = field("Chữ màn hình tạm nghỉ", prefs.getString("brb", "Quay lại ngay")!!, text)
        val pc = field("Máy tính (TailRemote), ví dụ pc.tail123.ts.net", prefs.getString("pc", "")!!, text or InputType.TYPE_TEXT_VARIATION_URI)
        val gop = choice("Keyframe", listOf("2 giây", "1 giây", "4 giây"), "gop")
        val abit = choice("Âm thanh", listOf("128 kbps", "96 kbps", "192 kbps"), "abit")
        val gridBox = check("Lưới căn khung hình", "grid")
        val confirm = check("Hỏi trước khi dừng live", "confirm")
        val travelBox = check("Chế độ đi xa: 720p30, tối đa 2500 kbps (≈1,2 GB/giờ), latency từ 4000 ms", "travel")
        val backup = check("Tự ghi dự phòng vào máy khi live", "backup")
        val stab = check("Chống rung", "stab")
        val retry = check("Tự kết nối lại", "retry")
        val abr = check("Tự giảm bitrate khi mạng yếu", "abr")
        AlertDialog.Builder(this).setTitle("Cài đặt").setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Lưu") { _, _ ->
                prefs.edit()
                    .putString("url", url.text.toString().trim()).putString("key", key.text.toString().trim())
                    .putInt("kbps", (kbps.text.toString().toIntOrNull() ?: 3000).coerceIn(300, 20000))
                    .putInt("latency", (latency.text.toString().toIntOrNull() ?: 2000).coerceIn(120, 15000))
                    .putString("pass", pass.text.toString())
                    .putInt("profile", slot.selectedItemPosition)
                    .putString("url${slot.selectedItemPosition}", url.text.toString().trim())
                    .putString("key${slot.selectedItemPosition}", key.text.toString().trim())
                    .putString("pass${slot.selectedItemPosition}", pass.text.toString())
                    .putInt("res", res.selectedItemPosition).putInt("fps", fps.selectedItemPosition)
                    .putBoolean("h265", h265.isChecked).putBoolean("hud", hud.isChecked)
                    .putString("title", caption.text.toString()).putString("brb", away.text.toString()).putBoolean("travel", travelBox.isChecked).putBoolean("backup", backup.isChecked)
                    .putBoolean("stab", stab.isChecked).putBoolean("retry", retry.isChecked).putString("pc", pc.text.toString().trim())
                    .putInt("gop", gop.selectedItemPosition).putInt("abit", abit.selectedItemPosition)
                    .putBoolean("grid", gridBox.isChecked).putBoolean("confirm", confirm.isChecked).putBoolean("abr", abr.isChecked).apply()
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
        param("latency", prefs.getInt("latency", 2000).let { if (travel()) maxOf(it, 4000) else it }.toString())
        param("passphrase", prefs.getString("pass", "")!!)
        if (!url.startsWith("srtla://")) return url
        val uri = Uri.parse(url)
        require(uri.port > 0)
        val relay = Srtla(uri.host!!, uri.port)
        srtla = relay
        // Địa chỉ Tailscale chỉ đi được qua VPN nên không tách ra Wi-Fi/4G
        if (uri.host!!.startsWith("100.") || uri.host!!.endsWith(".ts.net")) {
            relay.addLink("VPN") {}
            return "srt://127.0.0.1:${relay.localPort()}${uri.encodedPath.orEmpty()}?${uri.encodedQuery}"
        }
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
        if (s.isStreaming) {
            if (!prefs.getBoolean("confirm", true)) return stop("Đã dừng")
            AlertDialog.Builder(this).setMessage("Dừng live?")
                .setPositiveButton("Dừng") { _, _ -> stop("Đã dừng") }.setNegativeButton("Live tiếp", null).show()
            return
        }
        val server = prefs.getString("url", "")!!
        val key = prefs.getString("key", "")!!
        if (listOf("rtmp://", "rtmps://", "srt://", "srtla://").none { server.startsWith(it) }) return settings()
        bitrateAdapter.setMaxBitrate(videoBitrate())
        bitrateAdapter.reset()
        sentBytes = 0
        s.getStreamClient().setReTries(if (travel() || prefs.getBoolean("retry", true)) Int.MAX_VALUE else 0)
        meter.release()
        s.startStream(runCatching { target(server, key) }.getOrElse { return stop("Link sai, cần dạng srtla://host:port") })
        live.text = "DỪNG"
        keepAlive()
        if (prefs.getBoolean("backup", false) && !s.isRecording) record()
    }

    private fun stop(message: String) {
        stream?.stopStream()
        closeSrtla()
        if (stream?.isRecording != true) meter.listen()
        live.text = "LIVE"
        if (prefs.getBoolean("backup", false) && stream?.isRecording == true) record()
        keepAlive()
        timer.stop(); timer.visibility = View.GONE
        status.text = message
    }

    private fun ui(block: () -> Unit) = runOnUiThread { block() }
    override fun onConnectionStarted(url: String) = ui { status.text = "Đang kết nối..." }
    override fun onConnectionSuccess() = ui {
        status.text = "● LIVE"
        if (timer.visibility != View.VISIBLE) timer.base = SystemClock.elapsedRealtime()
        timer.visibility = View.VISIBLE; timer.start()
    }
    override fun onConnectionFailed(reason: String) = ui {
        val s = stream
        if (s != null && s.isStreaming) {
            if (s.getStreamClient().reTry(3000, reason)) status.text = "Mất kết nối, đang thử lại: $reason"
            else stop("Lỗi: $reason")
        }
    }
    override fun onNewBitrate(bitrate: Long) = ui {
        if (prefs.getBoolean("abr", true)) bitrateAdapter.adaptBitrate(bitrate, stream?.getStreamClient()?.hasCongestion() == true)
        sentBytes += bitrate / 8
        val hot = Build.VERSION.SDK_INT >= 29 &&
            getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
        if (hot != cooling) { // máy nóng thì hạ xuống 24 FPS, nguội thì trả lại
            cooling = hot
            stream?.getGlInterface()?.forceFpsLimit(if (hot) 24 else targetFps)
        }
        val net = getSystemService(ConnectivityManager::class.java).let { it.getNetworkCapabilities(it.activeNetwork) }
        val roaming = Build.VERSION.SDK_INT >= 28 && net?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING) == false
        status.text = "● LIVE ${bitrate / 1000} kbps · ${sentBytes / 1_000_000} MB" + (if (roaming) " · ROAMING" else "") +
            (if (hot) " · NÓNG, đang chạy 24 FPS" else "") + (srtla?.stats() ?: "")
    }
    // Thư viện gọi hàm này cả khi app tự dừng, nên không ghi đè thông báo lỗi
    override fun onDisconnect() {}
    override fun onAuthError() = ui { stop("Sai tài khoản hoặc mật khẩu") }
    override fun onAuthSuccess() {}

    private fun face(b: Button) {
        val s = stream ?: return
        val next = (faceMode + 1) % 5
        faceFilter.setMode(next == 2 || next == 4, next >= 3)
        if (next == 0) s.getGlInterface().removeFilter(faceFilter)
        else if (faceMode == 0) s.getGlInterface().addFilter(0, faceFilter)
        faceMode = next
        blurBar.visibility = if (next > 0) View.VISIBLE else View.GONE
        status.text = listOf("Đã tắt che", "Làm mờ mặt", "Pixel mặt", "Mờ nền, chừa mặt", "Pixel nền, chừa mặt")[next]
        mark(b, next > 0)
    }

    private var drawn = ""

    private fun drawOverlay() {
        if (!overlayOn) return
        val hud = prefs.getBoolean("hud", false)
        val time = if (brb || hud) System.currentTimeMillis() / 60000 else 0L
        val content = "$brb $time ${if (hud) speed else 0}"
        if (content == drawn) return
        drawn = content
        val bitmap = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(0.5f, 0.5f) // ảnh chữ nhỏ bằng 1/4, nạp lên GPU nhẹ hơn
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = 34f; isFakeBoldText = true; setShadowLayer(6f, 0f, 2f, Color.BLACK)
        }
        val clock = android.text.format.DateFormat.format("HH:mm", System.currentTimeMillis()).toString()
        if (brb) {
            canvas.drawColor(Color.rgb(23, 18, 43))
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText(clock, 640f, 440f, paint)
            paint.textSize = 72f
            canvas.drawText(prefs.getString("brb", "Quay lại ngay")!!, 640f, 360f, paint)
        } else {
            var y = 690f
            if (prefs.getBoolean("hud", false)) { canvas.drawText("$clock  ·  $speed km/h", 30f, y, paint); y -= 46f }
            canvas.drawText(prefs.getString("title", "")!!, 30f, y, paint)
        }
        overlay.setImage(bitmap)
    }

    private fun updateOverlay() {
        val gl = stream?.getGlInterface() ?: return
        val need = brb || prefs.getBoolean("hud", false) || prefs.getString("title", "")!!.isNotEmpty()
        val add = need && !overlayOn
        if (!need && overlayOn) gl.removeFilter(overlay)
        overlayOn = need
        drawn = ""
        drawOverlay()
        if (add) gl.addFilter(overlay)
    }

    private fun startGps() {
        val hud = prefs.getBoolean("hud", false)
        val need = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (hud) need.addAll(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        need.removeAll { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty() && !askedExtra) {
            askedExtra = true
            requestPermissions(need.toTypedArray(), 2)
            return
        }
        if (!hud) return
        runCatching {
            getSystemService(LocationManager::class.java)
                .requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, gps)
        }
    }

    private fun pause(b: Button) {
        if (stream == null) return
        brb = !brb
        if (brb) mic.mute() else if (!userMuted) mic.unMute()
        mark(b, brb)
        updateOverlay()
        status.text = if (brb) "Tạm nghỉ: đã che hình và tắt mic" else "Đã quay lại"
    }

    private fun lock() {
        val root = preview.parent as FrameLayout
        root.addView(TextView(this).apply {
            text = "Đã khóa cảm ứng · giữ để mở"; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, dp(60), 0, 0)
            setOnLongClickListener { root.removeView(it); brightness(-1f); true }
        }, FrameLayout.LayoutParams(-1, -1))
        brightness(0.02f) // tiết kiệm pin, đỡ nóng khi đi đường dài
    }

    private fun brightness(value: Float) {
        window.attributes = window.attributes.apply { screenBrightness = value }
    }

    private fun snapshot() {
        stream?.getGlInterface()?.takePhoto { bitmap ->
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "phos_${System.currentTimeMillis()}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            }
            thread {
                val ok = runCatching {
                    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
                    contentResolver.openOutputStream(uri)!!.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                }.isSuccess
                runOnUiThread { status.text = if (ok) "Đã lưu ảnh" else "Không lưu được ảnh" }
            }
        }
    }

    private fun vpnOn(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java)
        return manager.allNetworks.any {
            manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    }

    // Bật/tắt VPN của app Tailscale mà không phải mở nó ra
    private fun tailscale() {
        if (stream?.isStreaming == true) {
            status.text = "Dừng live trước khi đổi VPN"
            return
        }
        val app = "com.tailscale.ipn"
        if (packageManager.getLaunchIntentForPackage(app) == null) {
            status.text = "Cài Tailscale và đăng nhập một lần trước"
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$app"))) }
            return
        }
        val on = vpnOn()
        val action = "$app." + if (on) "DISCONNECT_VPN" else "CONNECT_VPN"
        runCatching { startActivity(Intent(action).setPackage(app)) }
            .onFailure { sendBroadcast(Intent(action).setClassName(app, "$app.IPNReceiver")) }
        status.text = if (on) "Đang tắt Tailscale..." else "Đang bật Tailscale..."
    }

    private fun exposure(b: Button) {
        if (stream == null) return
        val show = sunBar.visibility != View.VISIBLE
        val range = info(lens.id)?.get(CC.CONTROL_AE_COMPENSATION_RANGE)
        if (show && range != null) {
            sun.max = range.upper - range.lower
            sun.progress = camera.getExposure() - range.lower
        }
        sunBar.visibility = if (show) View.VISIBLE else View.GONE
        mark(b, show)
    }

    // Điều khiển máy tính qua trang web của TailRemote, live vẫn chạy phía dưới
    private fun openRemote() {
        var address = prefs.getString("pc", "")!!
        if (address.isEmpty()) {
            status.text = "Nhập địa chỉ máy tính trong Cài đặt"
            return
        }
        if (!address.startsWith("http")) address = "https://$address"
        if (!address.substringAfter("://").trimEnd('/').contains(':')) address = address.trimEnd('/') + ":7443"
        if (!vpnOn() && (".ts.net" in address || "//100." in address)) tailscale()
        val web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = WebViewClient()
            loadUrl(address)
        }
        val box = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(web, FrameLayout.LayoutParams(-1, -1))
            val label = if (stream?.isStreaming == true) "✕ LIVE" else "✕"
            addView(control(label) { closeRemote() },
                FrameLayout.LayoutParams(dp(76), dp(34), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        }
        (preview.parent as FrameLayout).addView(box, FrameLayout.LayoutParams(-1, -1))
        remote = box
    }

    private fun closeRemote() {
        val box = remote as? FrameLayout ?: return
        (box.parent as FrameLayout).removeView(box)
        (box.getChildAt(0) as WebView).destroy()
        remote = null
    }

    // Nút âm lượng để zoom khi cầm một tay
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val up = keyCode == KeyEvent.KEYCODE_VOLUME_UP
        if (stream != null && remote == null && (up || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            val min = if (lens == Lens(mainId)) minZoom else frontMin
            setZoom(lens, (zoom * if (up) 1.1f else 0.91f).coerceIn(min, maxOf(min, maxZoom)))
            return true
        }
        return super.onKeyDown(keyCode, event)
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
        if (stream != null) getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(netWatcher)
        stopService(Intent(this, LiveService::class.java))
        handler.removeCallbacks(tick)
        getSystemService(LocationManager::class.java).removeUpdates(gps)
        stream?.release()
        closeSrtla()
        super.onDestroy()
    }
}
