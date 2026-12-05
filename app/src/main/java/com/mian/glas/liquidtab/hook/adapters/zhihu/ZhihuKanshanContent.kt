// Adapted from user-supplied LiquidTab 2.0 (GPL-3.0); LiquidGlass retains its renderer.
package com.mian.glas.liquidtab.hook.adapters.zhihu

import com.mian.glas.liquidtab.hook.adapterRootView

import android.view.View
import com.mian.glas.XC_MethodHook
import com.mian.glas.XposedBridge
import com.mian.glas.XposedHelpers
import com.mian.glas.liquidtab.hook.GlassHostLayout
import java.util.WeakHashMap

/** Reserve space in the native RN container so Yoga reflows its bottom controls. */
internal object ZhihuKanshanContent {
    private const val MAIN = "com.zhihu.android.app.feed.kanshanassistant.fragment.MainActivityOneReactKanShanAssistantFragment"
    private val roots = WeakHashMap<View, Int>()
    fun install(loader: ClassLoader) {
        val type = runCatching { XposedHelpers.findClass(
            "com.zhihu.android.app.feed.kanshanassistant.fragment.OneReactKanShanAssistantFragment", loader)
        }.getOrNull() ?: return
        XposedBridge.hookAllMethods(type, "onViewCreated", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
 if (!com.mian.glas.liquidtab.hook.PortHookGate.enabled()) return
                if (param.thisObject.javaClass.name != MAIN) return
                val view = param.args.firstOrNull() as? View ?: return
                roots[view] = view.paddingBottom
                view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) = Unit
                    override fun onViewDetachedFromWindow(v: View) {
                        roots[v]?.let { v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, it) }
                    }
                })
            }
        })
    }
    fun update(host: GlassHostLayout) {
        val hostLocation = IntArray(2)
        val pageLocation = IntArray(2)
        host.getLocationOnScreen(hostLocation)
        for ((page, original) in roots) {
            if (!page.isAttachedToWindow || !page.isShown || page.adapterRootView !== host.adapterRootView) continue
            page.getLocationOnScreen(pageLocation)
            val padding = if (host.config.enabled && host.barVisibilityTarget && !host.outerRect.isEmpty) {
                val gap = 8f * page.resources.displayMetrics.density
                (pageLocation[1] + page.height - hostLocation[1] - host.outerRect.top + gap)
                    .toInt().coerceAtLeast(original)
            } else original
            if (page.paddingBottom != padding) page.setPadding(page.paddingLeft, page.paddingTop, page.paddingRight, padding)
        }
    }
}
