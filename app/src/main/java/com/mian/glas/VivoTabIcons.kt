package com.mian.glas

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate

/**
 * OriginOS 官方应用底栏的自绘图标集（vlass 1.0.29 起）。
 *
 * 为什么要有这一套：
 *  - 旧路径是“抓宿主页签图标像素 → 二值化成纯黑 alpha 遮罩 → 按内容外接框拉伸到 86% 占位”。
 *    这条路有三个固有的丑：
 *      1) 宿主选中态是实心、未选中是描边，两者外接框不同，归一化后一个偏大一个偏小；
 *      2) 抓取正好落在动画中间帧时，图标会被压扁或裁掉一角；
 *      3) 应用商店/时钟这类宿主的页签图标自带装饰（圆角底板、粗细不一的描边），
 *         二值化后全糊成一坨黑块，这就是用户说的“太丑”。
 *  - 现在按「应用 + 页签文字」直接用矢量路径画：统一 24dp 网格、统一 1.85dp 描边、
 *    统一光学尺寸（内容限制在 ±9，即 75% 占位），选中态换实心版本。
 *
 * 接不接得住由 [vivoTabIconKind] 单点决定，绘制与判定不会漂移。
 */
internal fun vivoTabIconKind(appKey: String, label: String): String? {
    val key = normalizeVivoLabel(label)
    if (key.isEmpty()) return null
    // 应用专属优先，避免不同宿主同名页签串味。
    val specific = when (appKey) {
        "vivo_gallery" -> when (key) {
            "照片", "照片和视频", "图片", "相片" -> "photo"
            "相册", "影集", "专辑" -> "album"
            "探索", "发现" -> "compass"
            else -> null
        }
        "vivo_clock" -> when (key) {
            "闹钟", "时钟", "闹铃" -> "alarm"
            "世界时钟", "世界时间", "时区" -> "world_clock"
            "计时器", "倒计时", "定时器" -> "timer"
            "秒表", "码表" -> "stopwatch"
            else -> null
        }
        "vivo_file_manager" -> when (key) {
            "最近", "最近文件", "最近使用" -> "recent"
            "文件", "全部文件", "浏览", "存储" -> "folder"
            "云盘", "云空间", "云端" -> "cloud"
            else -> null
        }
        "vivo_contacts" -> when (key) {
            "电话", "拨号", "通话", "拨号盘" -> "phone"
            "联系人", "通讯录", "名片" -> "contacts"
            else -> null
        }
        "vivo_app_store" -> when (key) {
            "推荐", "精选" -> "sparkle"
            "游戏", "手游" -> "game"
            "应用", "软件", "全部应用" -> "apps"
            "管理", "更新管理", "已安装" -> "sliders"
            "我的", "个人中心" -> "person"
            else -> null
        }
        "vivo_notes" -> when (key) {
            "笔记", "全部笔记" -> "note"
            "待办", "任务", "清单" -> "todo"
            "文件夹", "分组", "标签" -> "folder"
            "我的", "个人中心" -> "person"
            else -> null
        }
        else -> null
    }
    if (specific != null) return specific
    // 各宿主共用的通用页签。
    return when (key) {
        "我的", "我", "个人", "个人中心" -> "person"
        "首页", "主页", "推荐首页" -> "home"
        "消息", "通知", "动态" -> "message"
        "购物车", "购物袋" -> "cart"
        "设置", "管理" -> "sliders"
        "文件夹", "文件" -> "folder"
        "笔记" -> "note"
        "探索", "发现" -> "compass"
        "推荐" -> "sparkle"
        else -> null
    }
}

internal fun vivoTabIconHandles(appKey: String, label: String): Boolean =
    vivoTabIconKind(appKey, label) != null

/**
 * 给 Java 侧（VivoNavigatorAdapter）用的稳定入口。
 *
 * 存在的意义：vivo 宿主的页签图标改由矢量绘制后，适配器那边就**不需要再抓位图**了。
 * 旧逻辑每个适配器实例都会给每个页签 rasterizeIcon 一次（新实例 = 空缓存 = 全量重抓），
 * 而适配器每 6 秒会被心跳重建一次 —— 每 6 秒一批位图分配 + 重新 publish，
 * 这就是底栏周期性闪一下的直接原因。这里让 Java 侧能问一句"这个页签要位图吗"。
 */
object VivoTabIconSet {
    @JvmStatic
    fun handles(appKey: String?, label: String?): Boolean {
        if (appKey == null || label == null) return false
        return vivoTabIconKind(appKey, label) != null
    }
}

private fun normalizeVivoLabel(label: String): String =
    label.trim().lowercase().replace(" ", "").replace("\u3000", "")

/**
 * 画一个 OriginOS 风格页签图标。返回 false 表示这套图标没有覆盖该 label，调用方自行兜底。
 */
internal fun DrawScope.drawVivoTabIcon(
    appKey: String,
    label: String,
    color: Color,
    selected: Boolean,
): Boolean {
    val kind = vivoTabIconKind(appKey, label) ?: return false

    val s = size.minDimension / 24f
    val cx = size.width / 2f
    val cy = size.height / 2f
    // 未选中细描边、选中略粗 + 实心，和 OriginOS 自己的语义一致。
    val strokeW = (if (selected) 2.0f else 1.85f) * s
    val outline = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)

    fun p(x: Float, y: Float) = Offset(cx + x * s, cy + y * s)

    fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float = strokeW) {
        drawLine(color, p(x1, y1), p(x2, y2), width, StrokeCap.Round)
    }

    fun roundRect(
        left: Float, top: Float, w: Float, h: Float, corner: Float,
        filled: Boolean = false,
    ) {
        drawRoundRect(
            color = color,
            topLeft = p(left, top),
            size = Size(w * s, h * s),
            cornerRadius = CornerRadius(corner * s, corner * s),
            style = if (filled) Fill else outline,
        )
    }

    fun circle(x: Float, y: Float, radius: Float, filled: Boolean = false) {
        drawCircle(
            color = color,
            radius = radius * s,
            center = p(x, y),
            style = if (filled) Fill else outline,
        )
    }

    fun poly(vararg points: Pair<Float, Float>, closed: Boolean = true, filled: Boolean = false) {
        if (points.size < 2) return
        val path = Path().apply {
            points.forEachIndexed { index, point ->
                if (index == 0) moveTo(cx + point.first * s, cy + point.second * s)
                else lineTo(cx + point.first * s, cy + point.second * s)
            }
            if (closed) close()
        }
        drawPath(path, color, style = if (filled) Fill else outline)
    }

    /** 椭圆弧（描边）。角度同 Compose：0° 在 3 点方向，顺时针为正。 */
    fun arc(startAngle: Float, sweep: Float, left: Float, top: Float, w: Float, h: Float) {
        drawArc(
            color = color,
            startAngle = startAngle,
            sweepAngle = sweep,
            useCenter = false,
            topLeft = p(left, top),
            size = Size(w * s, h * s),
            style = outline,
        )
    }

    // ---------- 可复用的基础形 ----------
    fun personShape() {
        circle(0f, -4.8f, 3.5f, selected)
        if (selected) {
            // 实心肩部：圆角梯形，比半圆更接近 OriginOS 的实心人像。
            poly(
                -6.9f to 8.2f, -6.4f to 4.6f, -2.6f to 2.4f,
                2.6f to 2.4f, 6.4f to 4.6f, 6.9f to 8.2f,
                closed = true, filled = true,
            )
        } else {
            // 描边肩部：下开口的 U 形弧（椭圆下半部分）。
            arc(0f, 180f, -6.9f, -1.4f, 13.8f, 9.6f)
        }
    }

    fun folderShape() {
        if (selected) {
            poly(
                -9f to 7.0f, -9f to -4.6f, -4.4f to -4.6f, -2.9f to -2.6f,
                9f to -2.6f, 9f to 7.0f, closed = true, filled = true,
            )
        } else {
            poly(
                -9f to 7.0f, -9f to -4.6f, -4.4f to -4.6f, -2.9f to -2.6f,
                9f to -2.6f, 9f to 7.0f, closed = true,
            )
        }
    }

    fun compassShape() {
        circle(0f, 0f, 8.5f)
        poly(
            4.6f to -5.2f, 1.3f to 1.3f, -4.6f to 5.2f, -1.3f to -1.3f,
            closed = true, filled = selected,
        )
    }

    fun homeShape() {
        if (selected) {
            poly(
                -9f to -0.4f, 0f to -8.6f, 9f to -0.4f, 9f to 8.2f, 3.0f to 8.2f,
                3.0f to 2.6f, -3.0f to 2.6f, -3.0f to 8.2f, -9f to 8.2f,
                closed = true, filled = true,
            )
        } else {
            poly(-9f to -0.4f, 0f to -8.6f, 9f to -0.4f)
            poly(
                -7.2f to 1.4f, -7.2f to 8.2f, -2.6f to 8.2f, -2.6f to 3.2f,
                2.6f to 3.2f, 2.6f to 8.2f, 7.2f to 8.2f, 7.2f to 1.4f,
            )
        }
    }

    fun slidersShape() {
        val rows = floatArrayOf(-5.4f, 0f, 5.4f)
        val knobs = floatArrayOf(-3.2f, 3.0f, -1.4f)
        rows.forEachIndexed { index, y ->
            line(-8.2f, y, 8.2f, y)
            drawCircle(color, (if (selected) 2.5f else 2.3f) * s, p(knobs[index], y), style = Fill)
        }
    }

    /** 电话听筒：45° 放置的哑铃形，选中实心、未选中略小的实心形（描边版会糊成内部线）。 */
    fun phoneShape() {
        val scale = if (selected) 1f else 0.94f
        rotate(degrees = -45f, pivot = Offset(cx, cy)) {
            drawRoundRect(
                color = color,
                topLeft = p(-5.4f * scale, -1.9f * scale),
                size = Size(10.8f * scale * s, 3.8f * scale * s),
                cornerRadius = CornerRadius(1.9f * scale * s, 1.9f * scale * s),
                style = Fill,
            )
            drawCircle(color, 2.6f * scale * s, p(-5.6f * scale, 0f), style = Fill)
            drawCircle(color, 2.6f * scale * s, p(5.6f * scale, 0f), style = Fill)
        }
    }

    when (kind) {
        // ================= 相册 =================
        "photo" -> {
            roundRect(-9f, -6.8f, 18f, 13.6f, 2.6f)
            // 山形 + 太阳：一个连续的三角峰，避免两条重叠路径互相抵消。
            poly(6.6f to 6.8f, 1.2f to -0.6f, -4.6f to 6.8f, closed = true, filled = selected)
            circle(-4.8f, -3.2f, 1.5f, filled = true)
        }
        "album" -> {
            roundRect(-6.4f, -7.4f, 15.2f, 13.4f, 2.6f)
            poly(-9f to -4.0f, -9f to 6.6f, -1.8f to 6.6f)
            line(-9f, 5.0f, -1.8f, 5.0f)
        }
        // ================= 时钟 =================
        "alarm" -> {
            circle(0f, 1.4f, 7.2f)
            line(0f, -2.4f, 0f, 1.4f)
            line(0f, 1.4f, 3.2f, 3.2f)
            // 两只耳朵
            line(-7.6f, -5.6f, -4.6f, -8.6f)
            line(7.6f, -5.6f, 4.6f, -8.6f)
            arc(180f, 180f, -3.0f, -10.4f, 6.0f, 3.6f)
        }
        "world_clock" -> {
            circle(0f, 0f, 8.4f)
            drawOval(
                color = color,
                topLeft = p(-3.9f, -8.4f),
                size = Size(7.8f * s, 16.8f * s),
                style = outline,
            )
            line(-8.4f, 0f, 8.4f, 0f)
            line(-7.3f, -4.2f, 7.3f, -4.2f)
            line(-7.3f, 4.2f, 7.3f, 4.2f)
        }
        "timer" -> {
            // 沙漏：上下两条横梁 + 中间两个三角，读起来比纯钟面更区分“计时器”。
            line(-6.6f, -7.6f, 6.6f, -7.6f)
            line(-6.6f, 7.6f, 6.6f, 7.6f)
            poly(-4.8f to -6.0f, 4.8f to -6.0f, 0f to 0f, closed = true, filled = selected)
            poly(-4.8f to 6.0f, 4.8f to 6.0f, 0f to 0f, closed = true, filled = selected)
        }
        "stopwatch" -> {
            circle(0f, 1.8f, 6.8f)
            line(0f, 1.8f, 0f, -2.2f)
            line(0f, 1.8f, 3.0f, 3.6f)
            // 顶部按钮
            line(0f, -8.0f, 0f, -5.0f)
            line(-2.6f, -8.0f, 2.6f, -8.0f)
            // 侧边按钮
            line(5.4f, -3.6f, 6.8f, -5.0f)
        }
        // ================= 文件管理 =================
        "recent" -> {
            // 时钟 + 逆时针箭头
            arc(-50f, 290f, -8.2f, -8.2f, 16.4f, 16.4f)
            poly(-8.6f to -9.4f, -3.6f to -8.6f, -8.6f to -4.4f, closed = true, filled = true)
            line(0f, -4.4f, 0f, 0.6f)
            line(0f, 0.6f, 3.2f, 2.4f)
        }
        "cloud" -> if (selected) {
            poly(
                -8.4f to 5.8f, -8.4f to 2.4f, -5.6f to 0.0f, -3.0f to 0.8f,
                -1.4f to -2.8f, 2.2f to -3.6f, 4.8f to -1.0f, 7.4f to 0.2f,
                8.4f to 2.8f, 8.4f to 5.8f, closed = true, filled = true,
            )
        } else {
            arc(160f, 130f, -8.4f, -1.6f, 12.0f, 8.4f)
            arc(285f, 165f, -1.6f, -3.8f, 10.4f, 9.6f)
            arc(15f, 145f, 0.8f, -1.2f, 7.6f, 8.2f)
            line(-8.4f, 5.8f, 8.4f, 5.8f)
        }
        "folder" -> folderShape()
        // ================= 电话与联系人 =================
        "phone" -> phoneShape()
        "contacts" -> {
            roundRect(-7.8f, -8.6f, 15.6f, 17.2f, 2.8f, filled = false)
            line(3.6f, -8.6f, 3.6f, 8.6f)
            circle(-1.9f, -2.4f, 2.2f, filled = selected)
            if (!selected) arc(0f, 180f, -4.6f, 0.4f, 5.4f, 5.4f)
        }
        // ================= 应用商店 =================
        "sparkle" -> {
            // 四角星
            poly(
                0f to -8.8f, 2.2f to -2.2f, 8.8f to 0f, 2.2f to 2.2f,
                0f to 8.8f, -2.2f to 2.2f, -8.8f to 0f, -2.2f to -2.2f,
                closed = true, filled = selected,
            )
            if (!selected) {
                drawCircle(color, 1.5f * s, p(6.2f, -6.4f), style = Fill)
                drawCircle(color, 1.1f * s, p(-6.2f, 5.6f), style = Fill)
            }
        }
        "game" -> {
            roundRect(-9f, -5.4f, 18f, 11.0f, 4.4f, filled = selected)
            if (selected) {
                // 实心底板上的镂空十字：用背景色反画不可行（会露出玻璃），改为略小的描边十字。
                line(-5.0f, -0.6f, -5.0f, 3.4f, strokeW * 1.05f)
                line(-7.0f, 1.4f, -3.0f, 1.4f, strokeW * 1.05f)
            } else {
                line(-5.0f, -0.6f, -5.0f, 3.4f, strokeW * 0.95f)
                line(-7.0f, 1.4f, -3.0f, 1.4f, strokeW * 0.95f)
            }
            drawCircle(color, 1.5f * s, p(4.6f, 0.2f), style = Fill)
            drawCircle(color, 1.5f * s, p(7.0f, 2.6f), style = Fill)
        }
        "apps" -> {
            val cells = listOf(
                -7.9f to -7.9f, 0.7f to -7.9f,
                -7.9f to 0.7f, 0.7f to 0.7f,
            )
            cells.forEach { (x, y) -> roundRect(x, y, 7.2f, 7.2f, 2.0f, filled = selected) }
        }
        "sliders" -> slidersShape()
        // ================= 笔记 =================
        "note" -> {
            poly(
                -7.0f to -8.6f, 3.2f to -8.6f, 7.0f to -4.8f, 7.0f to 8.6f,
                -7.0f to 8.6f, closed = true, filled = selected,
            )
            if (!selected) {
                line(-3.4f, -3.2f, 3.2f, -3.2f)
                line(-3.4f, 0.8f, 3.2f, 0.8f)
                line(-3.4f, 4.8f, 0.6f, 4.8f)
            } else {
                // 实心页面上留一道折角缺口，读起来仍是“文档”。
                line(3.2f, -8.6f, 3.2f, -4.4f)
                line(3.2f, -4.4f, 7.0f, -4.4f)
            }
        }
        "todo" -> {
            roundRect(-8.0f, -8.6f, 16f, 17.2f, 2.8f)
            poly(-5.4f to -3.4f, -3.6f to -1.2f, -0.4f to -5.4f)
            line(1.0f, -3.4f, 5.2f, -3.4f)
            poly(-5.4f to 3.4f, -3.6f to 5.6f, -0.4f to 1.4f)
            line(1.0f, 3.4f, 5.2f, 3.4f)
        }
        // ================= 通用 =================
        "person" -> personShape()
        "home" -> homeShape()
        "compass" -> compassShape()
        "message" -> {
            roundRect(-8.6f, -7.4f, 17.2f, 12.4f, 3.8f, filled = selected)
            poly(-3.8f to 4.8f, -3.8f to 8.4f, 0.6f to 4.8f, closed = true, filled = selected)
            if (!selected) {
                line(-4.6f, -3.6f, 4.6f, -3.6f)
                line(-4.6f, 0.6f, 1.6f, 0.6f)
            }
        }
        "cart" -> {
            poly(-6.4f to -4.2f, 6.4f to -4.2f, 5.2f to 8.0f, -5.2f to 8.0f,
                closed = true, filled = selected)
            arc(180f, 180f, -3.8f, -9.4f, 7.6f, 10.4f)
        }
        else -> return false
    }
    return true
}
