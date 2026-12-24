package com.hiep.cgcam
import android.content.*
import android.graphics.*
import android.graphics.Canvas
import android.hardware.camera2.*
import android.hardware.camera2.CameraMetadata.*
import android.hardware.camera2.params.TonemapCurve
import android.net.Uri
import android.provider.MediaStore
import android.util.Range
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.camera.camera2.interop.*
import androidx.camera.core.Camera
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.*

data class Manual(val auto: Boolean = true, val iso: Float = .3f, val shutter: Float = .5f, val focus: Float = 0f)

fun applyManual(cam: Camera, m: Manual, log: Boolean, video: Boolean): Boolean {
  val info = Camera2CameraInfo.from(cam.cameraInfo)
  val o = CaptureRequestOptions.Builder()
  var ok = true
  if (log) {
    val modes = info.getCameraCharacteristic(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES)
    if (modes?.contains(TONEMAP_MODE_CONTRAST_CURVE) == true) {
      val pts = FloatArray(32) { val x = (it / 2) / 15f; if (it % 2 == 0) x else .06f + .88f * ln(1 + 30 * x) / ln(31f) }
      o.setCaptureRequestOption(CaptureRequest.TONEMAP_MODE, TONEMAP_MODE_CONTRAST_CURVE)
      o.setCaptureRequestOption(CaptureRequest.TONEMAP_CURVE, TonemapCurve(pts, pts, pts))
    } else ok = false
  }
  val iso = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
  val exp = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
  if (!m.auto && iso != null && exp != null) {
    val hi = if (video) min(exp.upper, 33_000_000L) else exp.upper
    o.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CONTROL_AE_MODE_OFF)
    o.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, (iso.lower + m.iso * (iso.upper - iso.lower)).toInt())
    o.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, (exp.lower * (hi.toDouble() / exp.lower).pow(m.shutter.toDouble())).toLong())
  } else if (video) {
    // Cho phép AE hạ fps để phơi lâu hơn khi tối
    val fps: Range<Int>? = info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
      ?.filter { it.upper == 30 }?.minByOrNull { it.lower }
    if (fps != null) o.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps)
  }
  val near = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
  if (m.focus > 0f && near > 0f) {
    o.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CONTROL_AF_MODE_OFF)
    o.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, m.focus * near)
  }
  Camera2CameraControl.from(cam.cameraControl).captureRequestOptions = o.build()
  return ok
}

@Composable
fun ProPanel(m: Manual, set: (Manual) -> Unit) = Column(Modifier.padding(horizontal = 16.dp)) {
  FilterChip(m.auto, { set(m.copy(auto = !m.auto)) }, { Text("Tự động phơi sáng") })
  @Composable fun line(n: String, v: Float, f: (Float) -> Manual) = Row { Text(n, Modifier.width(72.dp)); Slider(v, { set(f(it)) }) }
  if (!m.auto) { line("ISO", m.iso) { m.copy(iso = it) }; line("Màn trập", m.shutter) { m.copy(shutter = it) } }
  line("Lấy nét", m.focus) { m.copy(focus = it) }
}

private fun look(sat: Float, con: Float, r: Float = 1f, b: Float = 1f, lift: Float = 0f) = ColorMatrix().apply {
  setSaturation(sat)
  val t = 128 * (1 - con) + lift
  postConcat(ColorMatrix(floatArrayOf(con*r,0f,0f,0f,t, 0f,con,0f,0f,t, 0f,0f,con*b,0f,t, 0f,0f,0f,1f,0f)))
}
private val FILTERS = listOf("Gốc" to look(1f,1f), "Chuẩn Log" to look(1.35f,1.35f), "Rực" to look(1.5f,1.1f),
  "Ấm" to look(1.1f,1f,1.12f,.9f), "Lạnh" to look(1f,1f,.9f,1.12f), "Đen trắng" to look(0f,1.1f),
  "Phim" to look(.85f,.92f,1.05f,.95f,12f), "Cổ điển" to look(.4f,.95f,1.15f,.85f), "Điện ảnh" to look(.9f,1.2f,1.05f,1.08f,-4f),
  "Nhạt" to look(.75f,.85f,lift = 20f))

private fun load(c: Context, u: Uri) = ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, u)) { d, i, _ ->
  d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
  d.setTargetSampleSize(max(1, max(i.size.width, i.size.height) / 4096))
}

@Composable
fun Gallery(close: () -> Unit) {
  val c = LocalContext.current
  val items = remember {
    val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    buildList {
      c.contentResolver.query(base, arrayOf("_id"), "relative_path LIKE ?", arrayOf("DCIM/CGCam%"), "date_added DESC")?.use {
        while (it.moveToNext()) add(ContentUris.withAppendedId(base, it.getLong(0)))
      }
    }
  }
  var open by remember { mutableStateOf<Uri?>(null) }
  var f by remember { mutableIntStateOf(0) }
  BackHandler { if (open != null) open = null else close() }
  val u = open
  Column(Modifier.fillMaxSize().safeDrawingPadding()) {
    TextButton({ if (u != null) open = null else close() }) { Text("Quay lại") }
    if (u == null) LazyVerticalGrid(GridCells.Fixed(3)) {
      items(items) { item ->
        val t = remember(item) { runCatching { c.contentResolver.loadThumbnail(item, android.util.Size(300, 300), null).asImageBitmap() }.getOrNull() }
        if (t != null) Image(t, null, Modifier.aspectRatio(1f).padding(1.dp).clickable { open = item; f = 0 }, contentScale = ContentScale.Crop)
      }
    } else {
      val bmp = remember(u) { runCatching { load(c, u) }.getOrNull() }
      if (bmp == null) Text("Không mở được ảnh") else {
        Image(bmp.asImageBitmap(), null, Modifier.weight(1f).fillMaxWidth(),
          colorFilter = androidx.compose.ui.graphics.ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix(FILTERS[f].second.array)))
        LazyRow { items(FILTERS.size) { i -> FilterChip(f == i, { f = i }, { Text(FILTERS[i].first) }, Modifier.padding(4.dp)) } }
        Button({
          val out = bmp.copy(Bitmap.Config.ARGB_8888, true)
          Canvas(out).drawBitmap(bmp, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(FILTERS[f].second) })
          val v = ContentValues().apply {
            put("_display_name", SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()))
            put("mime_type", "image/jpeg"); put("relative_path", "DCIM/CGCam")
          }
          c.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)?.let { n ->
            c.contentResolver.openOutputStream(n)!!.use { out.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            Toast.makeText(c, "Đã lưu bản sao", Toast.LENGTH_SHORT).show()
          }
        }) { Text("Lưu") }
      }
    }
  }
}
