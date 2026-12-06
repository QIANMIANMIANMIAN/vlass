package com.mian.glas;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Method;

/**
 * OriginOS 的底栏白底/模糊层不是普通 background Drawable，而是框架自己挂的一个
 * RenderNode（View.getBackgroundRenderNode）加上 material 交叉淡入 alpha。
 * 只把 background 置 null 完全不影响它，所以笔记和商店会一直留一块白底。
 *
 * 这里按 LiquidVivo 的做法通过反射把 RenderNode alpha、material alpha、blur alpha 归零，
 * 并且每帧重新做一次——宿主每次 layout 都会把 material alpha 写回 1。
 */
final class VivoMaterialSuppressor {

    private static Method backgroundRenderNode;
    private static Method getMaterialAlpha;
    private static Method setMaterialAlpha;
    private static Method getBlurAlpha;
    private static Method setBlurAlpha;
    private static boolean resolved;

    private VivoMaterialSuppressor() {}

    private static synchronized void resolve() {
        if (resolved) return;
        resolved = true;
        try {
            Method method = View.class.getMethod("getBackgroundRenderNode");
            if (method.getReturnType().getName().equals("android.graphics.RenderNode")) {
                backgroundRenderNode = method;
            }
        } catch (Throwable ignored) {
        }
        try {
            getMaterialAlpha = View.class.getMethod("getMaterialCrossFadeAlpha");
            setMaterialAlpha = View.class.getMethod("setMaterialCrossFadeAlpha", float.class);
        } catch (Throwable ignored) {
        }
        try {
            getBlurAlpha = View.class.getMethod("getBlurAlpha");
            setBlurAlpha = View.class.getMethod("setBlurAlphaAndMaterialAlpha", float.class);
        } catch (Throwable ignored) {
        }
    }

    /** 关闭一个 View 上由框架绘制的那层材质。 */
    static void suppress(View view) {
        if (view == null) return;
        resolve();
        if (backgroundRenderNode != null) {
            try {
                Object node = backgroundRenderNode.invoke(view);
                if (node != null) {
                    Method getAlpha = node.getClass().getMethod("getAlpha");
                    Method setAlpha = node.getClass().getMethod("setAlpha", float.class);
                    Object alpha = getAlpha.invoke(node);
                    if (alpha instanceof Float && (Float) alpha != 0f) setAlpha.invoke(node, 0f);
                }
            } catch (Throwable ignored) {
            }
        }
        if (setMaterialAlpha != null) {
            try {
                Object current = getMaterialAlpha == null ? null : getMaterialAlpha.invoke(view);
                if (!(current instanceof Float) || (Float) current != 0f) {
                    setMaterialAlpha.invoke(view, 0f);
                }
            } catch (Throwable ignored) {
            }
        }
        if (setBlurAlpha != null) {
            try {
                setBlurAlpha.invoke(view, 0f);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 底栏自己 + 往上同底对齐的几层容器 + 宿主已知的 chrome 容器，全部压掉材质。
     * 只处理高度像底栏的容器，避免把整页内容一起抹掉。
     */
    static void suppressBar(Activity activity, View bar, int maxHeightDp, String[] chromeIds, String packageName) {
        if (activity == null || bar == null) return;
        float density = activity.getResources().getDisplayMetrics().density;
        int maxHeight = Math.round(maxHeightDp * density);
        suppress(bar);
        View current = bar;
        for (int level = 0; level < 4; level++) {
            if (!(current.getParent() instanceof View)) break;
            View parent = (View) current.getParent();
            if (parent instanceof ViewGroup && parent.getClass().getName().equals("android.widget.FrameLayout")
                    && parent.getId() == android.R.id.content) break;
            if (parent.getHeight() > maxHeight) break;
            if (parent.getBackground() != null) parent.setBackground(null);
            if (parent instanceof ViewGroup && ((ViewGroup) parent).getForeground() != null) {
                ((ViewGroup) parent).setForeground(null);
            }
            if (parent.getElevation() != 0f) parent.setElevation(0f);
            suppress(parent);
            current = parent;
        }
        if (chromeIds == null) return;
        View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (decor == null) return;
        for (String name : chromeIds) {
            int id;
            try {
                id = activity.getResources().getIdentifier(name, "id", packageName);
            } catch (Throwable ignored) {
                continue;
            }
            if (id == 0) continue;
            View chrome = decor.findViewById(id);
            if (chrome == null || chrome == bar) continue;
            if (chrome.getHeight() > maxHeight * 2) continue;
            if (chrome.getBackground() != null) chrome.setBackground(null);
            suppress(chrome);
        }
    }
}