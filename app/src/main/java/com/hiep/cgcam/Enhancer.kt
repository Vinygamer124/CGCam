package com.hiep.cgcam
import ai.onnxruntime.*
import android.graphics.*
import java.io.File
import java.nio.FloatBuffer

private const val HF = "https://huggingface.co/T8RIN/imagetoolbox-models/resolve/main/"
class Model(val label: String, val path: String) {
  val url = HF + path
  val file = path.substringAfterLast('/')
}
val MODELS = listOf(Model("Khử sương", "dehazeformer_t.onnx"), Model("Tăng sáng", "zero_dcepp.onnx"),
  Model("Upscale 2x", "upscalers/2xLiveActionV1_SPAN_490000.onnx"))

/* Giả định: vào/ra NCHW, RGB, float 0..1. */
object Enhancer {
  private class Out(val data: FloatArray, val w: Int, val h: Int)

  private fun size(s: OrtSession, def: Int): Pair<Int, Int> {
    val d = (s.inputInfo.values.first().info as TensorInfo).shape
    return (if (d[3] > 0) d[3].toInt() else def) to (if (d[2] > 0) d[2].toInt() else def)
  }

  private fun toFloat(px: IntArray) = FloatArray(px.size * 3).also {
    for (i in px.indices) for (c in 0..2) it[c * px.size + i] = (px[i] shr (16 - 8 * c) and 255) / 255f
  }

  private fun run(env: OrtEnvironment, s: OrtSession, inp: FloatArray, w: Int, h: Int): Out =
    OnnxTensor.createTensor(env, FloatBuffer.wrap(inp), longArrayOf(1, 3, h.toLong(), w.toLong())).use { t ->
      s.run(mapOf(s.inputNames.first() to t)).use { r ->
        val o = r[0] as OnnxTensor
        val d = o.info.shape
        require(d.size == 4 && d[1] == 3L) { "Model không đúng định dạng" }
        val a = FloatArray((3 * d[2] * d[3]).toInt()); o.floatBuffer.get(a)
        Out(a, d[3].toInt(), d[2].toInt())
      }
    }

  fun apply(src: Bitmap, dir: File, step: Int): Bitmap {
    val env = OrtEnvironment.getEnvironment()
    return env.createSession(File(dir, MODELS[step].file).path).use { s ->
      if (step == 2) upscale(env, s, src) else gainMap(env, s, src)
    }
  }

  // Chạy ảnh nhỏ, áp bản đồ gain lên ảnh gốc
  private fun gainMap(env: OrtEnvironment, s: OrtSession, src: Bitmap): Bitmap {
    val (mw, mh) = size(s, 512)
    val px = IntArray(mw * mh)
    Bitmap.createScaledBitmap(src, mw, mh, true).getPixels(px, 0, mw, 0, 0, mw, mh)
    val inp = toFloat(px)
    val out = run(env, s, inp, mw, mh)
    require(out.w == mw && out.h == mh) { "Kích thước đầu ra khác đầu vào" }
    val g = FloatArray(inp.size) { ((out.data[it] + .02f) / (inp[it] + .02f)).coerceIn(.25f, 6f) }
    val w = src.width; val h = src.height
    val dst = src.copy(Bitmap.Config.ARGB_8888, true)
    val row = IntArray(w)
    for (y in 0 until h) {
      dst.getPixels(row, 0, w, 0, y, w, 1)
      val fy = y * (mh - 1f) / (h - 1); val y0 = fy.toInt(); val y1 = minOf(y0 + 1, mh - 1); val dy = fy - y0
      for (x in 0 until w) {
        val fx = x * (mw - 1f) / (w - 1); val x0 = fx.toInt(); val x1 = minOf(x0 + 1, mw - 1); val dx = fx - x0
        var p = 0xFF000000.toInt()
        for (c in 0..2) {
          val o = c * mw * mh; val sh = 16 - 8 * c
          val v = (g[o+y0*mw+x0]*(1-dx) + g[o+y0*mw+x1]*dx)*(1-dy) + (g[o+y1*mw+x0]*(1-dx) + g[o+y1*mw+x1]*dx)*dy
          p = p or (((row[x] shr sh and 255) * v).toInt().coerceIn(0, 255) shl sh)
        }
        row[x] = p
      }
      dst.setPixels(row, 0, w, 0, y, w, 1)
    }
    return dst
  }

  // Chia ô, có viền chồng để không lộ đường ghép. Giới hạn đầu vào ~6MP để không hết RAM.
  private fun upscale(env: OrtEnvironment, s: OrtSession, full: Bitmap): Bitmap {
    val k = minOf(1f, kotlin.math.sqrt(6_000_000f / (full.width * full.height)))
    val src = if (k < 1f) Bitmap.createScaledBitmap(full, (full.width * k).toInt(), (full.height * k).toInt(), true) else full
    val (tw, th) = size(s, 128)
    val pad = 8; val cw = tw - 2 * pad; val ch = th - 2 * pad
    val w = src.width; val h = src.height
    val dst = Bitmap.createBitmap(w * 2, h * 2, Bitmap.Config.ARGB_8888)
    val px = IntArray(tw * th)
    for (y in 0 until h step ch) for (x in 0 until w step cw) {
      for (j in 0 until th) for (i in 0 until tw)
        px[j * tw + i] = src.getPixel((x + i - pad).coerceIn(0, w - 1), (y + j - pad).coerceIn(0, h - 1))
      val o = run(env, s, toFloat(px), tw, th)
      require(o.w == tw * 2 && o.h == th * 2) { "Model không phải 2x" }
      val bw = minOf(cw, w - x) * 2; val bh = minOf(ch, h - y) * 2
      val block = IntArray(bw * bh) {
        val n = (it / bw + pad * 2) * o.w + it % bw + pad * 2
        var p = 0xFF000000.toInt()
        for (c in 0..2) p = p or ((o.data[c * o.w * o.h + n] * 255 + .5f).toInt().coerceIn(0, 255) shl (16 - 8 * c))
        p
      }
      dst.setPixels(block, 0, bw, x * 2, y * 2, bw, bh)
    }
    return dst
  }
}
