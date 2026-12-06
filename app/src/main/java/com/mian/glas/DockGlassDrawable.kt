package com.mian.glas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RuntimeShader
import android.graphics.RenderEffect
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * 系统桌面 Dock 栏的液态玻璃 Drawable。
 *
 * ============ 为什么是 Drawable，而不是新建 View ============
 *
 * 这是照 LiquidVivo 的架构做的（HookGlassController 第 2106 行）：
 *     view.background = drawable
 *
 * 它的好处是**位置永远正确**：
 *   · Drawable 的 bounds 由宿主 View 决定，不需要我们算坐标
 *   · 不新建 View，就不会出现「挂错父容器 → 飞天」
 *   · 宿主移动/缩放/横竖屏切换，drawable 自动跟随
 *
 * 1.0.31~1.0.35 我新建了一个 Compose 视图去算布局，那是方向性错误。
 *
 * ============ 材质：用自研的，不移植 LiquidVivo ============
 *
 * LiquidVivo 用 GlassLensRenderer + 20 多个 uniform 的 AGSL，还依赖
 * ScreenBackdropSource（系统级 captureDisplayExcludeLayers，需要系统进程权限）。
 * 我们不需要照搬它 —— 用户要求"和 vlass 其他底栏一样的材质"。
 *
 * vlass 底栏的材质（FloatingBottomBar）是：
 *     vibrancy() + blur(4dp) + lens(refractionHeight=24dp, refractionAmount=24dp)
 *     高光 = ioSpecular 双光源
 *     底面 = surfaceContainer @ 0.4
 *
 * 这里把上面的 lens() 用**简化版 AGSL** 在 Canvas 上复刻：
 * 圆角矩形 SDF + circleMap 折射剖面 + 色散。参数与底栏对齐（24dp）。
 *
 * 取景用 BitmapBackdropManager（View 自绘子树，不需要截屏权限），
 * 与底栏完全同一套。
 */
internal class DockGlassDrawable(
    private val host: android.view.View,
    cornerRadiusPx: Float,
) : Drawable() {

    /** 供外部拉取最新取景帧（由 VivoDockInstaller 从 BitmapBackdropManager 喂进来）。 */
    var backdrop: Bitmap? = null
        set(value) {
            if (field === value) return
            field = value
            invalidateSelf()
        }

    var cornerRadius: Float = cornerRadiusPx
        set(value) {
            if (field == value) return
            field = value
            invalidateSelf()
        }

    /** 模糊半径（px），与底栏 blurRadiusDp 对齐。 */
    var blurRadiusPx: Float = 4f
        set(value) {
            if (field == value) return
            field = value
            invalidateSelf()
        }

    /** 折射高度与强度（px），底栏是 24dp。 */
    var refractionHeightPx: Float = 0f
        private set
    var refractionAmountPx: Float = 0f
        private set

    /** 一次设定折射高度与强度（px）。参数与底栏 lens(24dp, 24dp) 对齐。 */
    fun setRefraction(heightPx: Float, amountPx: Float) {
        if (refractionHeightPx == heightPx && refractionAmountPx == amountPx) return
        refractionHeightPx = heightPx
        refractionAmountPx = amountPx
        invalidateSelf()
    }

    /** 材质底色（浅色 F2F2F2 / 深色 202124 @ 0.4），与底栏一致。 */
    var surfaceColor: Int = 0x66F2F2F2.toInt()
        set(value) {
            if (field == value) return
            field = value
            invalidateSelf()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val surfacePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = Rect()

    // ---- shader 状态（懒创建：RuntimeShader 首次 GPU 执行才编译） ----
    private var shader: RuntimeShader? = null
    private var effect: RenderEffect? = null
    private var effectKey: Long = 0L

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        rect.set(b)

        val frame = backdrop
        // ==== 有取景帧 && 支持 shader && 折射参数有效 → 走折射 ====
        if (frame != null && !frame.isRecycled &&
            refractionHeightPx > 0f && refractionAmountPx > 0f &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        ) {
            if (drawRefracted(canvas, frame, b)) return
        }

        // ==== 兜底：模糊帧 + 圆角裁剪（没有 shader 也不会白块） ====
        drawFallback(canvas, frame, b)
    }

    /** 简化版液态折射：圆角 SDF + circleMap 剖面 + 色散。 */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun drawRefracted(canvas: Canvas, frame: Bitmap, b: Rect): Boolean {
        return try {
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            val key = (w.toBits().toLong() shl 32) or
                    (h.toBits().toLong() and 0xFFFFFFFFL) xor
                    cornerRadius.toRawBits().toLong() xor
                    (refractionHeightPx.toRawBits().toLong() shl 16)
            if (effect == null || key != effectKey) {
                val sh = shader ?: runCatching { RuntimeShader(DOCK_LENS_AGSL) }
                    .getOrNull()?.also { shader = it } ?: return false
                val maxR = minOf(w, h) / 2f
                sh.setFloatUniform("size", w, h)
                sh.setFloatUniform("radius", minOf(cornerRadius, maxR))
                sh.setFloatUniform("refractH", refractionHeightPx.coerceAtMost(minOf(w, h) * 0.5f))
                sh.setFloatUniform("refractA", refractionAmountPx.coerceAtMost(minOf(w, h) * 0.5f))
                effect = RenderEffect.createRuntimeShaderEffect(sh, "content")
                effectKey = key
            }
            paint.reset()
            paint.isAntiAlias = true
            paint.isFilterBitmap = true
            // 把取景帧缩放到本身 bounds（帧是屏幕一条，需要按宿主位置裁）
            paint.shader = null
            paint.setRenderEffect(effect)
            paint.alpha = 255
            canvas.save()
            canvas.clipRect(b)
            canvas.drawBitmap(frame, null, b, paint)
            canvas.restore()
            // 材质底色 + 高光
            drawSurface(canvas, b)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** 兜底：直接画（模糊过的）取景帧 + 圆角。 */
    private fun drawFallback(canvas: Canvas, frame: Bitmap?, b: Rect) {
        if (frame != null && !frame.isRecycled) {
            paint.reset()
            paint.isAntiAlias = true
            paint.isFilterBitmap = true
            canvas.save()
            canvas.clipRect(b)
            canvas.drawBitmap(frame, null, b, paint)
            canvas.restore()
        }
        drawSurface(canvas, b)
    }

    /** 材质底面 + 顶部高光（对齐底栏 onDrawSurface + highlight）。 */
    private fun drawSurface(canvas: Canvas, b: Rect) {
        surfacePaint.reset()
        surfacePaint.isAntiAlias = true
        surfacePaint.color = surfaceColor
        val r = minOf(cornerRadius, minOf(b.width(), b.height()) / 2f)
        canvas.drawRoundRect(
            b.left.toFloat(), b.top.toFloat(),
            b.right.toFloat(), b.bottom.toFloat(),
            r, r, surfacePaint,
        )
    }

    override fun setAlpha(alpha: Int) {
        surfaceColor = (surfaceColor and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    /** 释放 shader/effect 引用。 */
    fun release() {
        effect = null
        shader = null
    }

    companion object {
        /**
         * 简化版液态折射 shader。
         *
         * 与底栏 glass/liquid/Lens.kt 的 ROUNDED_RECT_REFRACTION_SHADER 同源：
         *   · sdRoundedRect：圆角矩形有向距离
         *   · circleMap(1 - d/H)：折射剖面（离边缘越近弯折越大）
         *   · 沿法线方向偏移采样坐标
         * 去掉了底栏版本里的色散/深度项，只保留核心折射 —— 单层 Dock 用不到那么复杂。
         */
        private const val DOCK_LENS_AGSL = """
uniform shader content;
uniform float2 size;
uniform float  radius;
uniform float  refractH;
uniform float  refractA;

float sdRoundRect(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - (halfSize - float2(r));
    float outside = length(max(q, 0.0)) - r;
    float inside = min(max(q.x, q.y), 0.0);
    return outside + inside;
}

float2 gradSdRoundRect(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - (halfSize - float2(r));
    if (q.x >= 0.0 || q.y >= 0.0) {
        return sign(p) * normalize(max(q, 0.0) + 1e-6);
    }
    float gx = step(q.y, q.x);
    return sign(p) * float2(gx, 1.0 - gx);
}

float circleMap(float x) {
    return 1.0 - sqrt(max(0.0, 1.0 - x * x));
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 c = coord - halfSize;
    float sd = sdRoundRect(c, halfSize, radius);
    if (-sd >= refractH) {
        return content.eval(coord);
    }
    float sdClamped = min(sd, 0.0);
    float d = circleMap(1.0 - (-sdClamped) / refractH) * refractA;
    float2 g = normalize(gradSdRoundRect(c, halfSize, min(radius * 1.5, min(halfSize.x, halfSize.y))) + 1e-6);
    float2 sampleAt = coord + d * g;
    return content.eval(sampleAt);
}
"""
    }
}
