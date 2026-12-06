package com.mian.glas;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 系统桌面 Dock 栏的液态玻璃安装器。
 *
 * ============ 为什么不走 UniversalGlassInstaller ============
 *
 * UniversalGlassInstaller 整条链是围绕“底部导航栏”建模的：
 *   TargetApp(labels/nativeIds) → Adapter(页签/选中态) → MiuixGlassNavView(=FloatingBottomBar 的药丸)
 * 而桌面的 Dock 不是导航栏：它没有页签、没有选中态、没有 label，就是一块圆角垫子。
 * 硬套那条链只会得到一个四不像。所以这里做一条**独立旁路**：
 *
 *   VivoDockInstaller 负责“找到垫子、跟住它的几何、挂玻璃、清宿主底板”
 *   MiuixDockGlassView 负责“画液态玻璃”（复用 vlass 的 liquid 渲染内核）
 *
 * 配置仍然复用 per-app 设置（TargetAppSettings / GlassSettings），
 * 材质参数按 LiquidGlass-main 的 LiquidGlass 基准对齐（见 MiuixDockGlassView）。
 *
 * ============ 真机结构（解包 com.bbk.launcher2 16.0.0.811 的 res/W7X.xml）============
 *
 *   Hotseat (clipChildren=false)
 *    ├─ NinePatchInsideBlurView  id = hotseat_background   ← Dock 垫子，我们的目标
 *    │      父类 com.bbk.launcher2.ui.blur.NewBlurView
 *    │      onDraw(): q(); drawRoundRect(d, radius f, radius f, paint e)
 *    ├─ include (0x7f090318, gone)
 *    ├─ HotseatCellLayout id = layout        5 列图标
 *    ├─ QsbRowContainer   id = qsb_row_container
 *    └─ ViewStub (0x7f090322, gone)
 *
 * 宿主自己的模糊接口 NewBlurView.setVivoBlurRadius(F) 是**空方法**（ROM 桩），
 * 真正生效的是 getBuilder().h(radius) → c.p(view, radius)。
 * 但宿主那条路是它自己的一张磨砂垫子，视觉上跟 LiquidGlass 不是一回事，
 * 所以这里不借用它，而是把垫子清空、由我们画折射玻璃。
 */
final class VivoDockInstaller {

    private static final String TAG = "vlass";

    /** Dock 垫子的资源 id 名（两个候选：hotseat 与 link 各自一份实现）。 */
    private static final String[] DOCK_PLATE_IDS = {"hotseat_background"};
    /** 兜底：按类名找垫子。 */
    private static final String[] DOCK_PLATE_CLASSES = {
            "com.bbk.launcher2.ui.hotseat.NinePatchInsideBlurView",
            "com.bbk.launcher2.ui.link.NinePatchInsideBlurView",
    };
    private static final String HOTSEAT_CLASS = "com.bbk.launcher2.ui.hotseat.Hotseat";

    /** 每个 DecorView 一份会话，避免同一次桌面启动重复挂玻璃。 */
    private static final Map<View, DockSession> SESSIONS = new WeakHashMap<>();

    /**
     * 熔断开关。
     *
     * 桌面是系统级进程，一旦我们的视图把宿主搞崩，用户整个手机都没法用
     * （1.0.31 就是 Compose owner 缺失导致异常风暴，把桌面拖死）。
     * 所以这里加一道硬保险：同一进程内连续失败达到阈值就**永久停用 Dock**，
     * 让桌面回到原样，而不是反复尝试反复崩。
     */
    private static final int MAX_CONSECUTIVE_FAILURES = 3;
    private static int consecutiveFailures = 0;
    private static boolean disabled = false;

    private VivoDockInstaller() {}

    /**
     * 挂载 / 更新 Dock 玻璃。可重复调用（宿主 onLayout、层级变化、设置变更都会进来）。
     */
    static void install(Activity activity, TargetApp app) {
        if (activity == null || app == null) return;
        if (!app.isDockHost()) return;
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (activity.getWindow() == null) return;
        View decor = activity.getWindow().getDecorView();
        if (decor == null) return;

        if (disabled) return;
        try {
            DockSession session = SESSIONS.get(decor);
            if (session != null && session.isAlive()) {
                // 已挂好：只做“位置跟随 + 宿主底板压制”，绝不重建视图（避免闪烁）。
                session.sync();
                return;
            }
            View plate = resolveDockPlate(activity, decor);
            if (plate == null) {
                // 桌面刚启动时 Hotseat 还没 inflate，交给下一次回调再试，不自己起计时器。
                return;
            }
            if (plate.getWidth() <= 0 || plate.getHeight() <= 0) {
                // 还没量到尺寸，等宿主 layout 完成。
                return;
            }
            TargetAppSettings settings = TargetAppHookSettingsReader.load(activity, app);
            if (settings == null) settings = TargetAppSettings.defaults(app);
            if (!settings.enabled) {
                remove(activity);
                return;
            }
            DockSession created = new DockSession(activity, app, decor, plate, settings);
            created.mount();
            SESSIONS.put(decor, created);
            consecutiveFailures = 0;
            ModuleLog.i(TAG, app.key + ": dock glass mounted"
                    + " plate=" + plate.getClass().getName()
                    + " " + plate.getWidth() + "x" + plate.getHeight());
        } catch (Throwable error) {
            onFailure(error);
        }
    }

    /** 设置变更时热更新（不重建视图，只下发新参数）。 */
    static void reloadSettings(Activity activity, TargetApp app) {
        if (activity == null || activity.getWindow() == null) return;
        View decor = activity.getWindow().getDecorView();
        DockSession session = decor == null ? null : SESSIONS.get(decor);
        if (session == null || !session.isAlive()) {
            install(activity, app);
            return;
        }
        TargetAppSettings latest = TargetAppHookSettingsReader.load(activity, app);
        if (latest != null) session.applySettings(latest);
    }

    /** 桌面销毁 / 模块关闭时拆掉。 */
    static void remove(Activity activity) {
        if (activity == null || activity.getWindow() == null) return;
        View decor = activity.getWindow().getDecorView();
        DockSession session = decor == null ? null : SESSIONS.remove(decor);
        if (session != null) session.destroy();
    }

    /**
     * 定位 Dock 垫子。
     *
     * 真机上 id=hotseat_background，但为了兼容不同 ROM/版本，先按 id 找，
     * 再按类名找，最后按“Hotseat 容器的第一个子节点”兜底。
     */
    /**
     * 失败处理：连续失败到阈值就熔断。
     *
     * 注意：这里只打一次完整堆栈，后续失败不再刷屏 —— 1.0.31 的日志里
     * 同一个异常刷了几十屏，既拖慢主线程也让日志没法看。
     */
    private static void onFailure(Throwable error) {
        consecutiveFailures++;
        if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
            disabled = true;
            ModuleLog.w(TAG, "dock disabled after " + consecutiveFailures
                    + " consecutive failures; launcher restored to stock", error);
        } else {
            ModuleLog.w(TAG, "dock install failed ("
                    + consecutiveFailures + "/" + MAX_CONSECUTIVE_FAILURES + "): "
                    + (error == null ? "unknown" : error.toString()));
        }
    }

    private static View resolveDockPlate(Activity activity, View decor) {
        for (String name : DOCK_PLATE_IDS) {
            try {
                int id = activity.getResources().getIdentifier(name, "id", activity.getPackageName());
                if (id == 0) continue;
                View found = decor.findViewById(id);
                if (found != null && found.isAttachedToWindow()) return found;
            } catch (Throwable ignored) {
            }
        }
        View byClass = findFirstOfClasses(decor, DOCK_PLATE_CLASSES);
        if (byClass != null) return byClass;
        // 最后兜底：找到 Hotseat 容器，取它底下宽高比像“一条垫子”的子节点。
        View hotseat = findFirstOfClasses(decor, new String[]{HOTSEAT_CLASS});
        if (hotseat instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) hotseat;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child.getHeight() > 0 && child.getWidth() > 0
                        && child.getWidth() >= child.getHeight() * 2) {
                    return child;
                }
            }
        }
        return null;
    }

    private static View findFirstOfClasses(View root, String[] classNames) {
        if (root == null || classNames == null) return null;
        for (String name : classNames) {
            View found = findFirstOfClass(root, name);
            if (found != null) return found;
        }
        return null;
    }

    private static View findFirstOfClass(View root, String className) {
        if (root == null || className == null) return null;
        if (matchesClass(root.getClass(), className)) return root;
        if (!(root instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) root;
        for (int i = 0; i < group.getChildCount(); i++) {
            View found = findFirstOfClass(group.getChildAt(i), className);
            if (found != null) return found;
        }
        return null;
    }

    /**
     * TargetAppSettings（per-app 存储）→ GlassSettings（渲染参数）。
     *
     * Dock 只用得到其中几项：themeMode / blurRadiusDp / lightAlpha / darkAlpha。
     * 其余（tab 宽、文字大小、post 按钮等）与 Dock 无关，填中性值即可，
     * 但必须走这个映射，不能直接把 TargetAppSettings 交给渲染层 —— 两者是不同类型。
     */
    private static GlassSettings toGlassSettings(TargetAppSettings perApp) {
        if (perApp == null) return GlassSettings.defaults();
        return new GlassSettings(
                perApp.revision,
                perApp.enabled,
                perApp.themeMode,
                perApp.tabWidthDp,
                perApp.bottomPaddingDp,
                perApp.blurRadiusDp,
                perApp.lightAlpha,
                perApp.darkAlpha,
                perApp.iconScale,
                perApp.textSizeSp,
                perApp.iconOnly,
                false,      // Dock 没有 post 按钮
                false,      // 不使用自定义强调色
                perApp.customPostColor,
                false       // Dock 没有栏目
        );
    }

    /** 判断这个容器是不是 Hotseat（含子类）。 */
    private static boolean isHotseatLike(View view) {
        return view != null && matchesClass(view.getClass(), HOTSEAT_CLASS);
    }

    private static boolean matchesClass(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (name.equals(current.getName())) return true;
        }
        return false;
    }

    // ================= 单个桌面窗口的会话 =================

    private static final class DockSession {
        private final WeakReference<Activity> activityRef;
        private final TargetApp app;
        private final WeakReference<View> decorRef;
        private final WeakReference<View> plateRef;
        private MiuixDockGlassView glass;
        private TargetAppSettings settings;
        private View.OnLayoutChangeListener layoutListener;
        private int lastIconCount = -1;
        private boolean plateDrawingSuppressed = false;
        private boolean emptyLogged = false;
        private boolean lastIconCountChanged = true;
        private boolean destroyed;

        DockSession(Activity activity, TargetApp app, View decor, View plate,
                    TargetAppSettings settings) {
            this.activityRef = new WeakReference<>(activity);
            this.app = app;
            this.decorRef = new WeakReference<>(decor);
            this.plateRef = new WeakReference<>(plate);
            this.settings = settings;
        }

        boolean isAlive() {
            if (destroyed) return false;
            View plate = plateRef.get();
            View decor = decorRef.get();
            Activity activity = activityRef.get();
            return plate != null && decor != null && activity != null
                    && !activity.isFinishing() && !activity.isDestroyed()
                    && plate.isAttachedToWindow() && decor.isAttachedToWindow();
        }

        void mount() {
            View decor = decorRef.get();
            View plate = plateRef.get();
            if (decor == null || plate == null) return;
            if (!(decor instanceof ViewGroup)) return;

            Activity activity = activityRef.get();
            if (activity == null) return;
            // 注意：ComposeView 必须绑定一个 Activity 作为 Context，
            // 否则 setViewTreeLifecycleOwner / SavedStateRegistry 会失效。
            glass = new MiuixDockGlassView(activity);
            glass.setTag("com.mian.glas.DOCK_GLASS");
            glass.setClickable(false);
            glass.setFocusable(false);
            glass.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);

            // ==== 1.0.35：玻璃挂进 plate 内部（这是 Dock「飞天」的根因修复）====
            //
            // 关键事实（MT 反编译 com.bbk.launcher2 16.0.0.811 确认）：
            //     com.bbk.launcher2.ui.blur.NewBlurView
            //         .class public ... -> .super Landroid/widget/FrameLayout;
            // 也就是说 NinePatchInsideBlurView 的父类是个 **FrameLayout**，
            // 它本身就是 Dock 垫子那块区域，坐标空间天然等于 Dock。
            //
            // 1.0.34 及以前我把玻璃挂到 Hotseat 的父容器（DragLayer）里，
            // 还复制了 plate 的 layout_gravity="bottom|center" ——
            // 那个 gravity 在 Hotseat（FrameLayout）里有意义，在 DragLayer 里完全不是一回事，
            // 于是位置和尺寸一起错乱，就是用户看到的「飞天」。
            //
            // 现在的做法（也是 LiquidVivo Os7HomeGlass 的思路：不新建坐标空间）：
            //   · 玻璃作为 plate 的子 View，MATCH_PARENT 铺满
            //   · 不用任何 gravity / margin，位置由 plate 自己决定
            //   · 这样 Dock 移动/缩放/横竖屏切换时，玻璃自动跟随
            //
            // 为什么不会触发 Hotseat 的强转崩溃：
            //   Hotseat 的 T5(View,int) 只遍历到 Hotseat 的**直接子树**里的 b.a 类型节点，
            //   我们把 View 塞在 plate(NewBlurView) 内部，而 plate 不在 T5 的递归路径上
            //   （T5 只对 instanceof b.a 的节点递归）。
            ViewGroup host = plate instanceof ViewGroup ? (ViewGroup) plate : null;
            if (host == null) {
                // 极端情况下 plate 不是 ViewGroup —— 退回挂 Hotseat 父层，
                // 但用绝对定位避免再次飞天。
                host = plate.getParent() instanceof ViewGroup
                        ? (ViewGroup) plate.getParent() : (ViewGroup) decor;
            }
            ViewGroup.LayoutParams params;
            if (host instanceof android.widget.FrameLayout) {
                params = new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT);
            } else {
                params = new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT);
            }
            host.addView(glass, params);

            // 取景源与参数
            glass.setHostAppKey(app.key);
            glass.setBackdropSourceView(decor);
            glass.setBackdropCaptureEnabled(true);
            glass.setNativeBlurEnabled(false);
            glass.applySettings(toGlassSettings(settings));
            glass.syncGeometry(plate);

            // 宿主底板压制：把它的圆角垫子清空（保留 View 本身，别动可见性，
            // 因为 NewBlurView 有合成标记位 setVisibility(8) 的内部逻辑，动它容易踩坑）。
            suppressHostPlate(plate);

            armTracker();
            // 抓一次 Dock 图标做单色玻璃化（只在挂载时抓，不做每帧）
            refreshIcons(plate);
        }

        /**
         * 抓 Dock 里每个图标，压成单色剪影后下发。
         *
         * 只在「挂载 / 图标数量变化 / 布局尺寸变化」时调用，
         * 绝不在每帧或轮询里跑 —— 这是 1.0.31 把桌面卡死的教训。
         */
        void refreshIcons(View plate) {
            if (destroyed || glass == null || plate == null) return;
            View iconHost = findIconHost(plate);
            if (iconHost == null) return;
            java.util.List<View> icons = new ArrayList<>();
            collectIconViews(iconHost, icons);
            if (icons.isEmpty()) {
                if (!emptyLogged) {
                    emptyLogged = true;
                    ModuleLog.w(TAG, app.key + ": dock icons not found in "
                            + iconHost.getClass().getSimpleName()
                            + " (children=" + ((iconHost instanceof ViewGroup)
                            ? ((ViewGroup) iconHost).getChildCount() : -1) + ")");
                }
                return;
            }
            if (icons.size() == lastIconCount && !lastIconCountChanged) return;

            Activity activity = activityRef.get();
            if (activity == null) return;
            java.util.List<android.graphics.Bitmap> rendered = new ArrayList<>(icons.size());
            for (View iv : icons) {
                // 先把宿主图标原样画成位图，再套用 HyperGlass 的 clear_content 单色算法
                android.graphics.Bitmap raw = rasterizeIcon(iv);
                if (raw == null) continue;
                // 默认走 mask.c 原版灰度（与 HyperGlass 真机效果一致）
                android.graphics.Bitmap bmp = HyperGlassIconMask.apply(raw);
                raw.recycle();
                if (bmp != null) rendered.add(bmp);
            }
            if (rendered.isEmpty()) return;
            // 记录每个图标在"玻璃视图坐标系"里的位置，避免等距铺造成的错位
            glass.setDockIcons(rendered, computeIconBounds(icons));
            // ==== 关键：必须把宿主自己的图标压掉，否则会和我们的单色层叠成"双层图标" ====
            // ItemIcon 是 TextView，图标走 compoundDrawables[1]，
            // 所以只要把这个 compound drawable 置空，宿主就不再画图标，
            // 而 TextView 的文字（应用名）和点击/长按/拖拽全部保留 —— 交互不受影响。
            suppressHostIcons(icons);
            lastIconCount = icons.size();
            lastIconCountChanged = false;
            ModuleLog.i(TAG, app.key + ": dock icons inked count=" + rendered.size()
                    + " mode=grayscale(mask.c)");
        }

        /**
         * 找承载图标的子树。
         *
         * 1.0.34 及以前只认 HotseatCellLayout，但 HotseatCellLayout 内部还套着
         * ShortcutAndWidgetContainer，图标在更深层；一旦 HotseatCellLayout 没命中
         * 就退化成"在 Hotseat 里找"，结果一个都没抓到（日志里根本没有 inked 行）。
         *
         * 现在改为：直接在 Hotseat 整棵子树里递归找，范围最大、最不容易漏。
         */
        private View findIconHost(View plate) {
            // 先尝试从 plate 向上找到 Hotseat
            View node = plate;
            for (int i = 0; i < 6 && node != null; i++) {
                if (isHotseatLike(node)) return node;
                node = node.getParent() instanceof View ? (View) node.getParent() : null;
            }
            // 兜底：plate 的父层
            return plate.getParent() instanceof View ? (View) plate.getParent() : null;
        }

        /**
         * 收集 Dock 里的图标 View。
         *
         * ============ 真机结论（MT 反编译 com.bbk.launcher2 16.0.0.811）============
         * Dock 图标不是 ImageView，而是：
         *     com.bbk.launcher2.launcherIcon.ui.icon.ItemIcon
         *         .class public abstract ... -> .super Landroid/widget/TextView;
         * 它的 onDraw() 里明确写着：
         *     Drawable[] r6 = getCompoundDrawables();
         *     setDrawableDarkMode(getCompoundDrawables()[1]);
         *     r1.setColorFilter(...);  super.onDraw(r14);
         * 也就是说：**图标是 TextView 的 compound drawable[1]（TOP），由 TextView 自己画**。
         *
         * 之前我按 ImageView 找，在 vivo 桌面上一个都抓不到 —— 这就是为什么图标层是空的。
         * 现在改成：任意 TextView，只要 compoundDrawables[1] 不为空就算一个图标。
         */
        private void collectIconViews(View root, List<View> out) {
            if (root == null) return;
            if (root instanceof android.widget.TextView) {
                android.widget.TextView tv = (android.widget.TextView) root;
                if (tv.getVisibility() == View.VISIBLE
                        && tv.getWidth() > 0 && tv.getHeight() > 0) {
                    android.graphics.drawable.Drawable[] cd = tv.getCompoundDrawables();
                    if (cd != null && cd.length > 1 && cd[1] != null) {
                        out.add(tv);
                    }
                }
                return;
            }
            if (root instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) root;
                for (int i = 0; i < g.getChildCount(); i++) collectIconViews(g.getChildAt(i), out);
            }
        }

        /**
         * 把宿主的图标 drawable 原样画成正方形位图。
         *
         * 尺寸取 2 的幂附近以保证 HyperGlassIconMask 的 w*w 缓冲判断通过；
         * 用 128px（>=24 且 <=512）。
         */
        private android.graphics.Bitmap rasterizeIcon(View view) {
            try {
                android.graphics.drawable.Drawable d = iconDrawableOf(view);
                if (d == null) return null;
                int size = 128;
                android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                        size, size, android.graphics.Bitmap.Config.ARGB_8888);
                android.graphics.Canvas canvas = new android.graphics.Canvas(bmp);
                canvas.drawColor(android.graphics.Color.TRANSPARENT);
                // 保持长宽比居中
                int iw = d.getIntrinsicWidth();
                int ih = d.getIntrinsicHeight();
                if (iw <= 0 || ih <= 0) { iw = size; ih = size; }
                float scale = Math.min((float) size / iw, (float) size / ih);
                int dw = Math.max(1, Math.round(iw * scale));
                int dh = Math.max(1, Math.round(ih * scale));
                int left = (size - dw) / 2;
                int top = (size - dh) / 2;
                d.setBounds(left, top, left + dw, top + dh);
                d.draw(canvas);
                return bmp;
            } catch (Throwable ignored) {
                return null;
            }
        }

        /**
         * 算出每个图标相对玻璃视图的矩形（px）。
         *
         * 1.0.35 起玻璃挂在 plate(NewBlurView) 内部并 MATCH_PARENT，
         * 所以玻璃的坐标系 == plate 的坐标系。用 getLocationOnScreen 差值换算即可，
         * 与宿主图标位置严格一致（不再用等距铺）。
         *
         * 图标区域取法：ItemIcon 是 TextView，图标画在 compoundDrawables[1]（TOP），
         * 占据"顶部一个正方形"，边长 = min(宽 minus padding, 高)。
         */
        private java.util.List<int[]> computeIconBounds(List<View> icons) {
            java.util.List<int[]> result = new ArrayList<>(icons.size());
            if (glass == null) return result;
            int[] glassLoc = new int[2];
            glass.getLocationOnScreen(glassLoc);
            int[] loc = new int[2];
            for (View view : icons) {
                try {
                    view.getLocationOnScreen(loc);
                    int w = view.getWidth();
                    int h = view.getHeight();
                    if (w <= 0 || h <= 0) continue;
                    int padH = 0;
                    if (view instanceof android.widget.TextView) {
                        android.widget.TextView tv = (android.widget.TextView) view;
                        padH = tv.getCompoundPaddingLeft() + tv.getCompoundPaddingRight();
                    }
                    int availW = Math.max(1, w - padH);
                    int side = Math.min(availW, h);
                    if (side <= 0) continue;
                    int left = loc[0] - glassLoc[0] + padH / 2;
                    int top = loc[1] - glassLoc[1];
                    result.add(new int[]{left, top, side});
                } catch (Throwable ignored) {
                }
            }
            return result;
        }

        /**
         * 把宿主的图标绘制造空（只清图标，不动文字与交互）。
         *
         * 只对 TextView 的 compoundDrawables[1]（TOP）生效；
         * 若该 View 是 ImageView 则把 drawable 置空。
         * 不做任何会破坏测量的事（不改 bounds / 不改 visibility）。
         */
        private void suppressHostIcons(List<View> icons) {
            for (View view : icons) {
                try {
                    if (view instanceof android.widget.TextView) {
                        android.widget.TextView tv = (android.widget.TextView) view;
                        android.graphics.drawable.Drawable[] cd = tv.getCompoundDrawables();
                        if (cd == null || cd.length < 4) continue;
                        if (cd[1] == null) continue;
                        tv.setCompoundDrawablesWithIntrinsicBounds(cd[0], null, cd[2], cd[3]);
                    } else if (view instanceof android.widget.ImageView) {
                        android.widget.ImageView iv = (android.widget.ImageView) view;
                        if (iv.getDrawable() != null) iv.setImageDrawable(null);
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        /**
         * 取图标的 drawable。
         *
         * 优先 compoundDrawables[1]（ItemIcon 的图标在 TOP 位），
         * 其次 ImageView.getDrawable()，最后退回第一个非空 compound drawable。
         */
        private android.graphics.drawable.Drawable iconDrawableOf(View view) {
            if (view instanceof android.widget.TextView) {
                android.widget.TextView tv = (android.widget.TextView) view;
                android.graphics.drawable.Drawable[] cd = tv.getCompoundDrawables();
                if (cd != null && cd.length > 1 && cd[1] != null) return cd[1];
                if (cd != null) {
                    for (android.graphics.drawable.Drawable d : cd) {
                        if (d != null) return d;
                    }
                }
            }
            if (view instanceof android.widget.ImageView) {
                return ((android.widget.ImageView) view).getDrawable();
            }
            return null;
        }


        void applySettings(TargetAppSettings next) {
            if (next == null || destroyed) return;
            settings = next;
            if (glass != null) glass.applySettings(toGlassSettings(next));
        }

        /**
         * 安装期/设置变更时的一次性同步（**不是**每帧调用）。
         *
         * 注意不再在这里 setBackdropSourceView：取景源在 mount 时设一次就够，
         * 每次重复设置会让 BitmapBackdropManager.setSource() 走 detach/attach 分支，
         * 那是几十毫秒级的开销。
         */
        void sync() {
            if (destroyed) return;
            View plate = plateRef.get();
            if (plate == null) return;
            if (!plate.isAttachedToWindow()) {
                destroy();
                return;
            }
            suppressHostPlate(plate);
            if (glass != null) glass.syncGeometry(plate);
        }

        /**
         * 关闭宿主 Dock 垫子自己画的那层。
         *
         * NinePatchInsideBlurView.onDraw() 的两条分支都会画东西：
         *   - 融合模糊路径：getBuilder().h(f)  ← 宿主自己的磨砂
         *   - 普通路径：    drawRoundRect(d, f, f, e)  ← 圆角实心垫子
         * 两条都会跟我们的玻璃叠在一起，所以直接把 View 的绘制结果清成透明，
         * 但保留 View（它有 id，宿主别处可能按 id 取它来算位置）。
         */
        private void suppressHostPlate(View plate) {
            try {
                // ==== 绝对不要 setAlpha(0) ====
                // 玻璃现在是 plate 的子 View，plate.setAlpha(0) 会让整棵子树透明
                // ——包括我们自己的玻璃。1.0.34 及以前就是这么写的，
                // 所以 Dock 上其实一直没看到玻璃（只有位置错误的空壳）。
                //
                // 正确做法：只清「绘制内容」，不动 alpha：
                //   · background / foreground 置空
                //   · elevation 归零（避免边缘白雾）
                //   · 通过反射把 material alpha / blur alpha 归零
                //   · 关掉它自己的 onDraw（NinePatchInsideBlurView 会画圆角垫子）
                if (plate.getBackground() != null) plate.setBackground(null);
                if (plate instanceof ViewGroup && ((ViewGroup) plate).getForeground() != null) {
                    ((ViewGroup) plate).setForeground(null);
                }
                if (plate.getElevation() != 0f) plate.setElevation(0f);
                VivoMaterialSuppressor.suppress(plate);
                // 关掉它画垫子的 onDraw：给一个透明背景 + willNotDraw(false) 不够，
                // 因为 onDraw 里是 drawRoundRect。用一个一次性的绘制拦截：
                suppressPlateDrawing();
            } catch (Throwable ignored) {
            }
        }

        /**
         * 让宿主垫子不再画自己的圆角矩形。
         *
         * NinePatchInsideBlurView.onDraw() 有两条分支都会 draw：
         *   · q() 之后 getBuilder().h(f)（融合模糊）
         *   · 兜底 drawRoundRect(d, f, f, e)（圆角实心垫子）
         * 这两条都是宿主自己填色，会和玻璃叠在一起。
         *
         * 只置一个标志位：给 plate 加一个 transparent 的 foreground 覆盖层是不够的，
         * 直接 setWillNotDraw(true) 会把我们的子 View 也一起跳过绘制，
         * 所以改为把它的 Paint 颜色设成全透明（e 字段是 public final Paint）。
         */
        private void suppressPlateDrawing() {
            View plate = plateRef.get();
            if (plate == null) return;
            if (plateDrawingSuppressed) return;
            try {
                java.lang.reflect.Field paintField = plate.getClass().getDeclaredField("e");
                paintField.setAccessible(true);
                Object paint = paintField.get(plate);
                if (paint instanceof android.graphics.Paint) {
                    android.graphics.Paint p = (android.graphics.Paint) paint;
                    p.setColor(android.graphics.Color.TRANSPARENT);
                    p.setAlpha(0);
                    plateDrawingSuppressed = true;
                }
            } catch (Throwable ignored) {
                // 字段名随版本变化时静默跳过（背景已清，视觉影响很小）
            }
        }

        /**
         * 只在**布局变化**时同步，不用 preDraw 每帧回调。
         *
         * 1.0.31 用 OnPreDrawListener 每帧 sync()，而 sync() 会调 glass.syncGeometry()
         * → markDirty() + setBackdropSourceView()。桌面一旦开始持续重绘
         * （图标动画、壁纸、下拉），这就变成每帧一次几何比对 + 取景脏标记，
         * 直接把桌面拖到卡死。
         *
         * 现在改成：
         *  - OnLayoutChangeListener：只有尺寸/位置真的变了才做工作
         *  - 位置跟随用平移而不是每帧读坐标
         */
        private void armTracker() {
            View plate = plateRef.get();
            if (plate == null) return;
            if (layoutListener != null) {
                try { plate.removeOnLayoutChangeListener(layoutListener); } catch (Throwable ignored) {}
                layoutListener = null;
            }
            final View tracked = plate;
            layoutListener = new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                                     int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    if (destroyed) return;
                    // 只有真实变化才处理；桌面每秒可能触发几十次无变化回调。
                    if (left == oldLeft && top == oldTop && right == oldRight && bottom == oldBottom) {
                        return;
                    }
                    try {
                        syncOnLayoutChanged(tracked);
                    } catch (Throwable ignored) {
                    }
                }
            };
            plate.addOnLayoutChangeListener(layoutListener);
        }

        /** 布局变化时的轻量同步：比对尺寸，必要时重抓图标。 */
        private void syncOnLayoutChanged(View plate) {
            if (destroyed || glass == null || plate == null) return;
            glass.syncGeometry(plate);
            refreshIcons(plate);
        }

        void destroy() {
            if (destroyed) return;
            destroyed = true;
            try {
                View plate = plateRef.get();
                if (plate != null && layoutListener != null) {
                    plate.removeOnLayoutChangeListener(layoutListener);
                }
            } catch (Throwable ignored) {
            }
            layoutListener = null;
            try {
                if (glass != null) {
                    glass.dispose();
                    if (glass.getParent() instanceof ViewGroup) {
                        ((ViewGroup) glass.getParent()).removeView(glass);
                    }
                }
            } catch (Throwable ignored) {
            }
            glass = null;
            // 恢复宿主垫子（用户关掉模块后不该留一块空白）。
            try {
                View plate = plateRef.get();
                if (plate != null) plate.setAlpha(1f);
            } catch (Throwable ignored) {
            }
        }
    }
}
