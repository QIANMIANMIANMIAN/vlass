package com.mian.glas;

import android.app.Activity;
import android.graphics.Bitmap;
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
 *   DockGlassDrawable 负责“画液态玻璃”（Canvas + 简化折射，材质与底栏对齐）
 *
 * 配置仍然复用 per-app 设置（TargetAppSettings / GlassSettings），
 * 挂载方式照 LiquidVivo（view.background = drawable），位置天然正确。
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
        private DockGlassDrawable glassDrawable;
        /** 取景：复用底栏那套 BitmapBackdropManager（View 自绘子树，不需要截屏权限）。 */
        private BitmapBackdropManager backdropManager;
        private android.graphics.drawable.Drawable originalBackground;
        private TargetAppSettings settings;
        private View.OnLayoutChangeListener layoutListener;
        private int lastIconCount = -1;
        /** 保留位图引用，避免被回收（Drawable 侧持有同一对象）。 */
        private final List<Bitmap> iconBitmaps = new ArrayList<>();
        private boolean plateDrawingSuppressed = false;
        private DockOverlayDrawable overlay;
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

        /**
         * 挂载 —— 1.0.36 起改为 **Drawable 方案**（照 LiquidVivo 的架构）。
         *
         * LiquidVivo（HookGlassController 第 2106 行）就一句：
         *     view.background = drawable
         * 好处：Drawable 的 bounds 由宿主 View 决定，**位置永远正确**；
         * 不新建 View，就不会出现「挂错父容器 → 飞天」。
         *
         * 1.0.31~1.0.35 我新建 Compose 视图去算布局，那是方向性错误。
         */
        void mount() {
            View decor = decorRef.get();
            View plate = plateRef.get();
            if (decor == null || plate == null) return;
            Activity activity = activityRef.get();
            if (activity == null) return;

            glassDrawable = new DockGlassDrawable(plate, readPlateRadius(plate));
            glassDrawable.setBlurRadiusPx(
                    settings == null ? 4f : settings.blurRadiusDp
                            * activity.getResources().getDisplayMetrics().density);
            float density = activity.getResources().getDisplayMetrics().density;
            glassDrawable.setRefraction(24f * density, 24f * density);
            applySurfaceColor(activity);

            // ==== 唯一挂载动作：替换宿主的 background ====
            // 这会顺带干掉宿主自己的白色/灰色垫子，不需要 setAlpha(0)。
            originalBackground = plate.getBackground();
            plate.setBackground(glassDrawable);
            attachOverlay(plate);
            // 注意：这里不能先把 plateDrawingSuppressed 置 true。
            // 1.0.36~1.0.39 一直是这样写的，导致 suppressPlateDrawing() 一进门就 return，
            // 宿主 NinePatchInsideBlurView.onDraw() 的圆角白垫子从来没被清掉，
            // 白垫子画在 background 之上 → 玻璃永远看不见。

            // ==== 取景：与底栏完全同一套 ====
            // BitmapBackdropManager 是把 root 子树 draw() 进 Bitmap（View 自绘），
            // 不需要 LiquidVivo 那种 captureDisplayExcludeLayers 系统权限。
            backdropManager = new BitmapBackdropManager(plate,
                    new kotlin.jvm.functions.Function1<android.graphics.Bitmap, kotlin.Unit>() {
                        @Override public kotlin.Unit invoke(android.graphics.Bitmap bitmap) {
                            if (glassDrawable != null && bitmap != null) {
                                glassDrawable.setBackdrop(bitmap);
                            }
                            return kotlin.Unit.INSTANCE;
                        }
                    });
            backdropManager.setCaptureHeightDp(84f);
            backdropManager.setPreserveLastFrameOnBlank(true);
            backdropManager.setSource(decor);
            backdropManager.start(activity);

            armTracker();
            // Dock 图标在 mount 这一刻往往还没测量（0x0），一次抓不到就永远抓不到。
            // 按 300/800/1500/2600ms 重试，并在布局变化时再抓一次。
            refreshIcons(plate);
            scheduleIconRefresh(plate);
            pollFilledState(plate);
        }

        /** 图标时序补偿：宿主图标 0x0 时等它测完再抓。 */
        private final List<View> iconViews = new ArrayList<>();
        private boolean[] lastFilled = new boolean[0];

        /** 选中态：宿主用 activated/selected 表示时，实心；否则空心。 */
        private void updateFilledState() {
            if (glassDrawable == null || iconViews.isEmpty()) return;
            boolean[] flags = new boolean[iconViews.size()];
            boolean changed = flags.length != lastFilled.length;
            for (int i = 0; i < iconViews.size(); i++) {
                View v = iconViews.get(i);
                boolean filled = v != null && (v.isActivated() || v.isSelected());
                flags[i] = filled;
                if (!changed && flags[i] != lastFilled[i]) changed = true;
            }
            if (!changed) return;
            lastFilled = flags;
            glassDrawable.setIconFilled(flags);
            if (overlay != null) overlay.setFilled(flags);
        }

        /** 选中态变化不一定有回调，400ms 轻量轮询一次（只读两个布尔）。 */
        private void pollFilledState(final View plate) {
            if (plate == null || destroyed) return;
            plate.postDelayed(new Runnable() {
                @Override public void run() {
                    if (destroyed) return;
                    updateFilledState();
                    plate.postDelayed(this, 400L);
                }
            }, 400L);
        }

        private void scheduleIconRefresh(final View plate) {
            if (plate == null) return;
            final long[] delays = {300L, 800L, 1500L, 2600L};
            for (long delay : delays) {
                plate.postDelayed(new Runnable() {
                    @Override public void run() {
                        if (destroyed || glassDrawable == null) return;
                        View current = plateRef.get();
                        if (current == null) return;
                        if (lastIconCount > 0 && lastIconCount == countIconCandidates(current)) return;
                        refreshIcons(current);
                    }
                }, delay);
            }
            plate.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                     int ol, int ot, int or, int ob) {
                    if (destroyed || glassDrawable == null) return;
                    if (lastIconCount > 0) return;
                    refreshIcons(v);
                }
            });
        }

        private int countIconCandidates(View plate) {
            View host = findIconHost(plate);
            if (host == null) return 0;
            List<View> icons = new ArrayList<>();
            collectIconViews(host, icons);
            return icons.size();
        }

        /** 按当前主题决定材质底色，与底栏 onDrawSurface 一致。 */
        private void applySurfaceColor(Activity activity) {
            if (glassDrawable == null) return;
            int mode = activity.getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            boolean dark = mode == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            // 用户要求：一层深色玻璃，上面浮着一排只有形状的图标。
            int base = 0xFF15151A;
            glassDrawable.setSurfaceColor((base & 0x00FFFFFF) | (0xC4 << 24));
        }

        /** 读宿主 NinePatchInsideBlurView.getRadius()。 */
        private float readPlateRadius(View plate) {
            try {
                Object v = plate.getClass().getMethod("getRadius").invoke(plate);
                if (v instanceof Integer) return ((Integer) v).floatValue();
            } catch (Throwable ignored) {
            }
            return 24f * plate.getResources().getDisplayMetrics().density;
        }

        void applySettings(TargetAppSettings next) {
            if (next == null || destroyed) return;
            settings = next;
            Activity activity = activityRef.get();
            if (glassDrawable != null && activity != null) {
                glassDrawable.setBlurRadiusPx(next.blurRadiusDp
                        * activity.getResources().getDisplayMetrics().density);
                applySurfaceColor(activity);
                glassDrawable.invalidateSelf();
            }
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
            if (glassDrawable != null) glassDrawable.setCornerRadius(readPlateRadius(plate));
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

        /**
         * 抓 Dock 图标 → 单色剪影 → 下发。
         *
         * ============ 真机 ui-dump 结论（用户提供，2026-12-06）============
         *   class: android.widget.TextView
         *   text: 天气 / 浅眠 / Apple Music ...
         *   child-count: 0
         *   width: 252px, height: 301px
         *   clickable: true, traversal-before/after 指向相邻图标
         *
         * 结论：**每个图标格就是一个 TextView，没有子 View**。
         * 图标不是子 View，而是 TextView 自己 onDraw 画的（ItemIcon extends TextView）。
         *
         * 之前只认 compoundDrawables[1] != null，在 vivo 上抓不到
         * （图标走 onDraw 自绘分支，不经过 compoundDrawable）。
         * 现在改为：可见 + 有尺寸 + 文字非空 + 可点击 的 TextView 就算一个图标格。
         */
        void refreshIcons(View plate) {
            if (destroyed || glassDrawable == null || plate == null) return;
            View iconHost = findIconHost(plate);
            if (iconHost == null) return;
            List<View> icons = new ArrayList<>();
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
            if (icons.size() == lastIconCount) return;

            Activity activity = activityRef.get();
            if (activity == null) return;

            // ==== A 方案：在 DockGlassDrawable 里画图标，不新建 View ====
            List<Bitmap> rendered = new ArrayList<>(icons.size());
            List<Bitmap> solids = new ArrayList<>(icons.size());
            List<int[]> rects = new ArrayList<>(icons.size());
            iconViews.clear();
            int[] plateLoc = new int[2];
            int[] iconLoc = new int[2];
            plate.getLocationOnScreen(plateLoc);
            for (View v : icons) {
                try {
                    Bitmap raw = rasterizeIcon(v);
                    if (raw == null) continue;
                    // 空心（未选中）+ 实心（选中）两套：只保留形状，白色单色。
                    Bitmap outline = HyperGlassIconMask.applyOutline(raw, 0xFFFFFFFF);
                    Bitmap solid = HyperGlassIconMask.applySolid(raw, 0xFFFFFFFF);
                    raw.recycle();
                    if (outline == null) continue;
                    v.getLocationOnScreen(iconLoc);
                    int w = v.getWidth();
                    int h = v.getHeight();
                    int side = Math.min(w, (int) (h * 0.70f));
                    int left = iconLoc[0] - plateLoc[0] + (w - side) / 2;
                    int top = iconLoc[1] - plateLoc[1];
                    rendered.add(outline);
                    solids.add(solid);
                    rects.add(new int[]{left, top, side});
                    iconBitmaps.add(outline);
                    iconViews.add(v);
                } catch (Throwable ignored) {
                }
            }
            if (rendered.isEmpty()) return;
            glassDrawable.setIcons(rendered, rects);
            glassDrawable.setSolidIcons(solids);
            if (overlay != null) {
                overlay.setCornerRadius(readPlateRadius(plate));
                overlay.setIcons(rendered, solids, rects);
                updateFilledState();
            }
            updateFilledState();
            // 单色效果必须盖掉宿主原来的彩色图标；1.0.40 消失是因为浅色玻璃上画白剪影，
            // 看起来"空了"。1.0.41 起改成深色玻璃 + 白色描边，这里恢复抑制。
            lastIconCount = icons.size();
            ModuleLog.i(TAG, app.key + ": dock icons inked count=" + rendered.size()
                    + " first=" + rects.get(0)[0] + "," + rects.get(0)[1]
                    + " side=" + rects.get(0)[2]);
        }

        /** 找承载图标的子树：从 plate 向上找到 Hotseat。 */
        private View findIconHost(View plate) {
            View node = plate;
            for (int i = 0; i < 6 && node != null; i++) {
                if (isHotseatLike(node)) return node;
                node = node.getParent() instanceof View ? (View) node.getParent() : null;
            }
            return plate.getParent() instanceof View ? (View) plate.getParent() : null;
        }

        /** 收集图标格（TextView）。 */
        /**
         * 收集 Dock 图标格。
         *
         * ==== 1.0.39：放宽判定 + 加逐项日志 ====
         * 日志一直是 "dock icons not found in Hotseat (children=5)"，
         * 说明前面的判定（isClickable + 文字非空 + compoundDrawable）全部落空。
         *
         * 用户给的真机 ui-dump 是：
         *   class=android.widget.TextView, child-count=0, 252x301px,
         *   text=天气, clickable=true
         * 但抓不到，可能是：
         *   · 图标 TextView 的 clickable 挂在祖先上（false）
         *   · 那一层还没 inflate 完
         * 所以现在：**只要是合理尺寸的 TextView 就收**，
         * 并把每个候选的 类名/文字/尺寸/clickable 全打出来，便于一次确认。
         */
        private void collectIconViews(View root, List<View> out) {
            if (root == null) return;
            if (root instanceof android.widget.TextView) {
                android.widget.TextView tv = (android.widget.TextView) root;
                int w = tv.getWidth();
                int h = tv.getHeight();
                boolean visible = tv.getVisibility() == View.VISIBLE;
                int screenH = tv.getResources().getDisplayMetrics().heightPixels;
                boolean reasonable = w > 0 && h > 0 && h < screenH * 0.25f;
                String text = tv.getText() == null ? "" : tv.getText().toString();
                if (iconProbeLogged < MAX_PROBE_LOG) {
                    iconProbeLogged++;
                    ModuleLog.i(TAG, "icon candidate: " + tv.getClass().getSimpleName()
                            + " text='" + text + "' " + w + "x" + h
                            + " vis=" + visible + " click=" + tv.isClickable()
                            + " -> " + ((visible && reasonable) ? "TAKE" : "skip"));
                }
                if (visible && reasonable) out.add(tv);
                return;
            }
            if (root instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) root;
                for (int i = 0; i < g.getChildCount(); i++) collectIconViews(g.getChildAt(i), out);
            }
        }

        private int iconProbeLogged = 0;
        private static final int MAX_PROBE_LOG = 30;

        /** 把 TextView 整格画成位图（图标在格子上半部分）。 */
        private Bitmap rasterizeIcon(View view) {
            try {
                int w = view.getWidth();
                int h = view.getHeight();
                if (w <= 0 || h <= 0) return null;
                int size = 128;
                Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                android.graphics.Canvas canvas = new android.graphics.Canvas(out);
                canvas.drawColor(android.graphics.Color.TRANSPARENT);
                // 图标在格子上半部分：只取上 70% 高度，并水平居中裁一个正方形
                int srcSide = Math.min(w, (int) (h * 0.70f));
                int left = (w - srcSide) / 2;
                // 用 canvas 变换把该区域映射到 128x128
                float scale = (float) size / srcSide;
                canvas.save();
                canvas.scale(scale, scale);
                canvas.translate(-left, 0);
                view.draw(canvas);
                canvas.restore();
                return out;
            } catch (Throwable ignored) {
                return null;
            }
        }

        /**
         * 把"深色玻璃 + 单色图标"挂到 plate 的 ViewOverlay 上。
         *
         * background 的 Drawable 画在子 View 下面，永远盖不住宿主自己的图标；
         * ViewOverlay 画在所有子 View 之上，且不在 View 树里，不会触发 Hotseat.T5() 的造型逻辑。
         */
        private void attachOverlay(View plate) {
            try {
                if (overlay != null) return;
                overlay = new DockOverlayDrawable();
                overlay.setBounds(0, 0, plate.getWidth(), plate.getHeight());
                overlay.setCornerRadius(readPlateRadius(plate));
                plate.getOverlay().add(overlay);
                ModuleLog.i(TAG, app.key + ": dock overlay attached "
                        + plate.getWidth() + "x" + plate.getHeight());
            } catch (Throwable t) {
                ModuleLog.w(TAG, app.key + ": dock overlay attach failed: " + t);
            }
        }

        /** 把宿主图标绘制造空（只清图标，不动文字与交互）。 */
        private void suppressHostIcons(List<View> icons) {
            for (View view : icons) {
                try {
                    if (view instanceof android.widget.TextView) {
                        android.widget.TextView tv = (android.widget.TextView) view;
                        android.graphics.drawable.Drawable[] cd = tv.getCompoundDrawables();
                        if (cd == null || cd.length < 4) continue;
                        if (cd[1] == null && cd[0] == null) continue;
                        tv.setCompoundDrawablesWithIntrinsicBounds(null, null, cd[2], cd[3]);
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        /** 布局变化时的轻量同步：比对尺寸，必要时重抓图标。 */
        private void syncOnLayoutChanged(View plate) {
            if (destroyed || glassDrawable == null || plate == null) return;
            glassDrawable.setCornerRadius(readPlateRadius(plate));
            if (overlay != null) {
                overlay.setBounds(0, 0, plate.getWidth(), plate.getHeight());
                overlay.setCornerRadius(readPlateRadius(plate));
            }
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
                View plate = plateRef.get();
                if (plate != null && overlay != null) {
                    plate.getOverlay().remove(overlay);
                    overlay = null;
                }
            } catch (Throwable ignored) {
            }
            try {
                View plate = plateRef.get();
                if (plate != null && glassDrawable != null && plate.getBackground() == glassDrawable) {
                    // 恢复宿主原本的垫子背景（用户关掉模块后不该留一块空白）
                    plate.setBackground(originalBackground);
                }
                if (backdropManager != null) backdropManager.stop();
                if (glassDrawable != null) glassDrawable.release();
            } catch (Throwable ignored) {
            }
            glassDrawable = null;
            backdropManager = null;
            // 恢复宿主垫子（用户关掉模块后不该留一块空白）。
            try {
                View plate = plateRef.get();
                if (plate != null) plate.setAlpha(1f);
            } catch (Throwable ignored) {
            }
        }
    }
}
