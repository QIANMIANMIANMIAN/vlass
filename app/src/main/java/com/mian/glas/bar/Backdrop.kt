package com.mian.glas.bar

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View

/**
 * 底栏背后的实时取样。
 *
 * 只取底栏覆盖的那一条区域，按 1/12 缩小后做多次盒式模糊，再放大绘制，
 * 等价于一次开销很低的高斯模糊，避免逐帧对整棵视图树做模糊。
 */
class BackdropSampler(private val content: View) {

    private var cached: Bitmap? = null
    private var lastSampleAt = 0L
    private var lastKey = 0

    fun bitmap(rectInContent: Rect, hostRect: Rect, blurDp: Int): Bitmap? {
        val now = System.currentTimeMillis()
        val key = (rectInContent.width() shl 16) xor rectInContent.height() xor (blurDp shl 4) xor hostRect.top
        if (cached != null && now - lastSampleAt < 220 && key == lastKey) return cached
        lastSampleAt = now
        lastKey = key

        if (rectInContent.width() <= 0 || rectInContent.height() <= 0) return cached
        val sampleW = 44
        val sampleH = (sampleW.toFloat() * rectInContent.height() / rectInContent.width())
            .toInt().coerceIn(6, 40)
        val scale = sampleW.toFloat() / rectInContent.width()

        val target = try {
            Bitmap.createBitmap(sampleW, sampleH, Bitmap.Config.ARGB_8888)
        } catch (_: Throwable) {
            return cached
        }
        try {
            val canvas = Canvas(target)
            canvas.scale(scale, scale)
            canvas.translate(-rectInContent.left.toFloat(), -rectInContent.top.toFloat())
            // 只画底栏覆盖区域，其余内容不进入离屏画布。
            canvas.clipRect(
                rectInContent.left.toFloat(),
                rectInContent.top.toFloat(),
                rectInContent.right.toFloat(),
                rectInContent.bottom.toFloat()
            )
            content.draw(canvas)
            blur(target, (blurDp / 3).coerceIn(1, 9))
            cached = target
            return target
        } catch (_: Throwable) {
            return cached
        }
    }

    fun invalidate() {
        lastSampleAt = 0L
        lastKey = 0
    }

    private fun blur(bitmap: Bitmap, radius: Int) {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 2 || h < 2 || radius <= 0) return
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val temp = IntArray(w * h)
        repeat(3) {
            horizontal(pixels, temp, w, h, radius)
            vertical(temp, pixels, w, h, radius)
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    }

    private fun horizontal(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var a = 0; var rr = 0; var gg = 0; var bb = 0
            for (i in -r..r) {
                val p = src[row + i.coerceIn(0, w - 1)]
                a += p ushr 24 and 0xFF
                rr += p shr 16 and 0xFF
                gg += p shr 8 and 0xFF
                bb += p and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = (a / div shl 24) or (rr / div shl 16) or (gg / div shl 8) or (bb / div)
                val out = src[row + (x - r).coerceIn(0, w - 1)]
                val inn = src[row + (x + r + 1).coerceIn(0, w - 1)]
                a += (inn ushr 24 and 0xFF) - (out ushr 24 and 0xFF)
                rr += (inn shr 16 and 0xFF) - (out shr 16 and 0xFF)
                gg += (inn shr 8 and 0xFF) - (out shr 8 and 0xFF)
                bb += (inn and 0xFF) - (out and 0xFF)
            }
        }
    }

    private fun vertical(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = r * 2 + 1
        for (x in 0 until w) {
            var a = 0; var rr = 0; var gg = 0; var bb = 0
            for (i in -r..r) {
                val p = src[i.coerceIn(0, h - 1) * w + x]
                a += p ushr 24 and 0xFF
                rr += p shr 16 and 0xFF
                gg += p shr 8 and 0xFF
                bb += p and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = (a / div shl 24) or (rr / div shl 16) or (gg / div shl 8) or (bb / div)
                val out = src[(y - r).coerceIn(0, h - 1) * w + x]
                val inn = src[(y + r + 1).coerceIn(0, h - 1) * w + x]
                a += (inn ushr 24 and 0xFF) - (out ushr 24 and 0xFF)
                rr += (inn shr 16 and 0xFF) - (out shr 16 and 0xFF)
                gg += (inn shr 8 and 0xFF) - (out shr 8 and 0xFF)
                bb += (inn and 0xFF) - (out and 0xFF)
            }
        }
    }
}