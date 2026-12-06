package com.mian.glas;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OriginOS 官方应用的底栏桥接。
 *
 * 与 LiquidGlass 其它宿主一样：只认已验证的视图类，不猜导航容器。
 * 底栏类名来自 OriginOS 5/6 实际 APK 的视图树：
 *  - 相册    com.android.gallery3d.vivo.main.base.GalleryBottomBar
 *  - 时钟/文件/电话  com.originui.widget.navigation.VBottomNavigationView
 *  - 应用商店 android.widget.TabWidget
 *  - i 音乐  id=bottom_tab_layout_outer
 *  - 笔记    com.android.notes.widget.navigation.CustomNavigationView
 */
final class VivoNavigatorAdapter extends UniversalHostAdapter {

    private static final String VIVO_NAV = "com.originui.widget.navigation.VBottomNavigationView";
    private static final String VIVO_GALLERY_BAR = "com.android.gallery3d.vivo.main.base.GalleryBottomBar";
    private static final String VIVO_NOTES_NAV = "com.android.notes.widget.navigation.CustomNavigationView";
    private static final String ANDROID_TAB_WIDGET = "android.widget.TabWidget";

    private static final String TAG = "vlass";
    private boolean retryArmed;
    private int lastLoggedCount = -1;
    private View cachedBar;
    private List<View> tabs = new ArrayList<>();
    private List<View> allTabs = new ArrayList<>();
    private String[] labels;
    private Bitmap[] icons;
    private Bitmap[] cachedIcons;

    VivoNavigatorAdapter(Activity activity, TargetApp app, TargetAppSettings settings) {
        super(activity, app, settings);
        cachedBar = resolveBar();
        ModuleLog.i(TAG, app.key + ": bar=" + (cachedBar == null ? "null" : cachedBar.getClass().getName())
                + " id=" + (cachedBar == null ? "?" : idName(cachedBar)));
        if (cachedBar == null) armRetry();
        refresh();
    }

    /** 底栏的资源 id 名，用来一眼确认到底绑到了哪条栏（v_bottom_navigation / tabLayout / …）。 */
    private String idName(View view) {
        if (view == null) return "?";
        int id = view.getId();
        if (id == android.R.id.tabhost) return "android:tabhost";
        if (id == android.R.id.tabs) return "android:tabs";
        try {
            return activity.getResources().getResourceEntryName(id);
        } catch (Throwable ignored) {
            return Integer.toHexString(id);
        }
    }

    private String barClass() {
        switch (app.key) {
            case "vivo_gallery": return VIVO_GALLERY_BAR;
            case "vivo_clock":
            case "vivo_file_manager":
            case "vivo_contacts": return VIVO_NAV;
            case "vivo_app_store": return ANDROID_TAB_WIDGET;
            case "vivo_notes": return VIVO_NOTES_NAV;
            default: return null;
        }
    }

    private View resolveBar() {
        View found = null;
        switch (app.key) {
            case "vivo_gallery":
                found = findExactClass(VIVO_GALLERY_BAR);
                break;
            case "vivo_clock":
            case "vivo_file_manager":
            case "vivo_contacts":
                // 时钟不再走任何专用分支：和文件管理、联系人用完全同一条解析/渲染管线，
                // 保证三个应用的玻璃底栏是同一个东西。
                found = findExactClass(VIVO_NAV);
                break;
            case "vivo_app_store":
                // ==== 真实结构（解包 com.bbk.appstore 10.6.39.5 的 res/-kJ.xml = home_page_root_view 确认）====
                //
                //   RelativeLayout (id 0x7f090838)
                //     ├─ FrameLayout (android.R.id.content 占位)
                //     ├─ 若干 ViewStub / include（都在 tab_container 之上）
                //     ├─ ImageView  bottom_bg        (0x7f090362)  visibility=gone
                //     ├─ FrameLayout tab_container   (0x7f091047)  layout_alignParentBottom=true
                //     │    ├─ VDivider tab_container_line (0x7f091048) visibility=gone
                //     │    └─ TabWidget (android.R.id.tabs)      ← 旧版底栏，容器里唯一子节点
                //     ├─ View (0x7f09042c) 高 0dp 的点击占位
                //     └─ ViewStub v_bottom_navigation_stub (0x7f091255) → inflatedId v_bottom_navigation
                //          layout=res/_CS.xml，内容就是 VBottomNavigationView
                //          （wrap_content × 70dp，marginBottom 30dp，app:vIsCardStyle=true）
                //
                // 也就是说：真正显示在底部的是 v_bottom_navigation 那条浮起的白卡片，
                // TabWidget 装在 tab_container 里、被白卡片整个盖住了。
                // 之前一直绑到 TabWidget（日志 bar=android.widget.TabWidget、tabs=2），
                // 于是玻璃贴在一条看不见的栏上，白卡片留在原地 = 用户看到的“白底”+“底栏不对”。
                //
                // 现在的顺序：先认 v_bottom_navigation；只要它 attached 就优先用它，
                // 只有它确实不存在（老版本商店）才退回 TabWidget。
                found = preferVisibleNav(findId("v_bottom_navigation"));
                if (found == null) found = tabHostWidget();
                if (found == null) found = barFromTabItems("com.bbk.appstore.ui.tab.TabView");
                if (found == null) found = lowestOfClass(ANDROID_TAB_WIDGET);
                break;
            case "vivo_notes":
                found = barFromTabItems("com.android.notes.widget.navigation.NavigationItemView");
                if (found == null) found = findExactClass(VIVO_NOTES_NAV);
                if (found == null) found = findId("navigation");
                break;
            case "vivo_music":
                found = findId("bottom_tab_layout_outer");
                break;
            default:
                break;
        }
        if (found == null) {
            // OriginOS 部分版本把底栏换成通用容器，按 id 兜底一次。
            found = findId("bottom_tab_layout_outer", "bottom_navigation", "bottom_tab_layout");
        }
        return found;
    }

    /**
     * OriginOS 的底栏通常在首次 onResume 之后才挂到窗口上。安装器第一次拿不到根视图时，
     * 这里挂一个一次性的 preDraw 监听：底栏一出现就重新触发安装，避免"模块生效但没有界面"。
     */
    private void armRetry() {
        if (retryArmed) return;
        final View decor = decor();
        if (decor == null) return;
        retryArmed = true;
        ViewTreeObserver observer = decor.getViewTreeObserver();
        observer.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            private int attempts = 0;
            private boolean done;
            private ViewTreeObserver attachedTo;

            private void detach() {
                if (done) return;
                done = true;
                // decor 重新 attach 时 ViewTreeObserver 会被换掉，只从捕获的那个 observer 上移除
                // 是无效的，监听会一直活到进程结束（日志里那个 388 帧就是这么来的）。
                ViewTreeObserver live = attachedTo != null && attachedTo.isAlive()
                        ? attachedTo : decor.getViewTreeObserver();
                if (live.isAlive()) live.removeOnPreDrawListener(this);
                retryArmed = false;
            }

            @Override public boolean onPreDraw() {
                attempts++;
                attachedTo = decor.getViewTreeObserver();
                boolean ready = resolveBar() != null;
                boolean mounted = UniversalGlassInstaller.isMounted(activity);
                if (ready && mounted) { detach(); return true; }
                if (!ready && attempts < 240) return true;
                detach();
                if (ready) {
                    ModuleLog.i(TAG, app.key + ": bottom bar appeared after " + attempts + " frames, reinstalling");
                    decor.post(new Runnable() {
                        @Override public void run() {
                            try {
                                UniversalGlassInstaller.install(activity, app);
                            } catch (Throwable error) {
                                ModuleLog.e(TAG, app.key + ": reinstall failed", error);
                            }
                        }
                    });
                } else {
                    ModuleLog.w(TAG, app.key + ": bottom bar not found in " + attempts + " frames");
                }
                return true;
            }
        });
    }

    /**
     * 底栏候选筛选：attached 就认为可用，不再要求 width>0。
     *
     * 为什么去掉 width>0：v_bottom_navigation 由 ViewStub 展开，inflate 后要等一次 layout 才有宽度。
     * 旧代码在这里判 width==0 就退回 TabWidget，于是模块在“底栏刚展开还没量到宽度”的那一帧
     * 就永久绑到了错误的 TabWidget 上（后续 cachedBar 一直有效，再也不会重新选）。
     * 现在只要求 attachedToWindow + visibility 不是 GONE；宽度问题交给后面的重试和 tickFrame。
     */
    private static View preferVisibleNav(View candidate) {
        if (candidate == null) return null;
        if (!candidate.isAttachedToWindow()) return null;
        if (candidate.getVisibility() == View.GONE) return null;
        return candidate;
    }

    /** 以页签项的真实实例反推底栏容器，避免抓到顶部栏目条或错误层级的同名控件。 */
    private View barFromTabItems(String itemClass) {
        View decor = decor();
        if (decor == null) return null;
        List<View> all = new ArrayList<>(256);
        walk(decor, all);
        Map<View, List<View>> groups = new LinkedHashMap<>();
        int[] location = new int[2];
        for (View view : all) {
            if (!matchesClass(view.getClass(), itemClass)) continue;
            if (!view.isAttachedToWindow() || !view.isShown()) continue;
            View parent = view.getParent() instanceof View ? (View) view.getParent() : null;
            if (parent == null) continue;
            List<View> group = groups.get(parent);
            if (group == null) {
                group = new ArrayList<>();
                groups.put(parent, group);
            }
            group.add(view);
        }
        View best = null;
        int bestTop = Integer.MIN_VALUE;
        int bestCount = 0;
        for (Map.Entry<View, List<View>> entry : groups.entrySet()) {
            int count = entry.getValue().size();
            if (count < 2) continue;
            entry.getKey().getLocationOnScreen(location);
            if (count > bestCount || (count == bestCount && location[1] > bestTop)) {
                bestCount = count;
                bestTop = location[1];
                best = entry.getKey();
            }
        }
        return best;
    }

    /** 应用商店/Gallery 等用 TabHost 承载底栏，直接问宿主要 tabWidget，最可靠。 */
    private View tabHostWidget() {
        View decor = decor();
        if (decor == null) return null;
        View host = decor.findViewById(android.R.id.tabhost);
        if (host instanceof android.widget.TabHost) {
            android.widget.TabWidget widget = ((android.widget.TabHost) host).getTabWidget();
            if (widget != null && widget.isAttachedToWindow()) return widget;
        }
        return null;
    }

    /** 同名控件可能有多个（应用商店顶部栏目条也是 TabWidget），取屏幕上最靠下的那个。 */
    private View lowestOfClass(String className) {
        View decor = decor();
        if (decor == null) return null;
        List<View> all = new ArrayList<>(256);
        walk(decor, all);
        int[] location = new int[2];
        View best = null;
        int bestTop = Integer.MIN_VALUE;
        for (View view : all) {
            if (!className.equals(view.getClass().getName())) continue;
            if (!view.isAttachedToWindow() || view.getVisibility() != View.VISIBLE) continue;
            if (view.getWidth() <= 0 || view.getHeight() <= 0) continue;
            view.getLocationOnScreen(location);
            if (location[1] > bestTop) {
                bestTop = location[1];
                best = view;
            }
        }
        return best;
    }

    private View navigation() {
        if (cachedBar == null || !cachedBar.isAttachedToWindow()) {
            View resolved = resolveBar();
            if (resolved != null) cachedBar = resolved;
            return cachedBar;
        }
        // ==== 允许“换绑到更优的底栏” ====
        // 商店的 ViewStub 是异步展开的：进首页时 v_bottom_navigation 可能还没 inflate，
        // 此时只能先绑 TabWidget。等它展开后必须能切过去，否则会一直贴在错误的栏上
        // （旧代码只有 cachedBar 失效才会重新 resolve，所以一旦绑错就是永久的）。
        // 只在“当前绑的不是首选目标、而首选目标现在可用了”时才换，避免来回抖动。
        View preferred = preferredBar();
        if (preferred != null && preferred != cachedBar) {
            ModuleLog.i(TAG, app.key + ": rebind bar " + cachedBar.getClass().getName()
                    + " -> " + preferred.getClass().getName());
            cachedBar = preferred;
            // 换了底层栏，页签列表必须重算，否则会沿用旧栏的页签对象。
            tabs.clear();
            allTabs.clear();
            icons = null;
            cachedIcons = null;
            labels = null;
            lastLoggedCount = -1;
            lastIconSignature = Long.MIN_VALUE;
            refresh();
        }
        return cachedBar;
    }

    /** 当前宿主“最应该被模块接管”的那条栏；null 表示没有更优选择。 */
    /**
     * 当前宿主“最应该被模块接管”的那条栏；null 表示没有更优选择。
     *
     * ============ 1.0.32：改成按几何找，不再依赖 id ============
     *
     * 真机日志（1.0.31）证明按 id 找不到：
     *     vivo_app_store: bar=android.widget.TabWidget id=android:tabs
     *     vivo_app_store: tabs=2
     * 从头到尾一次都没变成 v_bottom_navigation。
     *
     * 原因是那条栏由 ViewStub 展开，模块 resolve 的时刻它还不存在；
     * 而模块一旦缓存了 TabWidget 就再也不会重新选（旧 preferredBar 也依赖同一个 id）。
     *
     * home_page_root_view 的真实结构（res/-kJ.xml）：
     *   • tab_container  (alignParentBottom)  里面装 TabWidget ← 我们误绑的这条
     *   • v_bottom_navigation (alignParentBottom, 由 ViewStub 展开，vIsCardStyle=true)
     *     ↑ 它贴在同样的底部，且绘制在 TabWidget 之上，所以"用户看到的底栏"是它
     *
     * 所以改成：**扫描 decor 里所有贴在底部、可见、且宽度接近半屏以上的栏**，
     * 取最靠底/最靠上的那个（绘制顺序靠后 = 更靠近用户）。
     * 这样不管 ViewStub 何时展开都能找到，也不再依赖混淆后的 id 名。
     */
    private View preferredBar() {
        if (!"vivo_app_store".equals(app.key)) return null;
        View decor = decor();
        if (decor == null) return null;
        View best = findBottomBarByGeometry(decor);
        if (best == null) return null;
        if (best == cachedBar) return null;
        // 必须已经量到尺寸，否则会在一展开就换、自己抖动。
        if (best.getWidth() <= 0 || best.getHeight() <= 0) return null;
        return best;
    }

    /**
     * 按几何找"真正的底部栏"：贴在屏幕底部、可见、宽度≥半屏、高度≤180dp 的容器。
     * 多个命中时取屏幕 Y 最大（最靠下）的那个；同一 Y 取绘制顺序更靠后的（更上层）。
     */
    private View findBottomBarByGeometry(View decor) {
        List<View> all = new ArrayList<>(512);
        walk(decor, all);
        int screenHeight = activity.getResources().getDisplayMetrics().heightPixels;
        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        int minHeight = Math.round(dp(48f));
        int maxHeight = Math.round(dp(180f));
        int[] location = new int[2];
        View best = null;
        int bestTop = Integer.MIN_VALUE;
        for (View view : all) {
            if (view == decor) continue;
            if (!(view instanceof ViewGroup)) continue;
            if (!view.isAttachedToWindow() || !view.isShown()) continue;
            if (view.getVisibility() != View.VISIBLE) continue;
            int w = view.getWidth();
            int h = view.getHeight();
            if (w < screenWidth * 0.5f) continue;
            if (h < minHeight || h > maxHeight) continue;
            String name = view.getClass().getName();
            // ==== 1.0.36：只认 VBottomNavigationView 家族 ====
            // 真机日志暴露了上一版的问题：
            //     vivo_app_store: rebind bar android.widget.TabWidget -> android.widget.FrameLayout
            // 几何兜底把包裹用的 FrameLayout 也算了进来，于是绑到了错误的 View。
            // 现在收紧到只认类名，不再用 id/几何做兜底。
            // ==== 1.0.39：商店按真机 AUDIT 日志改判 ====
            // 审计证明：tab_container(1260x252) 里装着 TabWidget(1260x189)，
            // 两者底对齐，差 63px。用户看到的"白底"就是那 63px 露出的页面底色(#FFF8F8F8)。
            // 所以玻璃必须按 **tab_container** 的尺寸铺（252），而不是 TabWidget（189）。
            String idName = entryNameOf(view);
            boolean navLike = name.endsWith("VBottomNavigationView")
                    || name.endsWith("VBottomNavigationShadow")
                    || "tab_container".equals(idName);
            if (!navLike) continue;
            view.getLocationOnScreen(location);
            int top = location[1];
            // 必须贴在屏幕底部（下缘在屏幕下 1/4 内）
            if (top + h < screenHeight * 0.75f) continue;
            if (top > bestTop) {
                bestTop = top;
                best = view;
            }
        }
        return best;
    }

    private String entryNameOf(View view) {
        if (view == null || view.getId() == View.NO_ID) return "";
        try {
            return activity.getResources().getResourceEntryName(view.getId());
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 当前是否已经有可用的底栏 + 页签解析结果（用于决定要不要重装）。 */
    boolean isBound() {
        return cachedBar != null && cachedBar.isAttachedToWindow() && !tabs.isEmpty();
    }

    private void refresh() {
        View decorView = decor();
        if (decorView != null) attachHierarchyListener(decorView);
        View bar = navigation();
        List<View> found = collectTabs(bar);
        if (found.size() >= 2 && found.size() <= 6) {
            allTabs = found;
        } else if (allTabs.isEmpty()) {
            allTabs = found;
        }

        suppressHostChrome(bar);
        int hidden = settings == null ? 0 : settings.hiddenMask;
        List<View> shown = new ArrayList<>();
        for (int i = 0; i < allTabs.size(); i++) {
            if ((hidden & (1 << i)) != 0) continue;
            shown.add(allTabs.get(i));
        }
        tabs = shown;

        if (tabs.isEmpty()) {
            // 底栏已经找到但还没完成 measure（启动那几帧），先沿用上一轮结果，
            // 不要立刻退回静态文案，否则图标会闪成合成图。
            boolean barMeasured = bar != null && bar.isAttachedToWindow()
                    && bar.getWidth() > 0 && bar.getHeight() > 0;
            if (!barMeasured && labels != null) return;
            labels = app.visibleLabels(settings);
            icons = new Bitmap[0];
            if (lastLoggedCount != 0) {
                lastLoggedCount = 0;
                ModuleLog.w(TAG, app.key + ": no tabs resolved, falling back to declared labels");
            }
            return;
        }
        if (lastLoggedCount != tabs.size()) {
            lastLoggedCount = tabs.size();
            ModuleLog.i(TAG, app.key + ": tabs=" + tabs.size());
        }

        String[] resolvedLabels = new String[tabs.size()];
        Bitmap[] resolvedIcons = new Bitmap[tabs.size()];
        for (int i = 0; i < tabs.size(); i++) {
            View item = tabs.get(i);
            String label = textOf(item);
            if (label == null || label.trim().isEmpty()) {
                label = i < app.labels.length ? app.labels[i] : "";
            }
            resolvedLabels[i] = label;
            Bitmap cached = cachedIcons != null && i < cachedIcons.length ? cachedIcons[i] : null;
            Bitmap raster = cached;
            if (raster == null) {
                raster = rasterizeIcon(item);
            }
            resolvedIcons[i] = raster;
        }
        if (resolvedIcons.length > 0 && (cachedIcons == null || cachedIcons.length != resolvedIcons.length)) {
            cachedIcons = resolvedIcons.clone();
        } else if (cachedIcons != null) {
            for (int i = 0; i < resolvedIcons.length && i < cachedIcons.length; i++) {
                if (cachedIcons[i] == null && resolvedIcons[i] != null) cachedIcons[i] = resolvedIcons[i];
            }
        }
        // 有些宿主给每个页签挂同一个 contentDescription（例如都叫"首页"），
        // 这时用应用自己的栏目名兜底，避免四个图标都长成"首页"。
        if (resolvedLabels.length > 1) {
            boolean allSame = true;
            for (int i = 1; i < resolvedLabels.length; i++) {
                if (!resolvedLabels[i].equals(resolvedLabels[0])) { allSame = false; break; }
            }
            if (allSame && app.labels.length >= resolvedLabels.length) {
                System.arraycopy(app.labels, 0, resolvedLabels, 0, resolvedLabels.length);
            }
        }
        if ("vivo_clock".equals(app.key) && app.labels.length >= resolvedLabels.length) {
            // 时钟四个页签的 contentDescription 全是"首页"，按它取只会得到四个一样的文字。
            // 这一栏直接按应用自己的栏目名对齐，顺序与底栏一致。
            System.arraycopy(app.labels, 0, resolvedLabels, 0, resolvedLabels.length);
        }
        if (nativePassthrough || keepsHostBarVisible()) {
            String[] blanks = new String[resolvedLabels.length];
            java.util.Arrays.fill(blanks, "");
            labels = blanks;
            Bitmap[] empty = new Bitmap[resolvedLabels.length];
            for (int i = 0; i < empty.length; i++) {
                empty[i] = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
            }
            icons = empty;
            cachedIcons = empty.clone();
            return;
        }
        labels = resolvedLabels;
        icons = resolvedIcons;
    }

    private MiuixGlassNavView boundNav;
    private long lastTickAt;
    private int lastVisibilitySignature = Integer.MIN_VALUE;
    private int lastIconSelected = Integer.MIN_VALUE;
    private boolean iconBusyLast;
    private boolean lastFullscreen;

    void bindNav(MiuixGlassNavView nav) {
        boundNav = nav;
        if (icons != null && icons.length > 0) nav.setNavigationIconBitmaps(icons);
        if (!audited && ("vivo_app_store".equals(app.key) || "vivo_gallery".equals(app.key))) {
            audited = true;
            final VivoNavigatorAdapter self = this;
            nav.postDelayed(new Runnable() {
                @Override public void run() {
                    try { self.auditBottomStrip(); } catch (Throwable ignored) {}
                }
            }, 1200L);
        }
    }

    private boolean audited;
    private long lastIconSignature = Long.MIN_VALUE;
    private String lastBackdropSource;
    private boolean nativePassthrough;

    /** 原生底栏被搬进玻璃宿主里：图标、文字、动画全部用系统自己的，模块不再自己画。 */
    public void setNativePassthrough(boolean enabled) { nativePassthrough = enabled; }

    public boolean isNativePassthrough() { return nativePassthrough; }

    public View hostBar() { return cachedBar; }

    /** 商店：宿主底栏保持可见，原生图标透过玻璃显示，模块不再自己画图标。 */
    public boolean keepsHostBarVisible() { return "vivo_app_store".equals(app.key); }
    private ViewGroup hierarchyHost;
    private final ViewGroup.OnHierarchyChangeListener hierarchyListener =
            new ViewGroup.OnHierarchyChangeListener() {
                @Override public void onChildViewAdded(View parent, View child) {
                    forceTick();
                }

                @Override public void onChildViewRemoved(View parent, View child) {
                    forceTick();
                }
            };

    /** 有视图被加上/移除（相册打开大图、长按进编辑），立刻重算一次，不等下一个采样周期。 */
    private void forceTick() {
        lastTickAt = 0L;
        tickFrame();
    }

    private void attachHierarchyListener(View decor) {
        if (!(decor instanceof ViewGroup) || decor == hierarchyHost) return;
        if (hierarchyHost != null) hierarchyHost.setOnHierarchyChangeListener(null);
        hierarchyHost = (ViewGroup) decor;
        hierarchyHost.setOnHierarchyChangeListener(hierarchyListener);
    }

    /** 图标是否正处在动画/按压中——这时必须连续重采样，"抓一帧就冻住"就是从这来的。 */
    private boolean iconsBusy() {
        for (View item : tabs) {
            if (item == null) continue;
            if (item.isPressed() || item.getAnimation() != null) return true;
            if (hasBusyChild(item)) return true;
        }
        return false;
    }

    private static boolean hasBusyChild(View view) {
        if (!(view instanceof ViewGroup)) return false;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.isPressed() || child.getAnimation() != null) return true;
            if (child instanceof ViewGroup && hasBusyChild(child)) return true;
        }
        return false;
    }

    /**
     * 连续采样：动画跑的时候每帧都重抓，玻璃上的图标才会跟着动。
     * 只要有一格抓不到（宿主还没把 drawable 摆好），就整批不发布，
     * 避免"只截到一帧"的空窗。
     */
    private void recaptureIcons() {
        if (tabs.isEmpty()) return;
        Bitmap[] next = new Bitmap[tabs.size()];
        for (int i = 0; i < tabs.size(); i++) {
            Bitmap bitmap = rasterizeIcon(tabs.get(i));
            if (bitmap == null && icons != null && i < icons.length) bitmap = icons[i];
            if (bitmap == null) return; // 不发布残缺帧
            next[i] = bitmap;
        }
        icons = next;
        cachedIcons = next.clone();
        if (boundNav != null) boundNav.setNavigationIconBitmaps(next);
    }

    /**
     * 每帧轻量巡检：
     *  - 宿主自己把底栏设成 GONE（相册打开大图就是这样）时立刻同步隐藏，不再等 800ms 轮询；
     *  - 图标在按压/动画中时按 ~80ms 重采样，动画放完再抓最后一帧，不会停在中途。
     */
    /** 图标当前状态的指纹：drawable 身份/状态/bounds/缩放。没变就不用重抓。 */
    private long iconSignature() {
        long hash = 17L;
        for (View item : tabs) {
            if (item == null) continue;
            hash = hash * 31 + System.identityHashCode(item);
            hash = hash * 31 + Float.floatToIntBits(item.getScaleX());
            hash = hash * 31 + Float.floatToIntBits(item.getScaleY());
            hash = hash * 31 + Float.floatToIntBits(item.getTranslationY());
            View leaf = iconContainer(item);
            if (leaf == null) continue;
            hash = hash * 31 + leaf.getWidth() * 31L + leaf.getHeight();
            if (leaf instanceof ImageView) {
                Drawable drawable = ((ImageView) leaf).getDrawable();
                hash = hash * 31 + System.identityHashCode(drawable);
                if (drawable != null) {
                    hash = hash * 31 + drawable.getLevel();
                    hash = hash * 31 + java.util.Arrays.hashCode(drawable.getState());
                    hash = hash * 31 + drawable.getBounds().hashCode();
                }
            }
        }
        return hash;
    }

    private void tickFrame() {
        View bar = cachedBar;
        if (bar == null || !bar.isAttachedToWindow()) return;
        // 宿主的可见性信号不止 visibility：相册会平移/隐藏整条底栏。
        int signature = visibilitySignature(bar);
        if (signature != lastVisibilitySignature) {
            lastVisibilitySignature = signature;
            UniversalGlassInstaller.onHostBarVisibilityChanged(activity);
        }
        if ("vivo_gallery".equals(app.key)) {
            boolean fullscreen = coveredByFullscreenSibling() || fullscreenImageVisible();
            if (fullscreen != lastFullscreen) {
                lastFullscreen = fullscreen;
                UniversalGlassInstaller.onHostBarVisibilityChanged(activity);
            }
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastTickAt < ICON_CAPTURE_INTERVAL_MS) return;
        lastTickAt = now;
        if (tabs.isEmpty()) {
            // 底栏在但页签还没解析出来（时钟启动时会这样）：持续重试，别退回静态文案。
            refresh();
            return;
        }
        boolean animating = iconsBusy();
        long iconHash = iconSignature();
        if (!animating && iconHash == lastIconSignature && icons != null && icons.length == tabs.size()) {
            return; // 静止且没变化：不做任何位图工作
        }
        lastIconSignature = iconHash;
        recaptureIcons();
    }

    /** 底栏是否"还在原位显示"的复合信号。任何一项变了都说明宿主改了状态。 */
    private int visibilitySignature(View bar) {
        int signature = bar.getVisibility();
        signature = signature * 31 + (bar.isShown() ? 1 : 0);
        signature = signature * 31 + Math.round(bar.getTranslationY());
        View parent = bar.getParent() instanceof View ? (View) bar.getParent() : null;
        if (parent != null) {
            signature = signature * 31 + parent.getVisibility();
            signature = signature * 31 + (parent.isShown() ? 1 : 0);
            signature = signature * 31 + Math.round(parent.getTranslationY());
        }
        View row = tabs.isEmpty() ? null : (View) tabs.get(0).getParent();
        if (row != null) signature = signature * 31 + row.getVisibility();
        return signature;
    }

    private int detectSelectedIndexLight() {
        if ("vivo_app_store".equals(app.key)) {
            View decor = decor();
            View host = decor == null ? null : decor.findViewById(android.R.id.tabhost);
            if (host instanceof android.widget.TabHost) {
                int current = ((android.widget.TabHost) host).getCurrentTab();
                if (current >= 0 && current < tabs.size()) return current;
            }
        }
        if ("vivo_notes".equals(app.key)) {
            Integer current = invokeIndex(navigation(), "getCurTabIndex");
            if (current != null) {
                for (int i = 0; i < tabs.size(); i++) {
                    Object tag = tabs.get(i).getTag();
                    if (tag instanceof Integer && ((Integer) tag).intValue() == current.intValue()) return i;
                }
            }
        }
        for (int i = 0; i < tabs.size(); i++) {
            if (selected(tabs.get(i))) return i;
        }
        return lastSelectedIndex;
    }

    @Override public String[] getVisibleLabels() {
        refresh();
        return labels == null ? app.labels : labels;
    }

    @Override public Bitmap[] getNavigationIconBitmaps() {
        if (icons == null) refresh();
        return icons == null ? new Bitmap[0] : icons;
    }

    @Override public int getDefaultSelectedIndex() { return 0; }

    @Override public View getBottomBarRoot() { return navigation(); }

    @Override public boolean select(int index) {
        refresh();
        if (index < 0 || index >= tabs.size()) return false;
        View item = tabs.get(index);
        if (dispatchTap(item)) return true;
        if (dispatchClick(item)) return true;
        if (item != null) item.performClick();
        return true;
    }

    @Override public boolean post() { return false; }

    private int lastSelectedIndex = -1;

    /**
     * OriginOS 的页签并不都通过 View.isSelected() 暴露选中态（LiquidVivo 也是这么处理的）：
     *  - 笔记：CustomNavigationView.getCurTabIndex()，返回值对到页签的 tag；
     *  - 应用商店：TabHost.getCurrentTab()；
     * 其余宿主退回视图状态扫描，并保留上一次的结果，避免颜色/高亮在 -1 与真实值之间跳。
     */
    @Override public int detectSelectedIndex() {
        refresh();
        if (tabs.isEmpty()) return lastSelectedIndex;
        if ("vivo_notes".equals(app.key)) {
            Integer current = invokeIndex(navigation(), "getCurTabIndex");
            if (current != null) {
                for (int i = 0; i < tabs.size(); i++) {
                    Object tag = tabs.get(i).getTag();
                    if (tag instanceof Integer && ((Integer) tag).intValue() == current.intValue()) {
                        lastSelectedIndex = i;
                        return i;
                    }
                }
                if (current >= 0 && current < tabs.size()) {
                    lastSelectedIndex = current;
                    return current;
                }
            }
        }
        if ("vivo_app_store".equals(app.key)) {
            View decor = decor();
            View host = decor == null ? null : decor.findViewById(android.R.id.tabhost);
            if (host instanceof android.widget.TabHost) {
                int current = ((android.widget.TabHost) host).getCurrentTab();
                if (current >= 0 && current < tabs.size()) {
                    lastSelectedIndex = current;
                    return current;
                }
            }
        }
        for (int i = 0; i < tabs.size(); i++) {
            if (selected(tabs.get(i))) {
                lastSelectedIndex = i;
                return i;
            }
        }
        return lastSelectedIndex;
    }

    private static Integer invokeIndex(Object target, String method) {
        if (target == null) return null;
        try {
            Object value = target.getClass().getMethod(method).invoke(target);
            return value instanceof Integer ? (Integer) value : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Override public boolean preserveLastBackdropOnBlankFrame() { return true; }

    private static boolean selected(View view) {
        if (view == null) return false;
        if (view.isSelected() || view.isActivated()) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (selected(group.getChildAt(i))) return true;
            }
        }
        return false;
    }

    // ---- 视图树解析 ----

    private List<View> collectTabs(View bar) {
        List<View> result = new ArrayList<>();
        if (bar == null) return result;

        List<View> all = new ArrayList<>(64);
        walk(bar, all);

        // 优先用 OriginOS 自己的页签类，避免把底栏里的按钮/图标当成页签。
        List<View> typed = new ArrayList<>();
        for (View view : all) {
            if (!isTabItem(view)) continue;
            if (view.getVisibility() != View.VISIBLE || view.getWidth() <= 0 || view.getHeight() <= 0) continue;
            typed.add(view);
        }
        if (typed.size() >= 2) {
            typed.sort((a, b) -> Integer.compare(left(a), left(b)));
            return typed;
        }

        Map<String, List<View>> groups = new LinkedHashMap<>();
        for (View view : all) {
            if (view == bar || !view.isClickable() || view.getVisibility() != View.VISIBLE) continue;
            if (view.getWidth() <= 0 || view.getHeight() <= 0) continue;
            String name = view.getClass().getName();
            if ("android.widget.TextView".equals(name) || "android.widget.ImageView".equals(name)
                    || "android.widget.Button".equals(name)) continue;
            List<View> group = groups.get(name);
            if (group == null) {
                group = new ArrayList<>();
                groups.put(name, group);
            }
            group.add(view);
        }

        List<View> best = null;
        for (List<View> group : groups.values()) {
            if (group.size() < 2 || group.size() > 6) continue;
            if (best == null || group.size() > best.size()) best = group;
        }
        if (best == null) best = geometryRow(bar);
        if (best == null) best = directChildren(bar);
        if (best == null) return result;

        result.addAll(best);
        result.sort((a, b) -> Integer.compare(left(a), left(b)));
        return result;
    }

    /**
     * 纯几何找一个"页签行"：某个容器里 3~6 个等宽、同高、同一条水平线、横向排开的可见子 View。
     * 有些宿主（时钟 8.0.3.13）的页签类名和 OriginOS 通用类不一样，按类名找不到时靠这个兜底，
     * 保证仍然能拿到 4 个真实页签，而不是退回"四个首页"的占位图标。
     */
    private List<View> geometryRow(View bar) {
        if (bar == null) return null;
        List<View> all = new ArrayList<>(64);
        walk(bar, all);
        List<View> best = null;
        int bestScore = 0;
        for (View candidate : all) {
            if (!(candidate instanceof ViewGroup)) continue;
            ViewGroup group = (ViewGroup) candidate;
            int count = group.getChildCount();
            if (count < 2 || count > 6) continue;
            List<View> row = new ArrayList<>();
            int firstLeft = Integer.MIN_VALUE;
            int firstTop = Integer.MIN_VALUE;
            int childWidth = -1;
            int childHeight = -1;
            boolean sameLine = true;
            for (int i = 0; i < count; i++) {
                View child = group.getChildAt(i);
                if (child.getVisibility() != View.VISIBLE) continue;
                if (child.getWidth() <= 0 || child.getHeight() <= 0) continue;
                if (childWidth < 0) {
                    childWidth = child.getWidth();
                    childHeight = child.getHeight();
                    firstLeft = left(child);
                    firstTop = top(child);
                } else {
                    if (Math.abs(child.getHeight() - childHeight) > childHeight * 0.35f) sameLine = false;
                    if (Math.abs(top(child) - firstTop) > childHeight * 0.5f) sameLine = false;
                    if (child.getWidth() > childWidth * 1.6f || child.getWidth() < childWidth * 0.6f) sameLine = false;
                }
                row.add(child);
            }
            if (!sameLine || row.size() < 2) continue;
            int score = row.size() * 100 + group.getWidth();
            if (score > bestScore) {
                bestScore = score;
                best = row;
            }
        }
        return best;
    }

    /**
     * 判断一个 View 是不是"页签项"。
     *
     * ==== 1.0.39：按真机 AUDIT 日志补上应用商店 ====
     * 审计日志（vivo_app_store）里底栏长这样：
     *     TabWidget  id=android:tabs         1260x189
     *     TabView    id=rl_tab_container      252x189  @0 / @252 / @504 / @756 / @1008
     *     LottieAnimationView id=lottie_view   84x84
     *     TextView   id=textview               78x54
     * 一共 **5 个 TabView**，但模块日志一直只有 tabs=2。
     *
     * 原因：原来的类名写的是 com.bbk.appstore.ui.tab.TabView（LiquidVivo 时期的旧名），
     * 实际类名在 10.6.39.5 上已经变了，精确匹配落空，
     * 于是退回"按类名分组取最多"的启发式，只凑到 2 个。
     *
     * 现在改成：**只要父容器是 TabWidget，并且 id 是页签容器，就当作页签**。
     * 这条判据不依赖混淆后的类名，也不怕换版本。
     */
    private boolean isTabItem(View view) {
        if (view == null) return false;
        if (matchesClass(view.getClass(), "com.originui.widget.navigation.navigation.VNavMenuItem")) return true;
        if (matchesClass(view.getClass(), "com.android.notes.widget.navigation.NavigationItemView")) return true;
        if (matchesClass(view.getClass(), "com.bbk.appstore.ui.tab.TabView")) return true;
        // ==== 通用判据：TabWidget 的直接子节点 ====
        View parent = view.getParent() instanceof View ? (View) view.getParent() : null;
        if (parent != null && "android.widget.TabWidget".equals(parent.getClass().getName())) {
            return true;
        }
        // ==== 次判据：id 名是页签容器（rl_tab_container 等） ====
        String idName = entryNameOf(view);
        return idName.contains("tab_container") || idName.contains("tab_item");
    }

    /** 宿主换版本时常把页签做成子类，按继承链匹配，别用 == 比较类名。 */
    private static boolean matchesClass(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (name.equals(current.getName())) return true;
        }
        return false;
    }

    private List<View> directChildren(View bar) {
        if (!(bar instanceof ViewGroup)) return null;
        List<View> children = new ArrayList<>();
        ViewGroup group = (ViewGroup) bar;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.getVisibility() == View.VISIBLE && child.getWidth() > 0) children.add(child);
        }
        if (children.size() >= 2 && children.size() <= 6) return children;

        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (!(child instanceof ViewGroup)) continue;
            List<View> nested = new ArrayList<>();
            ViewGroup inner = (ViewGroup) child;
            for (int j = 0; j < inner.getChildCount(); j++) {
                View item = inner.getChildAt(j);
                if (item.getVisibility() == View.VISIBLE && item.getWidth() > 0) nested.add(item);
            }
            if (nested.size() >= 2 && nested.size() <= 6) return nested;
        }
        return null;
    }

    private static void walk(View view, List<View> out) {
        out.add(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) walk(group.getChildAt(i), out);
        }
    }

    private static int left(View view) {
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        return location[0];
    }

    private static int top(View view) {
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        return location[1];
    }

    private static String textOf(View view) {
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && text.length() > 0) return text.toString();
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                String text = textOf(group.getChildAt(i));
                if (text != null) return text;
            }
        }
        CharSequence description = view.getContentDescription();
        return description == null ? null : description.toString();
    }

    private static Drawable iconOf(View view) {
        if (view instanceof ImageView) {
            // 宿主常把选中/未选中图标做成两个 ImageView，其中一个被隐藏或 alpha=0；
            // 取到那个就会画出空白图标（看起来像"被吞了"）。
            if (view.getVisibility() != View.VISIBLE || view.getAlpha() <= 0.01f) return null;
            Drawable drawable = ((ImageView) view).getDrawable();
            if (drawable != null && drawable.getIntrinsicWidth() > 0) return drawable;
            if (drawable != null) return drawable;
            return null;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                Drawable drawable = iconOf(group.getChildAt(i));
                if (drawable != null) return drawable;
            }
        }
        return null;
    }

    /** 宿主的图标颜色往往在 ImageView 的 tintList 上，不在 drawable 里，取当前状态色补上。 */
    private static void applyHostTint(Drawable drawable, ImageView image) {
        try {
            android.content.res.ColorStateList tint = image.getImageTintList();
            if (tint == null) return;
            int color = tint.getColorForState(image.getDrawableState(), 0);
            if (color == 0) return;
            drawable.setColorFilter(color, PorterDuff.Mode.SRC_IN);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 图标捕获：对齐 LiquidVivo 的 GalleryTabInk。
     *
     * 关键点（之前一直没做对的地方）：
     *  1. 复制 drawable 之后要 copy.setState(image.getDrawableState()) + setLevel + jumpToCurrentState()，
     *     把状态过渡"走完"；不这么做，抓到的就是动画中间帧（图标被截/被压扁）。
     *  2. 用 drawable 自己的 bounds 和 ImageView 的 matrix 画，而不是硬按 intrinsic 尺寸铺满正方形，
     *     这样宿主对图标做的缩放（点击动画）会被如实还原。
     *  3. 连续采样（≤30Hz）。动画期间每一帧都重新抓，玻璃底栏上的图标才跟着动，而不是停在第一帧。
     */
    private static final int ICON_CAPTURE_INTERVAL_MS = 48;

    private Bitmap rasterizeIcon(View item) {
        if (item == null) return null;
        int size = Math.round(28f * activity.getResources().getDisplayMetrics().density);
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        View iconLeaf = iconContainer(item);
        boolean drew = drawIconLeaves(canvas, iconLeaf == null ? item : iconLeaf, size, 0);
        if (!drew || !hasPixels(bitmap)) {
            // AnimatedVector 的 ConstantState 在动画启动前是空路径，克隆出来是空白。
            // 这时只读地画一次活视图（只画图标那一个叶子，绝不连文字一起画）。
            bitmap.eraseColor(Color.TRANSPARENT);
            View fallback = iconLeaf == null ? item : iconLeaf;
            try {
                float scale = Math.min((float) size / Math.max(1, fallback.getWidth()),
                        (float) size / Math.max(1, fallback.getHeight()));
                canvas.save();
                canvas.translate((size - fallback.getWidth() * scale) / 2f,
                        (size - fallback.getHeight() * scale) / 2f);
                canvas.scale(scale, scale);
                fallback.draw(canvas);
                canvas.restore();
                drew = true;
            } catch (Throwable ignored) {
                drew = false;
            }
            if (!drew || !hasPixels(bitmap)) {
                bitmap.recycle();
                return null;
            }
        }
        // ==== 1.0.35：不再二值化重绘，直接返回宿主原图 ====
        //
        // 旧逻辑在这里做了三件事，全都会让图标「变丑」：
        //   1. 洗成纯 alpha 遮罩（wash SRC_IN）——丢掉宿主图标的抗锯齿与内部细节
        //   2. normalizeMask 按外接框强行缩放到 86% 占位——选中/未选中形状不同就大小不一
        //   3. 染成纯黑——不管宿主原本是描边还是实心，全糊成一坨
        // 用户明确要求「用系统自带的图标」，所以这里保留宿主原始像素与颜色，
        // 只做一件事：按内容外接框等比缩放到统一占位（避免选中/未选中大小跳动）。
        if (!hasPixels(bitmap)) return null;
        Bitmap normalized = normalizeMaskPreservingColor(bitmap, size);
        bitmap.recycle();
        return (normalized != null && hasPixels(normalized)) ? normalized : null;
    }

    /**
     * 按内容外接框等比缩放到统一占位，**保留原始颜色**。
     *
     * 与旧的 normalizeMask 的差别只有一点：不再把结果洗成单色，
     * 直接对原图做等比缩放 —— 这样宿主图标的描边/填充/颜色全部保留。
     */
    private static Bitmap normalizeMaskPreservingColor(Bitmap source, int size) {
        int width = source.getWidth();
        int height = source.getHeight();
        int[] pixels = new int[width * height];
        source.getPixels(pixels, 0, width, 0, 0, width, height);
        int minX = width, minY = height, maxX = -1, maxY = -1;
        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 0; x < width; x++) {
                if ((pixels[row + x] >>> 24) <= 8) continue;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
            }
        }
        if (maxX < 0 || maxY < 0) return null;
        int contentWidth = maxX - minX + 1;
        int contentHeight = maxY - minY + 1;
        float target = size * 0.86f;
        float scale = Math.min(target / contentWidth, target / contentHeight);
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        android.graphics.Matrix matrix = new android.graphics.Matrix();
        matrix.setScale(scale, scale);
        matrix.postTranslate((size - contentWidth * scale) / 2f, (size - contentHeight * scale) / 2f);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        canvas.drawBitmap(source, matrix, paint);
        return out;
    }

    /**
     * 找到页签里"承图标"的那一支：优先 ImageView 的直接父容器，
     * 其次第一个不含 TextView 的可见子节点。绝不要把整格（含文字）当图标。
     */
    private static View iconContainer(View item) {
        if (!(item instanceof ViewGroup)) return item instanceof ImageView ? item : null;
        ViewGroup group = (ViewGroup) item;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE) continue;
            if (child instanceof ImageView) return child;
        }
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE) continue;
            if (child instanceof TextView) continue;
            if (child instanceof ViewGroup) {
                View inner = iconContainer(child);
                if (inner != null) return inner;
            }
        }
        return null;
    }

    /** 把一个页签里的图标叶子画进方块，返回是否画到了东西。 */
    private boolean drawIconLeaves(Canvas canvas, View view, int size, int depth) {
        if (view == null || depth > 4) return false;
        if (view.getVisibility() != View.VISIBLE || view.getAlpha() <= 0.01f) return false;
        if (view instanceof ImageView) {
            ImageView image = (ImageView) view;
            Drawable source = image.getDrawable();
            if (source == null) return false;
            if (image.getWidth() <= 0 || image.getHeight() <= 0) return false;
            Drawable copy = null;
            try {
                Drawable.ConstantState state = source.getConstantState();
                copy = state != null ? state.newDrawable(activity.getResources()).mutate() : null;
            } catch (Throwable ignored) {
            }
            if (copy == null) return false;
            try {
                copy.setState(image.getDrawableState());
                copy.setLevel(source.getLevel());
                copy.jumpToCurrentState();
                copy.clearColorFilter();
                copy.setAlpha(255);
                // 宿主用 imageTintList 着色的图标，drawable 本身通常是纯白/纯黑，
                // 这里取当前状态色补上，保证遮罩的"形状"完整（颜色最后统一洗掉）。
                applyHostTint(copy, image);
                Rect bounds = source.getBounds();
                if (bounds == null || bounds.isEmpty()) {
                    copy.setBounds(0, 0,
                            Math.max(1, copy.getIntrinsicWidth()),
                            Math.max(1, copy.getIntrinsicHeight()));
                } else {
                    copy.setBounds(bounds);
                }
                canvas.save();
                // 让 ImageView 的绘制区域映射到方块里：图标在方块中居中并保持宽高比。
                float scale = Math.min((float) size / image.getWidth(), (float) size / image.getHeight());
                canvas.translate((size - image.getWidth() * scale) / 2f, (size - image.getHeight() * scale) / 2f);
                canvas.scale(scale, scale);
                canvas.translate(image.getPaddingLeft(), image.getPaddingTop());
                canvas.concat(image.getImageMatrix());
                copy.draw(canvas);
                canvas.restore();
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (drawIconLeaves(canvas, group.getChildAt(i), size, depth + 1)) return true;
            }
            return false;
        }
        // 宿主有些页签图标是自绘 View（不是 ImageView），直接画它本身。
        if (!(view instanceof TextView) && view.getWidth() > 0 && view.getHeight() > 0) {
            canvas.save();
            float scale = Math.min((float) size / view.getWidth(), (float) size / view.getHeight());
            canvas.translate((size - view.getWidth() * scale) / 2f, (size - view.getHeight() * scale) / 2f);
            canvas.scale(scale, scale);
            view.draw(canvas);
            canvas.restore();
            return true;
        }
        return false;
    }

    /** 把遮罩按内容外接框等比缩放到固定占位（86%），保证不同状态图标视觉大小一致。 */
    private static Bitmap normalizeMask(Bitmap source, int size) {
        int width = source.getWidth();
        int height = source.getHeight();
        int[] pixels = new int[width * height];
        source.getPixels(pixels, 0, width, 0, 0, width, height);
        int minX = width, minY = height, maxX = -1, maxY = -1;
        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 0; x < width; x++) {
                if ((pixels[row + x] >>> 24) <= 8) continue;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
            }
        }
        if (maxX < 0 || maxY < 0) return null;
        int contentWidth = maxX - minX + 1;
        int contentHeight = maxY - minY + 1;
        float target = size * 0.86f;
        float scale = Math.min(target / contentWidth, target / contentHeight);
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        android.graphics.Matrix matrix = new android.graphics.Matrix();
        matrix.setScale(scale, scale);
        matrix.postTranslate((size - contentWidth * scale) / 2f, (size - contentHeight * scale) / 2f);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        canvas.drawBitmap(source, matrix, paint);
        return out;
    }

    private static boolean hasPixels(Bitmap bitmap) {
        if (bitmap == null) return false;
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        for (int i = 0; i < pixels.length; i += 5) {
            if ((pixels[i] >>> 24) > 8) return true;
        }
        return false;
    }

    private static void drawFitted(Canvas canvas, Drawable drawable, int size) {
        int intrinsicWidth = drawable.getIntrinsicWidth();
        int intrinsicHeight = drawable.getIntrinsicHeight();
        int inset = Math.round(size * 0.06f);
        int box = size - inset * 2;
        int left = inset;
        int top = inset;
        int width = box;
        int height = box;
        if (intrinsicWidth > 0 && intrinsicHeight > 0) {
            float scale = Math.min((float) box / intrinsicWidth, (float) box / intrinsicHeight);
            width = Math.max(1, Math.round(intrinsicWidth * scale));
            height = Math.max(1, Math.round(intrinsicHeight * scale));
            left = (size - width) / 2;
            top = (size - height) / 2;
        }
        drawable.setBounds(left, top, left + width, top + height);
        drawable.draw(canvas);
    }

    /** 把宿主原底栏连同它的行容器一起透明掉，只留下承载页签的隐藏视图。 */
    private long lastChromePass;

    private void suppressHostChrome(View bar) {
        if (bar == null) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastChromePass < 400L) return;
        lastChromePass = now;
        try {
            // 1.0.39：不再对宿主底栏用 setAlpha(0)
            // 真机 AUDIT 证明它本来就 bg=none，alpha 压制只会把宿主布局推到异常位置
            // （TabWidget 曾出现在 @0,9716，而屏幕高仅 2800）。
            if (!nativePassthrough) {
                if (bar.getBackground() != null) bar.setBackground(null);
                if (bar.getElevation() != 0f) bar.setElevation(0f);
                View parent = bar.getParent() instanceof View ? (View) bar.getParent() : null;
                if (parent != null && parent.getHeight() > 0
                        && parent.getHeight() <= dp(160f)) {
                    if (parent.getBackground() != null) parent.setBackground(null);
                }
            }
            hideStorageHint(bar);
            hideLeftoverByIds(bar);
            clearChrome(bar);
            killBottomPlates(bar);
            VivoMaterialSuppressor.suppressBar(activity, bar, 400, chromeIds(), app.packageName);
            armFrameSuppressor();
        } catch (Throwable ignored) {}
    }

    /** 按宿主资源名找到并清掉「占着底栏位置的那层底板」。 */
    private void killNamedPlate(String idName) {
        View decor = decor();
        if (decor == null) return;
        try {
            int id = activity.getResources().getIdentifier(idName, "id", app.packageName);
            if (id == 0) return;
            View view = decor.findViewById(id);
            if (view == null) return;
            if (view.getBackground() != null) view.setBackground(null);
            if (view instanceof android.widget.ImageView) {
                ((android.widget.ImageView) view).setImageDrawable(null);
            }
            if (view instanceof ViewGroup) {
                ((ViewGroup) view).setForeground(null);
            }
            if (view.getAlpha() != 0f) view.setAlpha(0f);
            VivoMaterialSuppressor.suppress(view);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 干掉 OriginOS VBottomNavigationView 的「白色圆角卡片」。
     *
     * ==== 真机证据（解包 com.bbk.appstore 10.6.39.5 的 VBottomNavigationView）====
     *
     *   private int resolveBgMode() {
     *       if (isFloating()) {
     *           if (mMaterialHostedByFusion) return BG_MODE_TRANSPARENT_FOR_MATERIAL; // 0
     *           if (mGlassEffectDelegate != null && isNeedTransparent() && !isApplyTheme)
     *               return BG_MODE_TRANSPARENT_FOR_MATERIAL;                        // 0
     *           if (isBlurSuccess) return BG_MODE_LEGACY_RES;                       // 1（透明 res）
     *           return BG_MODE_ROUNDED_OPAQUE;                                     // 2  ← 白卡！
     *       }
     *       return BG_MODE_ROUNDED_STROKE_ONLY;                                    // 3
     *   }
     *
     *   private void applyBgMode(int mode, Integer color) {
     *       switch (mode) {
     *         case 0: setBackgroundColor(0); break;                    // 全透明
     *         case 1: setBackground(getDrawable(ctx, 0x0104000D)); break; // @android:color/transparent
     *         case 2: if (color != null) setBackground(buildRoundedBg(color));
     *                 else setBackground(buildRoundedBg(resolveOpaqueSolidColor())); // ← 不透明白卡
     *         case 4: setBackground(buildCustomResRoundedBg()); break;
     *       }
     *   }
     *
     * 结论：白卡 = bgMode 2 = isBlurSuccess == false。
     * 所以这里分两步：
     *   1. 每个绘制帧之前把 isBlurSuccess 强制为 true，让宿主自己走 case 1（透明 res）；
     *   2. 兜底直接把背景清成透明（防止宿主缓存的 mGradientDrawable 还挂着白底）。
     *
     * 不走改 APK 资源那条路：originui_vbottomnavigationview_background_color_* 这组颜色名
     * 在这个包名里解析不到，而且改 APK 会让这份映射随版本漂移，hook 字段更稳。
     */
    /**
     * 干掉 VBottomNavigationView 的白卡片。
     *
     * ============ 1.0.35：改成一个更靠前的注入点 ============
     *
     * 反编译 com.originui.widget.navigation.VBottomNavigationView 得到：
     *
     *   private int resolveBgMode() {
     *       if (mCustomBackground && isFloating()) return 4;
     *       if (!isFloating()) return 3;                       // ROUNDED_STROKE_ONLY
     *       if (mMaterialHostedByFusion) return 0;             // TRANSPARENT_FOR_MATERIAL
     *       if (mGlassEffectDelegate != null && isNeedTransparent() && !isApplyTheme)
     *           return 0;                                      // ← 我们要这条
     *       if (isBlurSuccess) return 1;                       // LEGACY_RES（透明 res）
     *       return 2;                                          // ← 白卡
     *   }
     *
     * 1.0.34 的做法是「把 isBlurSuccess 强置 true」，让它走 case 1（透明 res）。
     * 但日志证明商店底栏仍然白 —— 说明这个 ROM 上它没走 case 1，
     * 很可能 isFloating()==false（直接 return 3），或者 applyBgMode 之后
     * 又被宿主自己的 uiMode/主题回调重刷。
     *
     * 1.0.35 改成：**直接 hook applyBgMode，把 mode 改成 0（setBackgroundColor(0)）**。
     * 这样无论宿主算出来是什么，最终都是全透明，且不用猜哪个分支。
     * 同时在每帧压制里继续兜底清背景。
     */
    private void clearVivoNavCard() {
        View bar = cachedBar;
        if (bar == null) return;
        try {
            List<View> targets = new ArrayList<>(4);
            targets.add(bar);
            View parent = bar.getParent() instanceof View ? (View) bar.getParent() : null;
            if (parent != null && parent.getHeight() > 0 && parent.getHeight() <= dp(200f)) {
                targets.add(parent);
            }
            for (View target : targets) {
                ensureNavBgTransparent(target);
                if (target.getBackground() != null) target.setBackground(null);
                if (target instanceof ViewGroup && ((ViewGroup) target).getForeground() != null) {
                    ((ViewGroup) target).setForeground(null);
                }
                if (target.getElevation() != 0f) target.setElevation(0f);
                VivoMaterialSuppressor.suppress(target);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 让 VBottomNavigationView 强制使用「透明背景」模式。
     *
     * 做法：反射调用它自己的 applyBgMode(0, null)。
     *   case 0 → setBackgroundColor(0)  → 全透明
     * 这比改 isBlurSuccess 更直接，因为不依赖 resolveBgMode() 内部的判断链。
     *
     * 同时把 isBlurSuccess 置 true 作为双保险（万一宿主之后又自己 resolve 一次）。
     */
    private void ensureNavBgTransparent(View target) {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            if (!"com.originui.widget.navigation.VBottomNavigationView"
                    .equals(type.getName())) continue;
            try {
                java.lang.reflect.Field blurSuccess = type.getDeclaredField("isBlurSuccess");
                blurSuccess.setAccessible(true);
                if (!blurSuccess.getBoolean(target)) blurSuccess.setBoolean(target, true);
            } catch (Throwable ignored) {
            }
            try {
                // applyBgMode(int, Integer) —— 摸不到就跳过（背景已在别处清掉）
                java.lang.reflect.Method apply = type.getDeclaredMethod(
                        "applyBgMode", int.class, Integer.class);
                apply.setAccessible(true);
                apply.invoke(target, 0, null);
            } catch (Throwable ignored) {
            }
            return;
        }
    }

    /**
     * 诊断：把底栏附近所有 View 的完整信息打出来，用来定位"白底到底在哪一层"。
     *
     * 背景：应用商店的白底查了三轮都没定位到，靠手动 ui-dump 又容易抓错层
     * （两次都抓到列表项 app_content_layout / cl_icon）。
     * 这里直接从代码里把底栏周围的结构全打出来，一次就能看清。
     *
     * 只在 vivo_app_store 生效，且每个 Activity 只打一次。
     */
    private void auditBottomStripComprehensive(View bar) {
        if (!"vivo_app_store".equals(app.key)) return;
        if (bar == null) return;
        if (auditDone) return;
        auditDone = true;
        try {
            View decor = decor();
            if (decor == null) return;
            int[] barLoc = new int[2];
            bar.getLocationOnScreen(barLoc);
            int barTop = barLoc[1];
            int barBottom = barTop + bar.getHeight();
            List<View> all = new ArrayList<>(512);
            walk(decor, all);
            int[] loc = new int[2];
            ModuleLog.i(TAG, "=== AUDIT bottom strip START (bar=" + bar.getClass().getName()
                    + " " + bar.getWidth() + "x" + bar.getHeight()
                    + " @" + barLoc[0] + "," + barTop + ") ===");
            for (View v : all) {
                if (v.getVisibility() != View.VISIBLE) continue;
                int w = v.getWidth();
                int h = v.getHeight();
                if (w <= 0 || h <= 0) continue;
                v.getLocationOnScreen(loc);
                int top = loc[1];
                int bottom = top + h;
                // 只关心与底栏带垂直重叠的
                if (Math.min(bottom, barBottom) - Math.max(top, barTop) <= 0) continue;
                android.graphics.drawable.Drawable bg = v.getBackground();
                String bgDesc = "none";
                if (bg != null) {
                    bgDesc = bg.getClass().getSimpleName();
                    try {
                        // ColorDrawable / GradientDrawable 之类，尽量把颜色也打出来
                        java.lang.reflect.Method getColor = bg.getClass().getMethod("getColor");
                        Object c = getColor.invoke(bg);
                        if (c instanceof Integer) {
                            bgDesc += "(#" + String.format("%08X", (Integer) c) + ")";
                        }
                    } catch (Throwable ignored) {
                    }
                }
                ModuleLog.i(TAG, "AUDIT " + v.getClass().getSimpleName()
                        + " id=" + idName(v)
                        + " bg=" + bgDesc
                        + " alpha=" + v.getAlpha()
                        + " elev=" + v.getElevation()
                        + " " + w + "x" + h + " @" + loc[0] + "," + top);
            }
            ModuleLog.i(TAG, "=== AUDIT bottom strip END ===");
        } catch (Throwable ignored) {
        }
    }

    private boolean auditDone;

    /** 文件管理底栏上方的「已用 xx GB」占据底栏位置，必须一起去掉。 */
    private void hideStorageHint(View bar) {
        View decor = decor();
        if (decor == null) return;
        int decorHeight = decor.getHeight();
        if (decorHeight <= 0) return;
        List<View> all = new ArrayList<>(128);
        walk(decor, all);
        int[] location = new int[2];
        for (View view : all) {
            if (!(view instanceof TextView) || view == bar) continue;
            CharSequence text = ((TextView) view).getText();
            if (text == null || text.length() == 0) continue;
            String value = text.toString();
            if (!value.contains("已用") && !value.contains("可用") && !value.contains("剩余")) continue;
            view.getLocationOnScreen(location);
            if (location[1] < decorHeight * 0.55f) continue;
            if (view.getVisibility() != View.GONE) view.setVisibility(View.GONE);
        }
    }

    /**
     * 笔记与应用商店的原底栏外面还套着一层白底/分隔容器，只把底栏置透明会留下白块。
     * 把与底栏同底对齐、宽度铺满、高度较矮的同级容器一起透明掉。
     */
    /**
     * 对齐 LiquidVivo 的 clearChrome：原底栏的白底/阴影/选中条/分割线都不在底栏自己的 drawable 里，
     * 而是同级或父级的背景与 1~2px 分割线，只置 alpha 会留下白块。
     */
    private void clearChrome(View bar) {
        if (bar == null) return;
        try {
            if (bar.getBackground() != null) bar.setBackground(null);
            if (bar.getElevation() != 0f) bar.setElevation(0f);
            if (bar instanceof android.widget.TabWidget) {
                ((android.widget.TabWidget) bar).setStripEnabled(false);
            }
            if ("vivo_app_store".equals(app.key)) {
                View decor = decor();
                View tabHost = decor == null ? null : decor.findViewById(android.R.id.tabhost);
                if (tabHost != null) {
                    if (tabHost.getBackground() != null) tabHost.setBackground(null);
                    VivoMaterialSuppressor.suppress(tabHost);
                }
                // 旧版商店的残留底板（ViewStub 展开前的 TabWidget 那条）。
                killNamedPlate("bottom_bg");
                killNamedPlate("tab_container_line");
                // 真正显示在底部的是 v_bottom_navigation（VBottomNavigationView）。
                // 它的白卡片来自宿主自己的 applyBgMode()，必须用专用的清法，见下。
                clearVivoNavCard();
                // 一次性的底栏结构审计，用来定位白底层级
                auditBottomStripComprehensive(bar);
            }
            if ("vivo_clock".equals(app.key)) {
                // 时钟走专用实现（1.0.32 重写），不再在这里堆补丁。
                // 详见 VivoClockBar：一次清干净，之后只在布局变化时重做，不做每帧压制。
                VivoClockBar.normalize(activity, bar);
            }
            // ==== 1.0.39：不再对宿主的底栏 View 用 setAlpha(0) ====
            // 真机 AUDIT 日志暴露了副作用：
            //     AUDIT TabWidget id=android:tabs ... @0,9716     ← 屏幕高只有 2800
            // 底栏被挪到了远超屏幕的 Y 坐标，说明 setAlpha 触发了宿主自己的布局重算。
            // 而且日志证明它本来就 bg=none，根本不需要 alpha 压制。
            // 改为：只清 background / foreground / elevation，不动 alpha。

            View parent = bar.getParent() instanceof View ? (View) bar.getParent() : null;
            if (parent != null && parent.getHeight() > 0 && parent.getHeight() <= dp(420f)) {
                if (parent.getBackground() != null) parent.setBackground(null);
                if (parent instanceof ViewGroup) {
                    ViewGroup group = (ViewGroup) parent;
                    if (group.getForeground() != null) group.setForeground(null);
                    hideDividers(group, bar);
                }
                if (parent.getElevation() != 0f) parent.setElevation(0f);
                if (parent.getAlpha() != 0f) parent.setAlpha(0f);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 商店/笔记的底栏外面还有一层或几层"白板"（背景板、渐变遮罩、分割线容器）。
     * 这个版本资源名被混淆了，按名字找不到，所以改成按几何+绘制方式识别：
     * 与底栏同一水平带、宽度过半屏、高度不超过 300dp 的可见兄弟节点，一律清背景/清图/透明。
     */
    private void killBottomPlates(View bar) {
        if (bar == null || !(bar.getParent() instanceof ViewGroup)) return;
        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        int[] barLocation = new int[2];
        int[] viewLocation = new int[2];
        bar.getLocationOnScreen(barLocation);
        int barTop = barLocation[1];
        int barBottom = barTop + bar.getHeight();
        View current = bar;
        for (int level = 0; level < 4; level++) {
            if (!(current.getParent() instanceof ViewGroup)) break;
            ViewGroup parent = (ViewGroup) current.getParent();
            if (isContentRoot(parent)) break;
            for (int i = 0; i < parent.getChildCount(); i++) {
                View child = parent.getChildAt(i);
                if (child == current || child.getVisibility() != View.VISIBLE) continue;
                if (isAncestorOf(child, bar) || isAncestorOf(bar, child)) continue;
                if (child.getWidth() < screenWidth * 0.5f) continue;
                if (child.getHeight() <= 0 || child.getHeight() > dp(300f)) continue;
                child.getLocationOnScreen(viewLocation);
                int childTop = viewLocation[1];
                int childBottom = childTop + child.getHeight();
                int overlap = Math.min(childBottom, barBottom) - Math.max(childTop, barTop);
                if (overlap <= bar.getHeight() * 0.5f) continue;
                if (child.getBackground() != null) child.setBackground(null);
                if (child instanceof android.widget.ImageView
                        && ((android.widget.ImageView) child).getDrawable() != null) {
                    ((android.widget.ImageView) child).setImageDrawable(null);
                }
                if (child.getAlpha() != 0f) child.setAlpha(0f);
            }
            current = parent;
            if (current.getHeight() > dp(420f)) break;
        }
    }

    private static View firstScrollable(ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            String name = child.getClass().getName();
            if (name.contains("RecyclerView")
                    || child instanceof android.widget.ScrollView
                    || child instanceof android.widget.ListView) {
                if (child.getWidth() > 0 && child.getHeight() > 0) return child;
            }
            if (child instanceof ViewGroup) {
                View inner = firstScrollable((ViewGroup) child);
                if (inner != null) return inner;
            }
        }
        return null;
    }

    /** 找屏幕上某一点最顶层的可见 View（按绘制顺序，后画的在上）。 */
    private static View topmostAt(ViewGroup group, int x, int y) {
        int[] location = new int[2];
        for (int i = group.getChildCount() - 1; i >= 0; i--) {
            View child = group.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE) continue;
            child.getLocationOnScreen(location);
            if (x < location[0] || x >= location[0] + child.getWidth()) continue;
            if (y < location[1] || y >= location[1] + child.getHeight()) continue;
            if (child instanceof ViewGroup) {
                View inner = topmostAt((ViewGroup) child, x, y);
                if (inner != null) return inner;
            }
            return child;
        }
        return null;
    }

    private static boolean isContentRoot(View view) {
        try {
            if (view.getId() == android.R.id.content) return true;
            return "android.widget.FrameLayout".equals(view.getClass().getName())
                    && view.getId() == android.R.id.content;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 一次性审计：把底栏附近所有可见视图摊开写进日志，白底到底是谁画的可以直接看出来。 */
    private void auditBottomStrip() {
        View bar = cachedBar;
        if (bar == null) return;
        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        int[] barLocation = new int[2];
        int[] viewLocation = new int[2];
        bar.getLocationOnScreen(barLocation);
        int barTop = barLocation[1] - Math.round(dp(8f));
        int barBottom = barLocation[1] + bar.getHeight() + Math.round(dp(8f));
        List<View> all = new ArrayList<>(256);
        View decor = decor();
        if (decor == null) return;
        walk(decor, all);
        for (View view : all) {
            if (view == bar || !view.isShown()) continue;
            if (view.getWidth() < screenWidth * 0.4f) continue;
            view.getLocationOnScreen(viewLocation);
            int top = viewLocation[1];
            int bottom = top + view.getHeight();
            if (bottom < barTop || top > barBottom) continue;
            String id = "?";
            try {
                id = view.getResources().getResourceEntryName(view.getId());
            } catch (Throwable ignored) {
            }
            String background = view.getBackground() == null
                    ? "none" : view.getBackground().getClass().getSimpleName();
            ModuleLog.i(TAG, "audit " + view.getClass().getName() + " id=" + id
                    + " [" + viewLocation[0] + "," + top + "," + view.getWidth() + "x" + view.getHeight() + "]"
                    + " bg=" + background + " alpha=" + view.getAlpha()
                    + " vis=" + view.getVisibility() + " elev=" + view.getElevation());
        }
        // 底栏中心点上最顶层的那个 View 是谁——如果它不是我们的悬浮层，白底就是它画的。
        int[] center = new int[2];
        bar.getLocationOnScreen(center);
        int x = center[0] + bar.getWidth() / 2;
        int y = center[1] + bar.getHeight() / 2;
        StringBuilder chain = new StringBuilder();
        View hit = decor instanceof ViewGroup ? topmostAt((ViewGroup) decor, x, y) : null;
        while (hit != null) {
            if (chain.length() > 0) chain.append(" <- ");
            chain.append(hit.getClass().getSimpleName());
            hit = hit.getParent() instanceof View ? (View) hit.getParent() : null;
        }
        ModuleLog.i(TAG, "audit topmost@" + x + "," + y + " = " + chain);
    }

    /** 1~2px 的整行分割线是白线的来源，直接 GONE。 */
    private void hideDividers(ViewGroup group, View bar) {
        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        List<View> all = new ArrayList<>(32);
        walk(group, all);
        for (View view : all) {
            if (view == bar || view.getVisibility() != View.VISIBLE) continue;
            if (view.getHeight() <= 0 || view.getHeight() > dp(3f)) continue;
            if (view.getWidth() < screenWidth * 0.5f) continue;
            view.setVisibility(View.GONE);
        }
    }

    private void hideBottomScrim(View bar) {
        if (!"vivo_notes".equals(app.key) && !"vivo_app_store".equals(app.key)) return;
        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        int[] barLocation = new int[2];
        int[] childLocation = new int[2];
        bar.getLocationOnScreen(barLocation);
        int barTop = barLocation[1];
        // 原底栏外面可能套了两层浅色容器，逐层往上找，把同底对齐的矮容器一起透明掉。
        View current = bar;
        for (int level = 0; level < 3; level++) {
            View parent = current.getParent() instanceof View ? (View) current.getParent() : null;
            if (!(parent instanceof ViewGroup)) break;
            ViewGroup group = (ViewGroup) parent;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child == current || child.getVisibility() != View.VISIBLE) continue;
                if (child.getWidth() < screenWidth * 0.6f) continue;
                if (child.getHeight() <= 0 || child.getHeight() > dp(300f)) continue;
                child.getLocationOnScreen(childLocation);
                if (Math.abs((childLocation[1] + child.getHeight()) - (barTop + bar.getHeight())) > dp(32f)) continue;
                if (child.getAlpha() != 0f) child.setAlpha(0f);
            }
            if (!(parent instanceof ViewGroup)) break;
            if (parent.getHeight() > dp(300f)) break;
            if (parent.getAlpha() != 0f) parent.setAlpha(0f);
            current = parent;
        }
    }

    /** 文件管理"文件"页底部的空间清理卡片与已用容量提示，按资源名直接摘掉。 */
    private static final String[] LEFTOVER_IDS = {
            "space_func", "space_func_end", "space_situation", "storage_info_container",
            "space_used_title", "space_manager_is_here", "storage_info_tv",
    };

    private void hideLeftoverByIds(View bar) {
        View decor = decor();
        if (decor == null) return;
        int decorHeight = decor.getHeight();
        if (decorHeight <= 0) return;
        for (String name : LEFTOVER_IDS) {
            int id;
            try {
                id = activity.getResources().getIdentifier(name, "id", app.packageName);
            } catch (Throwable ignored) {
                continue;
            }
            if (id == 0) continue;
            View view = decor.findViewById(id);
            if (view == null || view == bar || view.getVisibility() == View.GONE) continue;
            if (isAncestorOf(view, bar)) continue;
            if (view.getHeight() > decorHeight * 0.45f) continue;
            view.setVisibility(View.GONE);
        }
    }

    private static boolean isAncestorOf(View ancestor, View child) {
        if (ancestor == null || child == null) return false;
        android.view.ViewParent parent = child.getParent();
        while (parent != null) {
            if (parent == ancestor) return true;
            if (!(parent instanceof View)) return false;
            parent = parent.getParent();
        }
        return false;
    }

    /** 各宿主承载底栏材质的容器 id（来自 LiquidVivo 的 clearChrome 列表）。 */
    private String[] chromeIds() {
        switch (app.key) {
            case "vivo_app_store":
                return new String[]{"tabhost", "bottom_bg", "tab_container_line", "tab_container",
                        "v_bottom_navigation"};
            case "vivo_clock":
                return new String[]{"navigation_fake_view"};
            case "vivo_notes":
                return new String[]{"nav_container", "navigation"};
            case "vivo_file_manager":
                return new String[]{"bottom_navigation", "navigation"};
            case "vivo_gallery":
                return new String[]{"gallery_bottom_bar_container"};
            case "vivo_contacts":
                return new String[]{"bottom_navigation", "navigation"};
            default:
                return new String[]{"navigation"};
        }
    }

    /**
     * 宿主每次 layout 都会把 material alpha 写回 1，所以必须每帧压一次；
     * 这里只做反射归零，不碰布局，成本可以忽略。
     */
    private void armFrameSuppressor() {
        if (frameSuppressorArmed) return;
        View decor = decor();
        if (decor == null) return;
        frameSuppressorArmed = true;
        decor.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                View bar = cachedBar;
                if (bar != null && bar.isAttachedToWindow()) {
                    // 1.0.39：去掉每帧 setAlpha(0)（会把宿主布局推到异常位置）
                    VivoMaterialSuppressor.suppress(bar);
                    // VBottomNavigationView 会在每次 uiMode/主题/模糊状态变化时重新 applyBgMode，
                    // 白卡随时可能被宿主自己画回来。这里每帧压一次（纯反射+判空，成本可忽略）。
                    clearVivoNavCard();
                    // 时钟不再每帧压制：VivoClockBar 只在布局变化时重做一次。
                    // （1.0.31 在这里每帧调 hideClockFakeView，是时钟卡顿的来源之一。）
                    View parent = bar.getParent() instanceof View ? (View) bar.getParent() : null;
                    if (parent != null && parent.getHeight() > 0 && parent.getHeight() <= dp(420f)) {
                        VivoMaterialSuppressor.suppress(parent);
                    }
                    frames++;
                    // 商店/笔记的浅色容器会被宿主重建，每 ~100ms 重新清一次。
                    if (frames % 6 == 0 && ("vivo_app_store".equals(app.key) || "vivo_notes".equals(app.key))) {
                        clearChrome(bar);
                        killBottomPlates(bar);
                        VivoMaterialSuppressor.suppressBar(activity, bar, 400, chromeIds(), app.packageName);
                    }
                    try { tickFrame(); } catch (Throwable ignored) {}
                }
                return true;
            }
        });
    }

    private boolean frameSuppressorArmed;
    private int frames;

    private float dp(float value) {
        return value * activity.getResources().getDisplayMetrics().density;
    }

    @Override public SuppressionPlan getSuppressionPlan() {
        SuppressionPlan plan = new SuppressionPlan();
        View bar = navigation();
        // 只把原底栏整体移出屏幕，保留它的测量尺寸与点击链；再配合 alpha=0 消除残留黑线。
        if (bar != null) plan.offscreen(bar);
        return plan;
    }

    @Override public float backdropSampleOffsetDp() {
        // 商店底栏后面就是页面底色 #FFF8F8F8，采它就是白条。
        // 取景窗口上移一个底栏高度，玻璃里就是上面真实的列表内容。
        if ("vivo_app_store".equals(app.key)) return 72f;
        return 0f;
    }

    @Override public View getBackdropSourceView() {
        // LiquidVivo 对相册固定用 gallery_tab_root 当取景页，底栏不在这个子树里，
        // 不会把底栏自己拍进取景纹理（否则会出现"透明/黑底"）。
        View decor = decor();
        if ("vivo_gallery".equals(app.key)) {
            int id = activity.getResources().getIdentifier("gallery_tab_root", "id", app.packageName);
            if (id != 0) {
                View root = decor == null ? null : decor.findViewById(id);
                if (root != null && root.isAttachedToWindow()) return root;
            }
        }
        if ("vivo_app_store".equals(app.key)) {
            // 商店底栏那条位置本身是一块白底（TabHost 的背板），采样屏幕永远是白。
            // 参考 LiquidVivo 的 preferListBackdrop：改为采样页面内容本身（推荐页 pager / 列表），
            // 玻璃里就是列表内容，不会出现白条。
            String[] names = {"recommend_home_viewpager", "appstore_common_recyclerview"};
            for (String name : names) {
                int id = activity.getResources().getIdentifier(name, "id", app.packageName);
                if (id == 0) continue;
                View candidate = decor == null ? null : decor.findViewById(id);
                if (candidate != null && candidate.isAttachedToWindow()
                        && candidate.getWidth() > 0 && candidate.getHeight() > 0) {
                    lastBackdropSource = name;
                    return candidate;
                }
            }
            View page = decor == null ? null : decor.findViewById(android.R.id.tabcontent);
            if (page instanceof ViewGroup) {
                View content = firstScrollable((ViewGroup) page);
                if (content != null) {
                    lastBackdropSource = "tabcontent";
                    return content;
                }
            }
        }
        return null;
    }

    @Override public boolean isNavigationVisible() {
        View bar = navigation();
        // 宿主进入看大图/全屏页时会自己把底栏藏起来，这里必须跟着藏，否则玻璃会挡在图片上。
        if (bar == null || !bar.isAttachedToWindow()) return false;
        if (bar.getVisibility() != View.VISIBLE || !bar.isShown()) return false;
        if (bar.getWidth() <= 0 || bar.getHeight() <= 0) return false;
        // 注意：原底栏是被模块自己移出屏幕/透明的，绝不能拿它的位置或 alpha 判断宿主是否隐藏，
        // 否则每一帧都会判定"宿主已隐藏"，玻璃底栏整体消失。
        if ("vivo_gallery".equals(app.key)
                && (coveredByFullscreenSibling() || fullscreenImageVisible() || statusBarHidden())) {
            return false;
        }
        return true;
    }

    /**
     * 玻璃底栏是挂在 decor 层上的悬浮视图，相册打开大图时图片页会作为同级视图盖在它上面。
     * 只要在 decor 里位于我们之上、且铺满屏幕的可见兄弟节点存在，就说明底栏已被盖住，必须让位。
     * 这比按类名找 GLView 可靠：不依赖具体版本的内核类名。
     */
    private boolean coveredByFullscreenSibling() {
        View decor = decor();
        View nav = boundNav;
        if (decor == null || nav == null) return false;
        View current = nav;
        View top = null;
        while (current != null && current != decor) {
            top = current;
            current = current.getParent() instanceof View ? (View) current.getParent() : null;
        }
        if (top == null || !(top.getParent() instanceof ViewGroup)) return false;
        ViewGroup root = (ViewGroup) top.getParent();
        int index = root.indexOfChild(top);
        if (index < 0) return false;
        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        int screenHeight = activity.getResources().getDisplayMetrics().heightPixels;
        for (int i = index + 1; i < root.getChildCount(); i++) {
            View sibling = root.getChildAt(i);
            if (sibling == null || !sibling.isShown()) continue;
            if (sibling.getWidth() >= screenWidth * 0.9f
                    && sibling.getHeight() >= screenHeight * 0.75f) return true;
        }
        return false;
    }

    private boolean statusBarHidden() {
        View decor = decor();
        if (decor == null) return false;
        try {
            android.view.WindowInsets insets = decor.getRootWindowInsets();
            return insets != null
                    && insets.getInsets(android.view.WindowInsets.Type.statusBars()).top == 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 相册的大图预览是一个铺满屏幕的图片视图，底栏此时必须让位。 */
    private boolean fullscreenImageVisible() {
        View decor = decor();
        if (decor == null) return false;
        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        int screenHeight = activity.getResources().getDisplayMetrics().heightPixels;
        List<View> all = new ArrayList<>(256);
        walk(decor, all);
        for (View view : all) {
            if (!view.isShown() || view.getVisibility() != View.VISIBLE) continue;
            if (view.getWidth() < screenWidth * 0.9f || view.getHeight() < screenHeight * 0.85f) continue;
            String name = view.getClass().getName().toLowerCase();
            if (name.contains("photoview") || name.contains("glview") || name.contains("imageviewer")
                    || name.contains("preview") || name.contains("viewer")
                    || name.contains("photopage") || name.contains("edit")
                    || name.contains("tileview")) {
                return true;
            }
        }
        // 相册的大图页用 GLView 渲染，尺寸不一定铺满，类名命中就足以判定。
        for (View view : all) {
            if (!view.isShown()) continue;
            if (view.getClass().getName().toLowerCase().contains("glview")) return true;
        }
        return false;
    }
}