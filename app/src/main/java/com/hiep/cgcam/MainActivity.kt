package com.hiep.cgcam
import android.Manifest.permission.*
import android.annotation.SuppressLint
import android.content.*
import android.graphics.*
import android.graphics.Matrix
import android.location.LocationManager
import android.os.*
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.camera.core.*
import androidx.camera.core.Camera
import androidx.camera.extensions.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import kotlin.concurrent.thread

val MODES = listOf("Video", "Chụp ảnh", "Chân dung", "Ban đêm", "Chuyên nghiệp")

class MainActivity : ComponentActivity() {
  private var mode by mutableIntStateOf(1)
  private var lens by mutableIntStateOf(0)
  private var lensCount by mutableIntStateOf(0)
  private var raw by mutableStateOf(false)
  private var ai by mutableStateOf(setOf<Int>())
  private var wide by mutableStateOf(false)
  private var status by mutableStateOf("")
  private var zoom by mutableFloatStateOf(1f)
  private var zoomRange by mutableStateOf(1f..2f)
  private var camera: Camera? = null
  private var front by mutableStateOf(false)
  private var lensNames by mutableStateOf(listOf<String>())
  private var left by mutableIntStateOf(0)
  private var secs by mutableIntStateOf(6)
  private var sky by mutableStateOf(false)
  private var saving by mutableStateOf(false)
  private var stopNight = false
  private var log by mutableStateOf(false)
  private var dual by mutableStateOf(false)
  private var proVideo by mutableStateOf(false)
  private var gallery by mutableStateOf(false)
  private var manual by mutableStateOf(Manual())
  private val isVideo get() = mode == 0 || (mode == 4 && proVideo)
  private fun controls() { camera?.let { if (!applyManual(it, if (mode == 4) manual else if (mode == 3 && sky) Manual(false, .25f, .95f, .001f) else Manual(), log, isVideo)) { log = false; toast("Máy không hỗ trợ Log") } } }
  private var photo: ImageCapture? = null
  private var video: VideoCapture<Recorder>? = null
  private var recording: Recording? = null
  private lateinit var view: PreviewView

  override fun onCreate(b: Bundle?) {
    super.onCreate(b)
    view = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FIT_CENTER }
    val ask = registerForActivityResult(RequestMultiplePermissions()) { bind() }
    setContent { MaterialTheme(darkColorScheme()) { Surface { if (gallery) Gallery { gallery = false } else Ui() } } }
    ask.launch(arrayOf(CAMERA, RECORD_AUDIO, ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION))
  }

  private fun toast(s: String) = runOnUiThread { Toast.makeText(this, s, Toast.LENGTH_LONG).show() }
  private fun granted(p: String) = checkSelfPermission(p) == 0

  private fun bind() {
    if (!granted(CAMERA)) return
    recording?.stop(); recording = null
    val f = ProcessCameraProvider.getInstance(this)
    f.addListener({
      val p = f.get()
      val e = ExtensionsManager.getInstanceAsync(this, p)
      e.addListener({
        val want = if (front) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
        val all = p.availableCameraInfos.filter { it.lensFacing == want }.ifEmpty { p.availableCameraInfos }
        val base = fov(all[0])
        lensNames = all.map { String.format(Locale.US, "%.1fx", fov(it) / base) }
        var sel = all[lens % all.size].cameraSelector
        val ext = if (mode == 2) ExtensionMode.BOKEH else null
        status = ""
        if (ext != null) {
          if (e.get().isExtensionAvailable(sel, ext)) sel = e.get().getExtensionEnabledCameraSelector(sel, ext)
          else status = "Ống kính này không hỗ trợ ${MODES[mode]}"
        }
        val ratio = if (wide) AspectRatio.RATIO_16_9 else AspectRatio.RATIO_4_3
        @Suppress("DEPRECATION")
        val preview = Preview.Builder().setTargetAspectRatio(ratio).build().also { it.surfaceProvider = view.surfaceProvider }
        photo = null; video = null
        val use: UseCase = if (isVideo) {
          VideoCapture.withOutput(Recorder.Builder().setAspectRatio(ratio)
            .setQualitySelector(QualitySelector.from(Quality.HIGHEST)).build()).also { video = it }
        } else {
          val canRaw = (mode == 1 || mode == 4) && ImageCapture.getImageCaptureCapabilities(all[lens % all.size])
            .supportedOutputFormats.contains(ImageCapture.OUTPUT_FORMAT_RAW)
          if (raw && !canRaw) { raw = false; toast("Không hỗ trợ RAW") }
          @Suppress("DEPRECATION")
          val builder = ImageCapture.Builder().setTargetAspectRatio(ratio)
            .setCaptureMode(if (mode == 3) ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY else ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
          if (raw) builder.setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW) else builder.setJpegQuality(95)
          builder.build().also { photo = it }
        }
        try {
          p.unbindAll()
          camera = if (dual && mode == 0) {
            val pair = p.availableConcurrentCameraInfos.firstOrNull { l -> l.map { it.lensFacing }.toSet() ==
              setOf(CameraSelector.LENS_FACING_BACK, CameraSelector.LENS_FACING_FRONT) }
            if (pair == null) { dual = false; toast("Máy không hỗ trợ camera kép"); p.bindToLifecycle(this, sel, preview, use) }
            else {
              val group = UseCaseGroup.Builder().addUseCase(preview).addUseCase(use).build()
              p.bindToLifecycle(pair.sortedByDescending { it.lensFacing }.mapIndexed { i, info ->
                val k = if (i == 0) 1f else .3f; val o = if (i == 0) 0f else -.65f
                ConcurrentCamera.SingleCameraConfig(info.cameraSelector, group,
                  CompositionSettings.Builder().setScale(k, k).setOffset(o, o).build(), this)
              }).cameras[0]
            }
          } else p.bindToLifecycle(this, sel, preview, use)
          controls()
          camera?.cameraInfo?.zoomState?.observe(this) { zoomRange = it.minZoomRatio..it.maxZoomRatio; zoom = it.zoomRatio }
        } catch (x: Exception) { toast("Lỗi camera: ${x.message}") }
      }, mainExecutor)
    }, mainExecutor)
  }

  private fun values(mime: String, dir: String) = ContentValues().apply {
    put(MediaStore.MediaColumns.DISPLAY_NAME, SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()))
    put(MediaStore.MediaColumns.MIME_TYPE, mime)
    put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/CGCam")
  }

  @SuppressLint("MissingPermission")
  private fun location() = if (!granted(ACCESS_FINE_LOCATION)) null else
    getSystemService(LocationManager::class.java).let { m -> m.getProviders(true).mapNotNull { m.getLastKnownLocation(it) }.maxByOrNull { it.time } }

  @SuppressLint("MissingPermission")
  private fun shoot() {
    val v = video
    if (v != null) {
      recording?.let { it.stop(); recording = null; status = ""; return }
      val out = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
        .setContentValues(values("video/mp4", "Movies")).setLocation(location()).build()
      var pending = v.output.prepareRecording(this, out)
      if (granted(RECORD_AUDIO)) pending = pending.withAudioEnabled()
      recording = pending.start(mainExecutor) {
        if (it is VideoRecordEvent.Finalize && it.hasError()) toast("Lỗi quay: ${it.error}")
      }
      status = "● Đang quay"; return
    }
    val cap = photo ?: return
    if (mode == 3) { night(cap); return }
    val meta = ImageCapture.Metadata().also { it.location = location() }
    val steps = MODELS.indices.filter { it in ai }
    val enhance = !raw && steps.isNotEmpty()
    val tmp = File(cacheDir, "shot_${System.currentTimeMillis()}.jpg")
    val builder = if (enhance) ImageCapture.OutputFileOptions.Builder(tmp) else
      ImageCapture.OutputFileOptions.Builder(contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        values(if (raw) "image/x-adobe-dng" else "image/jpeg", "DCIM"))
    if (enhance) status = "Đang chụp + xử lý AI..."
    cap.takePicture(builder.setMetadata(meta).build(), mainExecutor, object : ImageCapture.OnImageSavedCallback {
      override fun onError(e: ImageCaptureException) { status = ""; toast("Lỗi: ${e.message}") }
      override fun onImageSaved(r: ImageCapture.OutputFileResults) {
        if (!enhance) { status = ""; toast("Đã lưu"); return }
        thread { process(tmp, steps); tmp.delete(); runOnUiThread { status = "" } }
      }
    })
  }

  private fun process(tmp: File, steps: List<Int>) {
    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values("image/jpeg", "DCIM")) ?: return
    val old = ExifInterface(tmp)
    try {
      var out = BitmapFactory.decodeFile(tmp.path)
      for (i in steps) out = Enhancer.apply(out, filesDir, i)
      contentResolver.openOutputStream(uri)!!.use { out.compress(Bitmap.CompressFormat.JPEG, 95, it) }
      toast("Đã lưu ảnh AI")
    } catch (e: Throwable) {
      contentResolver.openOutputStream(uri, "wt")!!.use { o -> tmp.inputStream().use { it.copyTo(o) } }
      toast("AI lỗi, đã lưu ảnh gốc: ${e.message}")
    }
    contentResolver.openFileDescriptor(uri, "rw")!!.use { fd ->
      val new = ExifInterface(fd.fileDescriptor)
      for (t in listOf(ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_ORIENTATION, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF))
        old.getAttribute(t)?.let { new.setAttribute(t, it) }
      new.saveAttributes()
    }
  }

  private fun download(i: Int) = thread {
    val m = MODELS[i]
    try {
      toast("Đang tải ${m.label}...")
      val part = File(filesDir, m.file + ".part")
      URL(m.url).openStream().use { a -> part.outputStream().use { a.copyTo(it) } }
      check(part.renameTo(File(filesDir, m.file)))
      runOnUiThread { ai = ai + i }; toast("Đã tải ${m.label}")
    } catch (e: Exception) { toast("Tải lỗi: ${e.message}") }
  }

  private fun fov(i: CameraInfo): Float {
    val c = androidx.camera.camera2.interop.Camera2CameraInfo.from(i)
    val f = c.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 1f
    val sw = c.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: 1f
    return f / sw
  }

  private fun setZoom(z: Float) { camera?.cameraControl?.setZoomRatio(z.coerceIn(zoomRange.start, zoomRange.endInclusive)) }

  private fun night(cap: ImageCapture) {
    if (left > 0) { stopNight = true; return }
    if (saving) return
    stopNight = false
    val st = Stacker(); val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    val end = SystemClock.elapsedRealtime() + secs * 1000L
    val meta = location()
    left = secs
    fun finish() {
      left = 0; saving = true
      worker.execute {
        try {
          val out = st.result() ?: error("không có khung hình")
          val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values("image/jpeg", "DCIM"))!!
          contentResolver.openOutputStream(uri)!!.use { out.compress(Bitmap.CompressFormat.JPEG, 95, it) }
          contentResolver.openFileDescriptor(uri, "rw")!!.use { fd ->
            val x = ExifInterface(fd.fileDescriptor)
            x.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER); x.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
            meta?.let { x.setGpsInfo(it) }; x.saveAttributes()
          }
          toast("Đã lưu ảnh đêm")
        } catch (e: Throwable) { toast("Lỗi ảnh đêm: ${e.message}") }
        runOnUiThread { saving = false }; worker.shutdown()
      }
    }
    fun next() {
      left = (((end - SystemClock.elapsedRealtime()) + 999) / 1000).toInt().coerceAtLeast(1)
      cap.takePicture(mainExecutor, object : ImageCapture.OnImageCapturedCallback() {
        override fun onCaptureSuccess(image: ImageProxy) {
          val rot = image.imageInfo.rotationDegrees.toFloat()
          worker.execute {
            try {
              val b = image.use { it.toBitmap() }
              st.add(Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(rot) }, true))
            } catch (e: Throwable) { stopNight = true; toast("Thiếu bộ nhớ hoặc lỗi khung: ${e.message}") }
            runOnUiThread { if (stopNight || SystemClock.elapsedRealtime() >= end) finish() else next() }
          }
        }
        override fun onError(e: ImageCaptureException) { toast("Lỗi: ${e.message}"); finish() }
      })
    }
    next()
  }

  @Composable
  private fun Pill(text: String, on: Boolean, click: () -> Unit) =
    Surface(onClick = click, shape = CircleShape, color = if (on) Color(0xFFC3C6E0) else Color(0xAA222226), contentColor = if (on) Color(0xFF1B1F33) else Color.White) {
      Box(Modifier.defaultMinSize(48.dp, 44.dp).padding(horizontal = 10.dp), Alignment.Center) { Text(text) }
    }

  @Composable
  private fun Ui() {
    var sliding by remember { mutableStateOf(false) }
    val idle = recording == null && left == 0
    val thumb = remember(saving, status, idle) {
      runCatching {
        val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        contentResolver.query(base, arrayOf("_id"), null, null, "date_added DESC")?.use {
          if (it.moveToFirst()) contentResolver.loadThumbnail(ContentUris.withAppendedId(base, it.getLong(0)), android.util.Size(160, 160), null).asImageBitmap() else null
        }
      }.getOrNull()
    }
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
      Row(Modifier.height(64.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (idle) {
          Pill(if (wide) "9:16" else "3:4", false) { wide = !wide; bind() }
          if (mode == 1 || (mode == 4 && !proVideo)) Pill("RAW", raw) { raw = !raw; bind() }
          Pill("LOG", log) { log = !log; controls() }
          if (mode == 0) Pill("Kép", dual) { dual = !dual; bind() }
          if (mode == 4) Pill("Quay", proVideo) { proVideo = !proVideo; raw = false; bind() }
          if (mode == 3) { Pill("${secs}s", false) { secs = if (secs == 3) 6 else if (secs == 6) 15 else 3 }; Pill("Trời sao", sky) { sky = !sky; controls() } }
          if (mode == 1 || mode == 2 || (mode == 4 && !proVideo)) MODELS.forEachIndexed { i, m ->
            Pill(m.label, i in ai) { if (i in ai) ai = ai - i else if (File(filesDir, m.file).exists()) ai = ai + i else download(i) }
          }
        }
      }
      Box(Modifier.weight(1f).fillMaxWidth()) {
        AndroidView({ (view.parent as? android.view.ViewGroup)?.removeView(view); view }, Modifier.fillMaxSize())
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize().pointerInput(Unit) { detectTransformGestures { _, _, z, _ -> setZoom(zoom * z) } }) {
          for (k in 1..2) {
            drawLine(Color(0x55FFFFFF), Offset(size.width * k / 3, 0f), Offset(size.width * k / 3, size.height))
            drawLine(Color(0x55FFFFFF), Offset(0f, size.height * k / 3), Offset(size.width, size.height * k / 3))
          }
        }
        if (idle && lensNames.size > 1) Column(Modifier.align(Alignment.CenterEnd).padding(8.dp), Arrangement.spacedBy(6.dp)) {
          lensNames.forEachIndexed { i, n -> Pill(n, i == lens) { lens = i; bind() } }
        }
        Column(Modifier.align(Alignment.BottomCenter).padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
          if (sliding) Slider(zoom, { setZoom(it) }, Modifier.padding(horizontal = 40.dp), valueRange = zoomRange)
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(String.format(Locale.US, "%.1f×", zoom), true) { sliding = !sliding }
            listOf(zoomRange.start, 1f, 2f, 5f).distinct().filter { it in zoomRange }.forEach { z ->
              Pill(if (z < 1) String.format(Locale.US, "%.1f", z) else "${z.toInt()}", false) { setZoom(z) }
            }
          }
        }
        if (left > 0 || saving) Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
          if (saving) { CircularProgressIndicator(); Text("Đang ghép ảnh", color = Color.White) }
          else { Text(String.format(Locale.US, "0:%02d", left), color = Color.White, fontSize = 72.sp); Text("Giữ yên", color = Color.White, fontSize = 28.sp) }
        }
        Text(status, Modifier.align(Alignment.TopCenter), color = Color.White)
      }
      if (mode == 4) ProPanel(manual) { manual = it; controls() }
      Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
        Box(Modifier.size(60.dp).border(2.dp, Color.White, CircleShape).clickable(enabled = idle) { front = !front; lens = 0; dual = false; bind() }, Alignment.Center) {
          Text("⟲", color = Color.White, fontSize = 30.sp) }
        Box(Modifier.size(84.dp).border(4.dp, Color.White, CircleShape).clickable { shoot() }, Alignment.Center) {
          if (left > 0) CircularProgressIndicator({ 1f - left.toFloat() / secs }, Modifier.fillMaxSize())
          Box(Modifier.size(if (left > 0 || recording != null) 30.dp else 66.dp).background(if (isVideo) Color.Red else Color.White,
            if (left > 0 || recording != null) RoundedCornerShape(6.dp) else CircleShape)) }
        Box(Modifier.size(60.dp).clip(CircleShape).background(Color.DarkGray).clickable(enabled = idle && !saving) { gallery = true }) {
          if (thumb != null) Image(thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
      }
      Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 12.dp), Arrangement.spacedBy(8.dp)) {
        MODES.forEachIndexed { i, n -> Pill(n, mode == i) { if (idle && !saving) { mode = i; bind() } } }
      }
    }
  }
}
