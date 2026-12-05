package com.mian.glas.bar

import android.app.Activity
import android.content.SharedPreferences
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.mian.glas.AppTarget
import com.mian.glas.GlassSettings
import com.mian.glas.Prefs
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.util.WeakHashMap

/**
 * 生命周期与安装器：只做三件事。
 * 1. 找到原生底栏并把它变透明（保留布局，绝不 reparent 原生视图）；
 * 2. 在 decorView 上挂一层 Liquid Glass 胶囊，接管点击并回灌原生 tab；
 * 3. Activity 暂停/设置变化时完整恢复现场。
 */
class BarController(
    private val module: XposedModule,
    private val target: AppTarget
) {

    private class Session(
        val activity: Activity,
        val bar: View,
        val overlay: GlassBarView,
        val originalAlpha: Float,
        val tabCount: Int
    )

    private val sessions = WeakHashMap<Activity, Session>()
    private var prefs: SharedPreferences? = null
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    fun install() {
        try {
            val instrumentation = Class.forName("android.app.Instrumentation", false, Activity::class.java.classLoader)
            val resume = instrumentation.getDeclaredMethod("callActivityOnResume", Activity::class.java)
            module.hook(resume).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed(chain.args.toTypedArray())
                    val activity = chain.args.firstOrNull() as? Activity
                    if (activity != null && isOurs(activity)) {
                        activity.window?.decorView?.post { safe { onResume(activity) } }
                    }
                    result
                }

            val pause = instrumentation.getDeclaredMethod("callActivityOnPause", Activity::class.java)
            module.hook(pause).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed(chain.args.toTypedArray())
                    val activity = chain.args.firstOrNull() as? Activity
                    if (activity != null) safe { detach(activity) }
                    result
                }
            log("hooks installed")
        } catch (t: Throwable) {
            log("hook failed: $t")
        }
    }

    private fun isOurs(activity: Activity): Boolean {
        val name = activity.javaClass.name
        if (name == target.activity) return true
        // 部分版本里主页 Activity 会被分包/改名，兜底按包名 + 非对话框判断。
        return name.startsWith(target.packageName) && !name.contains("Dialog")
    }

    private fun onResume(activity: Activity) {
        if (!isOurs(activity)) return
        val p = prefs ?: module.getRemotePreferences(Prefs.NAME).also {
            prefs = it
            val l = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
                sessions.keys.toList().forEach { a -> a.window?.decorView?.post { safe { rebuild(a) } } }
            }
            listener = l
            it.registerOnSharedPreferenceChangeListener(l)
        }
        val settings = Prefs.read(p, target.packageName)
        if (!settings.enabled) {
            detach(activity)
            return
        }
        attach(activity, settings, attempt = 0)
    }

    private fun attach(activity: Activity, settings: GlassSettings, attempt: Int) {
        if (activity.isFinishing || activity.isDestroyed) return
        val decor = activity.window?.decorView as? ViewGroup ?: return
        val content = activity.findViewById<View>(android.R.id.content) ?: decor
        val bar = findBar(activity, decor)

        val existing = sessions[activity]
        if (bar == null || bar.width == 0) {
            if (attempt < 10) {
                decor.postDelayed({ safe { attach(activity, settings, attempt + 1) } }, 140L)
            } else {
                log("bottom bar not found in ${activity.javaClass.simpleName}")
            }
            return
        }

        val tabs = TabFinder.tabs(bar, target.minTabs, target.maxTabs)
        if (tabs.isEmpty()) {
            if (attempt < 10) {
                decor.postDelayed({ safe { attach(activity, settings, attempt + 1) } }, 140L)
            }
            return
        }

        if (existing != null && existing.bar === bar && existing.tabCount == tabs.size && existing.overlay.parent != null) {
            existing.overlay.syncSelection(TabFinder.selectedIndex(tabs))
            return
        }

        detach(activity)

        val barLoc = IntArray(2)
        val decorLoc = IntArray(2)
        bar.getLocationOnScreen(barLoc)
        decor.getLocationOnScreen(decorLoc)
        val topInDecor = barLoc[1] - decorLoc[1]
        val bottomGap = (decor.height - (topInDecor + bar.height)).coerceAtLeast(0)

        val overlay = GlassBarView(
            activity, settings, tabs, content, bottomGap
        ) { index -> tabs.getOrNull(index)?.host?.performClick() }

        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            bar.height + bottomGap
        ).apply { gravity = android.view.Gravity.BOTTOM }

        decor.addView(overlay, params)
        overlay.bringToFront()

        val originalAlpha = bar.alpha
        bar.alpha = 0f
        bar.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS

        val session = Session(activity, bar, overlay, originalAlpha, tabs.size)
        sessions[activity] = session
        startSync(session)

        log("attached ${target.key} tabs=${tabs.size} overlay=${params.height}px")
    }

    private fun startSync(session: Session) {
        val runnable = object : Runnable {
            override fun run() {
                val activity = session.activity
                if (activity.isFinishing || activity.isDestroyed || session.overlay.parent == null) return
                safe {
                    if (!session.bar.isAttachedToWindow) {
                        rebuild(activity)
                        return@safe
                    }
                    // 宿主可能自己恢复底栏透明度（材质淡入淡出），这里持续压回透明，
                    // 否则会看到原生底栏叠在玻璃底下。
                    if (session.bar.alpha != 0f) session.bar.alpha = 0f
                    val tabs = TabFinder.tabs(session.bar, target.minTabs, target.maxTabs)
                    if (tabs.size != session.tabCount) {
                        rebuild(activity)
                        return@safe
                    }
                    session.overlay.syncSelection(TabFinder.selectedIndex(tabs))
                }
                session.overlay.postDelayed(this, 260L)
            }
        }
        session.overlay.post(runnable)
    }

    private fun rebuild(activity: Activity) {
        detach(activity)
        val p = prefs ?: return
        val settings = Prefs.read(p, target.packageName)
        if (settings.enabled) attach(activity, settings, 0)
    }

    private fun detach(activity: Activity) {
        val session = sessions.remove(activity) ?: return
        try {
            session.overlay.clearAnimation()
            (session.overlay.parent as? ViewGroup)?.removeView(session.overlay)
            session.bar.alpha = session.originalAlpha
            session.bar.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        } catch (t: Throwable) {
            log("detach failed: $t")
        }
    }

    private fun findBar(activity: Activity, root: ViewGroup): View? {
        for (idName in target.barIds) {
            val id = try {
                activity.resources.getIdentifier(idName, "id", target.packageName)
            } catch (_: Throwable) {
                0
            }
            if (id != 0) {
                activity.findViewById<View>(id)?.let { return it }
            }
        }
        for (className in target.barClasses) {
            if (className == "android.widget.RelativeLayout" && target.barIds.isNotEmpty()) continue
            findViewByClass(root, className)?.let { return it }
        }
        return null
    }

    private fun findViewByClass(root: View, className: String): View? {
        if (root.javaClass.name == className) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findViewByClass(root.getChildAt(i), className)?.let { return it }
            }
        }
        return null
    }

    private fun dp(activity: Activity, value: Float): Int =
        (value * activity.resources.displayMetrics.density).toInt()

    private fun tag() = "vlass/${target.key}"

    private fun log(message: String) {
        try {
            module.log(Log.INFO, "vlass", "[${target.key}] $message")
        } catch (_: Throwable) {
            Log.i("vlass", "[${target.key}] $message")
        }
    }

    private inline fun safe(block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            log("error: $t")
        }
    }
}