package com.rollo36.camara

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RenderEffect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.CameraCaptureSession
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.AttributeSet
import android.util.Size
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.rollo36.camara.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Contenedor 3:4 para el visor (las fotos salen en 4:3). */
class AspectFrame(ctx: Context, attrs: AttributeSet?) : FrameLayout(ctx, attrs) {
    /** Alto reservado debajo (la franja de LEDs del ocular). */
    var reserve = 0
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (MeasureSpec.getSize(heightMeasureSpec) - reserve).coerceAtLeast(1)
        var fw = w
        var fh = w * 4 / 3
        if (fh > h) { fh = h; fw = h * 3 / 4 }
        super.onMeasure(MeasureSpec.makeMeasureSpec(fw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(fh, MeasureSpec.EXACTLY))
    }
}

@OptIn(ExperimentalCamera2Interop::class)
class MainActivity : ComponentActivity() {

    private lateinit var b: ActivityMainBinding
    private val prefs by lazy { getSharedPreferences("rollo36", MODE_PRIVATE) }
    private val sound by lazy { AnalogSound(applicationContext) }
    private val analysisExec = Executors.newSingleThreadExecutor()

    private lateinit var dial: DialView
    private lateinit var meter: MeterView
    private lateinit var overlay: ViewfinderOverlay
    private lateinit var led: LedBarView
    private var apertureText = "1.8"
    private val canisters = mutableListOf<CanisterView>()

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null

    // ---- estado
    private var stock = FilmStock.ALL[0]
    private var frame = 1
    private var roll = 1
    private var manual = false
    private var backLens = true
    private var flashMode = ImageCapture.FLASH_MODE_OFF
    private var busyShutter = false
    private var rewinding = false

    // ---- capacidades del sensor
    private var manualSupported = false
    private var isoValues = listOf(100, 200, 400, 800, 1600)
    private var shutterValues = listOf<Pair<String, Long>>()
    private var focusValues = listOf<Pair<String, Float>>()
    private var evStep = 1f / 3f
    private var evRange = -6..6

    private val wbModes = listOf(
        "AUTO" to CaptureRequest.CONTROL_AWB_MODE_AUTO,
        "DÍA" to CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT,
        "NUBLADO" to CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT,
        "SOMBRA" to CaptureRequest.CONTROL_AWB_MODE_SHADE,
        "TUNGST." to CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT,
        "FLUOR." to CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT,
    )

    private var isoIdx = 0
    private var shIdx = 0
    private var evIdx = 0
    private var focusIdx = 0
    private var wbIdx = 0
    private var tab = "EV"
    @Volatile private var peaking = false

    @Volatile private var liveExposureNs = 8_000_000L
    @Volatile private var liveIso = 200
    private var lastLcdUpdate = 0L

    // ---- revelado en cola
    private val labMutex = Mutex()
    private var pending = 0
    private var lastUri: Uri? = null

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res[Manifest.permission.CAMERA] == true) startCamera() else showPermissionHint()
    }

    private val pickLauncher = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) developImported(uri)
    }

    private val orientationListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(o: Int) {
                if (o == ORIENTATION_UNKNOWN) return
                val rot = when (o) {
                    in 45 until 135 -> Surface.ROTATION_270
                    in 135 until 225 -> Surface.ROTATION_180
                    in 225 until 315 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                imageCapture?.targetRotation = rot
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.root.background = android.graphics.drawable.BitmapDrawable(resources, leather()).apply {
            setTileModeXY(android.graphics.Shader.TileMode.REPEAT, android.graphics.Shader.TileMode.REPEAT)
        }
        ViewCompat.setOnApplyWindowInsetsListener(b.root) { v, insets ->
            val s = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(s.left, s.top, s.right, s.bottom)
            insets
        }

        loadState()
        buildWidgets()
        buildStockRow()
        wireButtons()
        sound.enabled = prefs.getBoolean("sound", true)
        // los botones de volumen del teléfono controlan el volumen de los sonidos de la cámara
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else requestPerms()
    }

    override fun onResume() { super.onResume(); orientationListener.enable() }
    override fun onPause() { super.onPause(); orientationListener.disable(); saveState() }

    private fun requestPerms() {
        val perms = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT <= 28) perms += Manifest.permission.WRITE_EXTERNAL_STORAGE
        permLauncher.launch(perms.toTypedArray())
    }

    private fun showPermissionHint() {
        b.permissionText.visibility = View.VISIBLE
        b.permissionText.setOnClickListener {
            val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            startActivity(intent)
        }
    }

    // ------------------------------------------------------------------ estado

    private fun loadState() {
        stock = FilmStock.byId(prefs.getString("stock", null))
        frame = prefs.getInt("frame", 1)
        roll = prefs.getInt("roll", 1)
        manual = prefs.getBoolean("manual", false)
        backLens = prefs.getBoolean("back", true)
        flashMode = prefs.getInt("flash", ImageCapture.FLASH_MODE_OFF)
        isoIdx = prefs.getInt("iso", -1)
        shIdx = prefs.getInt("sh", -1)
        evIdx = prefs.getInt("ev", 0)
        wbIdx = prefs.getInt("wb", 0)
        focusIdx = 0
        tab = if (manual) "ISO" else "EV"
    }

    private fun saveState() {
        prefs.edit()
            .putString("stock", stock.id).putInt("frame", frame).putInt("roll", roll)
            .putBoolean("manual", manual).putBoolean("back", backLens).putInt("flash", flashMode)
            .putInt("iso", isoIdx).putInt("sh", shIdx).putInt("ev", evIdx).putInt("wb", wbIdx)
            .apply()
    }

    // ------------------------------------------------------------------ interfaz

    private fun leather(): Bitmap {
        val n = noiseBitmap(128, 3, false)
        val px = IntArray(128 * 128)
        n.getPixels(px, 0, 128, 0, 0, 128, 128)
        for (i in px.indices) {
            val g = (px[i] and 255) - 128
            px[i] = android.graphics.Color.rgb(26 + g / 14, 22 + g / 15, 19 + g / 16)
        }
        return Bitmap.createBitmap(px, 128, 128, Bitmap.Config.ARGB_8888)
    }

    private fun buildWidgets() {
        overlay = ViewfinderOverlay(this)
        b.finder.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        b.finder.clipToOutline = true
        b.finder.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, 6 * resources.displayMetrics.density)
            }
        }
        b.finder.reserve = (40 * resources.displayMetrics.density).toInt()  // 30dp LEDs + 8dp margen + 2
        led = LedBarView(this)
        b.ledHolder.addView(led, FrameLayout.LayoutParams(-1, -1))
        meter = MeterView(this)
        b.meterHolder.addView(meter, FrameLayout.LayoutParams(-1, -1))
        dial = DialView(this)
        b.dialHolder.addView(dial, FrameLayout.LayoutParams(-1, -1))
        dial.onTick = { sound.tick() }
        dial.onChange = { onDialChanged(it) }
        b.preview.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        b.preview.scaleType = PreviewView.ScaleType.FILL_CENTER
        applyLook()
    }

    private fun buildStockRow() {
        val d = resources.displayMetrics.density
        FilmStock.ALL.forEach { s ->
            val v = CanisterView(this, s)
            v.contentDescription = "${s.name} ${s.iso}"
            v.setOnClickListener { selectStock(s) }
            v.setOnLongClickListener {
                Toast.makeText(this, "${s.name} ${s.iso} · ${s.kind}\n${s.note}", Toast.LENGTH_LONG).show(); true
            }
            canisters += v
            b.stockRow.addView(v, LinearLayout.LayoutParams((58 * d).toInt(), -1))
        }
        refreshCanisters()
    }

    private fun refreshCanisters() {
        canisters.forEach { it.selectedState = it.stock.id == stock.id }
        b.stockName.text = "${stock.name} ${stock.iso}"
        updateCounter()
    }

    private fun selectStock(s: FilmStock) {
        if (s.id == stock.id || rewinding) return
        b.root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (frame > 1) {
            rewind { loadStock(s) }
        } else loadStock(s)
    }

    private fun loadStock(s: FilmStock) {
        stock = s
        refreshCanisters()
        applyLook()
        sound.wind()
        saveState()
    }

    /** El visor aproxima el carrete en vivo (filtro de color en GPU + grano animado). */
    private fun applyLook() {
        val cm = stock.previewMatrix()
        if (Build.VERSION.SDK_INT >= 31) {
            b.preview.setRenderEffect(RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(cm)))
        } else {
            b.preview.setLayerType(View.LAYER_TYPE_HARDWARE, Paint().apply { colorFilter = ColorMatrixColorFilter(cm) })
        }
        overlay.setLook(stock)
    }

    private fun updateCounter() {
        b.frameCount.text = String.format("%02d", frame.coerceAtMost(36))
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun wireButtons() {
        b.shutterBtn.setOnClickListener { shoot() }
        b.thumb.setOnClickListener {
            lastUri?.let { uri ->
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
            }
        }
        b.modeBtn.setOnClickListener {
            if (!manual && !manualSupported) {
                Toast.makeText(this, "Este teléfono no permite ISO y velocidad manuales. Usa EV y BLANCO en modo A.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            manual = !manual
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            sound.tick()
            tab = if (manual) "ISO" else "EV"
            refreshMode()
            applyCameraSettings()
        }
        b.flashBtn.setOnClickListener {
            flashMode = when (flashMode) {
                ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
                ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                else -> ImageCapture.FLASH_MODE_OFF
            }
            imageCapture?.flashMode = flashMode
            refreshFlash()
            sound.tick()
        }
        b.flipBtn.setOnClickListener {
            backLens = !backLens
            focusIdx = 0
            sound.tick()
            bindCamera()
        }
        b.settingsBtn.setOnClickListener { showSettings(it) }

        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val cam = camera ?: return false
                val z = cam.cameraInfo.zoomState.value?.zoomRatio ?: 1f
                cam.cameraControl.setZoomRatio(z * d.scaleFactor)
                return true
            }
        })
        b.preview.setOnTouchListener { _, e ->
            scaleDetector.onTouchEvent(e)
            if (e.actionMasked == android.view.MotionEvent.ACTION_UP && !scaleDetector.isInProgress && e.pointerCount == 1) {
                tapFocus(e.x, e.y)
            }
            true
        }
        refreshFlash()
    }

    private fun refreshFlash() {
        b.flashText.text = when (flashMode) {
            ImageCapture.FLASH_MODE_AUTO -> "AUTO"
            ImageCapture.FLASH_MODE_ON -> "SÍ"
            else -> "NO"
        }
    }

    private fun showSettings(anchor: View) {
        val pm = PopupMenu(this, anchor, Gravity.END)
        pm.menuInflater.inflate(R.menu.settings, pm.menu)
        pm.menu.findItem(R.id.opt_date).isChecked = prefs.getBoolean("date", false)
        pm.menu.findItem(R.id.opt_border).isChecked = prefs.getBoolean("border", false)
        pm.menu.findItem(R.id.opt_leaks).isChecked = prefs.getBoolean("leaks", true)
        pm.menu.findItem(R.id.opt_sound).isChecked = prefs.getBoolean("sound", true)
        pm.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.opt_import -> pickLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                R.id.opt_rewind -> if (!rewinding) rewind {}
                else -> {
                    val key = when (item.itemId) {
                        R.id.opt_date -> "date"; R.id.opt_border -> "border"; R.id.opt_leaks -> "leaks"; else -> "sound"
                    }
                    val v = !item.isChecked
                    prefs.edit().putBoolean(key, v).apply()
                    if (key == "sound") sound.enabled = v
                    Toast.makeText(this, item.title.toString() + if (v) ": sí" else ": no", Toast.LENGTH_SHORT).show()
                }
            }
            true
        }
        pm.show()
    }

    // ------------------------------------------------------------------ cámara

    private fun startCamera() {
        b.permissionText.visibility = View.GONE
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            provider = f.get()
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera() {
        val p = provider ?: return
        val ratio = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()

        val previewBuilder = Preview.Builder().setResolutionSelector(ratio)
        Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { liveExposureNs = it }
                result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { liveIso = it }
            }
        })
        val preview = previewBuilder.build().also { it.setSurfaceProvider(b.preview.surfaceProvider) }

        val capture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(ratio)
            .setFlashMode(flashMode)
            .build()
        imageCapture = capture

        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder().setResolutionStrategy(
                    ResolutionStrategy(Size(320, 240), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                ).build()
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        analysis.setAnalyzer(analysisExec) { img -> meterFrame(img) }

        val selector = if (backLens) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
        try {
            p.unbindAll()
            camera = try {
                p.bindToLifecycle(this, selector, preview, capture, analysis)
            } catch (e: Exception) {
                // algunos teléfonos no aguantan tres casos de uso a la vez: sin fotómetro
                p.bindToLifecycle(this, selector, preview, capture)
            }
        } catch (e: Exception) {
            Toast.makeText(this, "No se pudo abrir la cámara: ${e.message}", Toast.LENGTH_LONG).show()
            return
        }
        readCapabilities()
        refreshMode()
        applyCameraSettings()
        updatePeaking()
    }

    private fun readCapabilities() {
        val cam = camera ?: return
        val info = Camera2CameraInfo.from(cam.cameraInfo)
        val caps = info.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        manualSupported = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)

        val isoRange = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val allIso = listOf(25, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400)
        isoValues = if (isoRange != null) allIso.filter { it in isoRange.lower..isoRange.upper }.ifEmpty { listOf(isoRange.lower) } else allIso

        val expRange = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val allSh = listOf(
            "1\"" to 1_000_000_000L, "1/2" to 500_000_000L, "1/4" to 250_000_000L, "1/8" to 125_000_000L,
            "1/15" to 66_666_667L, "1/30" to 33_333_333L, "1/60" to 16_666_667L, "1/125" to 8_000_000L,
            "1/250" to 4_000_000L, "1/500" to 2_000_000L, "1/1000" to 1_000_000L, "1/2000" to 500_000L,
            "1/4000" to 250_000L, "1/8000" to 125_000L
        )
        shutterValues = if (expRange != null) allSh.filter { it.second in expRange.lower..expRange.upper } else allSh
        if (shutterValues.isEmpty()) shutterValues = allSh.subList(6, 10)

        info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull()?.let {
            apertureText = if (it == it.toInt().toFloat()) it.toInt().toString() else String.format(java.util.Locale.US, "%.1f", it)
        }
        val minFocus = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        // anillo de enfoque: de infinito a la distancia mínima, más pasos cerca (como un objetivo real)
        val steps = 32
        val dists = (0..steps).map { k ->
            val t = k / steps.toFloat()
            val d = minFocus * t * t
            focusLabel(d) to d
        }.distinctBy { it.first }
        focusValues = listOf("AF" to -1f) + if (minFocus > 0f) dists else emptyList()

        val es = cam.cameraInfo.exposureState
        if (es.isExposureCompensationSupported) {
            evStep = es.exposureCompensationStep.toFloat()
            evRange = es.exposureCompensationRange.lower..es.exposureCompensationRange.upper
        } else {
            evStep = 1f; evRange = 0..0
        }

        if (isoIdx !in isoValues.indices) isoIdx = isoValues.indexOfFirst { it >= stock.iso }.let { if (it < 0) isoValues.size - 1 else it }
        if (shIdx !in shutterValues.indices) shIdx = shutterValues.indexOfFirst { it.first == "1/125" }.coerceAtLeast(0)
        evIdx = evIdx.coerceIn(evRange.first, evRange.last)
        if (focusIdx !in focusValues.indices) focusIdx = 0
        if (manual && !manualSupported) manual = false
    }

    private fun focusLabel(diopters: Float): String {
        if (diopters <= 0.001f) return "∞"
        val m = 1f / diopters
        return when {
            m >= 10f -> "${m.roundToInt()}m"
            m >= 1f -> String.format(java.util.Locale.US, "%.1fm", m).replace(".0m", "m")
            else -> "${(m * 100).roundToInt()}cm"
        }
    }

    private fun evLabels(): List<String> = evRange.map { i ->
        val v = i * evStep
        when {
            i == 0 -> "±0"
            v > 0 -> "+" + fmtEv(v)
            else -> "−" + fmtEv(-v)
        }
    }

    private fun fmtEv(v: Float): String {
        val r = (v * 10).roundToInt() / 10f
        return if (r == r.toInt().toFloat()) r.toInt().toString() else r.toString()
    }

    private fun refreshMode() {
        b.modeBtn.text = if (manual) "M" else "A"
        b.flashBtn.alpha = if (manual) 0.35f else 1f
        val tabsList = if (manual) listOf("ISO", "VEL", "FOCO", "BLANCO") else listOf("EV", "FOCO", "BLANCO")
        if (tab !in tabsList) tab = tabsList[0]
        b.tabs.removeAllViews()
        val d = resources.displayMetrics.density
        tabsList.forEach { name ->
            val tv = TextView(this).apply {
                text = name
                typeface = mono(true)
                textSize = 12f
                letterSpacing = 0.1f
                setPadding((14 * d).toInt(), 0, (14 * d).toInt(), 0)
                gravity = Gravity.CENTER
                setTextColor(if (name == tab) 0xFFFFB03A.toInt() else 0xFF8A8276.toInt())
                setOnClickListener {
                    tab = name; sound.tick(); refreshMode()
                    if (name == "FOCO" && focusValues.size <= 1) {
                        Toast.makeText(this@MainActivity, "Esta cámara tiene enfoque fijo: no se puede enfocar a mano.", Toast.LENGTH_LONG).show()
                    }
                }
            }
            b.tabs.addView(tv, LinearLayout.LayoutParams(-2, -1))
        }
        when (tab) {
            "ISO" -> { dial.labels = isoValues.map { it.toString() }; dial.setIndex(isoIdx) }
            "VEL" -> { dial.labels = shutterValues.map { it.first }; dial.setIndex(shIdx) }
            "EV" -> { dial.labels = evLabels(); dial.setIndex(evIdx - evRange.first) }
            "FOCO" -> { dial.labels = focusValues.map { it.first }; dial.setIndex(focusIdx) }
            "BLANCO" -> { dial.labels = wbModes.map { it.first }; dial.setIndex(wbIdx) }
        }
        updateExposureText()
    }

    private fun onDialChanged(i: Int) {
        when (tab) {
            "ISO" -> isoIdx = i
            "VEL" -> shIdx = i
            "EV" -> evIdx = i + evRange.first
            "FOCO" -> focusIdx = i
            "BLANCO" -> wbIdx = i
        }
        applyCameraSettings()
        updateExposureText()
        updatePeaking()
    }

    /** El resalte de enfoque se enciende al enfocar a mano. */
    private fun updatePeaking() {
        peaking = focusIdx > 0
        overlay.manualFocus = if (focusIdx > 0) focusValues.getOrNull(focusIdx)?.first else null
        if (!peaking) overlay.setPeaking(null, 0, false)
    }

    private fun applyCameraSettings() {
        val cam = camera ?: return
        val opts = CaptureRequestOptions.Builder()
        opts.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, wbModes[wbIdx].second)
        if (manual && manualSupported) {
            val ns = shutterValues[shIdx].second
            opts.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            opts.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, isoValues[isoIdx])
            opts.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, ns)
            opts.setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, max(ns, 33_333_333L))
        }
        if (focusIdx > 0 && focusIdx in focusValues.indices) {
            opts.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            opts.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, focusValues[focusIdx].second)
        }
        Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(opts.build())
        if (!manual && cam.cameraInfo.exposureState.isExposureCompensationSupported) {
            cam.cameraControl.setExposureCompensationIndex(evIdx)
        }
        imageCapture?.flashMode = if (manual) ImageCapture.FLASH_MODE_OFF else flashMode
    }

    private fun tapFocus(x: Float, y: Float) {
        val cam = camera ?: return
        val mf = focusIdx > 0
        if (mf && manual) return  // todo manual: tocar no cambia nada
        val flags = (if (mf) 0 else FocusMeteringAction.FLAG_AF) or (if (manual) 0 else FocusMeteringAction.FLAG_AE)
        val point = b.preview.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point, flags)
            .setAutoCancelDuration(4, java.util.concurrent.TimeUnit.SECONDS).build()
        cam.cameraControl.startFocusAndMetering(action)
        overlay.focus(x, y)
        b.preview.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /** Fotómetro: brillo medio del canal Y comparado con el gris medio. */
    private fun meterFrame(img: ImageProxy) {
        try {
            val plane = img.planes[0]
            val buf = plane.buffer
            val rs = plane.rowStride
            var sum = 0L; var n = 0
            var y = 0
            while (y < img.height) {
                var x = 0
                while (x < img.width) {
                    // ponderado al centro, como un fotómetro de los de antes
                    val cx = (x - img.width / 2f) / img.width
                    val cy = (y - img.height / 2f) / img.height
                    val wgt = if (cx * cx + cy * cy < 0.06f) 3 else 1
                    sum += (buf.get(y * rs + x).toInt() and 255) * wgt
                    n += wgt
                    x += 8
                }
                y += 8
            }
            if (peaking) buildPeaking(img, buf, rs)
            val avg = sum.toFloat() / max(1, n)
            val ev = (ln(max(avg, 1f) / 118f) / ln(2f))
            val now = System.currentTimeMillis()
            runOnUiThread {
                meter.setEv(ev)
                led.setEv(ev)
                if (now - lastLcdUpdate > 250) { lastLcdUpdate = now; updateExposureText() }
            }
        } catch (_: Exception) {
        } finally {
            img.close()
        }
    }

    /** Detecta bordes nítidos en el canal Y y los pinta en rojo sobre el visor. */
    private fun buildPeaking(img: ImageProxy, buf: java.nio.ByteBuffer, rs: Int) {
        val w = img.width; val h = img.height
        val px = IntArray(w * h)
        val red = 0xFFFF3B22.toInt()
        // umbral adaptativo: el 6% de bordes más fuertes
        val hist = IntArray(256)
        val grad = ShortArray(w * h)
        for (y in 1 until h - 1) {
            val r0 = (y - 1) * rs; val r1 = y * rs; val r2 = (y + 1) * rs
            for (x in 1 until w - 1) {
                val gx = (buf.get(r1 + x + 1).toInt() and 255) - (buf.get(r1 + x - 1).toInt() and 255)
                val gy = (buf.get(r2 + x).toInt() and 255) - (buf.get(r0 + x).toInt() and 255)
                val g = (kotlin.math.abs(gx) + kotlin.math.abs(gy)).coerceAtMost(255)
                grad[y * w + x] = g.toShort()
                hist[g]++
            }
        }
        var acc = 0; var thr = 255
        val target = (w * h * 0.06f).toInt()
        while (thr > 20 && acc < target) { acc += hist[thr]; thr-- }
        thr = max(thr, 28)
        for (i in grad.indices) if (grad[i] > thr) px[i] = red
        val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        val rot = img.imageInfo.rotationDegrees
        val mirror = !backLens
        runOnUiThread { if (peaking) overlay.setPeaking(bmp, rot, mirror) }
    }

    private fun updateExposureText() {
        val sh: String
        val iso: Int
        if (manual && shutterValues.isNotEmpty()) {
            sh = shutterValues[shIdx.coerceIn(shutterValues.indices)].first
            iso = isoValues[isoIdx.coerceIn(isoValues.indices)]
        } else {
            val s = liveExposureNs / 1e9
            sh = if (s >= 0.5) String.format("%.1f\"", s) else "1/" + (1.0 / s).roundToInt()
            iso = liveIso
        }
        val mode = if (manual) "M" else "A"
        val wb = if (wbIdx == 0) "" else "  " + wbModes[wbIdx].first
        val ev = if (!manual && evIdx != 0) "  " + evLabels().getOrElse(evIdx - evRange.first) { "" } else ""
        val mf = if (focusIdx > 0) "  MF " + (focusValues.getOrNull(focusIdx)?.first ?: "") else ""
        b.exposureText.text = "$mode  $sh  ISO $iso$ev$mf$wb"
        led.shutter = sh.removePrefix("1/")
        led.aperture = apertureText
        led.iso = iso.toString()
        led.manual = manual
        led.mf = if (focusIdx > 0) focusValues.getOrNull(focusIdx)?.first else null
        led.frames = 37 - frame
        led.flash = !manual && flashMode != ImageCapture.FLASH_MODE_OFF
        led.refresh()
    }

    // ------------------------------------------------------------------ disparo

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // bajar volumen = disparador; subir volumen sigue subiendo el sonido
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event?.repeatCount == 0) shoot()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun shoot() {
        val ic = imageCapture ?: return
        if (busyShutter || rewinding) return
        if (frame > 36) { rewind {}; return }
        busyShutter = true
        val exposureSec = if (manual && shutterValues.isNotEmpty()) shutterValues[shIdx].second / 1e9 else liveExposureNs / 1e9
        sound.shutter(exposureSec)
        // el botón se hunde como un disparador mecánico y el LCD parpadea
        b.shutterBtn.animate().scaleX(0.9f).scaleY(0.9f).setDuration(60).withEndAction {
            b.shutterBtn.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
        }.start()
        b.lcd.animate().alpha(0.35f).setDuration(50).withEndAction { b.lcd.animate().alpha(1f).setDuration(220).start() }.start()
        overlay.blackout((90 + exposureSec * 1000).toLong().coerceAtMost(1100))

        val shotFrame = frame
        val shotStock = stock
        val mirror = !backLens
        ic.takePicture(ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val rot = image.imageInfo.rotationDegrees
                val buf = image.planes[0].buffer
                val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                image.close()
                advanceFrame()
                develop(shotStock, shotFrame) { FilmProcessor.decode(bytes, rot, mirror) }
            }

            override fun onError(exc: ImageCaptureException) {
                busyShutter = false
                Toast.makeText(this@MainActivity, "El obturador se trabó: ${exc.message}", Toast.LENGTH_SHORT).show()
            }
        })
    }

    private fun advanceFrame() {
        lifecycleScope.launch {
            delay(120)
            sound.wind()
            delay(200)
            frame++
            updateCounter()
            b.frameCount.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            saveState()
            busyShutter = false
            if (frame > 36) {
                delay(500)
                Toast.makeText(this@MainActivity, "Fin del carrete. Rebobinando…", Toast.LENGTH_SHORT).show()
                rewind {}
            }
        }
    }

    private fun rewind(after: () -> Unit) {
        if (rewinding) return
        rewinding = true
        sound.rewindSound()
        b.statusText.text = "REBOBINANDO"
        val from = (frame - 1).coerceIn(0, 36)
        ValueAnimator.ofInt(from, 0).apply {
            duration = 1400
            addUpdateListener { b.frameCount.text = String.format("%02d", it.animatedValue as Int) }
            doOnEndCompat {
                frame = 1
                roll++
                rewinding = false
                updateCounter()
                updateStatus()
                saveState()
                after()
            }
            start()
        }
    }

    private fun ValueAnimator.doOnEndCompat(block: () -> Unit) {
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) = block()
        })
    }

    private fun updateStatus() {
        if (rewinding) return
        b.statusText.text = if (pending > 0) "● REVELANDO" + (if (pending > 1) " ($pending)" else "") else ""
    }

    // ------------------------------------------------------------------ laboratorio

    private fun develop(s: FilmStock, shotFrame: Int, source: () -> Bitmap) {
        pending++
        updateStatus()
        val opt = FilmProcessor.Options(
            dateStamp = prefs.getBoolean("date", false),
            border = prefs.getBoolean("border", false),
            leaks = prefs.getBoolean("leaks", true),
            frame = shotFrame,
            roll = roll,
        )
        lifecycleScope.launch {
            val result = labMutex.withLock {
                withContext(Dispatchers.Default) {
                    runCatching {
                        val src = source()
                        val out = FilmProcessor.develop(this@MainActivity, src, s, opt)
                        val uri = FilmProcessor.save(this@MainActivity, out)
                        val longEdge = max(out.width, out.height)
                        val k = 300f / longEdge
                        val thumb = Bitmap.createScaledBitmap(out, (out.width * k).toInt().coerceAtLeast(1), (out.height * k).toInt().coerceAtLeast(1), true)
                        out.recycle()
                        uri to thumb
                    }
                }
            }
            pending--
            updateStatus()
            result.onSuccess { (uri, thumb) ->
                lastUri = uri
                showDeveloped(thumb)
            }.onFailure {
                Toast.makeText(this@MainActivity, "Se veló la foto: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun developImported(uri: Uri) {
        Toast.makeText(this, "Revelando con ${stock.name} ${stock.iso}…", Toast.LENGTH_SHORT).show()
        develop(stock, frame) { FilmProcessor.decode(this, uri) }
    }

    /** La miniatura aparece poco a poco, como una instantánea revelándose. */
    private fun showDeveloped(thumb: Bitmap) {
        b.thumb.setImageBitmap(thumb)
        val start = floatArrayOf(
            0.25f, 0.25f, 0.2f, 0f, 40f,
            0.22f, 0.24f, 0.2f, 0f, 46f,
            0.2f, 0.22f, 0.26f, 0f, 58f,
            0f, 0f, 0f, 1f, 0f
        )
        val id = ColorMatrix().array
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2200
            addUpdateListener {
                val t = it.animatedValue as Float
                val m = FloatArray(20) { i -> start[i] + (id[i] - start[i]) * t }
                b.thumb.colorFilter = ColorMatrixColorFilter(m)
            }
            start()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        analysisExec.shutdown()
        sound.release()
    }
}
