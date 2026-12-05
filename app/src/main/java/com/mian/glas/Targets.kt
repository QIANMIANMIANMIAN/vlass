package com.mian.glas

/**
 * OriginOS 官方应用的底栏适配表。
 *
 * 类名来自 OriginOS 5/6 实际 APK 的资源与视图树（与 LiquidVivo 的 Target 表一致），
 * 这里只保留官方应用，不掺杂任何第三方 App。
 */
data class AppTarget(
    val key: String,
    val packageName: String,
    val activity: String,
    val displayName: String,
    val barClasses: List<String> = emptyList(),
    val barIds: List<String> = emptyList(),
    val accent: Long = 0xFFFFFFFF,
    /** 底栏标签数量下限/上限，用于校验视图树抓取结果是否合理。 */
    val minTabs: Int = 2,
    val maxTabs: Int = 5
)

object Targets {

    private const val VIVO_NAV = "com.originui.widget.navigation.VBottomNavigationView"
    private const val VIVO_ITEM = "com.originui.widget.navigation.VNavMenuItem"

    val ALL: List<AppTarget> = listOf(
        AppTarget(
            key = "gallery",
            packageName = "com.vivo.gallery",
            activity = "com.android.gallery3d.vivo.GalleryTabActivity",
            displayName = "相册",
            barClasses = listOf("com.android.gallery3d.vivo.main.base.GalleryBottomBar"),
            accent = 0xFF6EC6FF
        ),
        AppTarget(
            key = "clock",
            packageName = "com.android.BBKClock",
            activity = "com.android.BBKClock.Timer",
            displayName = "时钟",
            barClasses = listOf(VIVO_NAV),
            accent = 0xFFFFC46B,
            minTabs = 3,
            maxTabs = 4
        ),
        AppTarget(
            key = "filemanager",
            packageName = "com.android.filemanager",
            activity = "com.android.filemanager.FileManagerActivity",
            displayName = "文件管理",
            barClasses = listOf(VIVO_NAV),
            accent = 0xFF9CE5A6,
            minTabs = 2,
            maxTabs = 3
        ),
        AppTarget(
            key = "contacts",
            packageName = "com.android.contacts",
            activity = "com.android.dialer.BBKTwelveKeyDialer",
            displayName = "电话",
            barClasses = listOf(VIVO_NAV),
            accent = 0xFF8FE3C8,
            minTabs = 2,
            maxTabs = 3
        ),
        AppTarget(
            key = "appstore",
            packageName = "com.bbk.appstore",
            activity = "com.bbk.appstore.ui.AppStoreTabActivity",
            displayName = "应用商店",
            barClasses = listOf("android.widget.TabWidget"),
            accent = 0xFFC6B3FF,
            minTabs = 3,
            maxTabs = 5
        ),
        AppTarget(
            key = "music",
            packageName = "com.android.bbkmusic",
            activity = "com.android.bbkmusic.MusicMainActivity",
            displayName = "i 音乐",
            barIds = listOf("bottom_tab_layout_outer"),
            barClasses = listOf("android.widget.RelativeLayout"),
            accent = 0xFFFF9FB6,
            minTabs = 3,
            maxTabs = 5
        ),
        AppTarget(
            key = "notes",
            packageName = "com.android.notes",
            activity = "com.android.notes.Notes",
            displayName = "笔记",
            barClasses = listOf("com.android.notes.widget.navigation.CustomNavigationView"),
            accent = 0xFFFFE08A,
            minTabs = 2,
            maxTabs = 4
        )
    )

    /** 该包名的通用 tab item 类名，抓取时优先使用。 */
    val itemClassHint: String = VIVO_ITEM

    fun find(pkg: String): AppTarget? = ALL.firstOrNull { it.packageName == pkg }
}