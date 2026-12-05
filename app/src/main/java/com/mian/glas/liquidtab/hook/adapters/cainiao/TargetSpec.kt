// Adapted from user-supplied LiquidTab 2.0 (GPL-3.0); LiquidGlass retains its renderer.
package com.mian.glas.liquidtab.hook.adapters.cainiao

import com.mian.glas.liquidtab.targets.AdapterSource
import com.mian.glas.liquidtab.targets.HideOption
import com.mian.glas.liquidtab.targets.TargetSpec


internal val targetSpec: TargetSpec = TargetSpec("cainiao", "com.cainiao.wireless", "菜鸟", AdapterSource.GENERIC_FALLBACK,
            activityHints = setOf(
                "com.cainiao.wireless.homepage.view.activity.HomePageActivity",
            ),
            idHints = setOf("navigation_bar_layout", "navigation_tab_view", "ll_navigation_tab_layout"),
            classHints = setOf("HomePageActivity", "LinearLayout", "FrameLayout"),
            textHints = setOf("首页", "发现", "购物券", "消息", "我的"),
            preferredSlots = 5..5, supportsPostButton = false,
            entryLabels = listOf("首页", "发现", "购物券", "消息", "我的"),
            defaultAccentColor = 0xFFFF6A00.toInt(), drawsNavigationInOptics = true)
