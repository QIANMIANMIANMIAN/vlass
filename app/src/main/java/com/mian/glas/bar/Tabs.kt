package com.mian.glas.bar

import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView

class TabInfo(
    val host: View,
    val label: CharSequence,
    val icon: Drawable?
)

/**
 * 从原生底栏视图树里抽取 tab 项。
 *
 * OriginOS 官方应用一共有三种底栏形态：VBottomNavigationView(VNavMenuItem)、
 * GalleryBottomBar、以及应用商店/音乐那种老式 TabWidget/RelativeLayout。
 * 因此这里不硬编码具体类，而是按「可点击 + 有图标或文字 + 同一类 + 数量合理」抓取。
 */
object TabFinder {

    private val skipClasses = setOf(
        "android.widget.ImageButton",
        "android.widget.Button",
        "android.widget.ImageView",
        "android.widget.TextView"
    )

    fun tabs(bar: View, min: Int, max: Int): List<TabInfo> {
        val all = ArrayList<View>(48)
        walk(bar, all)

        val clickable = all.filter { v ->
            v !== bar && v.isClickable && v.visibility == View.VISIBLE && v.width > 0 && v.height > 0 &&
                v.javaClass.name !in skipClasses
        }

        val groups = clickable.groupBy { it.javaClass.name }
            .filter { it.value.size in min..max }
        val best = groups.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, List<View>>> { entry ->
                    // 同一类里宽度最大的一组通常就是 tab 项
                    entry.value.sumOf { it.width } / entry.value.size
                }.thenByDescending { it.value.size }
            )
            .firstOrNull()

        val hosts: List<View> = best?.value?.sortedBy { it.left }
            ?: fallback(bar, min, max)
            ?: return emptyList()

        return hosts.map { v ->
            TabInfo(v, labelOf(v), iconOf(v))
        }
    }

    fun selectedIndex(tabs: List<TabInfo>): Int {
        tabs.forEachIndexed { index, tab ->
            if (isSelected(tab.host)) return index
        }
        return 0
    }

    private fun isSelected(v: View): Boolean {
        if (v.isSelected || v.isActivated) return true
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                if (isSelected(v.getChildAt(i))) return true
            }
        }
        return false
    }

    private fun fallback(bar: View, min: Int, max: Int): List<View>? {
        if (bar !is ViewGroup) return null
        val direct = (0 until bar.childCount).map { bar.getChildAt(it) }
            .filter { it.visibility == View.VISIBLE && it.width > 0 }
        if (direct.size in min..max) return direct.sortedBy { it.left }

        for (i in 0 until bar.childCount) {
            val child = bar.getChildAt(i)
            if (child is ViewGroup) {
                val kids = (0 until child.childCount).map { child.getChildAt(it) }
                    .filter { it.visibility == View.VISIBLE && it.width > 0 }
                if (kids.size in min..max) return kids.sortedBy { it.left }
            }
        }
        return null
    }

    private fun labelOf(v: View): CharSequence {
        if (v is TextView) {
            val t = v.text
            if (!t.isNullOrBlank()) return t
        }
        if (v is ViewGroup) {
            var found: CharSequence? = null
            collect(v) { child ->
                if (child is TextView && !child.text.isNullOrBlank()) {
                    found = child.text
                    false
                } else true
            }
            found?.let { return it }
        }
        val cd = v.contentDescription
        return if (!cd.isNullOrBlank()) cd else ""
    }

    private fun iconOf(v: View): Drawable? {
        if (v is ImageView && v.drawable != null) return v.drawable
        var found: Drawable? = null
        if (v is ViewGroup) {
            collect(v) { child ->
                if (child is ImageView && child.drawable != null) {
                    found = child.drawable
                    false
                } else true
            }
        }
        return found ?: v.background
    }

    private fun walk(v: View, out: MutableList<View>) {
        out.add(v)
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) walk(v.getChildAt(i), out)
        }
    }

    /** 深度优先，visitor 返回 false 时停止。 */
    private fun collect(v: View, visitor: (View) -> Boolean): Boolean {
        if (!visitor(v)) return false
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                if (!collect(v.getChildAt(i), visitor)) return false
            }
        }
        return true
    }
}