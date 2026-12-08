package io.github.univers629.millet.ui.screen
import io.github.univers629.millet.ui.util.MilletSmallTopAppBar
import io.github.univers629.millet.ui.util.BlurredBar
import io.github.univers629.millet.ui.util.LocalBarBackdrop
import io.github.univers629.millet.ui.util.BarIconButton

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import io.github.univers629.millet.ui.component.effect.DeviceType
import io.github.univers629.millet.ui.component.effect.BgEffectConfig
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.univers629.millet.R
import io.github.univers629.millet.core.AppListPermissionHelper
import io.github.univers629.millet.core.LsposedHelper
import io.github.univers629.millet.ui.component.StatusTagMiuix
import io.github.univers629.millet.ui.component.effect.BgEffectBackground
import io.github.univers629.millet.ui.component.effect.GlowBackground
import io.github.univers629.millet.ui.theme.LocalEnableBlur
import io.github.univers629.millet.ui.theme.LocalEnableProgressiveBlur
import io.github.univers629.millet.ui.util.rememberBlurBackdrop
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurBlendMode
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.GridView
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.SecurityStatus
import top.yukonga.miuix.kmp.icon.symbol.Widget
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/**
 * OOBE 当前导航步骤：
 * - Startup: 最开场的欢迎入场动画与扩散光效页（HyperCeiler 同款 Glow 扩散光圈与三段式入场动画）
 * - Permissions: 核心权限配置向导页
 */
enum class OobeStep {
    Startup,
    Permissions
}

/**
 * XMillet 首次启动开箱引导（OOBE / Provision）与权限配置向导页面：
 * - 深度学研 HyperCeiler provision 模块现代动画与流光设计；
 * - 开场展示 OKLab 色彩空间计算的 Simplex 噪声与开场环形扩散光效（GlowBackground / glow.glsl）；
 * - 第一页的 Logo 图标、应用大标题 XMillet，以及底部的「下一步」右箭头按钮，统一使用「关于」页同款毛玻璃（textureBlur + logoBlend）效果；
 * - 毛玻璃跟随「外观个性化 → 背景模糊」档位：关闭时回退为纯色文字与不透明按钮，左上角返回按钮始终是普通图标按钮；
 * - Logo 缩放入场动画（0.5 -> 0.95 -> 1.0）+ 标题平移渐显 + 底部 70dp 圆形下一步按钮（带延时入场）；
 * - 下一步按钮点击后，权限配置向导页从按钮位置 Scale-Up 弹出（对齐 HyperCeiler OS3 OOBE 的转场）；
 * - 权限配置页遵循规范：盾牌图标、大标题与副标题均不使用 textureBlur；
 * - 四项核心系统权限统一纳项在同一张 Miuix 透光超椭圆卡片（Card）内；
 * - 权限配置完成后进入首页衔接 HyperCeiler 同款 enter_home 渐隐与弹跳动画（spring 0.65 scale 1.3 -> 1.0）。
 */
@Composable
fun OobeScreenMiuix(
    isPreview: Boolean = false,
    onBack: () -> Unit = {},
    onComplete: () -> Unit,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val layoutDirection = LocalLayoutDirection.current
    val colorScheme = MiuixTheme.colorScheme
    val isDark = colorScheme.surface.luminance() < 0.5f
    // 统一模糊开关：OOBE 的流光玻璃同样受「背景模糊」档位控制，关闭时回退为纯色/纯字。
    // 首屏是品牌页：Logo/标题/按钮的 Logo Blend 恒保留，模糊开关不剥离（与关于页一致）。
    val startupBackdrop = rememberBlurBackdrop(enableBlur = true)

    var currentStep by rememberSaveable { mutableStateOf(OobeStep.Startup) }
    var isTransitioning by remember { mutableStateOf(false) }
    val transitionProgress = remember { Animatable(0f) }

    // 正/反向共用同一条曲线：起止慢、中段快，正向展开后带轻微过冲；
    // 反向沿原路径收缩回「下一步」按钮，速度与正向一致，形成可逆的同一形变。
    val os3CubicEase = remember { CubicBezierEasing(0.42f, 0.0f, 0.58f, 1.0f) }

    // 反向：权限页收缩回首屏「下一步」按钮。动画期间两页同时在场（isTransitioning = true），
    // 权限页作为前景从满屏一路缩简为按钮大小的圆角面，首屏从它背后重新露出。
    val handleBackToStartup: () -> Unit = {
        if (!isTransitioning && currentStep == OobeStep.Permissions) {
            coroutineScope.launch {
                isTransitioning = true
                transitionProgress.snapTo(1f)
                transitionProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = 600, easing = os3CubicEase)
                )
                currentStep = OobeStep.Startup
                isTransitioning = false
                transitionProgress.snapTo(0f)
            }
        }
    }

    // 记录全局根容器与底部下一步按钮的物理坐标与几何尺寸，用于实现从按钮位置 Scale-Up 弹出第二页
    var rootCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    var btnCenterInRoot by remember { mutableStateOf(Offset.Zero) }
    var btnRadiusPx by remember { mutableFloatStateOf(0f) }

    // 拦截权限页的系统返回键，平滑回退至 Startup 欢迎页（接入共享 NavigationEventDispatcher，不抢占上层浮层）
    val oobeBackState = rememberNavigationEventState(NavigationEventInfo.None)
    NavigationBackHandler(
        state = oobeBackState,
        isBackEnabled = currentStep == OobeStep.Permissions && !isTransitioning,
        onBackCompleted = { handleBackToStartup() },
    )

    var isLspActive by remember { mutableStateOf(false) }
    var canReadApps by remember { mutableStateOf(false) }

    // 检查并更新当前所有权限状态（并发异步刷新）
    suspend fun refreshPermissions() = coroutineScope {
        val lspDeferred = async(Dispatchers.IO) { LsposedHelper.isScopeActive(context) }
        val appsDeferred = async(Dispatchers.IO) { AppListPermissionHelper.canReadInstalledApps(context) }

        isLspActive = lspDeferred.await()
        canReadApps = appsDeferred.await()
    }

    val appListPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        canReadApps = granted || AppListPermissionHelper.canReadInstalledApps(context)
    }

    // 应用列表权限入口：系统支持时走运行时权限对话框，否则回退到本应用详情页手动授权
    val requestAppListPermission: () -> Unit = {
        if (AppListPermissionHelper.isSupported(context)) {
            appListPermissionLauncher.launch(AppListPermissionHelper.PERMISSION)
        } else {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try { context.startActivity(intent) } catch (_: Throwable) {}
        }
    }

    // 打开 LSPosed 管理器并反馈结果：openModuleList 内部可能走 su，放到 IO 线程；Toast 回主线程弹出。
    // 返回本页时靠 ON_RESUME 观察者重新刷新 isLspActive，这里不加轮询。
    val openLspManager: () -> Unit = {
        coroutineScope.launch {
            val requested = withContext(Dispatchers.IO) { LsposedHelper.openModuleList(context) }
            Toast.makeText(
                context,
                if (requested) {
                    "请在 LSPosed 中启用推荐作用域，首次启用或卸载重装后需重启手机生效"
                } else {
                    "请在 LSPosed 中启用推荐作用域，首次启用或卸载重装后需重启手机生效"
                },
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // 仅在进入权限配置页（Permissions）时才自动触发申请，避免在 Startup 入场动画期间弹窗打断体验
    LaunchedEffect(currentStep) {
        if (currentStep == OobeStep.Permissions) {
            refreshPermissions()
            if (!canReadApps && AppListPermissionHelper.isSupported(context)) {
                appListPermissionLauncher.launch(AppListPermissionHelper.PERMISSION)
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                coroutineScope.launch {
                    refreshPermissions()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val displayCutoutInsets = WindowInsets.displayCutout.asPaddingValues()
    val horizontalSafeInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal).asPaddingValues()
    val navBarPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    // 触发从 Startup 到 Permissions 的衔接动画：先缓起、再展开、末端轻微过冲。
    // HyperCeiler 走的是系统 ActivityOptions Scale-Up（窗口从按钮矩形长到全屏），
    // 这里用同构的 Compose 动画还原：按钮位置的圆角面展开为整页，并与页面内容交叉淡入。
    val handleNextFromStartup: () -> Unit = {
        if (!isTransitioning) {
            coroutineScope.launch {
                isTransitioning = true
                transitionProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 600, easing = os3CubicEase)
                )
                currentStep = OobeStep.Permissions
                isTransitioning = false
                transitionProgress.snapTo(0f)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                rootCoordinates = coords
                rootSize = coords.size
            }
    ) {
        if (currentStep == OobeStep.Startup || isTransitioning) {
            Box(
                modifier = Modifier.fillMaxSize()
            ) {
                OobeStartupContent(
                    isPreview = isPreview,
                    backdrop = startupBackdrop,
                    isTransitioning = isTransitioning,
                    transitionProgress = transitionProgress.value,
                    rootCoordinates = rootCoordinates,
                    onBtnPositioned = { center, radius ->
                        btnCenterInRoot = center
                        btnRadiusPx = radius
                    },
                    onBack = onBack,
                    onNext = handleNextFromStartup
                )
            }
        }

        if (currentStep == OobeStep.Permissions || isTransitioning) {
            // 第二页与首屏共用同一套动态背景 / Effect Variant 渲染：背景层不参与转场，
            // 只让「浮在背景上」的元素（顶栏返回键、权限卡片、底部操作区）依次长出来。
            val revealProgress = if (isTransitioning) transitionProgress.value else 1f
            val permLightColors = remember { lightColorScheme() }
            MiuixTheme(colors = permLightColors) {
                val colorScheme = permLightColors
                // 权限页与设置/应用策略子页同一套顶栏实现：页面背景作为采样源，
                // 顶栏走渐进式模糊，返回键在列表滚过顶部后才浮起圆形液态玻璃。
                // 这一页的顶栏与「背景模糊」开关解耦：始终分配采样源并强制走渐进式模糊，
        // 否则关闭模糊（或选高斯档）时整块 surface 罩会把渐变切成一条白带。
        val permBackdrop = rememberBlurBackdrop(enableBlur = true)
                val permScrollBehavior = MiuixScrollBehavior()
                val permListState = rememberLazyListState()
                // 这一页内容通常不足一屏，列表不产生滚动；此时只有拖动折叠顶栏才会出现内容重叠，
                // 因此浮起态 = 已滚过顶部 || 正在拖动，静止时保持纯图标。
                val permContentScrolled = {
                    permListState.canScrollBackward || permListState.isScrollInProgress
                }
                // 头部三层随滚动错峰收缩，节奏对齐「关于」页：
                // 副标题 5%->20%、标题 20%->35%、图标 35%->50%，半个头部高度时收满。
                var permHeaderHeightPx by remember { mutableFloatStateOf(0f) }
                var permSpacerHeightPx by remember { mutableFloatStateOf(0f) }
                // 弹性回弹位移（px，内容被向上拽时为负）。内容不足一屏时列表几乎滚不动，
                // 拖动产生的位移不计入 firstVisibleItemScrollOffset，必须一并算进进度，
                // 否则头部只会「钉着不动」——与「关于」页同一套处理。
                var permOverscrollPx by remember { mutableFloatStateOf(0f) }
                val permHeaderProgress = remember {
                    derivedStateOf {
                        val measured = permSpacerHeightPx
                        if (measured <= 0f) {
                            0f
                        } else {
                            val offset = if (permListState.firstVisibleItemIndex > 0) {
                                measured
                            } else {
                                permListState.firstVisibleItemScrollOffset - permOverscrollPx
                            }
                            (offset / measured).coerceIn(0f, 1f)
                        }
                    }
                }
                fun permCollapse(start: Float): Float =
                    ((permHeaderProgress.value - start) / 0.15f).coerceIn(0f, 1f)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                ) {
                    Scaffold(
                        // 背景完全交给 BgEffectBackground：Scaffold 自身不铺 surface，
                        // 否则浅色主题的白色底会在转场淡入期间透出来，形成白屏过渡。
                        containerColor = Color.Transparent,
                        topBar = {
                            // 与「关于」页同一套：顶栏内容保持空白（不写标题），
                            // 等头部三元素收完之后才浮出背景带，滚动时像被顶栏吸收。
                            val permCollapsed = permHeaderProgress.value >= 1f
                            CompositionLocalProvider(
                                LocalBarBackdrop provides permBackdrop,
                                LocalEnableProgressiveBlur provides true,
                                LocalEnableBlur provides true,
                            ) {
                                BlurredBar(
                                    permBackdrop,
                                    blurActive = permBackdrop != null && permCollapsed,
                                ) {
                                    // 收起态的实底取动态背景的代表色：四个色心按各自 alpha 叠加页面底色后取均值，
                                    // 与背后渐变同色系；直接取 colorScheme.surface 会在渐变上切出一条明显的实色带。
                                    val permScreenWidthDp = LocalConfiguration.current.screenWidthDp
                                    val permBarTint = remember(colorScheme.surface, permScreenWidthDp) {
                                        val deviceType = if (permScreenWidthDp >= 600) {
                                            DeviceType.PAD
                                        } else {
                                            DeviceType.PHONE
                                        }
                                        val isDark = colorScheme.surface.luminance() < 0.5f
                                        val preset = BgEffectConfig.get(deviceType, isDark, true)
                                        val centers = preset.colors1
                                        var r = 0f
                                        var g = 0f
                                        var b = 0f
                                        for (i in 0 until 4) {
                                            val base = i * 4
                                            val a = centers[base + 3]
                                            r += centers[base] * a + colorScheme.surface.red * (1f - a)
                                            g += centers[base + 1] * a + colorScheme.surface.green * (1f - a)
                                            b += centers[base + 2] * a + colorScheme.surface.blue * (1f - a)
                                        }
                                        Color(r / 4f, g / 4f, b / 4f)
                                    }
                                    MilletSmallTopAppBar(
                                        title = "",
                                        modifier = Modifier.revealOnTransition(revealProgress, 0f),
                                        color = when {
                                            !permCollapsed -> colorScheme.surface.copy(alpha = 0f)
                                            // 本页强制渐进式模糊：色带由 GlassTopAppBar 的渐隐画刷负责。
                                            // 仅在没有 RuntimeShader 的设备上退回实底，避免内容裸露。
                                            permBackdrop == null -> permBarTint.copy(alpha = 0.94f)
                                            else -> Color.Transparent
                                        },
                                        titleColor = colorScheme.onSurface.copy(alpha = permHeaderProgress.value),
                                        scrollBehavior = permScrollBehavior,
                                        contentScrolledSignal = permContentScrolled,
                                        navigationIcon = {
                                            BarIconButton(
                                                icon = MiuixIcons.Symbol.Back,
                                                contentDescription = "返回欢迎页",
                                                onClick = { handleBackToStartup() },
                                            )
                                        },
                                    )
                                }
                            }
                        },
                    ) { innerPadding ->
                        BgEffectBackground(
                            dynamicBackground = remember { isRuntimeShaderSupported() },
                            isOs3Effect = true,
                            isFullSize = true,
                            // 采样源必须录在整页这一层：动态背景 + 列表 + 底部按钮。
                            // 只录背景 Spacer 时顶栏的渐进模糊只能采到一层平滑渐变，看不到内容向下渐隐。
                            modifier = Modifier
                                .fillMaxSize()
                                .then(permBackdrop?.let { Modifier.layerBackdrop(it) } ?: Modifier),
                            effectBackground = true,
                            isDarkTheme = false, // 严格保持浅色模式
                            // 背景层不瞬切：首屏的动态背景在下方持续存在，这里按转场进度淡入，
                            // 视觉上就是同一张背景，前景元素从它上面长出来。
                            alpha = { revealProgress },
                        ) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .widthIn(max = 640.dp)
                            ) {
                                // 红 / 黄权限提示按钮（红优先）会再多占一行固定高度，
                                // 内容区底部留白同步加高，避免提示按钮压住最后一张卡片
                                val bottomHintCount = when {
                                    !isLspActive -> 1
                                    !canReadApps -> 1
                                    else -> 0
                                }
                                val listContentPadding = PaddingValues(
                                    start = horizontalSafeInsets.calculateStartPadding(layoutDirection) + displayCutoutInsets.calculateLeftPadding(layoutDirection) + 12.dp,
                                    top = innerPadding.calculateTopPadding() + 8.dp,
                                    end = horizontalSafeInsets.calculateEndPadding(layoutDirection) + displayCutoutInsets.calculateRightPadding(layoutDirection) + 12.dp,
                                    // 多留 126dp：内容不足一屏时也能靠这段距离把头部收满，
                                    // 放在底部留白里，静止态看不见空白。
                                    bottom = navBarPadding + 96.dp + 62.dp * bottomHintCount + 126.dp,
                                )

                                // 头部与「关于」页同一套：钉在列表上方、不随内容滚走，
                                // 只按滚动进度做三元素收缩，列表用等高占位项留出首屏距离。
                                // 占位项只负责“盖住被钉住的头部”，不额外留白：
                                // 头部实测高度里含了内容区顶部 padding，先扣掉再换算成 dp。
                                val permTopPaddingPx = with(LocalDensity.current) {
                                    listContentPadding.calculateTopPadding().toPx()
                                }
                                val permHeaderBlockDp = with(LocalDensity.current) {
                                    (permHeaderHeightPx - permTopPaddingPx).coerceAtLeast(0f).toDp()
                                }


                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .revealOnTransition(revealProgress, 0f)
                                        .onSizeChanged { permHeaderHeightPx = it.height.toFloat() }
                                        .padding(
                                            start = listContentPadding.calculateStartPadding(layoutDirection),
                                            end = listContentPadding.calculateEndPadding(layoutDirection),
                                            top = listContentPadding.calculateTopPadding(),
                                            bottom = 28.dp,
                                        ),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Icon(
                                        painter = rememberSymbolPainter(MiuixIcons.Symbol.SecurityStatus),
                                        contentDescription = null,
                                        modifier = Modifier
                                            .size(72.dp)
                                            .graphicsLayer {
                                                val p = permCollapse(0.35f)
                                                alpha = 1f - p
                                                scaleX = 1f - p * 0.05f
                                                scaleY = 1f - p * 0.05f
                                            },
                                        tint = colorScheme.primary
                                    )

                                    Spacer(Modifier.height(18.dp))

                                    Text(
                                        modifier = Modifier
                                            .padding(bottom = 6.dp)
                                            .graphicsLayer {
                                                val p = permCollapse(0.20f)
                                                alpha = 1f - p
                                                scaleX = 1f - p * 0.05f
                                                scaleY = 1f - p * 0.05f
                                            },
                                        text = "权限设置",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 32.sp,
                                        color = colorScheme.onSurface,
                                        textAlign = TextAlign.Center
                                    )

                                    Text(
                                        modifier = Modifier.graphicsLayer {
                                            val p = permCollapse(0.05f)
                                            alpha = 1f - p
                                            scaleX = 1f - p * 0.05f
                                            scaleY = 1f - p * 0.05f
                                        },
                                        text = "你可以稍后设置下列必要权限",
                                        fontSize = 14.sp,
                                        color = colorScheme.onSurfaceVariantSummary,
                                        textAlign = TextAlign.Center
                                    )
                                }
                                val onPermOverscroll: (Float) -> Unit = remember(permScrollBehavior) {
                                    { offset ->
                                        permOverscrollPx = offset
                                        permScrollBehavior.state.overscrollOffset = offset
                                    }
                                }
                                LazyColumn(
                                    state = permListState,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .revealOnTransition(revealProgress, 0.10f)
                                        .scrollEndHaptic()
                                        .overScrollVertical(onOffsetChanged = onPermOverscroll)
                                        .nestedScroll(permScrollBehavior.nestedScrollConnection),
                                    contentPadding = listContentPadding,
                                    overscrollEffect = null,
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    // 头部钉在列表上方，不随内容滚走：
                                    // 占位项高度 = 头部外框高度 − 列表顶部内边距，滚动进度以它作分母，
                                    // 滚满后三行内容恰好全部收起。
                                    item(key = "headerSpacer") {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(permHeaderBlockDp)
                                                .onSizeChanged { permSpacerHeightPx = it.height.toFloat() },
                                        )
                                    }

                                    // 2. 核心系统权限卡片区域：Miuix 透光玻璃卡片（GlassCard）
                                    item(key = "permissions_card") {
                                        SmallTitle(
                                            text = "系统与服务权限",
                                            modifier = Modifier.fillMaxWidth()
                                        )

                                        GlassCard(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(bottom = 16.dp),
                                        ) {
                                            // 权限 1：在 Xposed 管理器中激活
                                            BasicComponent(
                                                startAction = {
                                                    Icon(
                                                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Widget),
                                                        contentDescription = null,
                                                        modifier = Modifier
                                                            .padding(end = 8.dp)
                                                            .size(24.dp),
                                                        tint = colorScheme.onSurface,
                                                    )
                                                },
                                                title = "在 Xposed 管理器中激活",
                                                summary = "在 LSPosed 中启用 XMillet，并勾选「系统框架」与「电量与性能」",
                                                endActions = {
                                                    if (isLspActive) {
                                                        GrantedCheckIndicator()
                                                    } else {
                                                        StatusTagMiuix(
                                                            label = "未激活",
                                                            backgroundColor = colorScheme.secondaryContainerVariant,
                                                            contentColor = colorScheme.onSecondaryContainerVariant
                                                        )
                                                    }
                                                },
                                            )

                                            // 权限 2：允许读取所有应用列表
                                            BasicComponent(
                                                startAction = {
                                                    Icon(
                                                        painter = rememberSymbolPainter(MiuixIcons.Symbol.GridView),
                                                        contentDescription = null,
                                                        modifier = Modifier
                                                            .padding(end = 8.dp)
                                                            .size(24.dp),
                                                        tint = colorScheme.onSurface,
                                                    )
                                                },
                                                title = "允许读取所有应用列表",
                                                summary = "用于在冻结策略中精确检索已安装用户应用与系统应用配置",
                                                endActions = {
                                                    if (canReadApps) {
                                                        GrantedCheckIndicator()
                                                    } else {
                                                        StatusTagMiuix(
                                                            label = "点击授权",
                                                            backgroundColor = colorScheme.secondaryContainerVariant,
                                                            contentColor = colorScheme.onSecondaryContainerVariant
                                                        )
                                                    }
                                                },
                                                onClick = {
                                                    if (canReadApps) {
                                                        Toast.makeText(context, "已获得读取应用列表权限", Toast.LENGTH_SHORT).show()
                                                    } else {
                                                        requestAppListPermission()
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }

                                // 3. 底部固定区：权限缺失提示（红 / 黄，红优先）+ 主操作“完成”按钮
                                Column(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .revealOnTransition(revealProgress, 0.22f)
                                        .fillMaxWidth()
                                        .padding(
                                            start = horizontalSafeInsets.calculateStartPadding(layoutDirection) + displayCutoutInsets.calculateLeftPadding(layoutDirection) + 16.dp,
                                            end = horizontalSafeInsets.calculateEndPadding(layoutDirection) + displayCutoutInsets.calculateRightPadding(layoutDirection) + 16.dp,
                                            bottom = navBarPadding + 16.dp
                                        )
                                ) {
                                    if (!isLspActive) {
                                        OobePermissionWarningButton(
                                            text = "没有获取到权限，应用将为未激活状态",
                                            containerColor = Color(0xFFE23B2E),
                                            contentColor = Color.White,
                                            onClick = openLspManager,
                                        )
                                        Spacer(Modifier.height(10.dp))
                                    } else if (!canReadApps) {
                                        OobePermissionWarningButton(
                                            text = "没有获取到应用列表权限，无法显示具体应用",
                                            containerColor = Color(0xFFF2A93B),
                                            contentColor = Color(0xFF3A2A00),
                                            onClick = requestAppListPermission,
                                        )
                                        Spacer(Modifier.height(10.dp))
                                    }

                                    Button(
                                        onClick = onComplete,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(52.dp),
                                        cornerRadius = 16.dp,
                                        colors = ButtonDefaults.buttonColors(
                                            color = colorScheme.primary,
                                            contentColor = colorScheme.onPrimary
                                        )
                                    ) {
                                        Text(
                                            text = if (isLspActive && canReadApps) "完成并进入" else "完成",
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
}

/**
 * XMillet 首次启动欢迎页（Startup）：
 * - 对齐 HyperCeiler 与 InstallerX-Revived 的流光混合 Token 与色彩体系；
 * - 图标采用 InstallerX-Revived 关于页同款裸露内部图案（ic_xmillet_about_logo），不使用背景底衬与圆角外框；
 * - 消除衔接动画中的矩形边缘边界：Box 与 Image 尺寸对齐（140dp），CompositingStrategy.Offscreen 直接施加于 Image 自身，
 *   使 DstIn 混色限制在矢量图形透明通道内，动画与淡出中不出现矩形方框边界；
 * - 应用标题为纯净裸字（XMillet），严格无底衬背景、无描边、无容器；
 * - 底部 70dp 圆形下一步按钮（CircleShape），流光毛玻璃球体 + 纯白右箭头（ic_oobe_arrow），点击后向外扩张并平滑进入权限配置向导；
 * - 竖向布局严格对齐 HyperCeiler 30 : 40 : 20 黄金比例；
 * - 入场动画：图标缩放入场（0.5 -> 1.0）与渐显，标题下落渐显（translationY +60dp -> 0dp），下一步按钮延时 1200ms 弹出。
 *
 * 第一页不再提供左上角返回按钮（仅系统返回键生效），isPreview / onBack 仅为对外签名保留。
 */
@Suppress("UNUSED_PARAMETER")
@Composable
private fun OobeStartupContent(
    isPreview: Boolean,
    backdrop: top.yukonga.miuix.kmp.blur.LayerBackdrop?,
    isTransitioning: Boolean,
    transitionProgress: Float,
    rootCoordinates: LayoutCoordinates?,
    onBtnPositioned: (center: Offset, radius: Float) -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit
) {
    var circleYOffset by remember { mutableFloatStateOf(0.18f) }
    val contentScale = remember { Animatable(0.5f) }
    val contentAlpha = remember { Animatable(0f) }
    val btnScale = remember { Animatable(0.9f) }
    val btnAlpha = remember { Animatable(0f) }
    var isBtnClickable by remember { mutableStateOf(false) }

    // 统一使用下方下一步按钮同款的 OS3 流光暗光玻璃材质（LinearLight + Lab）：
    // 避免 SrcOver 灰死色遮挡，使应用图标、应用标题、副标题和底部按钮拥有一致的流光折射
    val oobeGlassBlend = remember {
        listOf(
            BlendColorEntry(Color(0xCC4A4A4A), BlurBlendMode.ColorBurn),
            BlendColorEntry(Color(0xFF4F4F4F), BlurBlendMode.LinearLight),
            BlendColorEntry(Color(0xFF1AF200), BlurBlendMode.Lab),
        )
    }

    LaunchedEffect(Unit) {
        // 1. Logo 与标题完全同步绽放入场动画（严格对齐 HyperCeiler AnimHelper.startPageLogoAnim）：
        // scale: 0.5 -> 0.95 (440ms, sinOut) -> 1.0 (700ms, cubicOut)
        launch {
            contentScale.animateTo(
                0.95f,
                animationSpec = tween(440, easing = CubicBezierEasing(0.39f, 0.575f, 0.565f, 1f))
            )
            contentScale.animateTo(
                1.0f,
                animationSpec = tween(700, easing = CubicBezierEasing(0.33f, 1f, 0.68f, 1f))
            )
        }
        // alpha: 延时 60ms 后渐变到 1.0
        launch {
            delay(60)
            contentAlpha.animateTo(
                1.0f,
                animationSpec = tween(400, easing = CubicBezierEasing(0.33f, 1f, 0.68f, 1f))
            )
        }

        // 2. 底部下一步按钮延时入场动画（严格对齐 HyperCeiler AnimHelper.startPageBtnAnim）：
        // 延时 1340ms，scale: 0.9 -> 1.0 (450ms, cubicOut)，alpha: 0 -> 1.0 (450ms)
        launch {
            delay(1340)
            launch {
                btnScale.animateTo(
                    1.0f,
                    animationSpec = tween(450, easing = CubicBezierEasing(0.33f, 1f, 0.68f, 1f))
                )
            }
            launch {
                btnAlpha.animateTo(
                    1.0f,
                    animationSpec = tween(450, easing = CubicBezierEasing(0.33f, 1f, 0.68f, 1f))
                )
                isBtnClickable = true
            }
        }
    }

    GlowBackground(
        modifier = Modifier.fillMaxSize(),
        bgModifier = backdrop?.let { Modifier.layerBackdrop(it) } ?: Modifier,
        needAdmission = true,
        circleYOffset = circleYOffset,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(modifier = Modifier.weight(0.30f))

                // 1. Logo 图标（90dp × 90dp）
                val currentAlpha = contentAlpha.value

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(90.dp)
                        .graphicsLayer {
                            scaleX = contentScale.value
                            scaleY = contentScale.value
                            alpha = currentAlpha
                        }
                        .onGloballyPositioned { coordinates ->
                            val windowRoot = coordinates.findRootCoordinates()
                            val bounds = coordinates.boundsInWindow()
                            val screenH = windowRoot.size.height.toFloat()
                            if (screenH > 0f) {
                                val centerY = bounds.top + bounds.height / 2f
                                circleYOffset = (screenH / 2f - centerY) / screenH
                            }
                        }
                ) {
                    if (backdrop != null) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_xmillet_oobe_logo),
                            contentDescription = "XMillet Logo",
                            modifier = Modifier
                                .size(90.dp)
                                .graphicsLayer {
                                    compositingStrategy = CompositingStrategy.Offscreen
                                }
                                .textureBlur(
                                    backdrop = backdrop,
                                    shape = RectangleShape,
                                    blurRadius = BlurDefaults.BlurRadius,
                                    noiseCoefficient = BlurDefaults.NoiseCoefficient,
                                    colors = BlurDefaults.blurColors(blendColors = oobeGlassBlend),
                                    contentBlendMode = BlendMode.DstIn,
                                    enabled = true,
                                )
                        )
                    } else {
                        Image(
                            painter = painterResource(id = R.drawable.ic_xmillet_oobe_logo),
                            contentDescription = "XMillet Logo",
                            modifier = Modifier.size(90.dp),
                            colorFilter = ColorFilter.tint(Color.White)
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.40f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Spacer(modifier = Modifier.height(20.dp))

                    // 2. 标题（XMillet）：下方按钮同款流光玻璃材质窗口，透出通透流光
                    Text(
                        text = "XMillet",
                        fontSize = 46.sp,
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center,
                        letterSpacing = (-1.2).sp,
                        color = Color.White,
                        modifier = Modifier
                            .graphicsLayer {
                                scaleX = contentScale.value
                                scaleY = contentScale.value
                                alpha = currentAlpha
                                compositingStrategy = CompositingStrategy.Offscreen
                            }
                            .then(
                                if (backdrop != null) {
                                    Modifier.textureBlur(
                                        backdrop = backdrop,
                                        shape = RoundedCornerShape(16.dp),
                                        blurRadius = BlurDefaults.BlurRadius,
                                        noiseCoefficient = BlurDefaults.NoiseCoefficient,
                                        colors = BlurDefaults.blurColors(blendColors = oobeGlassBlend),
                                        contentBlendMode = BlendMode.DstIn,
                                        enabled = true,
                                    )
                                } else {
                                    Modifier
                                }
                            )
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    // 副标题：下方按钮同款流光玻璃材质，透出流动光彩
                    Text(
                        text = "小米官方墓碑millet的增强模块",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        letterSpacing = 0.5.sp,
                        modifier = Modifier
                            .graphicsLayer {
                                scaleX = contentScale.value
                                scaleY = contentScale.value
                                alpha = currentAlpha
                                compositingStrategy = CompositingStrategy.Offscreen
                            }
                            .then(
                                if (backdrop != null) {
                                    Modifier.textureBlur(
                                        backdrop = backdrop,
                                        shape = RoundedCornerShape(8.dp),
                                        blurRadius = BlurDefaults.BlurRadius,
                                        noiseCoefficient = BlurDefaults.NoiseCoefficient,
                                        colors = BlurDefaults.blurColors(blendColors = oobeGlassBlend),
                                        contentBlendMode = BlendMode.DstIn,
                                        enabled = true,
                                    )
                                } else {
                                    Modifier
                                }
                            )
                    )

                    Spacer(modifier = Modifier.weight(1f))

                    // 3. 底部圆形下一步按钮（70dp）
                    Box(
                        modifier = Modifier
                            .padding(bottom = 4.5.dp)
                            .graphicsLayer {
                                scaleX = btnScale.value
                                scaleY = btnScale.value
                                alpha = btnAlpha.value
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(70.dp)
                                .onGloballyPositioned { coordinates ->
                                    rootCoordinates?.let { root ->
                                        if (root.isAttached && coordinates.isAttached) {
                                            val posInRoot = root.localPositionOf(coordinates, Offset.Zero)
                                            val center = Offset(
                                                posInRoot.x + coordinates.size.width / 2f,
                                                posInRoot.y + coordinates.size.height / 2f
                                            )
                                            val radius = coordinates.size.width / 2f
                                            onBtnPositioned(center, radius)
                                        }
                                    }
                                }
                                .clip(CircleShape)
                                .then(
                                    if (backdrop != null) {
                                        Modifier.textureBlur(
                                            backdrop = backdrop,
                                            shape = CircleShape,
                                            blurRadius = BlurDefaults.BlurRadius,
                                            noiseCoefficient = BlurDefaults.NoiseCoefficient,
                                            colors = BlurDefaults.blurColors(blendColors = oobeGlassBlend),
                                            enabled = true,
                                        )
                                    } else {
                                        Modifier.background(Color(0xFF2E2E3E))
                                    }
                                )
                                .clickable(enabled = isBtnClickable && !isTransitioning) {
                                    onNext()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (!isTransitioning) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_oobe_arrow),
                                    contentDescription = "下一步",
                                    tint = Color.White,
                                    modifier = Modifier.size(width = 30.dp, height = 21.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(24.dp))
                }

                Spacer(modifier = Modifier.weight(0.20f))
            }
        }
    }
}

/**
 * 权限缺失提示按钮（向导权限页底部）：与「完成」同宽同高。
 * 红色 = 模块未激活 / 作用域未生效，点击去 LSPosed 管理器；黄色 = 应用列表权限缺失，点击重新授权。
 * 高度固定 52dp 且允许两行文案，因此收窄 Miuix Button 默认的竖向内边距，避免文字被裁切。
 */
@Composable
private fun OobePermissionWarningButton(
    text: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
        cornerRadius = 16.dp,
        colors = ButtonDefaults.buttonColors(
            color = containerColor,
            contentColor = contentColor,
        ),
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            text = text,
            modifier = Modifier.fillMaxWidth(),
            color = contentColor,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            lineHeight = 18.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

/**
 * 权限已就绪图标组件：Miuix 经典小圆底与 Check 对勾
 */
@Composable
private fun GrantedCheckIndicator() {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .padding(2.dp),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.Ok),
            contentDescription = "已授予",
            tint = colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
    }
}

/**
 * 权限页前景元素的「长出来」入场：进度 0 -> 1 时从 0.9 倍、下方 20px 处放大归位。
 * 只作用于浮在动态背景上的前景（顶栏、卡片列表、底部操作区），背景层保持不动。
 */
private fun Modifier.revealOnTransition(progress: Float, startFraction: Float): Modifier {
    val local = ((progress - startFraction) / (1f - startFraction)).coerceIn(0f, 1f)
    val eased = 1f - (1f - local) * (1f - local) * (1f - local)
    return graphicsLayer {
        alpha = eased
        scaleX = 0.9f + 0.1f * eased
        scaleY = 0.9f + 0.1f * eased
        transformOrigin = TransformOrigin(0.5f, 1f)
        translationY = (1f - eased) * 20f
    }
}
