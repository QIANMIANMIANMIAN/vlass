package com.mian.glas

import android.content.SharedPreferences

/** 模块与注入进程共用的设置结构（remote preferences，键名保持稳定）。 */
data class GlassSettings(
    val enabled: Boolean,
    val transparency: Float,   // 0.0 - 1.0 玻璃底色强度
    val blurDp: Int,           // 0 - 40 背景模糊
    val heightDp: Int,         // 40 - 84 底栏高度
    val radiusPct: Int,        // 0 - 100 圆角百分比（100 = 胶囊）
    val iconDp: Int,           // 16 - 30 图标尺寸
    val labels: Boolean,       // 是否显示文字
    val saturate: Int          // 100 - 220 背景饱和度 %
) {
    companion object {
        fun defaults() = GlassSettings(
            enabled = true,
            transparency = 0.58f,
            blurDp = 24,
            heightDp = 58,
            radiusPct = 100,
            iconDp = 22,
            labels = true,
            saturate = 168
        )
    }
}

object Prefs {
    const val NAME = "vlass_settings"

    const val KEY_ENABLED = "enabled"
    const val KEY_TRANSPARENCY = "transparency"
    const val KEY_BLUR = "blur"
    const val KEY_HEIGHT = "height"
    const val KEY_RADIUS = "radius"
    const val KEY_ICON = "icon"
    const val KEY_LABELS = "labels"
    const val KEY_SATURATE = "saturate"

    fun enabledKey(pkg: String) = "enabled_$pkg"

    fun read(prefs: SharedPreferences, pkg: String): GlassSettings {
        val d = GlassSettings.defaults()
        return GlassSettings(
            enabled = prefs.getBoolean(enabledKey(pkg), prefs.getBoolean(KEY_ENABLED, d.enabled)),
            transparency = prefs.getInt(KEY_TRANSPARENCY, (d.transparency * 100).toInt()) / 100f,
            blurDp = prefs.getInt(KEY_BLUR, d.blurDp),
            heightDp = prefs.getInt(KEY_HEIGHT, d.heightDp),
            radiusPct = prefs.getInt(KEY_RADIUS, d.radiusPct),
            iconDp = prefs.getInt(KEY_ICON, d.iconDp),
            labels = prefs.getBoolean(KEY_LABELS, d.labels),
            saturate = prefs.getInt(KEY_SATURATE, d.saturate)
        )
    }
}