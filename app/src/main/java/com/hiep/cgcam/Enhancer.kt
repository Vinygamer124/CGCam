package com.hiep.cgcam
import ai.onnxruntime.*
import android.graphics.Bitmap
import java.nio.FloatBuffer

/* Model chạy ở 512x512, chỉ lấy bản đồ gain rồi áp lên ảnh gốc nên giữ được chi tiết.
   Yêu cầu model: vào và ra NCHW float 0..1, output đầu tiên là ảnh cùng kích thước. */
object Enhancer {
  private const val S = 512
  fun apply(src: Bitmap, path: String): Bitmap {
    val env = OrtEnvironment.getEnvironment()
    val px = IntArray(S * S)
    Bitmap.createScaledBitmap(src, S, S, true).getPixels(px, 0, S, 0, 0, S, S)
    val inp = FloatArray(3 * S * S)
    for (i in px.indices) for (c in 0..2) inp[c * S * S + i] = (px[i] shr (16 - 8 * c) and 255) / 255f
    val gain = FloatArray(inp.size)
    env.createSession(path).use { s ->
      OnnxTensor.createTensor(env, FloatBuffer.wrap(inp), longArrayOf(1, 3, S.toLong(), S.toLong())).use { t ->
        s.run(mapOf(s.inputNames.first() to t)).use { r ->
          val out = (r[0] as OnnxTensor).floatBuffer
          require(out.remaining() == inp.size) { "Model không đúng định dạng" }
          for (i in gain.indices) gain[i] = ((out.get(i) + .02f) / (inp[i] + .02f)).coerceIn(.25f, 6f)
        }
      }
    }
    val w = src.width; val h = src.height
    val dst = src.copy(Bitmap.Config.ARGB_8888, true)
    val row = IntArray(w)
    for (y in 0 until h) {
      dst.getPixels(row, 0, w, 0, y, w, 1)
      val fy = y * (S - 1f) / (h - 1); val y0 = fy.toInt(); val y1 = minOf(y0 + 1, S - 1); val dy = fy - y0
      for (x in 0 until w) {
        val fx = x * (S - 1f) / (w - 1); val x0 = fx.toInt(); val x1 = minOf(x0 + 1, S - 1); val dx = fx - x0
        var p = 0xFF000000.toInt()
        for (c in 0..2) {
          val o = c * S * S; val sh = 16 - 8 * c
          val g = (gain[o+y0*S+x0]*(1-dx) + gain[o+y0*S+x1]*dx)*(1-dy) + (gain[o+y1*S+x0]*(1-dx) + gain[o+y1*S+x1]*dx)*dy
          p = p or (((row[x] shr sh and 255) * g).toInt().coerceIn(0, 255) shl sh)
        }
        row[x] = p
      }
      dst.setPixels(row, 0, w, 0, y, w, 1)
    }
    return dst
  }
}
