package io.github.univers629.millet.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import io.github.univers629.millet.ui.theme.keyColorOptions
import io.github.univers629.millet.ui.util.LazySheetMount
import io.github.univers629.millet.ui.util.PopupBackdropHolder
import io.github.univers629.millet.ui.util.rememberSheetProgressiveBlur
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.ColorPalette
import top.yukonga.miuix.kmp.basic.HsvHueSlider
import top.yukonga.miuix.kmp.basic.HsvSaturationSlider
import top.yukonga.miuix.kmp.basic.HsvValueSlider
import top.yukonga.miuix.kmp.basic.HsvAlphaSlider

import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassSegmentedTabRow
import top.yukonga.miuix.kmp.glass.GlassSegmentedTabRowDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.LocalDismissState
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.github.univers629.millet.ui.theme.LocalEnableBlur

/**
 * 三页共用的内容高度：以「色板」页为基准 —— 180dp 画布 + 12dp 间距 + 26dp 透明度条 = 218dp，
 * 再在最外侧各留 12dp，使色板页的上、中、下三处间距完全一致。
 * 预选页与调色盘页都把内容均匀铺进这个高度，切换分栏时 BottomSheet 不会跳动。
 */
private val ContentHeight = 242.dp

/** 预选色卡尺寸：较原设置卡片（64dp）缩小，正好四行铺满 [ContentHeight]。 */
private val SwatchSize = 48.dp
private val SwatchCorner = 14.dp
private val SwatchFanSize = 33.dp
private val SwatchDotSize = 17.dp

/**
 * 强调色选择面板：底部毛玻璃 BottomSheet。
 * 顶部「预览色 + HEX 输入 + 三页分段分栏」固定悬浮，下面按分栏切换「预选 / 色板 / 调色盘」。
 * 任一入口改色都会同步另外两页与顶部预览。
 *
 * @param onConfirm 回调传回 ARGB。
 */
@Composable
fun MiuixColorPickerSheet(
    show: Boolean,
    initialColor: Color,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    // 调用方传纯黑（Transparent / 0xFF000000）时视为「未设置」，用当前主题强调色兜底，
    // 避免明度条停在 0、怎么调色相都是黑。
    val themeAccent = MiuixTheme.colorScheme.primary
    val resolvedColor = when {
        (initialColor.toArgb() and 0xFFFFFF) == 0 -> themeAccent
        initialColor.alpha == 0f -> initialColor.copy(alpha = 1f)
        else -> initialColor
    }
    LazySheetMount(show = show) { onDismissFinished ->
        MiuixColorPickerSheetMounted(
            show = show,
            initialColor = resolvedColor,
            onDismiss = onDismiss,
            onDismissFinished = onDismissFinished,
            onConfirm = onConfirm,
        )
    }
}

@Composable
private fun MiuixColorPickerSheetMounted(
    show: Boolean,
    initialColor: Color,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var page by remember { mutableIntStateOf(0) }

    // 调色盘页的 HSV/alpha 由内部状态做真值源，避免 ARGB→HSV 往返把拖动结果塌回原位；
    // 色板页则完全交给 ColorPalette 自己维护。
    val initialHsv = remember(initialColor) {
        FloatArray(3).also { android.graphics.Color.colorToHSV(initialColor.toArgb(), it) }
    }
    var hue by remember { mutableFloatStateOf(initialHsv[0]) }
    var saturation by remember { mutableFloatStateOf(initialHsv[1]) }
    var value by remember { mutableFloatStateOf(initialHsv[2]) }
    var alpha by remember { mutableFloatStateOf(initialColor.alpha) }
    var selectedColor by remember { mutableStateOf(initialColor) }
    val hexState = rememberTextFieldState(initialText = selectedColor.toHexDigits())
    var lastSyncedHex by remember { mutableStateOf(selectedColor.toHexDigits()) }
    val scrollState = rememberScrollState()

    fun syncHex(color: Color) {
        val hex = color.toHexDigits()
        lastSyncedHex = hex
        if (hexState.text.toString() != hex) {
            // 外部改色时保留输入框内容长度，光标放到末尾；不重置到第 0 格。
            hexState.setTextAndPlaceCursorAtEnd(hex)
        }
    }

    fun applyColor(color: Color) {
        val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(color.toArgb(), it) }
        hue = hsv[0]
        saturation = hsv[1]
        value = hsv[2]
        alpha = color.alpha
        selectedColor = color
        syncHex(color)
    }

    fun applyHsv(
        newHue: Float = hue,
        newSaturation: Float = saturation,
        newValue: Float = value,
    ) {
        hue = newHue
        saturation = newSaturation
        value = newValue
        // Color.hsv 的饱和度与明度都是 0..1，hue 才是 0..360。
        selectedColor = Color.hsv(newHue, newSaturation, newValue, alpha)
        syncHex(selectedColor)
    }

    fun applyAlpha(newAlpha: Float) {
        alpha = newAlpha
        selectedColor = selectedColor.copy(alpha = newAlpha)
        syncHex(selectedColor)
    }

    // 每次打开都从传入色与顶部位置重新开始，避免复用残留滚动位置或上次选色。
    LaunchedEffect(show) {
        if (show) {
            page = 0
            scrollState.scrollTo(0)
            applyColor(initialColor)
        }
    }

    // 输入框：过滤非法字符、满 6 位且非程序同步回写时同步颜色，避免 ARGB→HSV 往返覆盖拖动状态。
    LaunchedEffect(hexState) {
        snapshotFlow { hexState.text.toString() }
            .collect { text ->
                if (text == lastSyncedHex) return@collect
                val sanitized = text
                    .removePrefix("#")
                    .filter { it.isDigit() || it.uppercaseChar() in 'A'..'F' }
                    .take(8)
                    .uppercase()
                if (sanitized != text) {
                    lastSyncedHex = sanitized
                    hexState.setTextAndPlaceCursorAtEnd(sanitized)
                } else {
                    lastSyncedHex = sanitized
                }
                if (sanitized.length == 6 || sanitized.length == 8) {
                    sanitized.toLongOrNull(16)?.let { parsed ->
                        // 6 位视为不透明 RRGGBB，8 位按 AARRGGBB 解释。
                        val argb = if (sanitized.length == 6) {
                            0xFF000000.toInt() or parsed.toInt()
                        } else {
                            parsed.toInt()
                        }
                        applyColor(Color(argb))
                    }
                }
            }
    }

    val backdrop = PopupBackdropHolder.current
    val progressiveBlur = rememberSheetProgressiveBlur(backdrop)

    GlassBottomSheet(
        backdrop = backdrop,
        show = show,
        title = "选择强调色",
        defaultWindowInsetsPadding = false,
        insideMargin = DpSize(16.dp, 0.dp),
        progressiveBlur = progressiveBlur,
        scrollOffset = { scrollState.value.toFloat() },
        headerBottomContent = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .checkerboard()
                            .background(selectedColor)
                            .border(
                                width = 1.dp,
                                color = MiuixTheme.colorScheme.outline,
                                shape = RoundedCornerShape(14.dp),
                            ),
                    )
                    TextField(
                        state = hexState,
                        modifier = Modifier.weight(1f),
                        label = "HEX",
                        useLabelAsPlaceholder = true,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        insideMargin = DpSize(14.dp, 12.dp),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Ascii,
                        ),
                    )
                }

                // 统一用分段式切换：模糊开启时是玻璃轨道，关闭时退化为实心轨道，
                // 两者的指示器滑行动画完全一致（墓碑统计页同款）。
                val fallbackTabBackdrop = rememberLayerBackdrop()
                val glassTrack = LocalEnableBlur.current
                GlassSegmentedTabRow(
                    tabs = listOf("预选", "色板", "调色盘"),
                    selectedIndex = page,
                    onSelect = { page = it },
                    backdrop = backdrop ?: fallbackTabBackdrop,
                    // 模糊开：和墓碑统计页一样启用玻璃材质轨道；模糊关：实心轨道 + 白色指示器。
                    surfaceAlpha = if (glassTrack) 1f else 0f,
                    // 模糊关时不能再用 surfaceVariant（与面板容器同色，轨道会「消失」），
                    // 用 onSurface 半透明叠加，在任何底色上都能显出一条轨道带。
                    trackColor = if (glassTrack) {
                        GlassSegmentedTabRowDefaults.restingTrackColor()
                    } else {
                        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.10f)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(top = 10.dp, bottom = 8.dp),
                )
            }
        },
        onDismissRequest = onDismiss,
        onDismissFinished = onDismissFinished,
    ) { innerPadding ->
        val dismissState = LocalDismissState.current
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.ime
                        .union(WindowInsets.navigationBars)
                        .union(WindowInsets.captionBar)
                        .only(WindowInsetsSides.Bottom)
                )
                .padding(bottom = 16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(scrollState)
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp)
            ) {
                when (page) {
                    0 -> PresetColorGrid(
                        selectedColor = selectedColor,
                        onSelect = ::applyColor,
                    )

                    1 -> Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(ContentHeight),
                        contentAlignment = Alignment.Center,
                    ) {
                        // ColorPalette 自带一条透明度条（内部 HsvAlphaSliderImpl），不用再加。
                        ColorPalette(
                            color = selectedColor,
                            onColorChanged = ::applyColor,
                            modifier = Modifier.padding(vertical = 8.dp),
                            showPreview = false,
                        )
                    }

                    else -> Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(ContentHeight),
                        // 四条滑条平分这页高度，间距均匀，不再挤在中间。
                        verticalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        HsvHueSlider(
                            currentHue = hue,
                            // 回调给的是归一化 0..1 的色相，换算成 0..360。
                            onHueChanged = { applyHsv(newHue = it * 360f) },
                        )
                        HsvSaturationSlider(
                            currentHue = hue,
                            currentSaturation = saturation,
                            onSaturationChanged = { applyHsv(newSaturation = it) },
                        )
                        HsvValueSlider(
                            currentHue = hue,
                            currentSaturation = saturation,
                            currentValue = value,
                            onValueChanged = { applyHsv(newValue = it) },
                        )
                        HsvAlphaSlider(
                            currentHue = hue,
                            currentSaturation = saturation,
                            currentValue = value,
                            currentAlpha = alpha,
                            onAlphaChanged = ::applyAlpha,
                        )
                    }
                }
            }

            Spacer(Modifier.size(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                TextButton(
                    text = "取消",
                    onClick = {
                        dismissState?.invoke()
                    },
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    text = "应用",
                    onClick = {
                        onConfirm(selectedColor.toArgb())
                        dismissState?.invoke()
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }
    }
}

@Composable
private fun PresetColorGrid(
    selectedColor: Color,
    onSelect: (Color) -> Unit,
) {
    val rows = remember { keyColorOptions.chunked(4) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(ContentHeight),
        verticalArrangement = Arrangement.SpaceEvenly,
    ) {
        rows.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                row.forEach { named ->
                    PresetSwatch(
                        color = named.color,
                        selected = named.color == selectedColor,
                        onClick = { onSelect(named.color) },
                    )
                }
            }
        }
    }
}

/**
 * 预选色卡：沿用设置卡片里那套「扇形 + 中心圆 + 刘海圈」的观感 ——
 * 圆角矩形底板 + 四段色扇 + 中心纯色圆点，选中时外框描成该色并轻微放大。
 */
@Composable
private fun PresetSwatch(
    color: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(SwatchCorner)
    val scale by animateFloatAsState(
        targetValue = if (selected) 1.06f else 1f,
        label = "swatchScale",
    )
    Box(
        modifier = Modifier
            .size(SwatchSize)
            .clip(shape)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) color else MiuixTheme.colorScheme.outline,
                shape = shape,
            )
            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .semantics { role = Role.RadioButton },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(SwatchFanSize)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val full = Size(size.width, size.height)
                // 四段色扇：180° 实色 + 90°/0.65 + 90°/0.35，正好铺满圆环一周。
                drawArc(
                    color = color,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = true,
                    topLeft = Offset.Zero,
                    size = full,
                )
                drawArc(
                    color = color.copy(alpha = 0.65f),
                    startAngle = 90f,
                    sweepAngle = 90f,
                    useCenter = true,
                    topLeft = Offset.Zero,
                    size = full,
                )
                drawArc(
                    color = color.copy(alpha = 0.35f),
                    startAngle = 0f,
                    sweepAngle = 90f,
                    useCenter = true,
                    topLeft = Offset.Zero,
                    size = full,
                )
            }
            Box(
                modifier = Modifier
                    .size(SwatchDotSize)
                    .clip(CircleShape)
                    .background(color),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedVisibility(
                    visible = selected,
                    enter = fadeIn() + scaleIn(),
                    exit = fadeOut() + scaleOut(),
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Ok),
                        contentDescription = null,
                        tint = if (color.luminance() > 0.5f) Color.Black else Color.White,
                        modifier = Modifier.size(11.dp),
                    )
                }
            }
        }
    }
}

// 半透明色块的棋盘格底：让 44dp 预览小方块能看出透明度。
private fun Modifier.checkerboard(cell: Dp = 6.dp): Modifier = drawBehind {
    val cellPx = cell.toPx()
    if (cellPx <= 0f) return@drawBehind
    var y = 0f
    var row = 0
    while (y < size.height) {
        var x = 0f
        var col = 0
        while (x < size.width) {
            val tone = if ((row + col) % 2 == 0) Color(0xFFE6E6E6) else Color(0xFFB8B8B8)
            drawRect(
                color = tone,
                topLeft = Offset(x, y),
                size = Size(minOf(cellPx, size.width - x), minOf(cellPx, size.height - y)),
            )
            x += cellPx
            col++
        }
        y += cellPx
        row++
    }
}

private fun Color.toHexDigits(): String = "%08X".format(toArgb())
