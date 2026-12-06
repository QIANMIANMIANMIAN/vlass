# vlass —— OriginOS 官方应用液态玻璃底栏模块

> 基于 LSPosed 的模块，把 vivo OriginOS 官方应用的底栏换成 LiquidGlass 风格的液态玻璃底栏，
> 并尝试为系统桌面 Dock 加液态玻璃 + 单色图标。
>
> 本文档记录**已经做成什么、怎么做的、踩过哪些坑、还有哪些没解决**，供后续接手直接开工。
> 版本范围：1.0.29 → 1.0.39（本阶段工作）。1.0.28 及以前见 `VLASS_NOTES_1.0.29.md`。

---

## 1. 项目基本信息

| 项 | 值 |
| --- | --- |
| 模块名 | vlass |
| 包名 | `com.mian.glas` |
| 上游视觉来源 | LiquidGlass-main（整仓拷贝，`rongyi.lingbai` → `com.mian.glas`） |
| 宿主适配参考 | LiquidVivo-codex-liquidvivo-open-source（`com.LiquidVivo.xposed`） |
| 仓库 | `QIANMIANMIANMIAN/vlass`（public，GitHub Actions 编译） |
| 当前版本 | **1.0.39 / versionCode 40** |
| minSdk / targetSdk | 33 / 37（compileSdk 37） |
| 架构 | 只编 `arm64-v8a`，AGP 9.2.1 / Gradle 9.7.1 / Kotlin 2.4.10 |
| 编译产物 | `vlass-1.0.39.apk`，Release tag `v1.0.39-build62` |
| 作用域（`scope.list`） | 相册、时钟、文件管理、电话与联系人、应用商店、笔记、**系统桌面**（新增） |

---

## 2. 本阶段（1.0.29 → 1.0.39）目标与结果总览

用户提出四类需求：

| # | 需求 | 结果 |
| --- | --- | --- |
| 1 | 去除应用商店底栏白底 | ❌ **未解决** |
| 2 | 重构时钟底栏 | ⚠️ 代码重写完成，视觉未验证 |
| 3 | 修复所有底栏 tab 闪动 + 长时间挂后台变纯白 | ⚠️ 闪动机制已改（心跳降级），纯白根因已定位并修，**未真机验证** |
| 4 | 重构应用图标（后明确为「单色玻璃图标」） | ⚠️ 算法已移植（mask.c），但**抓不到 Dock 图标**（时序问题） |
| + | 新增系统桌面 Dock 液态玻璃 | ❌ **位置错误 / 看不到玻璃** |

**诚实结论：9 个版本（1.0.31→1.0.39）里，0 个功能被用户确认为「成功」。**

---

## 3. 架构总览

```
宿主进程
 ├─ UniversalHookEntry          入口：按包名装 hook
 ├─ UniversalGlassInstaller     安装器：创建 MiuixGlassNavView、定位、同步可见性/选中、下发设置
 │   ├─ TargetApp               每个宿主的常量档案
 │   ├─ VivoNavigatorAdapter    vivo 专用适配器：找底栏、找页签、抓图标、清底板
 │   ├─ VivoClockBar            【新增】时钟底栏专用实现（1.0.32）
 │   └─ HostSettingsBridge      设置读取（显式广播桥）
 ├─ MiuixGlassNavView           Compose 玻璃视图（LiquidGlass 上游渲染）
 │   └─ BitmapBackdropManager   取景：把玻璃下方那条屏幕内容画进 Bitmap
 └─ VivoDockInstaller           【新增】系统桌面 Dock 安装器（独立旁路）
     ├─ DockGlassDrawable       【新增】Dock 玻璃（Drawable 方案）
     └─ HyperGlassIconMask      【新增】单色图标算法（移植 mask.c）
```

### 关键文件

| 文件 | 行数 | 作用 |
| --- | --- | --- |
| `UniversalGlassInstaller.java` | ~5600 | 安装/移除、可见性同步、设置应用、图标下发、取景源绑定 |
| `UniversalHostAdapter.java` | ~6500 | 各宿主适配器基类与具体实现 |
| `MiuixGlassNavView.kt` | ~3550 | 玻璃视图本体（Compose），图标/文字/玻璃/点击 |
| `UniversalHookEntry.java` | ~2600 | 全部 hook 入口 |
| `VivoNavigatorAdapter.java` | ~1800 | vivo 六应用适配核心 |
| **`VivoDockInstaller.java`** | **710** | **【本阶段新增】桌面 Dock 安装/挂载/图标** |
| **`DockGlassDrawable.kt`** | **325** | **【本阶段新增】Dock 玻璃 Drawable（RenderNode + AGSL）** |
| **`HyperGlassIconMask.java`** | **279** | **【本阶段新增】单色图标（移植 HyperGlass mask.c）** |
| **`VivoClockBar.java`** | **142** | **【本阶段新增】时钟底栏专用清理** |
| `BitmapBackdropManager.kt` | 771 | 逐帧取景 |

---

## 4. 版本演进（1.0.29 → 1.0.39，只记有信息量的）

| 版本 | 内容 | 结局 |
| --- | --- | --- |
| 1.0.29 | 自绘矢量图标集；商店悬浮卡拦截改「类型+几何」双判定；时钟全宽底栏带清理；心跳降级为重同步；材质常开修久置发白 | 图标太丑被否；商店白底未解决 |
| 1.0.30 | 用 MT 实测真机 APK：商店改绑 `v_bottom_navigation`；`clearVivoNavCard` 强制 `isBlurSuccess=true`；时钟 `navigation_fake_view` 置 GONE；撤销自绘图标 | **编译失败**（`clearChrome` 丢右花括号） |
| 1.0.31 | 修 1.0.30 语法；新增 `VivoDockInstaller` + `MiuixDockGlassView`（Compose 方案） | **桌面崩溃 + 卡死** |
| 1.0.32 | 桌面崩溃根因：ComposeView 找不到 `LifecycleOwner` → 补 rootView owner 三件套；去掉每帧 preDraw；加熔断（连续失败 3 次停用） | 编译失败（`setViewTreeSavedStateRegistryOwner` import 包错） |
| 1.0.33 | 单色图标改为**逐行移植 HyperGlass `mask.c`**；按真机 ui-dump 修正图标结构（`ItemIcon extends TextView`） | 编译失败（`ArrayList` 未 import、`dp()` 返回 float） |
| 1.0.34 | `mask.c` 原版灰度；图标按真实坐标定位（不再 Row 等距铺） | 编译失败（Kotlin `and`/`===` 写进 Java） |
| 1.0.35 | Dock 挂进 `plate` 内部；删 `setAlpha(0)`（会连玻璃一起透明）；商店改 `applyBgMode(0,null)`；时钟图标保留原色 | 编译失败（`Paint.renderEffect` 不存在） |
| 1.0.36 | Dock 全改 **Drawable 方案**（照 LiquidVivo 架构 `view.background = drawable`）；删 Compose 视图 | 编译失败（缺 `Bitmap` import） |
| 1.0.37 | `RenderNode` + `drawRenderNode` 正确用法；单色图标落到 Drawable；加 `auditBottomStripComprehensive` 全量审计日志 | **成功**，但功能 0 个 |
| 1.0.38 | 补 import | 成功 |
| 1.0.39 | 按 AUDIT 日志：商店玻璃改按 `tab_container`(252px)；`isTabItem` 改判父容器是 TabWidget；删所有 `setAlpha(0)`；Dock 图标放宽判定并加逐项日志 | **成功，功能仍 0 个** |

---

## 5. 关键机制说明（本阶段新增/改动）

### 5.1 底栏闪动 —— 心跳降级为重同步（1.0.29）

**根因**：vivo 宿主底栏 `onLayout` 回调极密。1.0.27 的 500ms 闸门只把「每帧重建」降到「每 0.5s 重建」，**每次仍是完整 install**：新建 adapter → 每个页签 `rasterizeIcon()` 分配位图 → `applySettings` 触发 Compose 重排。

**改法**：
- `installLater()` 对 `vivo_*` 走新增的 `resyncIfMounted()`：玻璃还在、宿主底栏引用未变、页签已解析 → 只同步可见性/选中态，**不碰 UI**
- `scheduleExactRetry()` 对 vivo 只排一次延后确认

### 5.2 久置发白 —— 材质常开（1.0.29）

**根因**：`liquidBackdropEnabled` 原写成 `capturedBackdrop != null || ...`。取景帧丢失时 `isBlurEnabled` 变 false → `FloatingBottomBar` 的 `containerColor` 走到 `else -> surfaceContainer`，**这个分支完全不透明**，整条底栏变白板。

**改法**：`liquidBackdropEnabled = true` 恒开。没像素时退化成 0.4 透明磨砂，有像素照常折射。同时 `rebindBackdropSource()` 不再清空最后一帧。

### 5.3 时钟底栏重写（1.0.32 `VivoClockBar`）

**弃用的补丁式做法**：`killNamedPlate("navigation_fake_view")` + `clearFullWidthBottomBand()` + 每帧压制，三者互相打架。

**真实结构**（`activity_timer.xml`）：
```
ConstraintLayout
 ├─ FrameLayout            fl_fragment_container   0dp 撑满
 ├─ VBottomNavigationView  tabLayout               match_parent × wrap_content
 ├─ ViewStub               vs_markup_view
 └─ NavigationBarFakeView  navigation_fake_view    match_parent × wrap_content  ← 最后声明
```

**新实现三条原则**：
1. 假底栏 `navigation_fake_view` 直接 GONE（它画在 tabLayout 之上，挡视觉又挡触摸）
2. `tabLayout` 只清「绘制」（background/foreground/elevation/material），**不动 alpha、不动布局**
3. 同带全宽行装饰一次性清掉；之后只在布局变化时重做，**不做每帧压制**

### 5.4 Dock 玻璃 —— Drawable 方案（1.0.36 起）

**这是照 LiquidVivo 的架构做的**。`HookGlassController.attachInternal()` 第 2106 行只有一句：
```kotlin
view.background = drawable
```

**好处**：Drawable 的 bounds 由宿主 View 决定 → **位置永远正确**；不新建 View → 不会有「挂错父容器 → 飞天」。

**材质自研**（不移植 LiquidVivo 的 20+ uniform AGSL）：
- `DockGlassDrawable` 内用简化 AGSL 复刻底栏 `lens()`：圆角 SDF + circleMap 折射剖面
- 参数对齐底栏：折射 24dp
- 取景复用 `BitmapBackdropManager`（View 自绘子树，**不需要** LiquidVivo 那种 `captureDisplayExcludeLayers` 系统截屏权限）
- 底面 0.4 alpha，与 `FloatingBottomBar` 的 `containerColor` 一致

**`RenderEffect` 正确用法**（1.0.35 曾写错成 `Paint.setRenderEffect`，该接口不存在）：
```kotlin
val node = RenderNode("vlass-dock-lens")
val rec = node.beginRecording(w, h)
rec.drawBitmap(frame, null, Rect(0,0,w,h), framePaint)
node.endRecording()
node.setRenderEffect(effect)      // 效果挂节点上
canvas.drawRenderNode(node)
node.setRenderEffect(null)
```

### 5.5 单色图标 —— 移植 HyperGlass `mask.c`（1.0.33 起）

**判断依据**：HyperGlass 是给 `com.miui.home`（小米桌面）写的 native ARM64 指令 patch，定位规则绑定小米 `libapp.so` 字段偏移，**vivo 桌面（`com.bbk.launcher2`，launcher3 派生）没有 `libapp.so`，其代码一行都用不了**。

但 `adapters/icons/mask.c` 的 `clear_content()` 是**纯像素处理**，不依赖宿主结构，可以移植。

**算法步骤**（`HyperGlassIconMask.java`）：
| 步骤 | 实现 |
| --- | --- |
| 合法性 | `w == h`，`24 ≤ w ≤ 512` |
| 底板检测 | 四角+四边中点 8 点采样，`alpha > 180` |
| 抠底板 | `distance()` 色差 + 亮度差（权重 `R*54+G*183+B*19`），对比度阈值 `36`/`160` |
| 边缘渐隐 | `inset < w/16` 时按比例压 alpha，`a*220/255` |
| 外圆角 | `q` 与 `(2r±1)²` 比较做 corner coverage |
| 合成 | `base = 18*coverage/255`，`value = (a*intensity+b*255)/total` |

**两种输出模式**：
- `MODE_GRAYSCALE`：**mask.c 原版**，`p[0]=p[1]=p[2]=value`，单通道灰度（默认）
- `MODE_TINT`：我加的改编，按 tint 颜色乘 value（可跟随壁纸深浅）

### 5.6 底栏安装闸门 / 熔断

- `installLater()` 500ms 去重（1.0.27 起）
- `VivoDockInstaller` 熔断：连续失败 3 次永久停用 Dock，桌面回原样（1.0.32 起）

---

## 6. 真机实测数据（MT MCP 解包，可直接引用）

### 6.1 应用商店 `com.bbk.appstore` 10.6.39.5

**`res/-kJ.xml`（= `home_page_root_view`）真实结构**：
```xml
RelativeLayout (0x7f090838)
 ├─ FrameLayout (android.R.id.content 占位)
 ├─ 若干 ViewStub / include
 ├─ ImageView      bottom_bg        (0x7f090362)  visibility=gone
 ├─ FrameLayout    tab_container    (0x7f090047)  alignParentBottom=true
 │    ├─ VDivider  tab_container_line (0x7f091048) visibility=gone
 │    └─ TabWidget (android.R.id.tabs)
 ├─ View (0x7f09042c) 高 0dp
 └─ ViewStub v_bottom_navigation_stub (0x7f091255)
      → inflatedId v_bottom_navigation (0x7f091254)
      → layout=res/_CS.xml = VBottomNavigationView
        (wrap_content × 70dp, marginBottom 30dp, app:vIsCardStyle="true")
```

**`VBottomNavigationView.resolveBgMode()` 反编译**：
```java
if (mCustomBackground && isFloating()) return 4;   // CUSTOM_RES_WITH_ROUND
if (!isFloating()) return 3;                        // ROUNDED_STROKE_ONLY
if (mMaterialHostedByFusion) return 0;              // TRANSPARENT_FOR_MATERIAL
if (mGlassEffectDelegate != null && isNeedTransparent() && !isApplyTheme) return 0;
if (isBlurSuccess) return 1;                        // LEGACY_RES（透明）
return 2;                                           // ROUNDED_OPAQUE ← 白卡
```

`applyBgMode` 的 `case 2` = `buildRoundedBg(resolveOpaqueSolidColor())` → **不透明白色圆角卡片**。

**`VTabLayout`（分类页顶部栏目条，非底栏）**：`setBackgroundColorResId()` → `LayerDrawable.setColor()`，底色 `#ffffff`（`originui_vtablayout_bg_color_rom13_0`）。这是**顶部栏目条**，与底栏无关。

### 6.2 时钟 `com.android.BBKClock` 8.0.3.13

`res/layout/activity_timer.xml`：
```xml
ConstraintLayout
 ├─ FrameLayout            fl_fragment_container (0x7f090189)
 ├─ VBottomNavigationView  tabLayout             (0x7f0903c0)  match_parent × wrap_content
 ├─ ViewStub               vs_markup_view        (0x7f0904d3)
 └─ NavigationBarFakeView  navigation_fake_view  (0x7f09027b)  match_parent × wrap_content
```

### 6.3 系统桌面 `com.bbk.launcher2` 16.0.0.811

**`res/W7X.xml`（Dock 布局）**：
```xml
Hotseat (clipChildren=false)
 ├─ NinePatchInsideBlurView  id=hotseat_background (0x7f090260)  ← Dock 垫子
 │      父类 com.bbk.launcher2.ui.blur.NewBlurView
 │      .super = android.widget.FrameLayout   ← 它本身就是 ViewGroup
 │      onDraw(): q(); drawRoundRect(d, radius f, radius f, paint e)
 ├─ include (0x7f090318, gone)
 ├─ HotseatCellLayout  id=layout (0x7f090308)  5 列图标
 ├─ QsbRowContainer    id=qsb_row_container (0x7f090466)
 └─ ViewStub (0x7f090322, gone)
```

**`Hotseat.T5(View,int)` 反编译**（**关键风险点**）：
```java
b.a item = (b.a) group.getChildAt(i);   // 没有 instanceof 保护
T5(item, mode);                          // 递归所有子孙
```
→ **绝不能往 `Hotseat` 内部塞普通 View**，必然 ClassCastException。

**`ItemIcon` 反编译**：
```
com.bbk.launcher2.launcherIcon.ui.icon.ItemIcon
  .class public abstract ...
  .super Landroid/widget/TextView;       ← 不是 ImageView
onDraw():
  Drawable[] r6 = getCompoundDrawables();
  setDrawableDarkMode(getCompoundDrawables()[1]);
```

### 6.4 关键常量

| 项 | 值 |
| --- | --- |
| `NewBlurView.setVivoBlurRadius(F)` | **空方法（ROM 桩）**，别依赖 |
| `NewBlurView` 真实模糊通道 | `getBuilder().h(radius)` → `c.p(view, radius)` |
| `qb.d` 字段 | `a:NewBlurView, b/c/d:I, e:F` |
| `NinePatchInsideBlurView` Paint 字段 | `e:Paint`（public final） |
| `NinePatchInsideBlurView` 圆角 | `getRadius():I`，`onSizeChanged` 里 `d.set(0,0,w,h)` |
| 系统玻璃 SDK | `com.spacesystem.materialsdk.Scene$GlassSetting`（OFF/WEAK/MEDIUM/STRONG/STRONG_OR_MEDIUM） |
| 玻璃映射表 | `com.originui.uidesign.glass.g`，含 `v_bottom_navigation` / `v_toolbar` / `v_search` / `v_blur_linear_layout` |

---

## 7. 真机日志实证（最重要的一节）

### 7.1 Store AUDIT（1.0.39，`@0,2548` 那次）

```
AUDIT RelativeLayout  id=home_root_layout   bg=ColorDrawable(#FFF8F8F8)  1260x2800
AUDIT FrameLayout     id=????????           bg=ColorDrawable(#FFF8F8F8)  1260x2800
AUDIT FrameLayout     id=tab_container      alpha=0.0   1260x252
AUDIT TabWidget       id=android:tabs       alpha=0.0/1.0  1260x189
AUDIT TabView         id=rl_tab_container   bg=none     252x189   ×5 个
```

**结论 1**：所谓「白底」**不是底栏背景**，而是整页底色 `#FFF8F8F8` 透出来。
**结论 2**：`tab_container`（252px）比 `TabWidget`（189px）高 **63px**，我的玻璃只盖 189px，露出的 63px 就是那块白。
**结论 3**：底栏真的是 `TabWidget`，且有 **5 个 `TabView`**，但模块只认出 `tabs=2`。

### 7.2 Dock 图标（1.0.39）

```
icon candidate: MorphItemIcon text='' 0x0 vis=true click=true -> skip
icon candidate: MorphItemIcon text='' 0x0 vis=true click=true -> skip
vivo_launcher: dock icons not found in Hotseat (children=5)
vivo_launcher: dock glass mounted plate=...NinePatchInsideBlurView 1134x269
```

**结论**：Dock 图标是 `MorphItemIcon`，但**尺寸是 `0x0`** —— `refreshIcons()` 被调用那一刻还没完成测量。这是**时序问题**，不是判定问题。

### 7.3 桌面崩溃（1.0.31/1.0.32）

```
IllegalStateException: ViewTreeLifecycleOwner not found from
  com.bbk.launcher2.ui.LauncherFrameLayout{... #7f0902fc app:id/launcher_container_view}
    at MiuixDockGlassView.onAttachedToWindow(...)
```

**根因**：`ComposeView` attach 时沿父链找不到 `LifecycleOwner`，每帧抛异常 → 异常风暴拖死桌面。
**修法**：`onAttachedToWindow` 里把 owner 三件套注入 `rootView` 链（与 `MiuixGlassNavView` 一致），detach 时只回滚自己注入的部分。

### 7.4 `setAlpha(0)` 的副作用

```
AUDIT TabWidget id=android:tabs ... @0,9716     ← 屏幕高只有 2800
```
底栏被推到远超屏幕的 Y 坐标。而日志证明它本来就 `bg=none`，**根本不需要 alpha 压制**。

---

## 8. 踩过的坑（按复用价值排序）

1. **`Paint` 没有 `setRenderEffect`**。`RenderEffect` 只能挂 `View` 或 `RenderNode`。正确写法见 5.4。
2. **`SavedStateRegistryOwner` 的扩展函数在 `androidx.savedstate`**，不在 `androidx.lifecycle`。
3. **ComposeView 必须能沿父链找到 LifecycleOwner**，否则每帧抛异常拖死宿主。挂到宿主树上时必须补 rootView owner 三件套。
4. **`setAlpha(0)` 会连子树一起透明**。玻璃若挂在某 View 内部，绝不能对该 View 用 alpha 压制。
5. **跨父容器复制 `layout_gravity` 是错的**。gravity 只在原父容器类型里有意义。
6. **往 `Hotseat` 塞普通 View 会 ClassCastException**（`T5()` 无保护强转）。
7. **`Hotseat` 的 Dock 图标是 `TextView` 子类（`ItemIcon`/`MorphItemIcon`），不是 `ImageView`**；图标走 `compoundDrawables[1]` 或 `onDraw` 自绘。
8. **抓图标有时序问题**。`mount()` 时图标可能 `0x0` 未测量，必须在 `onLayoutChange` 里重试。
9. **HyperGlass 的 native patch 不可移植**（绑定小米 `libapp.so`），但 `mask.c` 的像素算法可移植。
10. **Kotlin 语法混进 Java**：`and` → `&`，`===` → `==`。推送前必须扫。
11. **`dp()` 返回 `float`**，赋给 `int` 要 `Math.round()`。
12. **不要把多个功能塞进一个版本**。1.0.31 同时上 Dock+单色图标+时钟，出错时无法定位是哪一项坏的。

---

## 9. 还没解决的问题（按用户优先级）

### 9.1 应用商店白底（未解决）

**已确认事实**：白底 = 整页底色 `#FFF8F8F8` 从 `tab_container`(252) 与 `TabWidget`(189) 之间那 63px 露出。

**当前状态（1.0.39）**：
- 玻璃已改按 `tab_container`(252px) 铺 → 但日志仍显示 `tabs=2`、白底仍在
- `applyBgMode(0, null)` 反射调用 → 未验证是否成功

**下一步建议**：
- 先确认 `findBottomBarByGeometry` 是否真的选中了 `tab_container`（日志里 `rebind bar TabWidget -> FrameLayout` 说明选到了错误的 `FrameLayout`，需要收紧判据）
- 或者换思路：不清任何背景，直接把玻璃按 252px 铺满，盖住那 63px

### 9.2 Dock 玻璃（未解决）

**当前状态**：`plate=...1134x269` 挂载成功，但用户反馈「飞天」/ 看不到。

**可能原因**（未验证）：
- `plate.setBackground(glassDrawable)` 后，宿主可能重置 background
- `DockGlassDrawable.draw()` 的取景帧坐标换算错误
- 玻璃实际在画，但被宿主垫子或图标遮住

**下一步建议**：加一行日志打印 `draw()` 是否被调用、`bounds` 是多少、`backdrop` 是否为 null。

### 9.3 Dock 单色图标（未解决）

**当前状态**：`MorphItemIcon 0x0 -> skip`，一个都没抓到。

**下一步建议**：
- 把 `refreshIcons` 从 `mount()` 里移到 `onLayoutChange` 回调（图标测量完成时）
- 或者用 `View.post()` 延后一帧
- `MorphItemIcon` 的图标可能不在 `compoundDrawables` 里（`Morph` 前缀暗示是变形/自绘），需要真机 dump 确认

### 9.4 时钟底栏视觉（未验证）

代码已重写（`VivoClockBar`），但用户反馈「太垃圾」、「要求从头写」之后**尚未真机验证效果**。

### 9.5 联系人页签数量

用户认为应为 3 个；日志出现过 `tabs=3`，但未见确认。

### 9.6 图标着色开关

用户希望「黑色系 ↔ 宿主原色」可切换；当前 `MODE_GRAYSCALE` 固定，开关未实现。

---

## 10. 调试手册

### 10.1 拿日志

模块主界面「导出日志」→ `/sdcard/vlass.log`。关键行：

```
xxx: bar=<类名> id=<id名>          ← 底栏解析结果
xxx: tabs=N                        ← 页签数量
xxx: no tabs resolved, ...         ← 页签没解析出来
=== AUDIT bottom strip START ...   ← 底栏附近全量视图审计
AUDIT <类名> id=<id> bg=<背景(#色)> alpha=<a> elev=<e> <w>x<h> @<x>,<y>
icon candidate: <类名> text='' <w>x<h> vis=<> click=<> -> take/skip
vivo_launcher: dock glass mounted plate=<类名> <w>x<h>
vivo_launcher: dock icons inked count=N
settings revision=... delivered via broadcast
```

### 10.2 编译与发布

```
push → GitHub Actions（.github/workflows/build.yml）
     → assembleRelease → 上传 Release asset vlass-x.y.z.apk
```

注意事项：
- `android-actions/setup-android@v3` 在该 runner 上 sdkmanager 会失败，别用
- `sdkmanager "platforms;android-37"` 报 `Failed to find package`，已验证死路
- 版本号规则：每次改动 `versionCode +1`、`versionName` 递增，workflow 里 asset 名同步改

### 10.3 推送前必做的静态检查（本阶段 6 次编译失败的教训）

```python
# 1) 括号平衡（跳过注释/字符串）
# 2) Kotlin 语法混进 Java：`and 0x`、`===`、`!==`、`?:`
# 3) 未定义符号：所有大写开头类型名 vs import / java.lang / 同包类
# 4) Kotlin 文件里混入 `new X()` / `public` / `private final`
```

**已知本环境没有 JDK，无法本地编译**，只能靠上述静态检查 + CI。

### 10.4 用 MT MCP 解包宿主

```
mt_apk_workspace_open(mt://installed-app/<包名>)
→ mt_apk_search_structured(target=resource_table_names, pattern=<资源名>)
→ mt_apk_resource_read(locator=resource:0x...)
→ mt_apk_read_text(locator=axml:res/xxx.xml)
→ mt_apk_dex_read_pseudocode(locator=dex_method:Lcom/...;->method(...))
→ mt_apk_dex_read_class_outline(locator=dex_class:Lcom/...;)
```

---

## 11. 验收清单（改完照着测）

- [ ] 六个应用底栏都能显示，不消失
- [ ] 相册：打开大图瞬间底栏消失；退出后恢复
- [ ] 时钟：4 个页签为 闹钟/世界时钟/计时器/秒表；无灰底/白底
- [ ] 联系人：3 个页签
- [ ] **应用商店：`tabs=5`；底栏位置无白卡/白条**
- [ ] 原子笔记：无白底遮挡
- [ ] 图标：与宿主原生一致（保留原色）
- [ ] **系统桌面 Dock：玻璃位置正确、可见**
- [ ] **系统桌面 Dock：图标变单色**
- [ ] 切后台久置再回来：底栏不出现白块
- [ ] 下拉通知栏再收起：底栏不变灰

---

## 12. 建议的下一步（按性价比）

1. **回退到 1.0.30 保底**。1.0.30 是最后一个「六个应用底栏可用」的状态（只需修那个丢失的右花括号）。
2. **Dock 独立开一版**，不要再和底栏改造混在一起。
3. **Dock 先只做「能看见的玻璃」**，不碰图标；确认不崩、位置对，再上图标。
4. **图标抓取改到 `onLayoutChange`**，并用真机 dump 确认 `MorphItemIcon` 的图标到底在哪（`compoundDrawables` 还是 `onDraw` 自绘）。
5. **商店白底**：先确认 `findBottomBarByGeometry` 选中的是不是 `tab_container`，日志里 `rebind ... -> FrameLayout` 是错的。
6. **补一批 TRACE 日志**，把三条链路（collectTabs / refreshIcons / DockGlassDrawable.draw）的执行路径一次照清楚，避免继续盲改。

---

## 13. 待确认的疑问

1. 用户所处框架形态（root + LSPosed，还是 LSPatch/嵌入式）未确认。
2. 应用商店实际显示的是 `TabWidget`（已确认是）—— `v_bottom_navigation` 是否从未 inflate？
3. 时钟「和其它应用一模一样」的具体差异点，需要截图。
4. 用户对图标的最终期望：`MODE_GRAYSCALE`（纯剪影）还是 `MODE_TINT`（跟随壁纸）。
5. `MorphItemIcon` 的图标绘制方式（待真机 dump）。

---

## 14. 目录

- 工程（本环境）：`/workspace/work/vlass`
- 参考项目：`/workspace/work/dock/lv`（LiquidVivo）、`/workspace/work/dock/lg`（LiquidGlass）、`/workspace/work/dock/hg`（HyperGlass）
- 宿主 APK：`/workspace/*.apk`（相册/时钟/文件管理/电话与联系人/应用商店/原子笔记/系统桌面/系统界面/系统界面组件）
- 交付产物：`/sdcard/Download/vlass-1.0.39-build62.apk`
