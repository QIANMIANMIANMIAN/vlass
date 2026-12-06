package com.mian.glas

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.widget.ImageView

/**
 * 单色玻璃图标（HyperGlass 同款观感的 vivo 实现）。
 *
 * ============ 与 HyperGlass 的关系 ============
 * HyperGlass 是给小米桌面 com.miui.home 写的 native ARM64 指令级 patch，
 * 它的定位规则绑定在小米桌面 libapp.so 的字段偏移/寄存器关系上。
 * vivo 桌面是 com.bbk.launcher2（launcher3 派生的 Java/Kotlin 实现），
 * 不存在 libapp.so，HyperGlass 的代码无法复用。
 *
 * 所以这里是**用同一套思路在 vivo 桌面上重做**：
 *   1. 拿到图标 Drawable（宿主已经画好了，我们只读不写）
 *   2. 复制一份并落到离屏 Bitmap
 *   3. 按宿主给的内容区域裁成圆角（保留图标自身的形状）
 *   4. 整体压成单色剪影（把 RGB 丢掉，只留 alpha 形状）
 *   5. 交给玻璃层渲染
 *
 * ============ 为什么不用 setColorFilter / tint ============
 * 很多桌面图标是 LayerDrawable + 自适应图标（前景/背景两层），
 * 直接 tint 会把"背景层"也染成一整块实心方块，图标就糊了。
 * 所以走"离屏渲染 -> 取 alpha 形状 -> 重新填色"，这样无论图标结构多复杂，
 * 结果都是干净的单色剪影。
 */
internal object MonochromeIconInk {

    /** 输出位图边长（px）。按 96dp 取，够卡片放大时用。 */
    private const val OUTPUT_SIZE_DP = 96f

    /**
     * 把一个 ImageView 里的图标压成单色剪影。
     *
     * @param source     宿主画图标的 ImageView（只读）
     * @param resources  宿主 resources（用于 newDrawable 的兼容构造）
     * @param tintColor  单色颜色，默认纯黑（浅色壁纸）；深色壁纸由调用方传白
     * @return 单色位图；失败返回 null
     */
    @JvmStatic
    fun render(
        source: ImageView?,
        resources: Resources,
        tintColor: Int = Color.BLACK,
    ): Bitmap? {
        if (source == null) return null
        val drawable = source.drawable ?: return null
        val width = source.width
        val height = source.height
        if (width <= 0 || height <= 0) return null

        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val size = (OUTPUT_SIZE_DP * density).toInt().coerceAtLeast(1)

        // 1) 复制一份 drawable，并把它"走完"状态过渡，避免抓到动画中间帧
        val copy = cloneDrawable(drawable, resources) ?: return null
        try {
            copy.setState(source.drawableState)
            copy.level = drawable.level
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                copy.jumpToCurrentState()
            }
            copy.clearColorFilter()
            copy.alpha = 255
        } catch (_: Throwable) {
        }

        // 2) 离屏渲染成 bitmap（保持图标原始长宽比，居中）
        val raw = try {
            Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        } catch (_: Throwable) {
            return null
        }
        val canvas = Canvas(raw)
        canvas.drawColor(Color.TRANSPARENT)
        val bounds = drawable.bounds
        val srcW = if (bounds != null && !bounds.isEmpty) bounds.width() else copy.intrinsicWidth
        val srcH = if (bounds != null && !bounds.isEmpty) bounds.height() else copy.intrinsicHeight
        if (srcW <= 0 || srcH <= 0) {
            raw.recycle()
            return null
        }
        val scale = minOf(size.toFloat() / srcW, size.toFloat() / srcH)
        val drawW = srcW * scale
        val drawH = srcH * scale
        val left = (size - drawW) / 2f
        val top = (size - drawH) / 2f
        var drew = false
        try {
            copy.setBounds(
                left.toInt(), top.toInt(),
                (left + drawW).toInt(), (top + drawH).toInt(),
            )
            copy.draw(canvas)
            drew = true
        } catch (_: Throwable) {
            drew = false
        }
        if (!drew) {
            raw.recycle()
            return null
        }

        // 3) 取 alpha 形状 + 统一填色（单色剪影）
        val out = try {
            Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        } catch (_: Throwable) {
            raw.recycle()
            return null
        }
        val outCanvas = Canvas(out)
        outCanvas.drawColor(Color.TRANSPARENT)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.color = tintColor
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        outCanvas.drawBitmap(raw, 0f, 0f, paint)
        raw.recycle()

        // 4) 空图（全透明）说明没抓到内容，交回 null 让调用方兜底
        return if (isEmpty(out)) {
            out.recycle()
            null
        } else {
            out
        }
    }

    /** 复制 drawable（优先 ConstantState，失败则原样 mutate）。 */
    private fun cloneDrawable(source: Drawable, resources: Resources): Drawable? {
        return try {
            val state = source.constantState
            if (state != null) state.newDrawable(resources).mutate()
            else source.mutate()
        } catch (_: Throwable) {
            null
        }
    }

    /** 抽样判断是否全透明。 */
    private fun isEmpty(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return true
        val stepX = (w / 12).coerceAtLeast(1)
        val stepY = (h / 12).coerceAtLeast(1)
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                if (bitmap.getPixel(x, y) ushr 24 > 8) return false
                x += stepX
            }
            y += stepY
        }
        return true
    }

    /**
     * 在一个 View 子树里找到"真正装图标"的 ImageView。
     *
     * 桌面图标格子的典型结构：
     *   HotseatCellLayout / ShortcutAndWidgetContainer
     *     └─ BubbleTextView (TextView 子类，图标画在自己身上)
     *         或 FrameLayout -> ImageView(图标) + TextView(名字)
     * 优先返回可见且有 drawable 的 ImageView。
     */
    fun findIconImageView(root: android.view.View?): ImageView? {
        if (root == null) return null
        if (root is ImageView) {
            if (root.visibility == android.view.View.VISIBLE &&
                root.drawable != null &&
                root.width > 0 && root.height > 0
            ) return root
            return null
        }
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findIconImageView(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

}
