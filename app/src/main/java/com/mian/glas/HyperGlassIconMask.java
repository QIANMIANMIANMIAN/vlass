package com.mian.glas;

import android.graphics.Bitmap;

/**
 * 单色玻璃图标算法 —— **逐行移植自 HyperGlass 的 adapters/icons/mask.c**。
 *
 * 原文件是给小米桌面 com.miui.home 用的 native 指令 patch，
 * 但其中的 clear_content() 是**纯像素处理**：输入一段 ARGB 像素，输出单色剪影。
 * 它不依赖小米桌面的任何结构，所以这一段可以原样移植到 vivo 桌面。
 *
 * ============ 原算法（mask.c）做的事 ============
 *  1. 输入是正方形像素缓冲（w*w），w 在 24..512 之间；不是正方形直接放弃。
 *  2. **判断"底板"（plate）**：图标四角 + 四边中点共 8 个采样点，
 *     如果有 ≥3 个不透明 → 认为这个图标自带一张不透明底板（比如圆角方形的自适应图标底）。
 *  3. 若判定有底板，就先从四个"四分之一位置"采样出底色，
 *     再对每个像素算它和背景色的差（color distance + 亮度差），
 *     差值低于阈值的像素被压掉 —— 也就是**把底板抠掉，只留图形**。
 *  4. 边缘处理：贴着边的像素按 inset 渐隐（remove 时），
 *     四角做一个"外圆角" coverage 计算，把正方形的角吃掉变成圆角。
 *  5. 最后统一换算成 intensity（单色强度）写回 RGB，alpha 写总覆盖度。
 *
 * ============ 移植说明 ============
 *  - C 里的 u8/u32 直接用 int 表示（Java 无符号，这里数值范围都 < 2^32，用 long 过渡）
 *  - 原文件把三个通道按 R*54 + G*183 + B*19 算亮度（BT.601 附近的定点近似），
 *    属于 sRGB 权重，保持不变
 *  - 所有除法/移位与原文件一致，保证像素级对齐
 *  - 输出：单色 alpha 图（RGB 全设为 tint，A 为覆盖度）
 */
final class HyperGlassIconMask {

    private HyperGlassIconMask() {}

    /**
     * 输出模式。
     *
     *  - GRAYSCALE：**mask.c 原版行为** —— p[0]=p[1]=p[2]=value，单通道灰度。
     *               这是 HyperGlass 真机上的样子，不染色。
     *  - TINT     ：我自己加的改编 —— 用 tint 的颜色乘以 value。
     *               用于"跟随壁纸深浅"（深色壁纸白剪影 / 浅色壁纸黑剪影）。
     *
     * 默认走 GRAYSCALE，保证与 HyperGlass 一致；需要染色时显式传 TINT。
     */
    static final int MODE_GRAYSCALE = 0;
    static final int MODE_TINT = 1;

    /** 与原 mask.c 一致的常量 */
    private static final int MIN_SIZE = 24;
    private static final int MAX_SIZE = 512;
    private static final int ALPHA_PLATE = 180;
    private static final int EDGE_DIV = 16;      // m = w/16
    private static final int ALPHA_SCALE = 220;  // a = a*220/255
    private static final int CONTRAST_BASE = 36;
    private static final int CONTRAST_MAX = 160;
    private static final int LUM_CLAMP = 128;
    private static final int LUM_BASE = 160;
    private static final int LUM_SCALE = 95;
    private static final int BASE_ALPHA = 18;    // base = 18*coverage/255

    /**
     * 原地处理一个正方形图标的像素。
     *
     * @param src   源位图（会被读取，不修改）
     * @param tint  单色颜色（0xFF000000 黑 / 0xFFFFFFFF 白）
     * @return 处理后的新位图（尺寸同 src）；尺寸不合法返回 null
     */
    /** 原版灰度（与 mask.c 完全一致）。 */
    static Bitmap apply(Bitmap src) {
        return apply(src, 0xFFFFFFFF, MODE_GRAYSCALE);
    }

    static Bitmap apply(Bitmap src, int tint) {
        return apply(src, tint, MODE_TINT);
    }

    /** 空心模式：只保留描边（未选中）。 */
    static Bitmap applyOutline(Bitmap src, int tint) {
        return apply(src, tint, MODE_TINT, true);
    }

    static Bitmap applySolid(Bitmap src, int tint) {
        return apply(src, tint, MODE_TINT, false);
    }

    static Bitmap apply(Bitmap src, int tint, int mode) {
        return apply(src, tint, mode, false);
    }

    static Bitmap apply(Bitmap src, int tint, int mode, boolean outline) {
        if (src == null) return null;
        final int w = src.getWidth();
        final int h = src.getHeight();
        if (w != h || w < MIN_SIZE || w > MAX_SIZE) return null;

        final int n = w * w;
        final int[] px = new int[n];
        try {
            src.getPixels(px, 0, w, 0, 0, w, h);
        } catch (Throwable t) {
            return null;
        }

        // ---- 步骤 2：判断是否有底板 ----
        final int m = w / EDGE_DIV;
        if (m <= 0) return null;

        int plateHits = 0;
        // 原文件: 四角 + 上下左右中点，共 8 个点
        int[][] probe = new int[][]{
                {w / 2, m}, {w / 2, w - 1 - m},                       // i=0,1
                {m, w / 2}, {w - 1 - m, w / 2},                       // i=2,3
                {w / 4, m}, {w / 4, w - 1 - m},                       // a0,a1
                {3 * w / 4, m}, {3 * w / 4, w - 1 - m},               // b0,b1
        };
        for (int i = 0; i < 4; i++) {
            int x = probe[i][0];
            int y = probe[i][1];
            if (alphaOf(px[y * w + x]) > ALPHA_PLATE) plateHits++;
        }
        boolean plate = plateHits >= 3;
        // a0/a1/b0/b1 四个采样点也必须不透明才认为有底板
        for (int i = 4; i < 8; i++) {
            int x = probe[i][0];
            int y = probe[i][1];
            if (alphaOf(px[y * w + x]) <= ALPHA_PLATE) {
                plate = false;
                break;
            }
        }

        // ---- 步骤 3：采样底板四角底色（原 color() 会把 alpha 归一到 255）----
        int lt = 0, rt = 0, lb = 0, rb = 0;
        if (plate) {
            lt = premultipliedColor(px, probe[4][0], probe[4][1], w);
            rt = premultipliedColor(px, probe[5][0], probe[5][1], w);
            lb = premultipliedColor(px, probe[6][0], probe[6][1], w);
            rb = premultipliedColor(px, probe[7][0], probe[7][1], w);
        }

        // ---- 步骤 4/5：逐像素处理 ----
        final int half = w / 2;
        final int quarter = w / 4;
        final int threeQuarter = 3 * w / 4;
        final int cornerR = w / 4;
        final int innerSq = (2 * cornerR - 1) * (2 * cornerR - 1);
        final int outerSq = (2 * cornerR + 1) * (2 * cornerR + 1);
        final int span = w - 1 - 2 * m;

        int[] out = new int[n];
        int[] alphas = outline ? new int[n] : null;
        for (int y = 0; y < w; y++) {
            final int rowBase = y * w;
            final boolean remove = plate;

            // 每行的左右底板底色（垂直方向插值）
            int v = y < quarter ? 0 : (y > threeQuarter ? half : y - quarter);
            int left = blend(lt, lb, v, half);
            int right = blend(rt, rb, v, half);

            for (int x = 0; x < w; x++) {
                final int idx = rowBase + x;
                int p = px[idx];
                int a = alphaOf(p);
                int intensity = 255;

                if (remove && a != 0) {
                    int t = x < m ? 0 : (x > w - 1 - m ? w - 1 - 2 * m : x - m);
                    int bg = blend(left, right, t, span);
                    int metrics = distance(p, bg);
                    int d = metrics & 0xFF;
                    intensity = (metrics >>> 8) & 0xFFFF;
                    int contrast = d > CONTRAST_BASE ? d - CONTRAST_BASE : 0;
                    if (contrast > CONTRAST_MAX) contrast = CONTRAST_MAX;
                    a = a * contrast / CONTRAST_MAX;
                }

                // ---- finish() ----
                int edge = w / EDGE_DIV;
                int inset = Math.min(x, y);
                int z = w - 1 - x;
                if (z < inset) inset = z;
                z = w - 1 - y;
                if (z < inset) inset = z;
                if (remove && inset < edge) {
                    a = a * inset / Math.max(1, edge);
                }
                a = a * ALPHA_SCALE / 255;

                int dx = Math.min(x, w - 1 - x);
                int dy = Math.min(y, w - 1 - y);
                int coverage = 255;
                if (dx < cornerR && dy < cornerR) {
                    int cx = 2 * (cornerR - dx) - 1;
                    int cy = 2 * (cornerR - dy) - 1;
                    int q = cx * cx + cy * cy;
                    if (q >= outerSq) coverage = 0;
                    else if (q > innerSq) coverage = (outerSq - q) * 255 / (outerSq - innerSq);
                }

                a = a * coverage / 255;
                int base = BASE_ALPHA * coverage / 255;
                if (remove) base = base * alphaOf(p) / 255;

                int b = base * (255 - a) / 255;
                int total = a + b;
                int value = total != 0 ? (a * intensity + b * 255) / total : 0;

                if (alphas != null) alphas[idx] = total;
                // 写回：GRAYSCALE 走原版（RGB 同一灰度值），TINT 走染色
                out[idx] = mode == MODE_GRAYSCALE
                        ? packGrayscale(value, total)
                        : packTint(tint, value, total);
            }
        }

        // ==== 空心：alpha 减去「腐蚀后」的 alpha，只剩一圈描边 ====
        if (alphas != null) {
            int stroke = Math.max(2, w / 24);
            for (int y = 0; y < w; y++) {
                for (int x = 0; x < w; x++) {
                    int idx = y * w + x;
                    int a = alphas[idx];
                    if (a == 0) {
                        out[idx] = 0;
                        continue;
                    }
                    int inner = 255;
                    for (int dy = -stroke; dy <= stroke; dy++) {
                        int yy = y + dy;
                        if (yy < 0 || yy >= w) { inner = 0; break; }
                        for (int dx = -stroke; dx <= stroke; dx++) {
                            int xx = x + dx;
                            int sample = (xx < 0 || xx >= w) ? 0 : alphas[yy * w + xx];
                            if (sample < inner) inner = sample;
                        }
                    }
                    int edge = Math.max(0, a - inner);
                    out[idx] = (Math.min(255, edge) << 24)
                            | (tint & 0x00FFFFFF);
                }
            }
        }

        Bitmap dst;
        try {
            dst = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            dst.setPixels(out, 0, w, 0, 0, w, h);
        } catch (Throwable t) {
            return null;
        }
        return dst;
    }

    // ================= 原文件对应函数 =================

    /** distance(p, b)：返回 (maxChannelDiff) | ((160 + lumDiff*95/128) << 8) */
    private static int distance(int p, int b) {
        int d = 0;
        for (int i = 0; i < 3; i++) {
            int q = ((p >>> (8 * i)) & 255) - ((b >>> (8 * i)) & 255);
            int abs = q < 0 ? -q : q;
            if (abs > d) d = abs;
        }
        int pl = (((p & 255) * 54 + ((p >>> 8) & 255) * 183 + ((p >>> 16) & 255) * 19) >>> 8);
        int bl = (((b & 255) * 54 + ((b >>> 8) & 255) * 183 + ((b >>> 16) & 255) * 19) >>> 8);
        int lum = pl > bl ? pl - bl : bl - pl;
        if (lum > LUM_CLAMP) lum = LUM_CLAMP;
        return d | ((LUM_BASE + lum * LUM_SCALE / LUM_CLAMP) << 8);
    }

    /** blend(a, b, t, n)：三通道线性插值 */
    private static int blend(int a, int b, int t, int n) {
        if (n <= 0) return a;
        int v = 0;
        for (int j = 0; j < 3; j++) {
            int av = (a >>> (8 * j)) & 255;
            int bv = (b >>> (8 * j)) & 255;
            v |= (((av * (n - t) + bv * t) / n) & 255) << (8 * j);
        }
        return v;
    }

    /** color(p)：把像素按 alpha 归一化成"未预乘"的颜色（BGRA 顺序与 C 一致） */
    private static int premultipliedColor(int[] px, int x, int y, int w) {
        int p = px[y * w + x];
        int a = alphaOf(p);
        if (a == 0) return 0;
        int r = ((p >>> 16) & 255) * 255 / a;
        int g = ((p >>> 8) & 255) * 255 / a;
        int b = (p & 255) * 255 / a;
        return (Math.min(b, 255)) | (Math.min(g, 255) << 8) | (Math.min(r, 255) << 16);
    }

    private static int alphaOf(int p) {
        return (p >>> 24) & 255;
    }

    /**
     * 原版写回：mask.c 里就是
     *     p[0]=p[1]=p[2]=value;  p[3]=total;
     * 即 RGB 三通道都写同一个 value，形成灰度剪影。
     */
    private static int packGrayscale(int value, int alpha) {
        int v = Math.min(255, Math.max(0, value));
        int a = Math.min(255, Math.max(0, alpha));
        return (a << 24) | (v << 16) | (v << 8) | v;
    }

    /** 按 intensity 与 coverage 生成最终像素。 */
    private static int packTint(int tint, int value, int alpha) {
        // C 版是单通道值写进 RGB；这里改成"用 tint 的颜色、按 value 调亮度"
        int tr = (tint >>> 16) & 255;
        int tg = (tint >>> 8) & 255;
        int tb = tint & 255;
        // value=255 → tint 原色；value 越小越暗
        int r = tr * value / 255;
        int g = tg * value / 255;
        int b = tb * value / 255;
        int a = Math.min(255, alpha);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}
