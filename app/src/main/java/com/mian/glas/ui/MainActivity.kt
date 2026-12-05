package com.mian.glas.ui

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.mian.glas.Prefs
import com.mian.glas.Targets

private val Bg = Color(0xFF06070B)
private val CardFill = Color(0x14FFFFFF)
private val CardStroke = Color(0x1FFFFFFF)
private val TextPrimary = Color(0xFFF4F7FB)
private val TextSecondary = Color(0xFF8E97A6)
private val Accent = Color(0xFF8FD6FF)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { HomeScreen(this) }
    }
}

private fun intPref(ctx: Context, key: String, def: Int): Int =
    ctx.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE).getInt(key, def)

private fun boolPref(ctx: Context, key: String, def: Boolean): Boolean =
    ctx.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE).getBoolean(key, def)

private fun putInt(ctx: Context, key: String, value: Int) {
    ctx.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE).edit().putInt(key, value).apply()
}

private fun putBool(ctx: Context, key: String, value: Boolean) {
    ctx.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE).edit().putBoolean(key, value).apply()
}

@Composable
private fun HomeScreen(ctx: Context) {
    Box(modifier = Modifier.fillMaxSize().background(Bg)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(Color(0x332C7FFF), Color(0x00000000)),
                        center = Offset(220f, 120f),
                        radius = 900f
                    )
                )
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(top = 56.dp, bottom = 40.dp)
        ) {
            Header()
            Spacer(Modifier.height(22.dp))
            PreviewCard(ctx)
            Spacer(Modifier.height(26.dp))
            SectionTitle("已适配应用", "只会为下列 OriginOS 官方应用挂载")
            Spacer(Modifier.height(12.dp))
            AppList(ctx)
            Spacer(Modifier.height(26.dp))
            SectionTitle("外观", "与 LiquidGlass 一致的玻璃参数")
            Spacer(Modifier.height(12.dp))
            StyleCard(ctx)
            Spacer(Modifier.height(28.dp))
            Text(
                text = "改完设置后，把目标应用从后台划掉再打开即可生效。\nvlass 只换底栏外观，不改动应用内的任何布局与数据。",
                color = TextSecondary,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
            Spacer(Modifier.height(18.dp))
            Text("v1.0.0 · com.mian.glas", color = Color(0xFF4E5563), fontSize = 11.sp)
        }
    }
}

@Composable
private fun Header() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(listOf(Color(0x40FFFFFF), Color(0x0DFFFFFF)))
                )
                .border(1.dp, Color(0x40FFFFFF), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(24.dp)
                    .height(12.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xCCFFFFFF))
            )
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text("vlass", color = TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "OriginOS · Liquid Glass 底栏",
                color = TextSecondary,
                fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun PreviewCard(ctx: Context) {
    val transparency = remember { mutableStateOf(intPref(ctx, Prefs.KEY_TRANSPARENCY, 58)) }
    val radius = remember { mutableStateOf(intPref(ctx, Prefs.KEY_RADIUS, 100)) }
    val height = remember { mutableStateOf(intPref(ctx, Prefs.KEY_HEIGHT, 58)) }
    val saturation = remember { mutableStateOf(intPref(ctx, Prefs.KEY_SATURATE, 168)) }

    Card {
        Column(modifier = Modifier.padding(18.dp)) {
            Text("实时预览", color = TextSecondary, fontSize = 11.sp)
            Spacer(Modifier.height(14.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(150.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF1B2A3A), Color(0xFF2E1F3C), Color(0xFF12202B))
                        )
                    ),
                contentAlignment = Alignment.BottomCenter
            ) {
                // 模拟背后的内容
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    repeat(3) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0x33FFFFFF))
                        )
                    }
                }
                val h = (height.value * 0.72f).dp
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                        .height(h)
                        .clip(
                            RoundedCornerShape(
                                percent = radius.value.coerceIn(1, 100)
                            )
                        )
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    Color.White.copy(alpha = 0.30f * transparency.value / 58f),
                                    Color.White.copy(alpha = 0.10f * transparency.value / 58f)
                                )
                            )
                        )
                        .border(
                            1.dp,
                            Color.White.copy(alpha = 0.35f),
                            RoundedCornerShape(percent = radius.value.coerceIn(1, 100))
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val items = listOf("照片", "相册", "探索", "我")
                    items.forEachIndexed { i, label ->
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clip(CircleShape)
                                        .background(
                                            Color.White.copy(alpha = if (i == 0) 0.95f else 0.55f)
                                        )
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    label,
                                    color = Color.White.copy(alpha = if (i == 0) 0.95f else 0.6f),
                                    fontSize = 9.sp
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "饱和度 ${saturation.value}% · 圆角 ${radius.value}%",
                color = Color(0xFF5C6472),
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun AppList(ctx: Context) {
    val pm = ctx.packageManager
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Targets.ALL.forEach { target ->
            val enabledKey = Prefs.enabledKey(target.packageName)
            var enabled by remember { mutableStateOf(boolPref(ctx, enabledKey, true)) }
            val installed = remember {
                try {
                    pm.getApplicationInfo(target.packageName, 0)
                    true
                } catch (_: Throwable) {
                    false
                }
            }
            val icon = remember {
                if (!installed) null else try {
                    pm.getApplicationIcon(target.packageName).toBitmap(96, 96).asImageBitmap()
                } catch (_: Throwable) {
                    null
                }
            }

            Card {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(Color(0x1AFFFFFF)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (icon != null) {
                            Image(
                                bitmap = icon,
                                contentDescription = null,
                                modifier = Modifier.size(30.dp).clip(RoundedCornerShape(8.dp))
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.35f))
                            )
                        }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            target.displayName,
                            color = if (installed) TextPrimary else Color(0xFF6B7280),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            if (installed) target.packageName else "未安装",
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = enabled && installed,
                        enabled = installed,
                        onCheckedChange = {
                            enabled = it
                            putBool(ctx, enabledKey, it)
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFF0A0C11),
                            checkedTrackColor = Accent,
                            uncheckedThumbColor = Color(0xFF9AA3B2),
                            uncheckedTrackColor = Color(0x22FFFFFF),
                            uncheckedBorderColor = Color(0x22FFFFFF)
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun StyleCard(ctx: Context) {
    Card {
        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
            SliderRow(ctx, "透明度", Prefs.KEY_TRANSPARENCY, 20, 100, "%", 58)
            SliderRow(ctx, "背景模糊", Prefs.KEY_BLUR, 0, 40, "dp", 24)
            SliderRow(ctx, "底栏高度", Prefs.KEY_HEIGHT, 44, 80, "dp", 58)
            SliderRow(ctx, "圆角", Prefs.KEY_RADIUS, 30, 100, "%", 100)
            SliderRow(ctx, "图标大小", Prefs.KEY_ICON, 16, 28, "dp", 22)
            SliderRow(ctx, "背景饱和度", Prefs.KEY_SATURATE, 100, 220, "%", 168)
            var labels by remember { mutableStateOf(boolPref(ctx, Prefs.KEY_LABELS, true)) }
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("显示文字", color = TextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Switch(
                    checked = labels,
                    onCheckedChange = {
                        labels = it
                        putBool(ctx, Prefs.KEY_LABELS, it)
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color(0xFF0A0C11),
                        checkedTrackColor = Accent,
                        uncheckedThumbColor = Color(0xFF9AA3B2),
                        uncheckedTrackColor = Color(0x22FFFFFF),
                        uncheckedBorderColor = Color(0x22FFFFFF)
                    )
                )
            }
        }
    }
}

@Composable
private fun SliderRow(
    ctx: Context,
    label: String,
    key: String,
    min: Int,
    max: Int,
    unit: String,
    default: Int
) {
    var value by remember { mutableStateOf(intPref(ctx, key, default)) }
    Column(modifier = Modifier.padding(top = 14.dp, bottom = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = TextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text(
                "$value$unit",
                color = TextSecondary,
                fontSize = 12.sp
            )
        }
        Slider(
            value = value.toFloat(),
            onValueChange = {
                value = it.toInt()
                putInt(ctx, key, value)
            },
            valueRange = min.toFloat()..max.toFloat(),
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Accent,
                inactiveTrackColor = Color(0x22FFFFFF)
            )
        )
    }
}

@Composable
private fun SectionTitle(title: String, subtitle: String) {
    Column {
        Text(title, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(subtitle, color = TextSecondary, fontSize = 11.sp)
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(CardFill)
            .border(1.dp, CardStroke, RoundedCornerShape(22.dp))
    ) {
        content()
    }
}