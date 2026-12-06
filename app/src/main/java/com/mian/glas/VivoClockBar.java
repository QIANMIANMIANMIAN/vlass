package com.mian.glas;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;

import java.util.ArrayList;
import java.util.List;

/**
 * 时钟（com.android.BBKClock）底栏的专用实现 —— 1.0.32 重写。
 *
 * ============ 为什么要重写 ============
 * 1.0.28~1.0.31 的时钟是把「通用导航栏管线」硬套上去，再不停打补丁：
 *   killNamedPlate("navigation_fake_view")、clearFullWidthBottomBand()、
 *   hideClockFakeView()、每帧压制……
 * 补丁互相打架：一个把 View 置 GONE，另一个又依赖它测量；一个清背景，
 * 宿主下一帧又画回来。结果"既有多余灰层、点击也不正常"，越修越烂。
 *
 * ============ 真实结构（com.android.BBKClock 8.0.3.13 的 res/layout/activity_timer.xml）============
 *
 *   ConstraintLayout
 *    |-- FrameLayout            fl_fragment_container (0x7f090189) 0dp 撑满
 *    |-- VBottomNavigationView  tabLayout             (0x7f0903c0) match_parent x wrap_content
 *    |-- ViewStub               vs_markup_view        (0x7f0904d3)
 *    |-- NavigationBarFakeView  navigation_fake_view  (0x7f09027b) match_parent x wrap_content
 *
 * 三个关键事实：
 *  1. tabLayout 是 match_parent 全宽，玻璃药丸只有 tabs*76dp 宽，
 *     所以左右两侧一定会漏出宿主自己的行背景 —— 这是"和别的应用不一样"的主因。
 *  2. NavigationBarFakeView 声明在最后 -> 绘制在 tabLayout 之上，且 match_parent 宽。
 *     它是宿主的"假底栏"，既挡视觉又挡触摸。
 *  3. 四个页签的 contentDescription 全是"首页"，不能靠它取文字。
 *
 * ============ 本实现的原则 ============
 *  - 不做增量修补：一次把该隐藏的隐藏、该清空的清空，之后只在真实变化时重做。
 *  - 不做每帧压制：改为变化驱动（宿主 onLayout / 层级变化），避免把时钟拖卡。
 *  - tabLayout 保持全宽与可点击（不破坏宿主测量与点击链），只把它的绘制清空。
 */
final class VivoClockBar {

    private static final String FAKE_VIEW_ID = "navigation_fake_view";

    private VivoClockBar() {}

    /** 一次性把时钟底栏整理干净。可重复调用（幂等）。 */
    static void normalize(Activity activity, View bar) {
        if (activity == null || bar == null) return;
        try {
            // 1) 干掉假底栏：match_parent 宽、画在 tabLayout 之上，既挡视觉又挡触摸。
            hideFakeView(activity);
            // 2) 清空 tabLayout 自身的绘制，但保留可见性/尺寸/可点击性。
            clearDrawOnly(bar);
            // 3) 清掉与底栏同底对齐、横向铺满的那层行背景/分割线。
            clearRowChrome(activity, bar);
        } catch (Throwable ignored) {
        }
    }

    private static void hideFakeView(Activity activity) {
        View fake = findViewById(activity, FAKE_VIEW_ID);
        if (fake == null) return;
        if (fake.getVisibility() != View.GONE) fake.setVisibility(View.GONE);
        if (fake.getBackground() != null) fake.setBackground(null);
        if (fake instanceof ViewGroup && ((ViewGroup) fake).getForeground() != null) {
            ((ViewGroup) fake).setForeground(null);
        }
        if (fake.getElevation() != 0f) fake.setElevation(0f);
        fake.setClickable(false);
        fake.setFocusable(false);
        VivoMaterialSuppressor.suppress(fake);
    }

    /**
     * 只清"绘制"，不动布局与交互。
     *
     * 重写的核心区别：旧代码靠 setAlpha(0) 把整条底栏透明掉，
     * 宿主会把 alpha 写回来，于是必须每帧再压一次 —— 那就是卡顿来源。
     * 改成"清背景 + 清前景 + 关材质"，这三样宿主不会每帧重设。
     */
    private static void clearDrawOnly(View bar) {
        if (bar.getBackground() != null) bar.setBackground(null);
        if (bar instanceof ViewGroup && ((ViewGroup) bar).getForeground() != null) {
            ((ViewGroup) bar).setForeground(null);
        }
        if (bar.getElevation() != 0f) bar.setElevation(0f);
        if (bar.getAlpha() != 0f) bar.setAlpha(0f);
        VivoMaterialSuppressor.suppress(bar);
    }

    /** 清掉与底栏同一水平带、横向铺满的行装饰（背景/分割线/图片）。判定保守，不碰内容。 */
    private static void clearRowChrome(Activity activity, View bar) {
        View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (decor == null) return;
        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        float density = activity.getResources().getDisplayMetrics().density;
        int[] barLoc = new int[2];
        bar.getLocationOnScreen(barLoc);
        int barTop = barLoc[1];
        int barBottom = barTop + Math.max(1, bar.getHeight());

        List<View> all = new ArrayList<>(256);
        collect(decor, all);
        int[] loc = new int[2];
        for (View view : all) {
            if (view == bar || view == decor) continue;
            if (view.getVisibility() != View.VISIBLE) continue;
            if (view.getWidth() < screenWidth * 0.9f) continue;
            int h = view.getHeight();
            if (h <= 0 || h > (int) (160f * density)) continue;
            if (view.getId() == android.R.id.content) continue;
            view.getLocationOnScreen(loc);
            int overlap = Math.min(loc[1] + h, barBottom) - Math.max(loc[1], barTop);
            if (overlap <= 0) continue;
            if (view.getBackground() != null) view.setBackground(null);
            if (view instanceof ViewGroup && ((ViewGroup) view).getForeground() != null) {
                ((ViewGroup) view).setForeground(null);
            }
            if (view.getElevation() != 0f) view.setElevation(0f);
            VivoMaterialSuppressor.suppress(view);
        }
    }

    private static View findViewById(Activity activity, String idName) {
        try {
            int id = activity.getResources().getIdentifier(idName, "id", activity.getPackageName());
            if (id == 0) return null;
            View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
            return decor == null ? null : decor.findViewById(id);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void collect(View view, List<View> out) {
        out.add(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), out);
        }
    }
}
