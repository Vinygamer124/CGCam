package com.hiep.cgcam
import android.graphics.Bitmap
import kotlin.math.*

/* Cộng dồn nhiều khung, tự căn lệch tay (chỉ tịnh tiến) để giảm nhiễu rồi nâng sáng vùng tối. */
class Stacker {
  private var w = 0; private var h = 0; private var n = 0
  private lateinit var sum: ShortArray
  private lateinit var ref: IntArray
  private fun small(b: Bitmap): IntArray {
    val s = Bitmap.createScaledBitmap(b, 160, 160, true)
    val p = IntArray(25600); s.getPixels(p, 0, 160, 0, 0, 160, 160)
    return IntArray(25600) { ((p[it] shr 16 and 255) + (p[it] shr 8 and 255) * 2 + (p[it] and 255)) / 4 }
  }
  fun add(b: Bitmap) {
    if (n >= 100) return
    if (n == 0) { w = b.width; h = b.height; sum = ShortArray(w * h * 3); ref = small(b) }
    val cur = small(b)
    var bx = 0; var by = 0; var best = Long.MAX_VALUE
    for (dy in -6..6) for (dx in -6..6) {
      var e = 0L
      for (y in 8 until 152 step 3) for (x in 8 until 152 step 3) e += abs(ref[y * 160 + x] - cur[(y + dy) * 160 + x + dx])
      if (e < best) { best = e; bx = dx; by = dy }
    }
    val ox = bx * w / 160; val oy = by * h / 160
    val row = IntArray(w)
    for (y in 0 until h) {
      b.getPixels(row, 0, w, 0, (y + oy).coerceIn(0, h - 1), w, 1)
      for (x in 0 until w) {
        val p = row[(x + ox).coerceIn(0, w - 1)]; val i = (y * w + x) * 3
        sum[i] = (sum[i] + (p shr 16 and 255)).toShort()
        sum[i+1] = (sum[i+1] + (p shr 8 and 255)).toShort()
        sum[i+2] = (sum[i+2] + (p and 255)).toShort()
      }
    }
    n++
  }
  fun result(): Bitmap? {
    if (n == 0) return null
    var total = 0.0
    for (i in sum.indices step 97) total += sum[i].toDouble() / n
    val mean = (total / (sum.size / 97 + 1) / 255).coerceIn(.01, .99)
    val gamma = (ln(.35) / ln(mean)).coerceIn(.55, 1.0)
    val lut = IntArray(255 * n + 1) { ((it / (255.0 * n)).pow(gamma) * 255 + .5).toInt() }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val row = IntArray(w)
    for (y in 0 until h) {
      for (x in 0 until w) { val i = (y * w + x) * 3
        row[x] = -0x1000000 or (lut[sum[i].toInt()] shl 16) or (lut[sum[i+1].toInt()] shl 8) or lut[sum[i+2].toInt()] }
      out.setPixels(row, 0, w, 0, y, w, 1)
    }
    return out
  }
}
