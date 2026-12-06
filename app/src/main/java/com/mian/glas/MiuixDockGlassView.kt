package com.mian.glas

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.mian.glas.glass.GlassTheme
import com.mian.glas.glass.liquid.lens
import com.mian.glas.glass.liquid.vibrancy
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.highlight.BloomStroke
import top.yukonga.miuix.kmp.blur.highlight.Highlight
import top.yukonga.miuix.kmp.blur.highlight.LightPosition
import top.yukonga.miuix.kmp.blur.highlight.LightSource
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import kotlin.math.abs

/**
 * 系统桌面 Dock 栏的液态玻璃视图。
 *
 * ============ 1.0.32 修复的崩溃（真机日志）============
 *
 *   IllegalStateException: ViewTreeLifecycleOwner not found from
 *   com.bbk.launcher2.ui.LauncherFrameLayout{... #7f0902fc app:id/launcher_container_view}
 *       at MiuixDockGlassView.onAttachedToWindow(...)
 *
 * 原因：ComposeView 一旦 attach，第一帧就会沿**自己的父链**向上找 LifecycleOwner。
 * 桌面 LauncherFrameLayout 那一整条链上没有任何 owner，而我只给 this / composeView 设了，
 * ComposeView 是从「它的父 View」开始找的，够不到自己内部的 this。
 * 结果每帧都抛异常 → 异常风暴把桌面拖死（所以「崩溃」和「卡死」是同一个 bug）。
 *
 * 修法（与 MiuixGlassNavView 一致）：attach 时把 owner 三件套补到 rootView 整条链上，
 * 并且在 detach 时按“是我们注入的”才清掉，避免污染宿主。
 *
 * ============ 性能约束 ============
 * 桌面是常驻系统进程，这里**不做任何每帧工作**：
 *  - 不挂 OnPreDrawListener
 *  - 不轮询
 *  - 取景完全交给 BitmapBackdropManager 自己的脏标记机制
 */
class MiuixDockGlassView(context: Context) : FrameLayout(context),
    LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {

    private val hostActivity = ActivityFinder.from(context)
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private val localViewModelStore = ViewModelStore()

    private val composeView = ComposeView(context)
    private var disposed = false

    // 记录哪些 owner 是我们注入的，detach 时只回滚自己写的那部分
    private var rootLifecycleOwnerInjected = false
    private var rootViewModelOwnerInjected = false
    private var rootSavedStateOwnerInjected = false

    // ---- 状态（Compose 读取） ----
    private val capturedBackdropState = mutableStateOf<ImageBitmap?>(null)
    private val settingsState = mutableStateOf(GlassSettings.defaults())
    private val cornerRadiusDpState = mutableFloatStateOf(DEFAULT_CORNER_DP)
    private val generationState = mutableIntStateOf(0)
    private var hostAppKey: String = ""

    /**
     * Dock 内图标（单色玻璃观感）。
     * 由 VivoDockInstaller 在布局稳定后抓取并下发；null 表示还没抓到。
     */
    private val dockIconsState = mutableStateOf<List<ImageBitmap>>(emptyList())
    /** 图标单色着色：浅色壁纸用黑、深色壁纸用白，由调用方按当前主题决定。 */
    private val iconTintState = mutableStateOf(android.graphics.Color.BLACK)

    // ---- 取景：复用底栏那套 BitmapBackdropManager（同 package） ----
    private val backdropManagerDelegate = lazy(LazyThreadSafetyMode.NONE) {
        BitmapBackdropManager(
            glassView = this,
            onBitmapUpdated = { bitmap -> publishBackdrop(bitmap) },
        ).also { manager ->
            manager.setCaptureHeightDp(DEFAULT_CAPTURE_HEIGHT_DP)
            // 与底栏同一原则：丢帧时保留上一帧，避免空白期整块变白。
            manager.setPreserveLastFrameOnBlank(true)
        }
    }
    private val backdropManager: BitmapBackdropManager
        get() = backdropManagerDelegate.value

    init {
        setWillNotDraw(false)
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        clipChildren = false
        clipToPadding = false
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        contentDescription = null

        try {
            savedStateRegistryController.performAttach()
            savedStateRegistryController.performRestore(null)
        } catch (_: Throwable) {
        }
        try { setLayerType(View.LAYER_TYPE_HARDWARE, null) } catch (_: Throwable) {}

        composeView.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        composeView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        composeView.isFocusable = false
        composeView.clipChildren = false
        composeView.clipToPadding = false
        composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        composeView.setContent {
            val settings = settingsState.value
            GlassTheme(themeMode = settings.themeMode) {
                key(generationState.intValue) {
                    DockGlassSurface(
                        capturedBackdrop = capturedBackdropState.value,
                        settings = settings,
                        cornerRadiusDp = cornerRadiusDpState.floatValue,
                        dockIcons = dockIconsState.value,
                        iconTint = iconTintState.value,
                    )
                }
            }
        }
        addView(composeView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    // ================= 对外接口 =================

    fun setHostAppKey(key: String?) {
        hostAppKey = key ?: ""
    }

    fun applySettings(settings: GlassSettings?) {
        val next = settings ?: GlassSettings.defaults()
        if (settingsState.value == next) return
        settingsState.value = next
        generationState.intValue++
        composeView.invalidate()
        invalidate()
    }

    fun setBackdropCaptureEnabled(enabled: Boolean) {
        if (enabled) {
            if (isAttachedToWindow) backdropManager.resume()
        } else {
            backdropManager.pause()
        }
    }

    /** Dock 不走原生模糊，保留签名仅为调用方统一。 */
    fun setNativeBlurEnabled(enabled: Boolean) {
        // no-op
    }

    fun setBackdropSourceView(view: View?) {
        backdropManager.setSource(view)
    }

    /**
     * 下发 Dock 图标位图（单色剪影，已由 MonochromeIconInk 处理好）。
     * 空列表表示没有图标层，只画玻璃。
     */
    fun setDockIcons(icons: List<Bitmap?>?, tintColor: Int) {
        val next = icons
            ?.filterNotNull()
            ?.mapNotNull { bmp ->
                if (bmp.isRecycled) null else runCatching { bmp.asImageBitmap() }.getOrNull()
            }
            ?: emptyList()
        var changed = next.size != dockIconsState.value.size
        if (!changed) {
            for (i in next.indices) {
                if (next[i] !== dockIconsState.value[i]) { changed = true; break }
            }
        }
        if (iconTintState.value != tintColor) {
            iconTintState.value = tintColor
            changed = true
        }
        if (!changed) return
        dockIconsState.value = next
        composeView.invalidate()
        invalidate()
    }

    /**
     * 只在**布局真正变化**时被调用（宿主 onSizeChanged/onLayout 已做去重），
     * 不做每帧 sync。这里同步圆角并请求重采一帧。
     */
    fun syncGeometry(plate: View?) {
        if (plate == null || disposed) return
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val radiusPx = readHostRadius(plate)
        val radiusDp = if (radiusPx > 0) radiusPx / density else DEFAULT_CORNER_DP
        if (abs(cornerRadiusDpState.floatValue - radiusDp) > 0.5f) {
            cornerRadiusDpState.floatValue = radiusDp
        }
        backdropManager.markDirty()
    }

    private fun readHostRadius(plate: View): Int = try {
        val value = plate.javaClass.getMethod("getRadius").invoke(plate)
        if (value is Int) value else 0
    } catch (_: Throwable) {
        0
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        try { if (backdropManagerDelegate.isInitialized()) backdropManager.stop() } catch (_: Throwable) {}
        try { lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY) } catch (_: Throwable) {}
        try { composeView.disposeComposition() } catch (_: Throwable) {}
        try { localViewModelStore.clear() } catch (_: Throwable) {}
    }

    internal fun publishBackdrop(bitmap: Bitmap?) {
        val next = bitmap?.takeIf { !it.isRecycled }?.asImageBitmap()
        if (capturedBackdropState.value === next) return
        capturedBackdropState.value = next
        composeView.invalidate()
        invalidate()
    }

    // ================= Lifecycle =================

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = localViewModelStore
    override val savedStateRegistry: SavedStateRegistry get() = savedStateRegistryController.savedStateRegistry

    /**
     * 关键修复：把 owner 三件套补到 rootView 链上。
     *
     * ComposeView 内部会执行 findViewTreeLifecycleOwner()，从**它的父 View** 开始向上遍历。
     * 桌面 DecorView 链上没有 owner，所以必须在 attach 时把我们自己注到 rootView 上。
     * 顺序也很重要：先给 root 注入，再 super.onAttachedToWindow() 触发 Compose 的第一次组合。
     */
    override fun onAttachedToWindow() {
        if (disposed) {
            super.onAttachedToWindow()
            return
        }
        try {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        } catch (_: Throwable) {}

        try {
            val root = rootView
            if (root != null && root !== this) {
                if (root.findViewTreeLifecycleOwner() == null) {
                    root.setViewTreeLifecycleOwner(this)
                    rootLifecycleOwnerInjected = true
                }
                if (root.findViewTreeViewModelStoreOwner() == null) {
                    root.setViewTreeViewModelStoreOwner(this)
                    rootViewModelOwnerInjected = true
                }
                if (root.findViewTreeSavedStateRegistryOwner() == null) {
                    root.setViewTreeSavedStateRegistryOwner(this)
                    rootSavedStateOwnerInjected = true
                }
            }
            // 自己也设一遍，覆盖 ComposeView 直接向父链查找的最内层
            this.setViewTreeLifecycleOwner(this)
            this.setViewTreeViewModelStoreOwner(this)
            this.setViewTreeSavedStateRegistryOwner(this)
        } catch (_: Throwable) {}

        super.onAttachedToWindow()

        try {
            backdropManager.start(hostActivity)
        } catch (_: Throwable) {}
    }

    override fun onDetachedFromWindow() {
        try { if (backdropManagerDelegate.isInitialized()) backdropManager.pause() } catch (_: Throwable) {}
        try { lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP) } catch (_: Throwable) {}
        clearInjectedRootOwners()
        super.onDetachedFromWindow()
    }

    /** 只回滚我们注入的 owner，宿主自己的不动。 */
    private fun clearInjectedRootOwners() {
        try {
            val root = rootView
            if (root != null && root !== this) {
                if (rootLifecycleOwnerInjected) root.setViewTreeLifecycleOwner(null)
                if (rootViewModelOwnerInjected) root.setViewTreeViewModelStoreOwner(null)
                if (rootSavedStateOwnerInjected) root.setViewTreeSavedStateRegistryOwner(null)
            }
        } catch (_: Throwable) {
        }
        rootLifecycleOwnerInjected = false
        rootViewModelOwnerInjected = false
        rootSavedStateOwnerInjected = false
    }

    companion object {
        const val DEFAULT_CORNER_DP = 24f
        const val DEFAULT_CAPTURE_HEIGHT_DP = 84f
    }
}

/**
 * 一块圆角液态玻璃。只有一层 —— Dock 就是一片垫子。
 */
@androidx.compose.runtime.Composable
private fun DockGlassSurface(
    capturedBackdrop: ImageBitmap?,
    settings: GlassSettings,
    cornerRadiusDp: Float,
    dockIcons: List<ImageBitmap>,
    iconTint: Int,
) {
    val backdrop = rememberLayerBackdrop()
    val dark = when (settings.themeMode) {
        GlassSettings.THEME_LIGHT -> false
        GlassSettings.THEME_DARK -> true
        else -> isSystemInDarkTheme()
    }
    val refractionHeightDp = 24f
    val refractionAmountDp = 24f
    val blurDp = settings.blurRadiusDp.coerceIn(0f, 40f)
    val radiusDp = cornerRadiusDp.coerceIn(0f, 60f)
    val highlight = remember { dockSpecularHighlight() }
    val shape = remember(radiusDp) { RoundedCornerShape(radiusDp.dp) }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = 0f }
                .layerBackdrop(backdrop),
        ) {
            val bitmap = capturedBackdrop
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.FillBounds,
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { shape },
                    effects = {
                        vibrancy()
                        if (blurDp > 0f) blur(blurDp.dp.toPx(), blurDp.dp.toPx())
                        lens(
                            refractionHeight = refractionHeightDp.dp.toPx(),
                            refractionAmount = refractionAmountDp.dp.toPx(),
                            depthEffect = true,
                            chromaticAberration = 0.35f,
                        )
                    },
                    highlight = { highlight },
                    onDrawSurface = {
                        val surface = if (dark) Color(0xFF202124) else Color(0xFFF2F2F2)
                        drawRect(surface.copy(alpha = 0.4f))
                    },
                ),
        )
        // 单色图标层：等距铺在玻璃之上，与 Dock 的实际图标位置对齐。
        // 图标位图已经是"纯形状"，这里只负责摆放和轻微投影（让它从玻璃上"浮"起来）。
        if (dockIcons.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                dockIcons.forEach { bmp ->
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        modifier = Modifier
                            .size(48.dp)
                            .graphicsLayer {
                                // 单色剪影在玻璃上需要一点微光才不是死板的一块黑
                                shadowElevation = 0f
                                alpha = 0.92f
                            },
                        contentScale = ContentScale.Fit,
                        colorFilter = ColorFilter.tint(Color(iconTint)),
                    )
                }
            }
        }
    }
}

private fun dockSpecularHighlight(): Highlight = Highlight(
    width = 1.dp,
    alpha = 1f,
    style = BloomStroke(
        color = Color.White.copy(alpha = 0.12f),
        innerBlurRadius = 2.0.dp,
        primaryLight = LightSource(
            position = LightPosition(0.5f, -0.3f, -0.05f),
            color = Color.White,
            intensity = 1f,
        ),
        secondaryLight = LightSource(
            position = LightPosition(0.5f, 0.8f, -0.5f),
            color = Color.White,
            intensity = 0.4f,
        ),
        dualPeak = true,
    ),
)
