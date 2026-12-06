package com.mian.glas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * 桌面 Dock 的"深色液态玻璃 + 单色图标"层。
 *
 * ============ 为什么用 ViewOverlay ============
 *
 * DockGlassDrawable 挂在 plate 的 background 上，**画在子图标下面**，
 * 所以之前无论怎么调，用户看到的都是宿主原来的彩色图标 —— 这就是
 * "图标也没变化"的真正原因（不是颜色问题，是图层顺序错了）。
 *
 * 而 plate 是 NinePatchInsideBlurView，往它里面 addView 会经过
 * Hotseat.T5() —— 那里没有 instanceof 保护，会直接崩。
 *
 * ViewOverlay 正好绕开这两点：
 *   · 它画在 plate 的**所有子 View 之上**
 *   · 它不在 View 树里（只是绘制层），Hotseat 完全感知不到
 *   · 坐标就是 plate 的本地坐标，跟随移动/旋转/横竖屏
 *
 * 所以这层玻璃直接盖住宿主彩色图标，再画上我们的白色剪影，
 * 天然就是"深色玻璃上浮着一排只有形状的图标"。
 */
internal class DockOverlayDrawable : Drawable() {

    var cornerRadius: Float = 0f
        set(value) { if (field != value) { field = value; invalidateSelf() } }

    var iconBitmaps: List<Bitmap> = emptyList()
    var solidBitmaps: List<Bitmap> = emptyList()
    var iconRects: List<IntArray> = emptyList()
    var filledFlags: BooleanArray = BooleanArray(0)

    fun setIcons(bitmaps: List<Bitmap>, solids: List<Bitmap>, rects: List<IntArray>) {
        iconBitmaps = bitmaps
        solidBitmaps = solids
        iconRects = rects
        invalidateSelf()
    }

    fun setFilled(flags: BooleanArray) {
        filledFlags = flags
        invalidateSelf()
    }

    private val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = 0x33FFFFFF
    }
    private val rectF = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        rectF.set(b)

        // ---- 深色玻璃主体 ----
        if (glassPaint.shader == null) {
            glassPaint.shader = LinearGradient(
                0f, b.top.toFloat(), 0f, b.bottom.toFloat(),
                intArrayOf(0xE81A1A20.toInt(), 0xD8121218.toInt(), 0xE80C0C10.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(rectF, cornerRadius, cornerRadius, glassPaint)
        canvas.drawRoundRect(rectF, cornerRadius, cornerRadius, edgePaint)

        // ---- 单色图标 ----
        if (iconBitmaps.isEmpty() || iconRects.size < iconBitmaps.size) return
        val dst = Rect()
        iconBitmaps.forEachIndexed { i, outline ->
            val r = iconRects.getOrNull(i) ?: return@forEachIndexed
            if (r.size < 3 || r[2] <= 0) return@forEachIndexed
            val bmp = if (filledFlags.getOrNull(i) == true && solidBitmaps.getOrNull(i) != null)
                solidBitmaps[i] else outline
            val left = b.left + r[0]
            val top = b.top + r[1]
            dst.set(left, top, left + r[2], top + r[2])
            runCatching { canvas.drawBitmap(bmp, null, dst, iconPaint) }
        }
    }

    override fun setAlpha(alpha: Int) { glassPaint.alpha = alpha }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        glassPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}
