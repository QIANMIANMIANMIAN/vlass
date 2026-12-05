package com.mian.glas;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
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
    private View cachedBar;
    private List<View> tabs = new ArrayList<>();
    private List<View> allTabs = new ArrayList<>();
    private String[] labels;
    private Bitmap[] icons;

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
                found = findExactClass(ANDROID_TAB_WIDGET);
                if (found == null) found = findId("tabs");
                break;
            case "vivo_notes":
                found = findExactClass(VIVO_NOTES_NAV);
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
        final ViewTreeObserver observer = decor.getViewTreeObserver();
        observer.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            private int attempts = 0;
            @Override public boolean onPreDraw() {
                attempts++;
                boolean ready = resolveBar() != null;
                if (!ready && attempts < 180) return true;
                if (observer.isAlive()) observer.removeOnPreDrawListener(this);
                retryArmed = false;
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

        int hidden = settings == null ? 0 : settings.hiddenMask;
        List<View> shown = new ArrayList<>();
        for (int i = 0; i < allTabs.size(); i++) {
            if ((hidden & (1 << i)) != 0) continue;
            shown.add(allTabs.get(i));
        }
        tabs = shown;

        if (tabs.isEmpty()) {
            labels = app.visibleLabels(settings);
            icons = new Bitmap[0];
            ModuleLog.w(TAG, app.key + ": no tabs resolved, falling back to declared labels");
            return;
        }
        ModuleLog.i(TAG, app.key + ": tabs=" + tabs.size());

        String[] resolvedLabels = new String[tabs.size()];
        Bitmap[] resolvedIcons = new Bitmap[tabs.size()];
        for (int i = 0; i < tabs.size(); i++) {
            View item = tabs.get(i);
            String label = textOf(item);
            if (label == null || label.trim().isEmpty()) {
                label = i < app.labels.length ? app.labels[i] : "";
            }
            resolvedLabels[i] = label;
            resolvedIcons[i] = rasterize(iconOf(item));
        }
        labels = resolvedLabels;
        icons = resolvedIcons;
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

    @Override public int detectSelectedIndex() {
        refresh();
        for (int i = 0; i < tabs.size(); i++) {
            if (selected(tabs.get(i))) return i;
        }
        return -1;
    }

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
            Drawable drawable = ((ImageView) view).getDrawable();
            if (drawable != null) return drawable;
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

    private Bitmap rasterize(Drawable drawable) {
        if (drawable == null) return null;
        try {
            int size = Math.round(24f * activity.getResources().getDisplayMetrics().density);
            Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            drawable.setBounds(0, 0, size, size);
            drawable.draw(canvas);
            return bitmap;
        } catch (Throwable ignored) {
            return null;
        }
    }
}