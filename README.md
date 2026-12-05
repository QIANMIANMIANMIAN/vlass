# vlass

为 **OriginOS 官方应用**准备的 Liquid Glass 底栏模块（LSPosed，libxposed API 102）。

- 包名 / namespace：`com.mian.glas`
- 风格与渲染参考：`LiquidGlass-main`（实时取样 + 降采样模糊 + 提饱和 + 胶囊高光/亮环 + 选中药丸）
- 底栏结构与各应用适配点参考：`LiquidVivo-codex-liquidvivo-open-source`（OriginOS 的 `VBottomNavigationView` / `GalleryBottomBar` / `TabWidget` 等）

## 已适配

| 应用 | 包名 | 底栏类型 |
| --- | --- | --- |
| 相册 | `com.vivo.gallery` | `GalleryBottomBar` |
| 时钟 | `com.android.BBKClock` | `VBottomNavigationView` |
| 文件管理 | `com.android.filemanager` | `VBottomNavigationView` |
| 电话 | `com.android.contacts` | `VBottomNavigationView` |
| 应用商店 | `com.bbk.appstore` | `TabWidget` |
| i 音乐 | `com.android.bbkmusic` | `bottom_tab_layout_outer` |
| 笔记 | `com.android.notes` | `CustomNavigationView` |

## 实现

1. 只 hook `Instrumentation.callActivityOnResume/Pause`，按表命中官方应用时才介入。
2. 找到原生底栏后**只把 alpha 归零**，布局与数据完全不动，退出即恢复。
3. 在 `decorView` 上挂 `GlassBarView`：对底栏背后区域按 1/12 取样 → 三次盒式模糊 → 提饱和 → 裁进胶囊，再叠白色渐变与边缘亮环。
4. tab 项通过「可点击 + 同类型 + 数量合理」通用抓取，图标统一白色 `SRC_IN` 着色，选中态从原生视图树读取并同步。
5. 点击回灌 `performClick()`，选中药丸用 340ms 减速动画滑动。
