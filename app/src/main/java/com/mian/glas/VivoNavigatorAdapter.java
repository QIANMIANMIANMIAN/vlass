package com.mian.glas;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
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
        ModuleLog.i(TAG, app.key + ": bar=" + (cachedBar == null ? "null" : cachedBar.getClass().getName()));
        if (cachedBar == null) armRetry();
        refresh();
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
                found = findExactClass(VIVO_NAV);
                break;
            case "vivo_app_store":
                // id=tabs 在商店里不止一个（首页顶部还有栏目条），必须从 TabHost 自己问：
                // TabHost.getTabWidget() 返回的就是这个 Activity 的底栏，不会错拿顶部那条。
                found = tabHostWidget();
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

    /** 以页签项的真实实例反推底栏容器，避免抓到顶部栏目条或错误层级的同名控件。 */
    private View barFromTabItems(String itemClass) {
        View decor = decor();
        if (decor == null) return null;
        List<View> all = new ArrayList<>(256);
        walk(decor, all);
        Map<View, List<View>> groups = new LinkedHashMap<>();
        int[] location = new int[2];
        for (View view : all) {
            if (!itemClass.equals(view.getClass().getName())) continue;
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
        }
        return cachedBar;
    }

    private void refresh() {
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
        labels = resolvedLabels;
        icons = resolvedIcons;
    }

    private MiuixGlassNavView boundNav;
    private long lastTickAt;
    private int lastBarVisibility = -1;
    private int lastIconSelected = Integer.MIN_VALUE;
    private boolean iconBusyLast;
    private boolean lastFullscreen;

    void bindNav(MiuixGlassNavView nav) {
        boundNav = nav;
        if (icons != null && icons.length > 0) nav.setNavigationIconBitmaps(icons);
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

    private void recaptureIcons() {
        if (tabs.isEmpty()) return;
        Bitmap[] next = new Bitmap[tabs.size()];
        for (int i = 0; i < tabs.size(); i++) next[i] = rasterizeIcon(tabs.get(i));
        boolean same = icons != null && icons.length == next.length;
        if (same) {
            for (int i = 0; i < next.length; i++) {
                if (icons[i] != next[i]) { same = false; break; }
            }
        }
        if (same) return;
        icons = next;
        cachedIcons = next.clone();
        if (boundNav != null) boundNav.setNavigationIconBitmaps(next);
    }

    /**
     * 每帧轻量巡检：
     *  - 宿主自己把底栏设成 GONE（相册打开大图就是这样）时立刻同步隐藏，不再等 800ms 轮询；
     *  - 图标在按压/动画中时按 ~80ms 重采样，动画放完再抓最后一帧，不会停在中途。
     */
    private void tickFrame() {
        View bar = cachedBar;
        if (bar == null || !bar.isAttachedToWindow()) return;
        long now = android.os.SystemClock.uptimeMillis();
        int visibility = bar.getVisibility();
        if (visibility != lastBarVisibility) {
            lastBarVisibility = visibility;
            UniversalGlassInstaller.onHostBarVisibilityChanged(activity);
        }
        if (now - lastTickAt < 80L) return;
        lastTickAt = now;
        if ("vivo_gallery".equals(app.key)) {
            boolean fullscreen = coveredByFullscreenSibling() || fullscreenImageVisible();
            if (fullscreen != lastFullscreen) {
                lastFullscreen = fullscreen;
                UniversalGlassInstaller.onHostBarVisibilityChanged(activity);
            }
        }
        if (tabs.isEmpty()) return;
        boolean busy = iconsBusy();
        int selected = detectSelectedIndexLight();
        // 只在动画停下来之后抓：动画中间帧会把图标抓成"压缩/变形"的样子。
        if (!busy && (iconBusyLast || selected != lastIconSelected)) {
            lastIconSelected = selected;
            recaptureIcons();
        }
        iconBusyLast = busy;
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
        if (best == null) best = directChildren(bar);
        if (best == null) return result;

        result.addAll(best);
        result.sort((a, b) -> Integer.compare(left(a), left(b)));
        return result;
    }

    private static boolean isTabItem(View view) {
        String name = view.getClass().getName();
        return "com.originui.widget.navigation.navigation.VNavMenuItem".equals(name)
                || "com.bbk.appstore.ui.tab.TabView".equals(name)
                || "com.android.notes.widget.navigation.NavigationItemView".equals(name);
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

    /** 直接绘制宿主图标 View 当前帧，避免改它自己的 bounds 造成的"只截一帧/被压扁"。 */
    private Bitmap rasterizeIcon(View item) {
        ImageView icon = iconViewOf(item);
        if (icon != null) {
            Bitmap drawn = drawViewMask(icon);
            if (drawn != null) return drawn;
        }
        if (icon != null) return rasterize(icon.getDrawable(), icon);
        return rasterize(null, null);
    }

    private Bitmap drawViewMask(View view) {
        if (view == null || !view.isShown()) return null;
        int width = view.getWidth();
        int height = view.getHeight();
        if (width <= 0 || height <= 0) return null;
        try {
            int size = Math.round(28f * activity.getResources().getDisplayMetrics().density);
            Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            // 只画图标本身，不画 ImageView 的 background/ripple，否则遮罩会变成圆角色块。
            Drawable drawable = view instanceof ImageView ? ((ImageView) view).getDrawable() : null;
            if (drawable != null) {
                Drawable.ConstantState state = drawable.getConstantState();
                Drawable copy = state != null
                        ? state.newDrawable(activity.getResources()).mutate() : drawable;
                copy.clearColorFilter();
                copy.setAlpha(255);
                applyHostTint(copy, (ImageView) view);
                drawFitted(canvas, copy, size);
            } else {
                float scale = Math.min((float) size / width, (float) size / height);
                canvas.save();
                canvas.translate((size - width * scale) / 2f, (size - height * scale) / 2f);
                canvas.scale(scale, scale);
                view.draw(canvas);
                canvas.restore();
            }
            return bitmap;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 按图标自身宽高比把它画进 size×size 的方格中间。
     * 之前直接 setBounds(0,0,size,size) 会把不是正方形的图标拉扁，
     * 看起来就是"图标样子不对/被吞了"。
     */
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

    private static ImageView iconViewOf(View view) {
        if (view instanceof ImageView) {
            if (view.getVisibility() != View.VISIBLE || view.getAlpha() <= 0.01f) return null;
            ImageView image = (ImageView) view;
            if (image.getDrawable() == null) return null;
            return image;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                ImageView found = iconViewOf(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private Bitmap rasterize(Drawable drawable, ImageView owner) {
        if (drawable == null) return null;
        try {
            // 直接复用宿主 Drawable 会改掉它自己的 bounds/alpha，宿主下一帧重绘时就把图标画坏了
            // （看起来像只截了一帧、被压扁）。这里复制一份再画。
            Drawable copy = drawable;
            Drawable.ConstantState state = drawable.getConstantState();
            if (state != null) {
                Drawable fresh = state.newDrawable(activity.getResources());
                if (fresh != null) copy = fresh.mutate();
            }
            int size = Math.round(28f * activity.getResources().getDisplayMetrics().density);
            Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            copy.clearColorFilter();
            copy.setAlpha(255);
            if (owner != null) applyHostTint(copy, owner);
            drawFitted(canvas, copy, size);
            return bitmap;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 把宿主原底栏连同它的行容器一起透明掉，只留下承载页签的隐藏视图。 */
    private long lastChromePass;

    private void suppressHostChrome(View bar) {
        if (bar == null) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastChromePass < 400L) return;
        lastChromePass = now;
        try {
            if (bar.getAlpha() != 0f) bar.setAlpha(0f);
            View parent = bar.getParent() instanceof View ? (View) bar.getParent() : null;
            if (parent != null && parent.getHeight() > 0
                    && parent.getHeight() <= dp(160f)) {
                if (parent.getAlpha() != 0f) parent.setAlpha(0f);
            }
            hideStorageHint(bar);
            hideLeftoverByIds(bar);
            clearChrome(bar);
            VivoMaterialSuppressor.suppressBar(activity, bar, 400, chromeIds(), app.packageName);
            armFrameSuppressor();
        } catch (Throwable ignored) {}
    }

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
            }
            if (bar.getAlpha() != 0f) bar.setAlpha(0f);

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
                return new String[]{"tabhost", "bottom_bg", "tab_container_line"};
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
                    if (bar.getAlpha() != 0f) bar.setAlpha(0f);
                    VivoMaterialSuppressor.suppress(bar);
                    View parent = bar.getParent() instanceof View ? (View) bar.getParent() : null;
                    if (parent != null && parent.getHeight() > 0 && parent.getHeight() <= dp(420f)) {
                        VivoMaterialSuppressor.suppress(parent);
                    }
                    frames++;
                    // 商店/笔记的浅色容器会被宿主重建，每 ~100ms 重新清一次。
                    if (frames % 6 == 0 && ("vivo_app_store".equals(app.key) || "vivo_notes".equals(app.key))) {
                        clearChrome(bar);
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

    @Override public View getBackdropSourceView() {
        // LiquidVivo 对相册固定用 gallery_tab_root 当取景页，底栏不在这个子树里，
        // 不会把底栏自己拍进取景纹理（否则会出现"透明/黑底"）。
        if ("vivo_gallery".equals(app.key)) {
            int id = activity.getResources().getIdentifier("gallery_tab_root", "id", app.packageName);
            if (id != 0) {
                View root = decor() == null ? null : decor().findViewById(id);
                if (root != null && root.isAttachedToWindow()) return root;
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
                    || name.contains("preview") || name.contains("viewer")) {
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