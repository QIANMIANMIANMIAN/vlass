# 已移除：重力倾斜高光（tilt highlight）

## 移除原因
用户要求模块内不包含"桌面动画 / 倾斜动画"这类与液态底栏无关的动效。原实现位于
`app/src/main/java/com/mian/glas/glass/FloatingBottomBar.kt` 的 `rememberGravityRotatedHighlight`，
通过 `rememberDeviceTilt()` 读取重力传感器，让双峰高光的主光源随机身倾斜方向旋转；
设置页卡片则使用 `PressFeedbackType.Tilt` 的按压倾斜反馈。

## 归档代码（原始实现）
```kotlin
private const val GRAVITY_DIR_THRESHOLD_SQ = 0.01f // |g_xy| > 0.1, ≈ 6° tilt

@Composable
private fun rememberGravityRotatedHighlight(
    base: Highlight,
    extraDegrees: Float = 0f,
): Highlight {
    val baseStyle = base.style as BloomStroke
    val tilt by rememberDeviceTilt()
    val rotatedPrimary = remember(tilt, baseStyle.primaryLight, extraDegrees) {
        val basePrimary = baseStyle.primaryLight
        val gx = tilt.gravityX
        val gy = tilt.gravityY
        val gMagSq = gx * gx + gy * gy
        val (lx0, ly0) = if (gMagSq > GRAVITY_DIR_THRESHOLD_SQ) {
            val invMag = 1f / sqrt(gMagSq)
            (gx * invMag) to (gy * invMag)
        } else {
            0f to -1f
        }
        val rad = extraDegrees * PI / 180.0
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val lx = c * lx0 - s * ly0
        val ly = s * lx0 + c * ly0
        basePrimary.copy(
            position = LightPosition(
                x = LIGHT_REF_X + lx,
                y = LIGHT_REF_Y + ly,
                z = basePrimary.position.z,
            ),
        )
    }
    return remember(base, rotatedPrimary) {
        base.copy(style = baseStyle.copy(primaryLight = rotatedPrimary))
    }
}
```

## 当前替代实现
同一函数保留签名，但不再读取传感器：固定 `lx0 = 0f, ly0 = -1f` 后按 `extraDegrees` 旋转，
高光方向稳定，不再随机身倾斜漂移。`PressFeedbackType.Tilt` 参数已从设置页卡片上删除。
