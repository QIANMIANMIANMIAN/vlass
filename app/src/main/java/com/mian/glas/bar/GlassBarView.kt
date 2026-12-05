package com.mian.glas.bar

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.mian.glas.GlassSettings
import kotlin.math.min

/**
 * Liquid Glass 底栏本体。
 *
 * 画法完全对齐 LiquidGlass 的思路：
 * 实时取样底栏背后的画面 → 降采样 + 多次模糊 + 提饱和 → 裁进胶囊 → 叠一层白色高光与边缘亮环，
 * 再在胶囊里画原生 tab 的图标与文字。原生底栏只做透明化处理（不销毁、不改布局），
 * 点击事件回灌给原生 tab，选中态实时同步。
 */
class GlassBarView(
    context: Context,
    private val settings: GlassSettings,
    private val tabs: List<TabInfo>,
    private val contentView: View,
    private val bottomInsetPx: Int,
    private val onTabSelected: (Int) -> Unit
) : View(context) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val sampler = BackdropSampler(contentView)
    private val capsule = RectF()
    private val capsulePath = Path()
    private val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backdropPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isSubpixelText = true
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val overlayPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val saturationFilter = ColorMatrixColorFilter(
        ColorMatrix().apply { setSaturation(settings.saturate / 100f) }
    )

    private var selected = 0
    private var pillCenter = 0f
    private var animator: ValueAnimator? = null
    private var pressedIndex = -1
    private var touchDownX = 0f
    private var downTime = 0L

    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            sampler.invalidate()
            invalidate()
            handler.postDelayed(this, 320L)
        }
    }

    private val icons: List<Drawable?> = tabs.map { copyDrawable(it.icon) }

    init {
        isClickable = true
        isFocusable = false
        setWillNotDraw(false)
        elevation = 0f
        textPaint.textSize = dp(10.4f)
        textPaint.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }

    fun updateSettings(next: GlassSettings) {
        invalidate()
    }

    fun syncSelection(index: Int) {
        if (index == selected || index !in tabs.indices) return
        selected = index
        movePill(animate = true)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        selected = TabFinder.selectedIndex(tabs)
        pillCenter = 0f
        handler.post(refresh)
        post { movePill(animate = false) }
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    private fun copyDrawable(source: Drawable?): Drawable? {
        val state = source?.constantState ?: return null
        return try {
            state.newDrawable(resources).mutate().apply {
                setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun barHeight(): Float = min(dp(settings.heightDp.toFloat()), height - bottomInsetPx - dp(12f)).coerceAtLeast(dp(38f))

    private fun layoutCapsule() {
        val margin = dp(12f)
        val h = barHeight()
        val bottom = bottomInsetPx.toFloat() + dp(6f)
        capsule.set(margin, height - bottom - h, width - margin, height - bottom)
    }

    private fun radius(): Float {
        val h = capsule.height()
        return h / 2f * (settings.radiusPct / 100f).coerceIn(0.12f, 1f) +
            dp(6f) * (1f - (settings.radiusPct / 100f).coerceIn(0.12f, 1f))
    }

    private fun tabWidth(): Float = capsule.width() / tabs.size.coerceAtLeast(1)

    private fun tabCenter(index: Int): Float = capsule.left + tabWidth() * (index + 0.5f)

    private fun movePill(animate: Boolean) {
        val target = tabCenter(selected)
        if (!animate || pillCenter == 0f) {
            pillCenter = target
            invalidate()
            return
        }
        animator?.cancel()
        animator = ValueAnimator.ofFloat(pillCenter, target).apply {
            duration = 340L
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener {
                pillCenter = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutCapsule()
        pillCenter = tabCenter(selected)
    }

    override fun onDraw(canvas: Canvas) {
        if (tabs.isEmpty() || width == 0) return
        layoutCapsule()
        val r = radius()

        capsulePath.reset()
        capsulePath.addRoundRect(capsule, r, r, Path.Direction.CW)

        // 1. 软投影（多层描边模拟，避免 BlurMaskFilter 触发软件层）
        shadowPaint.style = Paint.Style.FILL
        for (i in 0..5) {
            val grow = dp(1.2f) * i
            shadowPaint.color = Color.argb(10 - i, 0, 0, 0)
            canvas.drawRoundRect(
                capsule.left - grow, capsule.top - grow + dp(4f),
                capsule.right + grow, capsule.bottom + grow + dp(4f),
                r + grow, r + grow, shadowPaint
            )
        }

        // 2. 背景取样 + 模糊 + 提饱和
        val bmp = sampleBackdrop()
        canvas.save()
        canvas.clipPath(capsulePath)
        if (bmp != null) {
            backdropPaint.colorFilter = saturationFilter
            backdropPaint.alpha = 255
            canvas.drawBitmap(bmp, null, capsule, backdropPaint)
            // 轻微压暗，保证白字可读
            overlayPaint.shader = null
            overlayPaint.color = Color.argb(26, 0, 0, 0)
            canvas.drawRect(capsule, overlayPaint)
        } else {
            overlayPaint.color = Color.argb(120, 18, 20, 26)
            canvas.drawRect(capsule, overlayPaint)
        }

        // 3. 玻璃底色：上亮下暗的白色渐变
        val t = settings.transparency.coerceIn(0.05f, 1f)
        glassPaint.shader = LinearGradient(
            capsule.left, capsule.top, capsule.left, capsule.bottom,
            intArrayOf(
                Color.argb((70 * t).toInt(), 255, 255, 255),
                Color.argb((30 * t).toInt(), 255, 255, 255),
                Color.argb((46 * t).toInt(), 255, 255, 255)
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        glassPaint.style = Paint.Style.FILL
        canvas.drawPath(capsulePath, glassPaint)
        canvas.restore()

        // 4. 边缘亮环
        rimPaint.strokeWidth = dp(1.15f)
        rimPaint.shader = LinearGradient(
            capsule.left, capsule.top, capsule.left, capsule.bottom,
            intArrayOf(
                Color.argb(190, 255, 255, 255),
                Color.argb(70, 255, 255, 255),
                Color.argb(120, 255, 255, 255)
            ),
            floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(capsulePath, rimPaint)

        innerRimPaint.strokeWidth = dp(1f)
        innerRimPaint.color = Color.argb(22, 255, 255, 255)
        val inner = RectF(capsule)
        inner.inset(dp(1.6f), dp(1.6f))
        canvas.drawRoundRect(inner, r - dp(1.6f), r - dp(1.6f), innerRimPaint)

        // 5. 选中态玻璃药丸
        drawSelectionPill(canvas, r)

        // 6. 图标与文字
        drawTabs(canvas, r)
    }

    private fun drawSelectionPill(canvas: Canvas, r: Float) {
        if (tabs.size <= 1) return
        val w = tabWidth() - dp(6f)
        val h = capsule.height() - dp(12f)
        if (h <= 0) return
        val left = pillCenter - w / 2f
        val top = capsule.top + dp(6f)
        val pillR = min(r - dp(6f), h / 2f)

        pillPaint.shader = LinearGradient(
            0f, top, 0f, top + h,
            intArrayOf(Color.argb(48, 255, 255, 255), Color.argb(16, 255, 255, 255)),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(left, top, left + w, top + h, pillR, pillR, pillPaint)

        rimPaint.shader = null
        rimPaint.color = Color.argb(40, 255, 255, 255)
        rimPaint.strokeWidth = dp(1f)
        canvas.drawRoundRect(left, top, left + w, top + h, pillR, pillR, rimPaint)
    }

    private fun drawTabs(canvas: Canvas, r: Float) {
        val iconSize = dp(settings.iconDp.toFloat())
        val showLabel = settings.labels && tabs.any { it.label.isNotBlank() }
        val labelGap = dp(3f)
        val blockHeight = iconSize + if (showLabel) labelGap + textPaint.textSize else 0f
        val centerY = capsule.centerY()
        val iconTop = if (showLabel) centerY - blockHeight / 2f else centerY - iconSize / 2f

        for (i in tabs.indices) {
            val cx = tabCenter(i)
            val isSelected = i == selected
            val alpha = if (isSelected) 255 else 170
            val pressScale = if (i == pressedIndex) 0.88f else 1f
            val size = iconSize * pressScale

            val icon = icons[i]
            if (icon != null) {
                val left = (cx - size / 2f).toInt()
                val top = (iconTop + (iconSize - size) / 2f).toInt()
                icon.setBounds(left, top, left + size.toInt(), top + size.toInt())
                icon.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
                icon.alpha = alpha
                icon.draw(canvas)
            } else {
                iconPaint.color = Color.argb(alpha, 255, 255, 255)
                canvas.drawCircle(cx, iconTop + iconSize / 2f, size / 2.6f, iconPaint)
            }

            if (showLabel) {
                textPaint.color = Color.argb(alpha, 255, 255, 255)
                val baseline = iconTop + iconSize + labelGap + textPaint.textSize * 0.82f
                val label = tabs[i].label.toString()
                if (label.isNotBlank()) canvas.drawText(label, cx, baseline, textPaint)
            }
        }
    }

    private fun sampleBackdrop(): android.graphics.Bitmap? {
        val content = contentView ?: return null
        if (!content.isAttachedToWindow) return null
        val contentLoc = IntArray(2)
        val selfLoc = IntArray(2)
        content.getLocationOnScreen(contentLoc)
        getLocationOnScreen(selfLoc)
        val left = selfLoc[0] + capsule.left.toInt() - contentLoc[0]
        val top = selfLoc[1] + capsule.top.toInt() - contentLoc[1]
        val rect = Rect(left, top, left + capsule.width().toInt(), top + capsule.height().toInt())
        if (rect.width() <= 0 || rect.height() <= 0) return null
        val hostRect = Rect(0, 0, width, height)
        return sampler.bitmap(rect, hostRect, settings.blurDp)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (tabs.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!capsule.contains(event.x, event.y)) return true
                touchDownX = event.x
                downTime = System.currentTimeMillis()
                pressedIndex = indexAt(event.x)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = if (capsule.contains(event.x, event.y)) indexAt(event.x) else -1
                if (idx != pressedIndex) {
                    pressedIndex = idx
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val idx = pressedIndex
                pressedIndex = -1
                invalidate()
                val quick = System.currentTimeMillis() - downTime < 900
                if (idx in tabs.indices && quick && capsule.contains(event.x, event.y)) {
                    select(idx)
                }
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                pressedIndex = -1
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun select(index: Int) {
        if (index !in tabs.indices) return
        selected = index
        movePill(animate = true)
        onTabSelected(index)
    }

    private fun indexAt(x: Float): Int {
        val i = ((x - capsule.left) / tabWidth()).toInt()
        return i.coerceIn(0, tabs.size - 1)
    }
}