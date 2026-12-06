package com.mian.glas;

import android.app.Activity;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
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
    /** Dock 图标容器的类名，用来确认几何是否已经稳定。 */
    private static final String HOTSEAT_CELL_LAYOUT = "com.bbk.launcher2.ui.hotseat.HotseatCellLayout";
    private static final String HOTSEAT_CLASS = "com.bbk.launcher2.ui.hotseat.Hotseat";

    /** 每个 DecorView 一份会话，避免同一次桌面启动重复挂玻璃。 */
    private static final Map<View, DockSession> SESSIONS = new WeakHashMap<>();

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
            ModuleLog.i(TAG, app.key + ": dock glass mounted"
                    + " plate=" + plate.getClass().getName()
                    + " " + plate.getWidth() + "x" + plate.getHeight());
        } catch (Throwable error) {
            ModuleLog.w(TAG, app.key + ": dock install failed", error);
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
        private ViewTreeObserver.OnPreDrawListener tracker;
        private ViewTreeObserver trackedObserver;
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

            // ==== 为什么不挂进 Hotseat ====
            // Hotseat 里有一个 T5(View, int) 的递归方法：它会遍历自己所有子孙，
            // 对每个节点做强制类型转换 b.a：
            //     b.a item = (b.a) group.getChildAt(i);   // 不加 instanceof 保护
            // 我们往里塞一个普通 View（MiuixDockGlassView）就会触发
            // ClassCastException，直接把桌面崩掉。
            // 所以玻璃挂到 Hotseat 的**父容器**里，与 Hotseat 同级：
            //  - 不影响 Hotseat 的子节点遍历；
            //  - 仍然跟着桌面页一起平移/裁剪（和 Hotseat 同一个坐标空间）；
            //  - 不挂 decor，避免盖住图标或吃掉触摸。
            ViewGroup hotseatParent = plate.getParent() != null
                    && plate.getParent() instanceof ViewGroup
                    ? (ViewGroup) plate.getParent() : null;
            ViewGroup host;
            if (hotseatParent != null && isHotseatLike(hotseatParent)) {
                // plate 的父亲已经是 Hotseat → 再往上一层
                host = hotseatParent.getParent() instanceof ViewGroup
                        ? (ViewGroup) hotseatParent.getParent() : hotseatParent;
            } else if (hotseatParent != null) {
                // plate 直接挂在 Hotseat 的父层（结构差异），照常使用
                host = hotseatParent;
            } else {
                host = (ViewGroup) decor;
            }
            ViewGroup.LayoutParams plateParams = plate.getLayoutParams();
            ViewGroup.LayoutParams params;
            if (plateParams instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams margins = new ViewGroup.MarginLayoutParams(
                        plateParams.width, plateParams.height);
                margins.setMargins(
                        ((ViewGroup.MarginLayoutParams) plateParams).leftMargin,
                        ((ViewGroup.MarginLayoutParams) plateParams).topMargin,
                        ((ViewGroup.MarginLayoutParams) plateParams).rightMargin,
                        ((ViewGroup.MarginLayoutParams) plateParams).bottomMargin);
                params = margins;
            } else {
                params = new ViewGroup.LayoutParams(plateParams.width, plateParams.height);
            }
            // 复制垫子的 layout_gravity（Hotseat 是 FrameLayout 子类）。
            if (params instanceof android.widget.FrameLayout.LayoutParams
                    && plateParams instanceof android.widget.FrameLayout.LayoutParams) {
                ((android.widget.FrameLayout.LayoutParams) params).gravity =
                        ((android.widget.FrameLayout.LayoutParams) plateParams).gravity;
            }
            // 插在“包含 Dock 垫子的那个子树”之后，保证盖在垫子之上、图标之下。
            int anchorIndex = host.indexOfChild(hotseatParent != null ? hotseatParent : plate);
            if (anchorIndex < 0) anchorIndex = host.getChildCount() - 1;
            host.addView(glass, Math.max(0, anchorIndex + 1), params);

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
        }

        void applySettings(TargetAppSettings next) {
            if (next == null || destroyed) return;
            settings = next;
            if (glass != null) glass.applySettings(toGlassSettings(next));
        }

        /** 每帧之前：跟随垫子的几何 + 持续压制宿主底板。 */
        void sync() {
            if (destroyed) return;
            View plate = plateRef.get();
            if (plate == null) return;
            if (!plate.isAttachedToWindow()) {
                destroy();
                return;
            }
            suppressHostPlate(plate);
            if (glass != null) {
                glass.syncGeometry(plate);
                glass.setBackdropSourceView(decorRef.get());
            }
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
                if (plate.getAlpha() != 0f) plate.setAlpha(0f);
                if (plate.getBackground() != null) plate.setBackground(null);
                VivoMaterialSuppressor.suppress(plate);
            } catch (Throwable ignored) {
            }
        }

        /** 用 preDraw 跟帧：桌面滑动/拖拽时垫子会动，玻璃必须跟着。 */
        private void armTracker() {
            View plate = plateRef.get();
            View decor = decorRef.get();
            if (plate == null || decor == null) return;
            final ViewTreeObserver observer = decor.getViewTreeObserver();
            if (!observer.isAlive()) return;
            if (trackedObserver == observer && tracker != null) return;
            trackedObserver = observer;
            tracker = new ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    if (destroyed) return true;
                    try {
                        sync();
                    } catch (Throwable ignored) {
                    }
                    return true;
                }
            };
            observer.addOnPreDrawListener(tracker);
        }

        void destroy() {
            if (destroyed) return;
            destroyed = true;
            try {
                if (tracker != null && trackedObserver != null && trackedObserver.isAlive()) {
                    trackedObserver.removeOnPreDrawListener(tracker);
                }
            } catch (Throwable ignored) {
            }
            tracker = null;
            trackedObserver = null;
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
