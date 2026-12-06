# vlass —— OriginOS 官方应用液态玻璃底栏模块

> 一个基于 LSPosed 的模块，把 vivo OriginOS 官方应用的底栏换成 LiquidGlass 风格的液态玻璃底栏。
> 本文档记录这个模块**已经做成什么、怎么做的、踩过哪些坑、还有哪些没解决**，供后续继续开发时直接接手。

---

## 1. 项目基本信息

| 项 | 值 |
| --- | --- |
| 模块名 | vlass |
| 包名 | `com.mian.glas` |
| 上游视觉来源 | LiquidGlass-main（整仓拷贝，包名 `rongyi.lingbai` → `com.mian.glas`） |
| 宿主适配参考 | LiquidVivo-codex-liquidvivo-open-source（`com.LiquidVivo.xposed`） |
| 仓库 | `QIANMIANMIANMIAN/vlass`（public，GitHub Actions 编译） |
| 当前版本 | 1.0.29 / versionCode 30 |
| minSdk / targetSdk | 33 / 37（compileSdk 37） |
| 架构 | 只编 `arm64-v8a`，AGP 9.2.1 / Gradle 9.7.1 / Kotlin 2.4.10 |
| 支持宿主 | 相册 `com.vivo.gallery`、时钟 `com.android.BBKClock`、文件管理 `com.android.filemanager`、电话与联系人 `com.android.contacts`、应用商店 `com.bbk.appstore`、原子笔记 `com.android.notes`（i 音乐已按要求移除） |

产物：每次 push `main` 由 `.github/workflows/build.yml` 编译，产出 `vlass-<version>.apk` 并发布到 Release（tag 形如 `v1.0.29-build47`）。

---

## 2. 架构总览

```
宿主进程
 ├─ UniversalHookEntry        入口：按包名装 hook（Activity 生命周期 / 底栏 View 的 onAttached、onLayout）
 ├─ UniversalGlassInstaller   安装器：创建 MiuixGlassNavView、定位、同步可见性/选中、下发设置
 │   ├─ TargetApp             每个宿主的常量档案（包名、入口 Activity、页 id、页签文字）
 │   ├─ VivoNavigatorAdapter  vivo 专用适配器：找底栏、找页签、抓图标、清宿主底板、算可见性
 │   └─ HostSettingsBridge    设置读取（显式广播桥，见第 6 节）
 └─ MiuixGlassNavView         Compose 玻璃视图（LiquidGlass 上游渲染）
     └─ BitmapBackdropManager 取景：把玻璃下方那一条屏幕内容画进 Bitmap 当折射纹理
```

### 关键文件

| 文件 | 行数 | 作用 |
| --- | --- | --- |
| `UniversalGlassInstaller.java` | 5578 | 安装/移除、可见性同步、设置应用、图标下发、取景源绑定 |
| `MiuixGlassNavView.kt` | 3544 | 玻璃视图本体（Compose），图标/文字/玻璃材质/点击 |
| `UniversalHookEntry.java` | 2605 | 全部 hook 入口，含各宿主的 View 级 hook |
| `VivoNavigatorAdapter.java` | 1530 | vivo 六应用的宿主适配核心 |
| `BitmapBackdropManager.kt` | 771 | 逐帧取景（View.draw 到 Bitmap + 硬件层 PixelCopy） |
| `TargetAppSettingsActivity.kt` | — | 每应用设置页（宽度/底部距离/模糊/图标缩放/文字大小/隐藏页签/打开·重启） |
| `MainActivity.kt` | — | 模块主界面（全局开关、应用列表、导出日志） |

---

## 3. 版本演进（只记有信息量的）

| 版本 | 内容 |
| --- | --- |
| 1.0.0–1.0.1 | 首版；修 java_init 表 |
| 1.0.2 | 恢复每应用尺寸/玻璃/模糊滑块，删除重力倾斜高光 |
| 1.0.5–1.0.7 | 修“自伤”bug：曾用“原底栏 alpha==0 / 位置移出屏幕”判断宿主是否隐藏，而这正是模块自己造成的，导致所有底栏消失 |
| 1.0.9 | 删除全部 toast；加“导出日志到 /sdcard/vlass.log”；加每应用“打开/重启”入口 |
| 1.0.10–1.0.11 | 清 chrome、隐藏文件管理“已用 xx GB”、设置改走显式广播桥 |
| 1.0.12 | 删除 i 音乐三处引用；加 RenderNode/material alpha 压制 |
| 1.0.13 | 相册逐帧跟宿主底栏可见性；图标动画期间重采样 |
| 1.0.14 | 修“重装风暴”：decor 重新 attach 后旧 ViewTreeObserver 失效，监听活到进程结束 |
| 1.0.15 | 商店改 `TabHost.getTabWidget()`；图标改彩色直取；相册改“被全屏同级视图盖住”判定 |
| 1.0.16 | 图标按 LiquidVivo `GalleryTabInk` 方式捕获（clone + setState + setLevel + jumpToCurrentState + live bounds） |
| 1.0.17 | 图标自绘兜底；取景加“纯色帧丢弃”；商店白板进 100ms 巡检 |
| 1.0.18 | 图标只抓 icon 叶子（不再把 label 烘进位图）；按状态指纹去重；商店取景窗口上移 56dp（后被否决） |
| 1.0.19 | 层级变化即刻重算（相册开图/长按编辑立即让位） |
| 1.0.20 | 图标统一纯黑 + 按内容外接框归一化；商店取景改采页面内容 |
| 1.0.21 | **失败**：把原生底栏整条搬进玻璃容器 → 适配层找不到底栏（`no tabs resolved`）→ 所有底栏消失 |
| 1.0.22 | 回滚 1.0.21；保留图标纯黑归一化、商店页面取景、回前台重抓 |
| 1.0.23 | 商店改绑真正可见的 `v_bottom_navigation`，清 `tab_container`/`bottom_bg`/`tab_container_line`；时钟清 `navigation_fake_view` |
| 1.0.24 | 切后台不再清空最后一帧底图，修“久置发白” |
| 1.0.25 | **商店真白底**：hook 系统 `HoverEffect#addHoverTargets`，阻止白色悬浮卡注册；时钟按 `tabLayout` 绑定 |
| 1.0.26 | 时钟页签固定 闹钟/世界时钟/计时器/秒表（宿主四个 description 全是“首页”） |
| 1.0.27 | 安装闸门 500ms，止住 `VBottomNavigationView.onLayout` 反复触发导致的底栏不停重建 |
| 1.0.28 | 时钟彻底并入通用管线（与文件管理/联系人同一套解析与渲染），删除时钟专用绑定分支 |
| 1.0.29 | ①商店白底：悬浮卡拦截从"只认 tabhost id"改成"类型+底部带几何"双判定，并扫多个 hover 类；②时钟：新增 `clearFullWidthBottomBand()` 清整条全宽底栏带；③闪动：`installLater` 对 vivo 心跳降级为 `resyncIfMounted()`（不重建视图/不重抓图标），图标改矢量后适配器也不再抓位图；④久置发白：`liquidBackdropEnabled` 恒为 true，材质不再因丢帧退化成不透明 `surfaceContainer`，`rebindBackdropSource` 不再清空最后一帧；⑤图标：新增 `VivoTabIcons.kt`，六应用改用统一 24dp 网格矢量图标（选中实心/未选中描边） |

---

## 4. 宿主适配档案（来自真机日志 + APK 解包实测）

### 4.1 相册 `com.vivo.gallery`
- 底栏类：`com.android.gallery3d.vivo.main.base.GalleryBottomBar`
- 入口：`com.android.gallery3d.vivo.GalleryTabActivity`；取景页 id：`gallery_tab_root`
- 关键：宿主打开大图/长按进编辑时会把底栏平移或隐藏，模块必须跟着让位
- 判定：`coveredByFullscreenSibling()`（decor 里位于玻璃之上、铺满屏幕的可见兄弟）+ `fullscreenImageVisible()`
- 用户结论：**相册在较早版本已修好**，之后没再报

### 4.2 时钟 `com.android.BBKClock`
- 布局：`res/layout/activity_timer.xml`
  - `FrameLayout id=fl_fragment_container`
  - `VBottomNavigationView id=tabLayout`（fill_parent 宽、wrap_content 高，ConstraintLayout 直系子）
  - `com.android.BBKClock.view.NavigationBarFakeView id=navigation_fake_view`（**叠在底栏位置的假体，灰底来源**）
- 页签：4 个，`VNavMenuItem`
- 坑 1：四个页签 contentDescription 全是“首页” → 必须用应用自己的栏目名
- 坑 2：`onLayout` 触发极其频繁 → 曾导致每 8ms 重建一次底栏（见第 6 节安装闸门）
- 当前状态：已并入通用管线；视觉是否与其它应用一致**尚未确认**

### 4.3 文件管理 `com.android.filemanager`
- 底栏：`VBottomNavigationView`，入口 `FileManagerActivity`，页 id `main_recent_fragment`
- 残留容器资源名：`space_func`、`space_situation`、`storage_info_container`、`storage_used_title`、`storage_info_tv`、`storage_usage`
- 需要额外隐藏“已用 xx GB”文本（`hideStorageHint`）

### 4.4 电话与联系人 `com.android.contacts`
- 底栏：`VBottomNavigationView`，入口 `com.android.dialer.BBKTwelveKeyDialer`，页 id `fos_main_fl`
- 外层是 `com.originui.widget.navigation.VBottomNavigationShadow`（frameParent）
- 用户期望 3 个页签；日志中出现过 `tabs=3`，但界面是否一致未确认

### 4.5 应用商店 `com.bbk.appstore`（问题最多）
- 布局：`res/layout/home_page_root_view.xml`（真实结构，1.0.23 解包确认）
  - `FrameLayout id=tabcontent`
  - `ImageView id=bottom_bg`（89dp 渐变背景，默认 gone）
  - `FrameLayout id=tab_container`（66dp，底栏容器）+ `VDivider id=tab_container_line` + `TabWidget id=android:id/tabs`
  - `ViewStub id=v_bottom_navigation_stub` → `VBottomNavigationView id=v_bottom_navigation`（70dp，marginBottom 30dp，`vIsCardStyle=true`）**新版悬浮底栏**
- 旧版底栏：`TabWidget` + `com.bbk.appstore.ui.tab.TabView`（LiquidVivo 的 profile 就是按这个写的）
- **白底真凶**：不是任何 View 的 background，而是系统 `com.vivo.widget.hover.HoverEffect#addHoverTargets(List, View, Scene, int, int, int)` 给 `TabHost` + `TabView` 注册的**悬浮白卡**，由系统绘制
  - 1.0.25 起 hook 该方法，parent 是 `android.R.id.tabhost` 时不注册
- 次级白板：`tab_container`、`bottom_bg`、`tab_container_line`（按宿主资源名清，`getIdentifier(name,"id","com.bbk.appstore")` 可解析）

### 4.6 原子笔记 `com.android.notes`
- 底栏：`com.android.notes.widget.navigation.CustomNavigationView` + `NavigationItemView`
- 入口 `com.android.notes.Notes`，页 id `side_view`，选中态读 `getCurTabIndex()`
- 用户最新反馈：笔记已正常

---

## 5. 关键机制说明

### 5.1 取景（backdrop）
- `BitmapBackdropManager.capture()`：按玻璃位置算出屏幕上的一条矩形（默认高度 84dp，下采样 0.30），把 root 子树 `draw()` 进 Bitmap，硬件层再走 PixelCopy 合成
- 空白帧处理：`isNearlyUniform()`（92% 同色视为空白）→ 丢帧，保留上一帧
- 失焦冻结：`onWindowFocusChanged(false)` → `freezeBackdrop()`，避免把窗口压暗的灰抓进玻璃
- 回前台：`thawBackdrop()` → `rebindBackdropSource()` + `refreshBackdropSoon()`（1.0.24 起不再清空最后一帧）

### 5.2 图标
- 现在：从宿主每个页签的 icon 叶子 View 抓像素 → 归一化成 alpha 遮罩 → 按内容外接框缩放到固定占位（86%）→ 染成纯黑 → 交给 Compose 绘制
- 采样：48ms，且带“状态指纹”（drawable 身份/level/state/bounds/缩放），静止时不产生任何位图
- **这不是系统原生图标**，是重绘；用户明确希望“沿用系统自带图标”

### 5.3 安装闸门（1.0.27）
`installLater()` 里对同一 Activity 做 500ms 去重。原因：`VBottomNavigationView.onLayout` 会被高频回调，之前每次都会新建适配器 + 玻璃视图，表现成底栏不停重建、卡顿、动画乱。

### 5.4 设置通道
- 该环境 `ContentProvider`（`com.mian.glas.prefs`）报 `Unknown authority`，`RemotePreferences` 不可靠
- 现方案：模块侧 `PrefsBridge` 发显式广播 → 宿主侧 `HostSettingsBridge` 接收并写本地缓存 → `TargetAppHookSettingsReader` 读取
- 日志里能看到 `settings revision=... width=...dp bottom=...dp blur=...dp iconScale=... text=...sp hidden=...` 与 `settings delivered via broadcast`

### 5.5 可见性同步
- 绝不能用“原底栏 alpha / 位置”判断宿主是否隐藏（那是模块自己改的，会自伤）
- 用复合信号：`bar.getVisibility()`、`isShown()`、`bar/parent` 的 `translationY`、行容器可见性
- 相册额外用“被全屏同级视图盖住”；层级变化时用 `OnHierarchyChangeListener` 立刻重算（1.0.19）

---

## 6. 踩过的坑（按复用价值排序）

1. **不能用模块自己改过的属性判断宿主状态**。用 alpha==0 / 位置判断“宿主已隐藏”，结果是模块把自己判成隐藏，所有底栏消失（1.0.5–1.0.7 反复）。
2. **商店白底不在 View 树里**。系统 HoverEffect 悬浮卡由 framework 绘制，清背景/清 alpha/按 id 隐藏全部无效，只能拦注册。
3. **资源名可能被混淆**。早期对商店 `getIdentifier("bottom_bg","id",pkg)` 返回 0，导致所有按名字清白板的代码空转；后来用宿主 `activity.getResources()` + 正确包名才解析到（`bottom_bg=0x7f090362`、`tab_container_line=0x7f091048`）。
4. **`onLayout` 风暴**。宿主底栏每次布局都回调安装，不设闸门就每几毫秒重建一次玻璃视图。
5. **搬移原生底栏会打断解析**。1.0.21 把底栏移进玻璃容器后，`resolveBar()` 在 decor 里再也找不到它 → `no tabs resolved` → 底栏消失。若要做原生直通，必须保留 `cachedBar` 引用并让解析短路返回它。
6. **图标抓取的三重陷阱**：克隆 `AnimatedVectorDrawable` 的 ConstantState 在动画启动前是空路径；按 intrinsic 尺寸硬铺正方形会破坏宿主缩放；整格 `item.draw()` 会把 label 文字一起烘进位图（出现“多一个很小文字”）。
7. **ContentProvider / RemotePreferences 在该环境不可用**，设置只能走广播桥。
8. **相册的“让位”不能靠轮询**。宿主把底栏平移/隐藏的时机很早，靠 800ms 轮询一定滞后；要挂层级变化和 preDraw。
9. **切后台清空底图 = 回来先白一块**。保留最后一帧直到新帧到达。
10. **不要在模块里弹 toast**（用户明确反感），日志统一走“导出到 /sdcard/vlass.log”。

---

## 7. 还没解决的问题（按用户优先级）

> **1.0.29 已针对下面 7.1–7.4 全部动手，见本节末尾的“1.0.29 处理方式”。**
> 7.5（联系人 3 个页签）日志里已经是 `tabs=3`，7.6（图标着色开关）仍未做。


### 7.1 图标不是系统原生
- 现状：重绘的纯黑遮罩，形状/大小已统一，但仍是“模块画的”
- 用户诉求：**沿用系统自带图标**，且保留动画
- 可选路线：
  - A. 原生底栏直通：把原生底栏搬进玻璃宿主（1.0.21 失败过，失败点是解析，不是搬移本身）
  - B. 玻璃垫底：原生底栏留在原位只清背景，玻璃以 z 序垫在它后面，模块不再画图标
  - B 风险更低（不移动任何 View），但要把玻璃从“decor 悬浮层”改成“底栏同级、位于其下”
- 未做

### 7.2 时钟底栏形态
- 已做：清 `navigation_fake_view`、固定页签文字、并入通用管线、安装闸门
- 未做：视觉上“和其它应用一模一样”还未验证；用户两次要求“重做”，当前只是代码路径统一
- 需要：一张时钟底栏截图才能判断差在形状、宽度、间距还是材质

### 7.3 应用商店白卡验证
- 1.0.25 已拦 `HoverEffect#addHoverTargets`，但用户尚未在装到该版本后反馈
- 若仍白：下一步在日志里打印 hook 是否命中（当前只有安装成功/失败一行），并在 `suspendNative` 等价逻辑里主动 `clearTargetsByParent(tabhost)`

### 7.4 久置发白
- 1.0.24 保留最后一帧，未验证
- 若仍白：说明空白帧判定把整页浅色内容也丢了，需要对 vivo 关闭 `preserveLastFrameOnBlank`，改为“只在失焦期间冻结”

### 7.5 联系人页签数量
- 用户认为应为 3 个；日志出现过 `tabs=3`，但未见确认

### 7.6 图标着色开关
- 用户希望“黑色系 ↔ 宿主原色”可切换；当前统一纯黑，开关未实现

---

### 7.7 1.0.29 的处理方式（接手时先读这段）

**7.1 白底（应用商店）**
- 根因确认：白卡由 framework 绘制，不属于任何 View 的 background。
- 1.0.28 只拦 `args[1]` 且要求 `id == android.R.id.tabhost`，漏了新版 `v_bottom_navigation`（parent 不是 TabHost），也漏了参数顺序变化的版本。
- 1.0.29：`hookAppStoreHover()` 改成扫多个 hover 类 + 方法名含 `HoverTarget`，判定交给 `shouldBlockHoverRegistration()`：
  目标是底栏类（TabHost/TabWidget/VBottomNavigationView/CustomNavigationView/GalleryBottomBar/NavigationBarFakeView，含向上两层的 parent）**或** 目标落在窗口底部 22% 且高度 ≤30% 屏高的扁容器里，就整次注册取消。
- 命中了多少次记在 `UniversalHookEntry.HOVER_BLOCKED`，日志里有 `appstore hover hook installed, methods=N classes=M` 一行，N=0 说明这个 ROM 的类名不在候选表里，需要补类名。

**7.2 时钟底栏**
- 根因：`activity_timer.xml` 里 `tabLayout` 是 `fill_parent` 宽、ConstraintLayout 直系子节点，整条横贯屏幕；而玻璃药丸只有 `4*76dp` 宽，左右两侧漏出宿主自己的行背景/分割线，看起来就和别人不是同一个东西。
- 1.0.29：新增 `clearFullWidthBottomBand(bar)`，把与底栏垂直重叠、宽度 ≥90% 屏宽、高度 ≤160dp 的兄弟/祖先层清背景/前景/图片/elevation/material。
- 仍待确认：如果真机上时钟的**药丸宽度/位置**和其它应用不同（而不是残留底板），需要看截图再调 `updateNavBounds`。

**7.3 闪动**
- 根因：vivo 宿主底栏 `onLayout` 回调极密，1.0.27 的 500ms 闸门只是把"每帧重建"降到"每 0.5s 重建"，**但每次都是完整 install**：
  新建 adapter → 每个页签 `rasterizeIcon()` 分配位图 → `applySettings` 让 Compose 重新 requestLayout。
  另外心跳每 6s 也会 `UniversalHostAdapter.create()` 造新适配器，位图缓存全丢，再抓一遍。
- 1.0.29：
  - `installLater()` 对 `vivo_*` 走 `resyncIfMounted()`：玻璃还在、宿主底栏引用还是同一个、页签已解析 → 只同步可见性/选中态/层级，**不碰 UI**；
  - `scheduleExactRetry()` 对 vivo 只排一次延后确认；
  - 图标改成矢量后，`VivoNavigatorAdapter` 对已覆盖的页签直接返回 `null` 位图，`recaptureIcons()` 也跳过 → 一个位图都不分配。

**7.4 久置发白**
- 根因（这是最关键的发现）：`liquidBackdropEnabled` 以前写成 `portBackdropReady || capturedBackdrop != null || …`。
  取景帧一旦丢失（挂后台久了、宿主重建内容视图、`rebindBackdropSource()` 把 `capturedBackdropState` 置 null），
  `isBlurEnabled` 变 false → `FloatingBottomBar` 的 `containerColor` 走到 `else -> surfaceContainer`——
  这个分支是**完全不透明**的，于是整条底栏变成一块纯白板。
- 1.0.29：材质恒开（`liquidBackdropEnabled = true`）。没像素时退化成 0.4 透明的磨砂亚克力，有像素照常折射，
  丢帧不会造成"白板跳变"。同时 `rebindBackdropSource()` 不再清空最后一帧（与 1.0.24 同一原则）。

**7.6 图标（本次重构）**
- 新文件 `VivoTabIcons.kt`：`vivoTabIconKind(app, label)` 单点决定"接不接得住"，`drawVivoTabIcon()` 负责画。
- 统一 24dp 网格、内容限制在 ±9（75% 占位）、未选中 1.85dp 描边、选中 2.0dp + 实心。
- 覆盖：相册（照片/相册/探索）、时钟（闹钟/世界时钟/计时器/秒表）、文件管理（最近/文件/云盘）、
  电话与联系人（电话/联系人）、应用商店（推荐/游戏/应用/管理/我的）、笔记（笔记/待办/文件夹/我的）+ 通用（首页/消息/购物车/设置）。
- 覆盖不到的 label 自动落回宿主位图 → 不会出现空白图标。

## 8. 调试手册

### 8.1 拿日志
模块主界面有“导出日志”，写到 `/sdcard/vlass.log`。关键行：
- `xxx: bar=<类名>` / `xxx: tabs=N`：底栏解析结果
- `xxx: no tabs resolved, falling back to declared labels`：页签没解析出来（多半是底栏没找到或没 measure）
- `settings revision=... delivered via broadcast`：设置通道是否生效
- `audit ...` / `audit topmost@x,y = ...`：底栏附近视图审计

### 8.2 编译与发布
```
push → GitHub Actions（.github/workflows/build.yml）
     → 只装 platform-tools / build-tools;37.0.0 / ndk;29.0.14206865 / cmake;4.1.2
     → assembleRelease → 上传 Release asset vlass-x.y.z.apk
```
注意事项：
- `android-actions/setup-android@v3` 在该 runner 上 sdkmanager 会失败，别用
- `sdkmanager "platforms;android-37"` 报 `Failed to find package`，是已验证死路
- 版本号规则：每次改动 `versionCode +1`、`versionName` 递增，workflow 里的 asset 名同步改

### 8.3 解包宿主 APK
```
java -jar apktool.jar d -s -f -o out app.apk     # -s 只解资源，快
```
应用商店、时钟的真实布局都是这样确认的（第 4 节）。

---

## 9. 验收清单（改完照着测）

- [ ] 六个应用底栏都能显示，不消失
- [ ] 相册：打开大图瞬间底栏消失；长按进编辑二级界面同样让位；退出后恢复
- [ ] 时钟：4 个页签文字为 闹钟/世界时钟/计时器/秒表；形态与文件管理/联系人一致；无灰底
- [ ] 联系人：3 个页签
- [ ] 应用商店：底栏位置无白卡/白条；页签数与宿主一致
- [ ] 原子笔记：无白底遮挡
- [ ] 图标：大小一致、颜色一致、切换动画完整无卡顿
- [ ] 切后台久置再回来：底栏不出现白块，按压特效正常
- [ ] 下拉通知栏再收起：底栏不变灰

---

## 10. 待确认的疑问

1. 用户所处框架形态（root + LSPosed，还是 LSPatch/嵌入式）未确认，这决定广播桥是否长期可靠。
2. 应用商店在用户机上到底显示的是 `v_bottom_navigation`（新版悬浮栏）还是 `tabs`（旧版 TabWidget）——两条都在布局里，需真机确认。
3. 时钟“和其它应用一模一样”的具体差异点（宽度？高度？圆角？图标间距？），需要截图。
4. 用户对“图标”的最终期望：纯黑统一，还是跟随宿主原色（当前者，但希望可切换）。

---

## 11. 建议的下一步（按性价比）

1. 先验证 1.0.25–1.0.28 四版的商店白卡、时钟重建、久置发白是否真的解决（这三项都有明确机制解释）。
2. 图标走“玻璃垫底”路线（不移动原生底栏，只清背景 + z 序下沉），一次性拿到系统原生图标与动画。
3. 时钟在“玻璃垫底”落地后自然与其它应用同构，不需要再单独写一套。
4. 补一个 `HoverEffect` 命中计数进日志，避免下次再靠猜。

---

## 12. 目录

- 工程：`/home/user/Doubao/chats/38437495041223938/vlass`
- 旧自研备份：`/home/user/Doubao/chats/38437495041223938/vlass-old`
- 上游参考：`ref/glass/LiquidGlass-main`、`ref/vivo/LiquidVivo-codex-liquidvivo-open-source`
- 参考 APK：`ref/相册.apk`、`ref/时钟.apk`；宿主 APK 在会话附件目录（应用商店/原子笔记/文件管理/电话与联系人）
- 交付产物：`/home/user/Doubao/chats/38453804956819202/vlass-*.apk`
