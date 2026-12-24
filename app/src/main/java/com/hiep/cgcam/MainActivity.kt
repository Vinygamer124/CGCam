package com.hiep.cgcam
import android.Manifest.permission.*
import android.annotation.SuppressLint
import android.content.*
import android.graphics.*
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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import kotlin.concurrent.thread

val MODES = listOf("Video", "Chụp ảnh", "Chân dung", "Ban đêm")

class MainActivity : ComponentActivity() {
  private var mode by mutableIntStateOf(1)
  private var lens by mutableIntStateOf(0)
  private var lensCount by mutableIntStateOf(0)
  private var raw by mutableStateOf(false)
  private var ai by mutableStateOf(false)
  private var wide by mutableStateOf(false)
  private var status by mutableStateOf("")
  private var zoom by mutableFloatStateOf(1f)
  private var zoomRange by mutableStateOf(1f..2f)
  private var camera: Camera? = null
  private var photo: ImageCapture? = null
  private var video: VideoCapture<Recorder>? = null
  private var recording: Recording? = null
  private lateinit var view: PreviewView
  private val model get() = File(filesDir, "model.onnx")

  override fun onCreate(b: Bundle?) {
    super.onCreate(b)
    view = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FIT_CENTER }
    val ask = registerForActivityResult(RequestMultiplePermissions()) { bind() }
    setContent { MaterialTheme(darkColorScheme()) { Surface { Ui() } } }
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
        val all = p.availableCameraInfos; lensCount = all.size
        var sel = all[lens % all.size].cameraSelector
        val ext = when (mode) { 2 -> ExtensionMode.BOKEH; 3 -> ExtensionMode.NIGHT; else -> null }
        status = ""
        if (ext != null) {
          if (e.get().isExtensionAvailable(sel, ext)) sel = e.get().getExtensionEnabledCameraSelector(sel, ext)
          else status = "Ống kính này không hỗ trợ ${MODES[mode]}"
        }
        val ratio = if (wide) AspectRatio.RATIO_16_9 else AspectRatio.RATIO_4_3
        @Suppress("DEPRECATION")
        val preview = Preview.Builder().setTargetAspectRatio(ratio).build().also { it.surfaceProvider = view.surfaceProvider }
        photo = null; video = null
        val use: UseCase = if (mode == 0) {
          VideoCapture.withOutput(Recorder.Builder().setAspectRatio(ratio)
            .setQualitySelector(QualitySelector.from(Quality.HIGHEST)).build()).also { video = it }
        } else {
          val canRaw = mode == 1 && ImageCapture.getImageCaptureCapabilities(all[lens % all.size])
            .supportedOutputFormats.contains(ImageCapture.OUTPUT_FORMAT_RAW)
          if (raw && !canRaw) { raw = false; toast("Không hỗ trợ RAW") }
          @Suppress("DEPRECATION")
          val builder = ImageCapture.Builder().setTargetAspectRatio(ratio)
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
          if (raw) builder.setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW) else builder.setJpegQuality(95)
          builder.build().also { photo = it }
        }
        try {
          p.unbindAll()
          camera = p.bindToLifecycle(this, sel, preview, use)
          camera?.cameraInfo?.zoomState?.value?.let { zoomRange = it.minZoomRatio..it.maxZoomRatio; zoom = it.zoomRatio }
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
    if (mode == 3) status = "Giữ yên hoặc dựng máy..."
    val meta = ImageCapture.Metadata().also { it.location = location() }
    val enhance = ai && !raw && model.exists()
    val tmp = File(cacheDir, "shot.jpg")
    val builder = if (enhance) ImageCapture.OutputFileOptions.Builder(tmp) else
      ImageCapture.OutputFileOptions.Builder(contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        values(if (raw) "image/x-adobe-dng" else "image/jpeg", "DCIM"))
    if (enhance) status = "Đang chụp + xử lý AI..."
    cap.takePicture(builder.setMetadata(meta).build(), mainExecutor, object : ImageCapture.OnImageSavedCallback {
      override fun onError(e: ImageCaptureException) { status = ""; toast("Lỗi: ${e.message}") }
      override fun onImageSaved(r: ImageCapture.OutputFileResults) {
        if (!enhance) { status = ""; toast("Đã lưu"); return }
        thread { process(tmp); runOnUiThread { status = "" } }
      }
    })
  }

  private fun process(tmp: File) {
    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values("image/jpeg", "DCIM")) ?: return
    val old = ExifInterface(tmp)
    try {
      val out = Enhancer.apply(BitmapFactory.decodeFile(tmp.path), model.path)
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

  private fun download(url: String) = thread {
    try {
      require(url.startsWith("https://huggingface.co/")) { "Cần link huggingface.co" }
      toast("Đang tải model...")
      val part = File(filesDir, "model.part")
      URL(url.replace("/blob/", "/resolve/")).openStream().use { i -> part.outputStream().use { i.copyTo(it) } }
      check(part.renameTo(model)); toast("Đã tải model")
    } catch (e: Exception) { toast("Tải lỗi: ${e.message}") }
  }

  @Composable
  private fun Ui() {
    var dialog by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(wide, { wide = !wide; bind() }, { Text(if (wide) "9:16" else "3:4") })
        if (mode == 1) FilterChip(raw, { raw = !raw; bind() }, { Text("RAW") })
        if (mode != 0) FilterChip(ai, { ai = !ai; if (ai && !model.exists()) dialog = true }, { Text("AI") })
        TextButton({ dialog = true }) { Text("Model") }
      }
      AndroidView({ view }, Modifier.weight(1f).fillMaxWidth())
      Text(status)
      Slider(zoom, { zoom = it; camera?.cameraControl?.setZoomRatio(it) }, Modifier.padding(horizontal = 24.dp), valueRange = zoomRange)
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(32.dp)) {
        OutlinedButton({ startActivity(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY)) }) { Text("Ảnh") }
        FilledIconButton({ shoot() }, Modifier.size(72.dp)) { Text(if (mode == 0) "●" else "◉") }
        OutlinedButton({ if (lensCount > 0) { lens = (lens + 1) % lensCount; bind() } }) { Text("Cam ${lens + 1}/$lensCount") }
      }
      ScrollableTabRow(mode) { MODES.forEachIndexed { i, n -> Tab(mode == i, { mode = i; bind() }, text = { Text(n) }) } }
    }
    if (dialog) AlertDialog({ dialog = false },
      confirmButton = { TextButton({ download(url.trim()); dialog = false }) { Text("Tải") } },
      title = { Text("Model ONNX từ Hugging Face") },
      text = { OutlinedTextField(url, { url = it }, label = { Text("Link file .onnx") }) })
  }
}
