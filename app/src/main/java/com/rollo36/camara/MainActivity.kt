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
import android.widget.TextView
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
import androidx.camera.core.UseCaseGroup
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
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
@androidx.annotation.OptIn(markerClass = [androidx.camera.camera2.interop.ExperimentalCamera2Interop::class])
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

    // ---- modo cine
    private var cine = false
    private var cineFormat = CineFormat.MM16
    private var processor: CineProcessor? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var torch = false
    private var lastMime = "image/jpeg"

    // ---- modo 100% analógico
    private var analog = false
    private var anLoaded = false
    private var anTotal = 36
    private var anShot = 0
    private var anWound = false
    private var anRoll = ""
    private lateinit var lever: LeverView
    private var loadingView: LoadingView? = null
    private var darkroomView: DarkroomView? = null
    private val content: FrameLayout get() = findViewById(android.R.id.content)
    private fun rollDir() = java.io.File(filesDir, "rollos/$anRoll").apply { mkdirs() }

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

    private val audioLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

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
                if (recording == null) videoCapture?.targetRotation = rot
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
        refreshModeRow()
        refreshCanisters()
        refreshThumb()
        overlay.grid = prefs.getBoolean("grid", false)
        refreshLedExtras()
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val h = hoja
                if (h != null) { h.dismiss(); return }
                isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true
            }
        })
        if (analog && !anLoaded) b.root.post { showLoading() }
        else if (analog && anShot > 0) {
            say("Rollo reanudado: ${stock.name} ${stock.iso}, $anShot de $anTotal fotos", true)
        }
        recoverRoll()
    }

    override fun onResume() { super.onResume(); orientationListener.enable(); setLevel(prefs.getBoolean("level", false)) }
    override fun onPause() {
        super.onPause()
        orientationListener.disable()
        setLevel(false)
        if (timerJob != null) { timerJob?.cancel(); timerJob = null; overlay.timer = 0; refreshLedExtras() }
        recording?.stop()
        saveState()
    }

    // ---- nivel de horizonte (acelerómetro)
    private val sensors by lazy { getSystemService(SENSOR_SERVICE) as android.hardware.SensorManager }
    private var levelOn = false
    private val levelListener = object : android.hardware.SensorEventListener {
        private var smooth = 0f
        override fun onSensorChanged(e: android.hardware.SensorEvent) {
            val x = e.values[0]; val y = e.values[1]; val z = e.values[2]
            // mirando de frente: ángulo del horizonte; boca arriba (mesa) no tiene sentido
            if (kotlin.math.abs(z) > 8.5f) { overlay.level = null; return }
            var a = Math.toDegrees(kotlin.math.atan2(x.toDouble(), y.toDouble())).toFloat()
            // en apaisado se mide respecto al lado largo
            if (a > 45f && a < 135f) a -= 90f else if (a < -45f && a > -135f) a += 90f else if (a >= 135f) a -= 180f else if (a <= -135f) a += 180f
            smooth += (a - smooth) * 0.2f
            overlay.level = smooth
        }
        override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {}
    }

    private fun setLevel(on: Boolean) {
        if (on == levelOn) return
        levelOn = on
        if (on) {
            sensors.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER)?.let {
                sensors.registerListener(levelListener, it, android.hardware.SensorManager.SENSOR_DELAY_UI)
            }
        } else {
            sensors.unregisterListener(levelListener)
            overlay.level = null
        }
    }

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
        cine = prefs.getBoolean("cine", false)
        analog = prefs.getBoolean("analog", false) && !cine
        anLoaded = prefs.getBoolean("an_loaded", false)
        anTotal = prefs.getInt("an_total", 36)
        anShot = prefs.getInt("an_shot", 0)
        anWound = prefs.getBoolean("an_wound", false)
        anRoll = prefs.getString("an_roll", "") ?: ""
        if (analog && anLoaded) stock = FilmStock.byId(prefs.getString("an_stock", stock.id))
        cineFormat = CineFormat.entries.getOrElse(prefs.getInt("formato", 1)) { CineFormat.MM16 }
        if (cine) manual = false
        tab = if (cine) "FORMATO" else if (manual) "ISO" else "EV"
    }

    private fun saveState() {
        prefs.edit()
            .putString("stock", stock.id).putInt("frame", frame).putInt("roll", roll)
            .putBoolean("manual", manual).putBoolean("back", backLens).putInt("flash", flashMode)
            .putInt("iso", isoIdx).putInt("sh", shIdx).putInt("ev", evIdx).putInt("wb", wbIdx)
            .putBoolean("cine", cine).putInt("formato", cineFormat.ordinal)
            .putBoolean("analog", analog).putBoolean("an_loaded", anLoaded).putInt("an_total", anTotal)
            .putInt("an_shot", anShot).putBoolean("an_wound", anWound).putString("an_roll", anRoll)
            .putString("an_stock", if (analog && anLoaded) stock.id else prefs.getString("an_stock", stock.id))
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
        lever = LeverView(this)
        b.leverHolder.addView(lever, FrameLayout.LayoutParams(-1, -1))
        lever.onStep = { sound.ratchet() }
        lever.onWound = { analogWound() }
        lever.onLockedTry = {
            if (anShot >= anTotal) finishRoll()
            else say("La película ya está avanzada. Dispara.")
        }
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
                showStockSheet(s); true
            }
            canisters += v
            b.stockRow.addView(v, LinearLayout.LayoutParams((58 * d).toInt(), -1))
        }
        refreshCanisters()
    }

    private fun refreshCanisters() {
        canisters.forEach { it.selectedState = it.stock.id == stock.id }
        updateCounter()
    }

    private fun selectStock(s: FilmStock) {
        if (s.id == stock.id || rewinding) return
        if (analog && anLoaded) {
            say("Hay un rollo de ${stock.name} en la cámara. Termínalo o rebobínalo (menú ≡) para cambiarlo.", true)
            return
        }
        b.root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (frame > 1 && !cine && !analog) {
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
        processor?.stock = stock
        processor?.format = cineFormat
        overlay.cine = cine
        if (cine) {
            // en cine el efecto lo pinta OpenGL directamente en el visor y en el video
            if (Build.VERSION.SDK_INT >= 31) b.preview.setRenderEffect(null)
            else b.preview.setLayerType(View.LAYER_TYPE_NONE, null)
            overlay.setLook(stock)
            return
        }
        val cm = stock.previewMatrix()
        if (Build.VERSION.SDK_INT >= 31) {
            b.preview.setRenderEffect(RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(cm)))
        } else {
            b.preview.setLayerType(View.LAYER_TYPE_HARDWARE, Paint().apply { colorFilter = ColorMatrixColorFilter(cm) })
        }
        overlay.setLook(stock)
    }

    private fun updateCounter() {
        if (cine) {
            if (recording == null) { b.frameCount.text = "00:00"; b.frameTotal.text = "" }
            b.stockName.text = "${stock.name} ${stock.iso} · ${cineFormat.label}"
            return
        }
        if (analog) {
            val n = if (!anLoaded) 0 else if (anWound) anShot + 1 else anShot
            b.frameCount.text = if (anLoaded) String.format("%02d", n) else "--"
            b.frameTotal.text = "/$anTotal"
            b.stockName.text = if (anLoaded) "${stock.name} ${stock.iso}" else "SIN ROLLO"
            return
        }
        b.frameCount.text = String.format("%02d", frame.coerceAtMost(36))
        b.frameTotal.text = "/36"
        b.stockName.text = "${stock.name} ${stock.iso}"
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun wireButtons() {
        b.shutterBtn.setOnClickListener { if (cine) toggleRecording() else shoot() }
        b.modePhoto.setOnClickListener { setMode("foto") }
        b.modeCine.setOnClickListener { setMode("cine") }
        b.modeAnalog.setOnClickListener { setMode("analog") }
        refreshModeRow()
        b.thumb.setOnClickListener {
            if (analog) {
                say("Como en una cámara de verdad: verás las fotos cuando reveles el rollo ($anShot/$anTotal).", true)
                return@setOnClickListener
            }
            lastUri?.let { openInGallery(it) }
        }
        b.modeBtn.setOnClickListener {
            if (cine) {
                say("En CINE la exposición es automática; corrige con EV.")
                return@setOnClickListener
            }
            if (!manual && !manualSupported) {
                say("Este teléfono no permite ISO y velocidad manuales. Usa EV y BLANCO en modo A.", true)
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
            if (cine) {
                torch = !torch
                camera?.cameraControl?.enableTorch(torch)
                refreshFlash(); sound.tick()
                return@setOnClickListener
            }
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
            if (recording != null) return@setOnClickListener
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
        if (cine) { b.flashText.text = if (torch) "LUZ" else "NO"; return }
        b.flashText.text = when (flashMode) {
            ImageCapture.FLASH_MODE_AUTO -> "AUTO"
            ImageCapture.FLASH_MODE_ON -> "SÍ"
            else -> "NO"
        }
    }

    // ------------------------------------------------------------------ hojas (ajustes, fichas, preguntas)

    private var hoja: Hoja? = null
    private val aviso by lazy { Aviso(content) }

    private fun say(msg: String, long: Boolean = false) {
        // el aviso baja justo debajo del LCD, sobre el visor
        if (!b.finder.isLaidOut) { b.finder.post { say(msg, long) }; return }
        val loc = IntArray(2); b.finder.getLocationInWindow(loc)
        val cl = IntArray(2); content.getLocationInWindow(cl)
        aviso.top = (loc[1] - cl[1] + 12 * resources.displayMetrics.density).toInt().coerceAtLeast(0)
        aviso.show(msg, long)
    }

    private fun nuevaHoja(titulo: String): Hoja {
        hoja?.dismiss()
        val h = Hoja(this, titulo, sound)
        h.bottomInset = ViewCompat.getRootWindowInsets(b.root)?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        h.onClose = { if (hoja === h) hoja = null }
        hoja = h
        return h
    }

    private fun showSettings(@Suppress("UNUSED_PARAMETER") anchor: View) {
        val h = nuevaHoja("AJUSTES")
        fun pref(key: String, def: Boolean) = prefs.getBoolean(key, def)
        fun set(key: String, v: Boolean) { prefs.edit().putBoolean(key, v).apply() }

        if (analog && anLoaded) {
            h.seccion("ROLLO EN LA CÁMARA · ${stock.name} ${stock.iso} · $anShot/$anTotal")
            if (anShot > 0) h.accion("Revelar el rollo ahora", "Rebobina y pasa al cuarto oscuro sin acabarlo", destacada = true) { confirmDevelop() }
            else h.accion("Cambiar de carrete", "El rollo aún está sin usar") {
                anLoaded = false; saveState(); updateCounter(); showLoading()
            }
        }

        h.seccion("DISPARO")
        h.interruptor("Disparador automático", "Cuenta 10 segundos con piloto rojo antes de disparar", pref("timer", false)) { set("timer", it); refreshLedExtras() }
        if (!cine) h.interruptor("Exposición múltiple", "Las dos próximas tomas se superponen en el mismo fotograma", meArmed) { armMultiple(it) }

        h.seccion("VISOR")
        h.interruptor("Cuadrícula de tercios", "Líneas finas grabadas en la pantalla de enfoque", pref("grid", false)) { set("grid", it); overlay.grid = it }
        h.interruptor("Nivel de horizonte", "Una línea que se vuelve ámbar cuando la cámara está recta", pref("level", false)) { set("level", it); setLevel(it) }

        h.seccion("LABORATORIO")
        h.interruptor("Objetivo antiguo", "Suaviza un poco y abre el fondo en las esquinas", pref("lens", true)) { set("lens", it) }
        h.interruptor("Fugas de luz", "Destellos naranjas en algunas fotos, según el carrete", pref("leaks", true)) { set("leaks", it) }
        h.interruptor("Fecha impresa", "Los numeritos naranjas en la esquina", pref("date", false)) { set("date", it) }
        h.interruptor("Marco de película", "Perforaciones y rótulo del borde del negativo", pref("border", false)) { set("border", it) }
        h.accion("Revelar una foto de la galería", "Pasa una foto que ya tienes por el carrete elegido") {
            pickLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }

        h.seccion("CÁMARA")
        h.interruptor("Sonido mecánico", "Obturador, arrastre y tope grabados de una réflex", pref("sound", true)) { set("sound", it); sound.enabled = it }
        if (!analog && !cine) h.accion("Rebobinar y cargar carrete nuevo", "Empieza otra vez en el fotograma 1") { if (!rewinding) rewind {} }

        h.pie("ROLLO36 · ${versionName()}\nPARA LOS QUE AÚN HUELEN EL FIJADOR")
        h.show(content)
    }

    private fun versionName(): String = runCatching {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    }.getOrDefault("")

    private fun confirmDevelop() {
        val h = nuevaHoja("¿REVELAR YA?")
        h.texto("Llevas $anShot de $anTotal fotos. La cámara rebobina el rollo y lo lleva al cuarto oscuro; los fotogramas que quedan sin usar se pierden.")
        h.botones("REVELAR", "SEGUIR DISPARANDO") { finishRoll() }
        h.show(content)
    }

    /** Ficha técnica del carrete (al mantener apretada una lata). */
    private fun showStockSheet(s: FilmStock) {
        val h = nuevaHoja("${s.name} ${s.iso}")
        h.texto("${s.kind.uppercase()}\n\n${s.note}")
        h.seccion("FICHA")
        h.dato("Sensibilidad", null, "ISO ${s.iso}")
        h.dato("Grano", s.grain / 0.95f)
        h.dato("Contraste", (s.contrast + 0.2f) / 1.1f)
        if (s.bw) h.dato("Color", null, "Blanco y negro") else h.dato("Saturación", (s.saturation - 0.6f) / 0.9f)
        h.dato("Halación", s.halation)
        h.dato("Viñeta", s.vignette)
        h.dato("Objetivo", (s.lens - 0.6f) / 0.9f)
        if (!(analog && anLoaded) && s.id != stock.id) h.botones("CARGAR ESTE CARRETE", "CERRAR") { selectStock(s) }
        h.show(content)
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
        if (cine) { bindCine(); return }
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
            say("No se pudo abrir la cámara: ${e.message}", true)
            return
        }
        readCapabilities()
        refreshMode()
        applyCameraSettings()
        updatePeaking()
    }

    /** CINE: visor + video, ambos pasando por el procesador de película (OpenGL). */
    private fun bindCine() {
        val p = provider ?: return
        val proc = processor ?: CineProcessor().also { processor = it }
        proc.stock = stock; proc.format = cineFormat
        val ratio = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY).build()
        val previewBuilder = Preview.Builder().setResolutionSelector(ratio)
        Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { liveExposureNs = it }
                result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { liveIso = it }
            }
        })
        val preview = previewBuilder.build().also { it.setSurfaceProvider(b.preview.surfaceProvider) }
        val recorder = Recorder.Builder()
            .setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)))
            .build()
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(
                ResolutionStrategy(Size(320, 240), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        analysis.setAnalyzer(analysisExec) { img -> meterFrame(img) }
        val selector = if (backLens) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA

        fun video(fps: Boolean): VideoCapture<Recorder> {
            val vb = VideoCapture.Builder(recorder)
            if (fps) vb.setTargetFrameRate(android.util.Range(cineFormat.fps, cineFormat.fps.coerceAtLeast(24)))
            return vb.build()
        }
        fun group(vc: VideoCapture<Recorder>, withMeter: Boolean): UseCaseGroup {
            val g = UseCaseGroup.Builder().addUseCase(preview).addUseCase(vc).addEffect(CineEffect(proc))
            if (withMeter) g.addUseCase(analysis)
            return g.build()
        }
        imageCapture = null
        p.unbindAll()
        // de lo más completo a lo más sencillo, según lo que aguante el teléfono
        val attempts = listOf(true to true, false to true, true to false, false to false)
        for ((fps, meterOn) in attempts) {
            try {
                val vc = video(fps)
                camera = p.bindToLifecycle(this, selector, group(vc, meterOn))
                videoCapture = vc
                break
            } catch (e: Exception) {
                p.unbindAll()
                camera = null
            }
        }
        if (camera == null) {
            say("Este teléfono no pudo abrir el modo CINE.", true)
            return
        }
        readCapabilities()
        refreshMode()
        applyCameraSettings()
        updatePeaking()
        camera?.cameraControl?.enableTorch(torch)
    }

    private fun setMode(m: String) {
        val cur = if (cine) "cine" else if (analog) "analog" else "foto"
        if (m == cur || recording != null || rewinding) return
        val wasCine = cine
        analog = m == "analog"
        cine = m == "cine"
        if (analog) {
            if (anLoaded) stock = FilmStock.byId(prefs.getString("an_stock", stock.id))
            refreshCanisters()
        }
        if (cine) {
            manual = false
            tab = "FORMATO"
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                audioLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        } else {
            tab = "EV"
            torch = false
        }
        sound.tick()
        refreshModeRow()
        refreshFlash()
        applyLook()
        updateCounter()
        refreshThumb()
        saveState()
        if (cine != wasCine) bindCamera()
        if (analog && !anLoaded) showLoading()
    }

    private fun refreshModeRow() {
        b.modePhoto.setTextColor(if (!cine && !analog) 0xFFFFB03A.toInt() else 0xFF8A8276.toInt())
        b.modeAnalog.setTextColor(if (analog) 0xFFFFB03A.toInt() else 0xFF8A8276.toInt())
        b.leverHolder.visibility = if (analog) View.VISIBLE else View.GONE
        b.stockScroll.visibility = if (analog) View.GONE else View.VISIBLE
        b.flipBtn.visibility = if (analog) View.GONE else View.VISIBLE
        lever.locked = anWound
        lever.invalidate()
        b.modeCine.setTextColor(if (cine) 0xFFFFB03A.toInt() else 0xFF8A8276.toInt())
        b.modeBtn.alpha = if (cine) 0.35f else 1f
    }

    @SuppressLint("MissingPermission")
    private fun toggleRecording() {
        val vc = videoCapture ?: return
        recording?.let { it.stop(); return }
        val name = "R36_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        val cv = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Video.Media.DISPLAY_NAME, name)
            put(android.provider.MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) {
                put(android.provider.MediaStore.Video.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_MOVIES + "/Rollo36")
            }
        }
        val opts = MediaStoreOutputOptions.Builder(contentResolver, android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(cv).build()
        var pending = vc.output.prepareRecording(this, opts)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            pending = pending.withAudioEnabled()
        }
        sound.recStart()
        b.shutterBtn.animate().scaleX(0.9f).scaleY(0.9f).setDuration(80).start()
        recording = pending.start(ContextCompat.getMainExecutor(this)) { ev ->
            when (ev) {
                is VideoRecordEvent.Start -> {
                    overlay.recording = true
                    b.frameTotal.text = " REC"
                    b.statusText.text = "● GRABANDO"
                }
                is VideoRecordEvent.Status -> {
                    val sec = ev.recordingStats.recordedDurationNanos / 1_000_000_000L
                    b.frameCount.text = String.format("%02d:%02d", sec / 60, sec % 60)
                    led.cineText = String.format("%02d:%02d", sec / 60, sec % 60)
                    led.refresh()
                }
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    overlay.recording = false
                    b.shutterBtn.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
                    sound.recStop()
                    b.statusText.text = ""
                    updateCounter()
                    if (ev.hasError() && ev.error != VideoRecordEvent.Finalize.ERROR_NONE &&
                        ev.error != VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE) {
                        say("El rollo se atascó (error ${ev.error}).", true)
                    }
                    val uri = ev.outputResults.outputUri
                    if (uri != Uri.EMPTY) {
                        rememberLast(uri, "video/mp4")
                        say("Película guardada en Movies/Rollo36")
                        lifecycleScope.launch {
                            val thumb = withContext(Dispatchers.IO) { videoThumb(uri) }
                            thumb?.let { showDeveloped(it) }
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ 100% analógico

    private fun analogWound() {
        if (anShot >= anTotal) { finishRoll(); return }
        sound.wind()
        anWound = true
        lever.locked = true
        lever.invalidate()
        updateCounter()
        saveState()
    }

    private fun showLoading() {
        if (loadingView != null) return
        val lv = LoadingView(this, stock, sound)
        lv.onCancel = {
            content.removeView(lv); loadingView = null
            setMode("foto")
        }
        lv.onLoaded = { total ->
            stock = lv.stock
            applyLook(); refreshCanisters()
            anTotal = total; anShot = 0; anWound = true; anLoaded = true
            anRoll = System.currentTimeMillis().toString()
            prefs.edit().putInt("an_rolls", prefs.getInt("an_rolls", 0) + 1).apply()
            prefs.edit().putString("an_stock", stock.id).apply()
            saveState()
            lv.animate().alpha(0f).setDuration(350).withEndAction { content.removeView(lv); loadingView = null }.start()
            lever.locked = true
            refreshModeRow(); updateCounter(); refreshThumb()
        }
        loadingView = lv
        content.addView(lv, FrameLayout.LayoutParams(-1, -1))
        lv.alpha = 0f
        lv.animate().alpha(1f).setDuration(250).start()
    }

    /** Rebobina el rollo terminado y lo lleva al cuarto oscuro. */
    private fun finishRoll() {
        if (rewinding || !anLoaded) return
        rewinding = true
        sound.rewindSound()
        b.statusText.text = "REBOBINANDO"
        ValueAnimator.ofInt(anShot, 0).apply {
            duration = 1500
            addUpdateListener { b.frameCount.text = String.format("%02d", it.animatedValue as Int) }
            doOnEndCompat {
                rewinding = false
                b.statusText.text = "AL LABORATORIO…"
                openDarkroom()
            }
            start()
        }
    }

    private fun openDarkroom() {
        val dir = rollDir()
        lifecycleScope.launch {
            // espera a que terminen de revelarse las últimas fotos
            labMutex.withLock { }
            val files = withContext(Dispatchers.IO) {
                val fs = (dir.listFiles { f -> f.extension == "jpg" } ?: emptyArray()).sortedBy { it.name }
                fs.forEachIndexed { i, f -> FilmProcessor.saveFile(this@MainActivity, f, "R36_${anRoll}_${String.format("%02d", i + 1)}.jpg") }
                fs
            }
            b.statusText.text = ""
            anLoaded = false; anShot = 0; anWound = false
            saveState(); updateCounter()
            if (files.isEmpty()) { showLoading(); return@launch }
            val dv = DarkroomView(this@MainActivity, files, stock.bw, sound)
            dv.onDone = {
                content.removeView(dv); darkroomView = null
                dir.deleteRecursively()
                showLoading()
            }
            darkroomView = dv
            content.addView(dv, FrameLayout.LayoutParams(-1, -1))
        }
    }

    private fun refreshThumb() {
        if (!analog) { b.thumb.colorFilter = null; b.thumb.setImageDrawable(null); restoreLastShot(); return }
        // en analógico no se ve nada: solo la ventanita de la tapa con el carrete
        val bm = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bm)
        c.drawColor(0xFF15110E.toInt())
        if (anLoaded) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = stock.canister }
            c.drawRect(30f, 20f, 90f, 100f, p)
            p.color = stock.label; p.textSize = 22f; p.textAlign = Paint.Align.CENTER; p.typeface = mono(true)
            c.drawText(stock.iso.toString(), 60f, 68f, p)
        }
        b.thumb.colorFilter = null
        b.thumb.setImageBitmap(bm)
    }

    /**
     * Abre la última foto o película. Con el tipo exacto (image/jpeg, video/mp4) Android recuerda
     * la app elegida con "Siempre"; si aún no hay una predeterminada, va directo a la galería del teléfono.
     */
    private fun openInGallery(uri: Uri) {
        val mime = runCatching { contentResolver.getType(uri) }.getOrNull()
            ?: if (lastMime.startsWith("video")) "video/mp4" else "image/jpeg"
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val pm = packageManager
        val def = runCatching { pm.resolveActivity(view, PackageManager.MATCH_DEFAULT_ONLY) }.getOrNull()
        val hasDefault = def?.activityInfo?.packageName.let { it != null && it != "android" && !it.contains("resolver", true) && it != "com.android.intentresolver" }
        if (!hasDefault) {
            // la galería del sistema (Fotos, Galería de Samsung, Xiaomi…)
            val gallery = runCatching {
                pm.resolveActivity(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY), 0)?.activityInfo?.packageName
            }.getOrNull()
            if (gallery != null && gallery != "android") {
                val direct = Intent(view).setPackage(gallery)
                if (runCatching { pm.queryIntentActivities(direct, 0).isNotEmpty() }.getOrDefault(false)) {
                    if (runCatching { startActivity(direct) }.isSuccess) return
                }
            }
        }
        runCatching { startActivity(view) }.onFailure { say("No hay una app para abrir la foto.") }
    }

    /** Al volver a abrir la app, la miniatura muestra la última foto revelada. */
    private fun restoreLastShot() {
        val u = prefs.getString("last_uri", null) ?: return
        lastMime = prefs.getString("last_mime", "image/jpeg") ?: "image/jpeg"
        val uri = Uri.parse(u)
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= 29) contentResolver.loadThumbnail(uri, Size(320, 320), null)
                    else if (lastMime.startsWith("video")) videoThumb(uri)
                    else contentResolver.openInputStream(uri)?.use {
                        android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = 8 })
                    }
                }.getOrNull()
            }
            if (bmp != null) {
                lastUri = uri
                if (!analog) b.thumb.setImageBitmap(bmp)
            } else prefs.edit().remove("last_uri").apply()  // la borraron de la galería
        }
    }

    private fun rememberLast(uri: Uri, mime: String) {
        lastUri = uri; lastMime = mime
        prefs.edit().putString("last_uri", uri.toString()).putString("last_mime", mime).apply()
    }

    private fun videoThumb(uri: Uri): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= 29) contentResolver.loadThumbnail(uri, Size(320, 320), null)
        else android.media.MediaMetadataRetriever().run {
            setDataSource(this@MainActivity, uri); val f = getFrameAtTime(0); release(); f
        }
    }.getOrNull()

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
        val tabsList = when {
            cine -> listOf("FORMATO", "EV", "FOCO", "BLANCO")
            manual -> listOf("ISO", "VEL", "FOCO", "BLANCO")
            else -> listOf("EV", "FOCO", "BLANCO")
        }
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
                        say("Esta cámara tiene enfoque fijo: no se puede enfocar a mano.", true)
                    }
                }
            }
            b.tabs.addView(tv, LinearLayout.LayoutParams(-2, -1))
        }
        when (tab) {
            "FORMATO" -> { dial.labels = CineFormat.entries.map { it.label.replace("35MM ANAMÓRFICO", "ANAMÓRF.") }; dial.setIndex(cineFormat.ordinal) }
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
            "FORMATO" -> {
                cineFormat = CineFormat.entries[i]
                processor?.format = cineFormat
                updateCounter(); saveState()
            }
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
        // el LCD dice lo esencial; el resto está en los LEDs del visor
        val wb = if (wbIdx == 0) "" else " " + wbModes[wbIdx].first.take(4).trimEnd('.')
        val ev = if (!manual && evIdx != 0) " " + evLabels().getOrElse(evIdx - evRange.first) { "" } else ""
        b.exposureText.text = "$mode $sh ISO$iso$ev$wb"
        led.shutter = sh.removePrefix("1/")
        led.aperture = apertureText
        led.iso = iso.toString()
        led.manual = manual
        led.mf = if (focusIdx > 0) focusValues.getOrNull(focusIdx)?.first else null
        led.frames = 37 - frame
        if (cine) {
            led.shutter = "${cineFormat.fps}F"
            if (recording == null) led.cineText = cineFormat.label.substringBefore(" ")
        } else led.cineText = null
        led.flash = !manual && flashMode != ImageCapture.FLASH_MODE_OFF
        led.refresh()
    }

    // ------------------------------------------------------------------ disparo

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // bajar volumen = disparador; subir volumen sigue subiendo el sonido
        // subir volumen = palanca de avance en el modo 100% analógico
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP && analog && anLoaded && loadingView == null && darkroomView == null) {
            if (event?.repeatCount == 0) lever.autoWind()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event?.repeatCount == 0) { if (cine) toggleRecording() else shoot() }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    // ---- disparador automático y exposición múltiple
    private var timerJob: kotlinx.coroutines.Job? = null
    private var meArmed = false
    private var meFirst: Triple<ByteArray, Int, Boolean>? = null

    private fun armMultiple(on: Boolean) {
        meArmed = on
        if (!on) meFirst = null
        refreshLedExtras()
        if (on) say("Exposición múltiple: las dos próximas tomas van al mismo fotograma")
    }

    private fun refreshLedExtras() {
        val parts = mutableListOf<String>()
        if (prefs.getBoolean("timer", false)) parts += "10s"
        if (meArmed) parts += if (meFirst == null) "ME1" else "ME2"
        led.extra = parts.joinToString(" ").ifEmpty { null }
        led.refresh()
    }

    private fun startTimer() {
        // cuenta atrás con piloto: lento los primeros 8 s, rápido los 2 últimos
        overlay.timer = 10
        timerJob = lifecycleScope.launch {
            for (i in 10 downTo 1) {
                overlay.timer = i
                led.extra = "%2ds".format(i); led.refresh()
                if (i > 2) { sound.tick(); delay(1000) }
                else repeat(4) { sound.tick(); delay(250) }
            }
            overlay.timer = 0
            timerJob = null
            refreshLedExtras()
            shoot(fromTimer = true)
        }
    }

    private fun cancelTimer() {
        timerJob?.cancel(); timerJob = null
        overlay.timer = 0
        refreshLedExtras()
        say("Disparador automático cancelado")
    }

    private fun shoot(fromTimer: Boolean = false) {
        val ic = imageCapture ?: return
        if (timerJob != null) { cancelTimer(); return }
        if (busyShutter || rewinding) return
        if (analog) {
            if (!anLoaded) { showLoading(); return }
            if (!anWound) {
                // disparador trabado: hay que avanzar la película
                sound.tick()
                b.shutterBtn.animate().translationX(12f).setDuration(40).withEndAction {
                    b.shutterBtn.animate().translationX(-10f).setDuration(50).withEndAction { b.shutterBtn.animate().translationX(0f).setDuration(40).start() }.start()
                }.start()
                say(if (anShot >= anTotal) "Se acabó el rollo: desliza la palanca para rebobinar." else "Avanza la película: desliza la palanca o pulsa subir volumen")
                return
            }
        } else if (frame > 36) { rewind {}; return }
        if (!fromTimer && prefs.getBoolean("timer", false)) { startTimer(); return }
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
                // exposición múltiple: la primera toma espera a la segunda, sin avanzar la película
                val first = meFirst
                if (meArmed && first == null) {
                    meFirst = Triple(bytes, rot, mirror)
                    busyShutter = false
                    refreshLedExtras()
                    say("Primera exposición hecha. Dispara la segunda.")
                    return
                }
                val multiple = meArmed && first != null
                val source: () -> Bitmap = if (multiple && first != null) {
                    {
                        val a = FilmProcessor.decode(first.first, first.second, first.third)
                        val b2 = FilmProcessor.decode(bytes, rot, mirror)
                        FilmProcessor.multiExpose(a, b2).also { a.recycle(); b2.recycle() }
                    }
                } else ({ FilmProcessor.decode(bytes, rot, mirror) })
                if (multiple) { meArmed = false; meFirst = null; refreshLedExtras() }
                if (analog) {
                    anShot++
                    anWound = false
                    lever.locked = false; lever.invalidate()
                    busyShutter = false
                    updateCounter(); saveState()
                    val target = java.io.File(rollDir(), String.format("%02d.jpg", anShot))
                    // el negativo crudo se guarda antes de revelar: si se cierra la app, no se pierde
                    val raw = java.io.File(rollDir(), String.format("%02d_%d_%d_%s.raw", anShot, rot, if (mirror) 1 else 0, shotStock.id))
                    runCatching { raw.writeBytes(bytes) }
                    develop(shotStock, anShot, target, raw, exposureSec, multiple, source)
                    return
                }
                advanceFrame()
                develop(shotStock, shotFrame, exposureSec = exposureSec, multiple = multiple, source = source)
            }

            override fun onError(exc: ImageCaptureException) {
                busyShutter = false
                say("El obturador se trabó: ${exc.message}")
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
                say("Fin del carrete. Rebobinando…")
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
        if (analog) { b.statusText.text = ""; return }
        b.statusText.text = if (pending > 0) "● REVELANDO" + (if (pending > 1) " ($pending)" else "") else ""
    }

    // ------------------------------------------------------------------ laboratorio

    /** Revela los negativos que quedaron sin revelar si la app se cerró a mitad de un rollo. */
    private fun recoverRoll() {
        if (!anLoaded || anRoll.isEmpty()) return
        val raws = rollDir().listFiles { f -> f.extension == "raw" } ?: return
        for (r in raws.sortedBy { it.name }) {
            val parts = r.nameWithoutExtension.split("_")
            val n = parts.getOrNull(0)?.toIntOrNull() ?: continue
            val target = java.io.File(r.parentFile, String.format("%02d.jpg", n))
            if (target.exists()) { r.delete(); continue }
            val rot = parts.getOrNull(1)?.toIntOrNull() ?: 0
            val mirror = parts.getOrNull(2) == "1"
            val st = FilmStock.byId(parts.drop(3).joinToString("_").ifEmpty { stock.id })
            develop(st, n, target, r) { FilmProcessor.decode(r.readBytes(), rot, mirror) }
        }
    }

    private fun develop(
        s: FilmStock, shotFrame: Int, toFile: java.io.File? = null, rawFile: java.io.File? = null,
        exposureSec: Double = 0.0, multiple: Boolean = false, source: () -> Bitmap,
    ) {
        pending++
        updateStatus()
        val opt = FilmProcessor.Options(
            dateStamp = prefs.getBoolean("date", false),
            border = prefs.getBoolean("border", false),
            leaks = prefs.getBoolean("leaks", true),
            frame = shotFrame,
            roll = if (toFile != null) prefs.getInt("an_rolls", 1) else roll,
            lens = prefs.getBoolean("lens", true),
            exposureSec = exposureSec,
            fNumber = apertureText.toFloatOrNull() ?: 0f,
            multiple = multiple,
        )
        lifecycleScope.launch {
            val result = labMutex.withLock {
                withContext(Dispatchers.Default) {
                    runCatching {
                        val src = source()
                        val out = FilmProcessor.develop(this@MainActivity, src, s, opt)
                        if (toFile != null) {
                            // modo analógico: la foto queda "en el rollo", sin verla
                            val tmp = java.io.File(toFile.path + ".tmp")
                            tmp.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 94, it) }
                            FilmProcessor.writeExif(tmp, s, opt)
                            tmp.renameTo(toFile)
                            rawFile?.delete()
                            out.recycle()
                            return@runCatching null to null
                        }
                        val uri = FilmProcessor.save(this@MainActivity, out, s, opt)
                        val longEdge = max(out.width, out.height)
                        val k = 300f / longEdge
                        val thumb = Bitmap.createScaledBitmap(out, (out.width * k).toInt().coerceAtLeast(1), (out.height * k).toInt().coerceAtLeast(1), true)
                        out.recycle()
                        uri to (thumb as Bitmap?)
                    }
                }
            }
            pending--
            updateStatus()
            result.onSuccess { (uri, thumb) ->
                if (thumb == null) return@onSuccess
                if (uri != null) rememberLast(uri, "image/jpeg")
                showDeveloped(thumb)
            }.onFailure {
                say("Se veló la foto: ${it.message}", true)
            }
        }
    }

    private fun developImported(uri: Uri) {
        say("Revelando con ${stock.name} ${stock.iso}…")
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
        processor?.release()
        sound.release()
    }
}
