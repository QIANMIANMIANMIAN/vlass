package com.mian.glas

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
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
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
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
 * 与 MiuixGlassNavView 的关系：
 *  - **共用**：同一套渲染内核 —— Miuix blur 的 Backdrop + drawBackdrop，
 *    以及 glass/liquid 里的 vibrancy() / blur() / lens()（LiquidGlass 的折射、色散、亮度）。
 *    这样 Dock 的材质和六个应用的底栏是同一个东西，符合“整个项目保持一致”。
 *  - **不共用**：MiuixGlassNavView 是“导航栏”模型（页签/选中态/图标/点击分发），
 *    Dock 只需要一块圆角折射玻璃。塞进导航栏模型会多出一整套无意义的 tab 逻辑。
 *
 * 材质参数对齐 LiquidGlass-main 的 LiquidGlass 基准（与 FloatingBottomBar 一致）：
 *  圆角跟随宿主垫子 getRadius()；模糊 = settings.blurRadiusDp；折射 24dp/24dp；
 *  高光 = iosIndicatorSpecular 同款 BloomStroke 双光源；底面 0.4 透明。
 */
class MiuixDockGlassView(context: Context) : FrameLayout(context),
    LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {

    private val hostActivity = ActivityFinder.from(context)
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private val localViewModelStore = ViewModelStore()

    private val composeView = ComposeView(context)
    private var disposed = false

    // ---- 状态（Compose 读取） ----
    private val capturedBackdropState = mutableStateOf<ImageBitmap?>(null)
    private val settingsState = mutableStateOf(GlassSettings.defaults())
    private val cornerRadiusDpState = mutableFloatStateOf(DEFAULT_CORNER_DP)
    private val generationState = mutableIntStateOf(0)
    private var hostAppKeyState: String = ""

    // ---- 取景：直接复用底栏那套 BitmapBackdropManager（同 package，internal 可见） ----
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
            this.setViewTreeLifecycleOwner(this)
            this.setViewTreeViewModelStoreOwner(this)
            this.setViewTreeSavedStateRegistryOwner(this)
        } catch (_: Throwable) {
        }
        try { setLayerType(View.LAYER_TYPE_HARDWARE, null) } catch (_: Throwable) {}

        composeView.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        composeView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        composeView.isFocusable = false
        composeView.clipChildren = false
        composeView.clipToPadding = false
        composeView.setViewTreeLifecycleOwner(this)
        composeView.setViewTreeViewModelStoreOwner(this)
        composeView.setViewTreeSavedStateRegistryOwner(this)
        composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        composeView.setContent {
            val settings = settingsState.value
            GlassTheme(themeMode = settings.themeMode) {
                key(generationState.intValue) {
                    DockGlassSurface(
                        capturedBackdrop = capturedBackdropState.value,
                        settings = settings,
                        cornerRadiusDp = cornerRadiusDpState.floatValue,
                    )
                }
            }
        }
        addView(composeView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    // ================= 对外接口（与 MiuixGlassNavView 同名，便于调用方统一处理） =================

    /**
     * 记录注入宿主 key。Dock 目前不用它做图标/文案分支，但保持与
     * MiuixGlassNavView 一致的方法签名，便于日志与后续扩展。
     */
    fun setHostAppKey(key: String?) {
        hostAppKeyState = key ?: ""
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

    /**
     * 取景源。Dock 固定用 Activity 的 decor：
     * 桌面没有“页面内容根”这种稳定容器，垫子上方就是壁纸+图标，decor 最准。
     */
    fun setBackdropSourceView(view: View?) {
        backdropManager.setSource(view)
    }

    /**
     * 跟随宿主垫子：几何由 Java 侧 LayoutParams 控制，这里同步圆角半径并请求重采一帧。
     */
    fun syncGeometry(plate: View?) {
        if (plate == null) return
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val radiusPx = readHostRadius(plate)
        val radiusDp = if (radiusPx > 0) radiusPx / density else DEFAULT_CORNER_DP
        if (abs(cornerRadiusDpState.floatValue - radiusDp) > 0.5f) {
            cornerRadiusDpState.floatValue = radiusDp
        }
        backdropManager.markDirty()
    }

    /** 读宿主 NinePatchInsideBlurView.getRadius()。 */
    private fun readHostRadius(plate: View): Int = try {
        val value = plate.javaClass.getMethod("getRadius").invoke(plate)
        if (value is Int) value else 0
    } catch (_: Throwable) {
        0
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        try { backdropManagerDelegate.value.stop() } catch (_: Throwable) {}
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

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (disposed) return
        try { lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START) } catch (_: Throwable) {}
        backdropManager.start(hostActivity)
    }

    override fun onDetachedFromWindow() {
        try { backdropManager.pause() } catch (_: Throwable) {}
        try { lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP) } catch (_: Throwable) {}
        super.onDetachedFromWindow()
    }

    companion object {
        /** 读不到宿主半径时的兜底，接近 OriginOS Dock 的实际圆角。 */
        const val DEFAULT_CORNER_DP = 24f
        /** 取景条高度：Dock 比底栏矮，取 84dp 已足够覆盖折射区域。 */
        const val DEFAULT_CAPTURE_HEIGHT_DP = 84f
    }
}

/**
 * 一块圆角液态玻璃。只有一层 —— Dock 就是一片垫子，没有药丸/独立圆钮/角标。
 */
@androidx.compose.runtime.Composable
private fun DockGlassSurface(
    capturedBackdrop: ImageBitmap?,
    settings: GlassSettings,
    cornerRadiusDp: Float,
) {
    val backdrop = rememberLayerBackdrop()
    val dark = when (settings.themeMode) {
        GlassSettings.THEME_LIGHT -> false
        GlassSettings.THEME_DARK -> true
        else -> isSystemInDarkTheme()
    }
    // 与 FloatingBottomBar 的 LiquidGlass 基准一致
    val refractionHeightDp = 24f
    val refractionAmountDp = 24f
    val blurDp = settings.blurRadiusDp.coerceIn(0f, 40f)
    val radiusDp = cornerRadiusDp.coerceIn(0f, 60f)
    val highlight = remember { dockSpecularHighlight() }
    val shape = remember(radiusDp) { RoundedCornerShape(radiusDp.dp) }

    Box(modifier = Modifier.fillMaxSize()) {
        // 取景层：alpha=0 的盒子把宿主像素记录进 backdrop（与底栏同款写法）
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
        // 玻璃本体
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
                    // 材质底色：有像素时是折射玻璃；没像素时这块 0.4 透明底色
                    // 保证不会退化成不透明白板（底栏 1.0.29 那次的教训）。
                    onDrawSurface = {
                        val surface = if (dark) Color(0xFF202124) else Color(0xFFF2F2F2)
                        drawRect(surface.copy(alpha = 0.4f))
                    },
                ),
        )
    }
}

/** 与 FloatingBottomBar 的 iosIndicatorSpecular 同款双光源高光。 */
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
