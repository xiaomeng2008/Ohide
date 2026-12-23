package dev.probe.normsg

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.registerForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import surf.comma.android.ui.widget.BackdropBlurLayout
import surf.comma.android.ui.widget.LiquidGlass
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.GridView
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import java.io.File
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private lateinit var host: BackdropBlurLayout
    private lateinit var background: BackgroundView
    private lateinit var controller: PanelController
    private lateinit var bar: GlassTabBar
    private var lastNightMode = -1

    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@registerForActivityResult
        val saved = runCatching {
            contentResolver.openInputStream(uri)!!.use { input ->
                File(filesDir, UiPrefs.BG_FILE).outputStream().use { input.copyTo(it) }
            }
            true
        }.getOrDefault(false)
        if (saved) {
            UiPrefs.setUseBgImage(this, true)
        } else {
            UiPrefs.setUseBgImage(this, false)
            Toast.makeText(this, "图片读取失败，换一张试试", Toast.LENGTH_SHORT).show()
        }
        controller.reloadBackground()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Comma's material is opt-in: every glass piece reads this before it is created.
        LiquidGlass.enabled = true
        val themeMode = UiPrefs.theme(this)
        val theme = ThemeController(themeMode)
        val tab = mutableStateOf(0)

        // Comma's page recorder holds only the background, so that is all the glass samples; the page is drawn
        // above it and registers its pieces of glass with the recorder (GlassPatches), which draws them itself.
        host = BackdropBlurLayout(this).apply {
            mode = BackdropBlurLayout.Mode.GLASS
            blurRadiusPx = UiPrefs.blur(this@MainActivity) * MAX_BLUR_DP * resources.displayMetrics.density
        }
        background = BackgroundView(this)
        host.addView(background, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val patches = GlassPatches(host)
        controller = PanelController(this, host, background, patches) { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        controller.reloadBackground()

        val page = ComposeView(this).apply {
            setContent {
                CompositionLocalProvider(
                    LocalGlassPatches provides patches,
                    LocalPanelController provides controller
                ) {
                    MiuixTheme(controller = theme) { GuardApp(tab.value) { tab.value = it } }
                }
            }
        }
        // The host's recorded content must include the page, so the bar's glass (and the page's own glass) refracts
        // what is scrolled beneath it, not just the wallpaper. The host has no page as a child (its patches are drawn
        // under the page, so text sits above the glass), so the page is recorded into a render node and handed to the
        // host as its overlay, which the host draws as part of what the glass samples.
        val pageCopy = android.graphics.RenderNode("page-copy")
        page.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            val w = r - l
            val h = b - t
            if (w > 0 && h > 0) {
                pageCopy.setPosition(0, 0, w, h)
                val rec = pageCopy.beginRecording(w, h)
                try {
                    page.draw(rec)
                } finally {
                    pageCopy.endRecording()
                }
                host.overlay = pageCopy
                host.invalidate()
            }
        }
        // Before each frame: every piece of glass takes its place on the page, and the host re-records its content
        // (the page copy it samples is only replayed when the host itself is drawn).
        page.viewTreeObserver.addOnPreDrawListener { patches.sync(); host.invalidate(); true }
        bar = GlassTabBar(this, host, theme, tab, TAB_ITEMS) { tab.value = it }
        controller.attachBar(bar)

        val root = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            addView(host, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(page, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(bar, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                val side = (40 * resources.displayMetrics.density).toInt()
                marginStart = side
                marginEnd = side
                bottomMargin = barBottomMargin(0)
            })
        }
        // The bar floats above the gesture area; the page keeps room clear under it (its own bottom padding).
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            (bar.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
                it.bottomMargin = barBottomMargin(insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom)
                bar.layoutParams = it
            }
            insets
        }
        setContentView(root)
        applySystemBars(themeMode)
        lastNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    }

    private fun barBottomMargin(inset: Int) = ((16 * resources.displayMetrics.density) + inset).toInt()

    /** Icon colours follow the theme in use, not the system's: Android 15+ only honours the insets controller. */
    private fun applySystemBars(mode: ColorSchemeMode) {
        val dark = when (mode) {
            ColorSchemeMode.Light -> false
            ColorSchemeMode.Dark -> true
            else -> isSystemNight()
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }

    private fun isSystemNight() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val night = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (night != lastNightMode) {
            // The glass reads its colours once, when it is created: a new night mode needs a new glass.
            lastNightMode = night
            recreate()
        } else {
            applySystemBars(UiPrefs.theme(this))
        }
    }

    private companion object {
        val TAB_ITEMS = listOf(
            MiuixIcons.GridView to "首页",
            MiuixIcons.Settings to "设置",
            MiuixIcons.Info to "关于"
        )
    }
}

val LocalPanelController = staticCompositionLocalOf<PanelController> { error("PanelController not provided") }

/** The blur slider's top end in dp; Comma's own default is 20dp, the middle of the range. */
private const val MAX_BLUR_DP = 40f

/** What the page may ask of the window: the theme, the background picture, the blur, and the bottom bar. */
class PanelController(
    private val activity: Activity,
    private val host: BackdropBlurLayout,
    val background: BackgroundView,
    val patches: GlassPatches,
    private val pickImage: () -> Unit
) {
    /** Bumped whenever a preference changes, so the page re-reads it. */
    val revision = mutableStateOf(0)
    val hasBackgroundImage = mutableStateOf(false)
    private var bar: GlassTabBar? = null

    fun attachBar(bar: GlassTabBar) {
        this.bar = bar
    }

    fun setBarHidden(hidden: Boolean) = bar?.setHidden(hidden)

    fun theme(): ColorSchemeMode = UiPrefs.theme(activity)

    fun setTheme(mode: ColorSchemeMode) {
        UiPrefs.setTheme(activity, mode)
        activity.recreate()
    }

    fun pickBackground() = pickImage()

    fun removeBackground() {
        File(activity.filesDir, UiPrefs.BG_FILE).delete()
        UiPrefs.setUseBgImage(activity, false)
        reloadBackground()
    }

    fun reloadBackground() {
        val file = File(activity.filesDir, UiPrefs.BG_FILE)
        hasBackgroundImage.value = UiPrefs.useBgImage(activity) && file.isFile
        background.loadImage(if (hasBackgroundImage.value) file else null)
    }

    fun blur(): Float = UiPrefs.blur(activity)
    fun previewBlur(value: Float) { host.blurRadiusPx = value * MAX_BLUR_DP * activity.resources.displayMetrics.density }
    fun setBlur(value: Float) {
        UiPrefs.setBlur(activity, value)
        host.blurRadiusPx = value * MAX_BLUR_DP * activity.resources.displayMetrics.density
    }

    fun collapseTitle(): Boolean = UiPrefs.collapseTitle(activity)
    fun setCollapseTitle(value: Boolean) = change { UiPrefs.setCollapseTitle(activity, value) }
    fun hideBar(): Boolean = UiPrefs.hideBar(activity)
    fun setHideBar(value: Boolean) = change { UiPrefs.setHideBar(activity, value) }

    private fun change(block: () -> Unit) {
        block()
        revision.value++
    }
}

private val TAB_TITLES = listOf("Ohide", "设置", "关于")
private val TAB_SUBS = listOf("手机管家 · 家庭守护", "外观 · 诊断 · 兼容", "模块信息")

@Composable
fun GuardApp(tab: Int, onSelect: (Int) -> Unit) {
    val ui = LocalPanelController.current
    val rev = ui.revision.value
    val collapseTitle = remember(rev) { ui.collapseTitle() }
    val hideBar = remember(rev) { ui.hideBar() }

    val scrolls = remember { List(3) { ScrollState(0) } }
    val scroll = scrolls[tab]
    val appBarState = remember { TopAppBarState(-Float.MAX_VALUE, 0f, 0f) }
    val scrollBehavior = MiuixScrollBehavior(state = appBarState)

    // The page's colour is the background's colour; a picture gets a veil of it.
    val surface = MiuixTheme.colorScheme.surface
    SideEffect { ui.background.pageColor = surface.toArgb() }

    // Scrolling down sends the bar away; coming back up, or reaching the top, brings it back.
    LaunchedEffect(scroll, hideBar) {
        if (!hideBar) {
            ui.setBarHidden(false)
            return@LaunchedEffect
        }
        var last = scroll.value
        snapshotFlow { scroll.value }.collect { value ->
            if (value > last + 1) ui.setBarHidden(true)
            else if (value < last - 1 || value <= 0) ui.setBarHidden(false)
            last = value
        }
    }
    LaunchedEffect(tab) {
        appBarState.heightOffset = 0f
        ui.setBarHidden(false)
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = TAB_TITLES[tab],
                largeTitle = TAB_TITLES[tab],
                subtitle = TAB_SUBS[tab],
                scrollBehavior = if (collapseTitle) scrollBehavior else null
            )
        }
    ) { padding ->
        Box(Modifier.padding(padding)) {
            Box(Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)) {
                when (tab) {
                    0 -> HomeScreen(scroll)
                    1 -> SettingsScreen(scroll)
                    else -> AboutScreen(scroll)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 屏幕

private fun Modifier.pageScroll(scroll: ScrollState): Modifier = verticalScroll(scroll)

@Composable
private fun HomeScreen(scroll: ScrollState) {
    val ctx = localContext()
    val prefs = remember { Settings.of(ctx) }

    var provider by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PROVIDER, true)) }
    var afb by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_ANTI_FRAUD, true)) }
    var pmFull by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PM_FULL_SCORE, true)) }
    var pmVirus by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PM_VIRUS_SAFE, true)) }
    var pmInstall by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PM_INSTALL_RISK, true)) }
    var pmFamily by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PM_FAMILY_GUARD, true)) }

    Column(
        Modifier
            .fillMaxSize()
            .pageScroll(scroll)
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 170.dp)
    ) {
        SectionTitle("状态")
        GlassPanel {
            InfoRow("模块状态", "已装载")
            RowDivider()
            InfoRow("作用范围", "手机管家 · 家庭守护")
            RowDivider()
            InfoRow("版本", appVersion(ctx))
        }

        Spacer(Modifier.height(22.dp))
        SectionTitle("手机管家 · 增强项")
        GlassPanel {
            SwitchRow(
                title = "强制满分",
                summary = "手机管家健康分始终显示 100；扫描模块的扣分不再影响总分。",
                scope = "管家",
                checked = pmFull,
                onChange = { pmFull = it; Settings.set(ctx, Settings.KEY_PM_FULL_SCORE, it) }
            )
            RowDivider()
            SwitchRow(
                title = "安装风险拦截",
                summary = "系统安装应用查询风险结果时返回空风险；安装后的实时扫描也会跳过。",
                scope = "管家",
                checked = pmInstall,
                onChange = { pmInstall = it; Settings.set(ctx, Settings.KEY_PM_INSTALL_RISK, it) }
            )
            RowDivider()
            SwitchRow(
                title = "家庭守护事件拦截",
                summary = "拦截家庭守护在应用安装时写入的“安装风险应用”安全事件。",
                scope = "管家",
                checked = pmFamily,
                onChange = { pmFamily = it; Settings.set(ctx, Settings.KEY_PM_FAMILY_GUARD, it) }
            )
        }

        Spacer(Modifier.height(22.dp))
        SectionTitle("手机管家 · 接管项")
        GlassPanel {
            SwitchRow(
                title = "风险数据接口",
                summary = "管家向系统查询“这个应用有没有风险”时，我们让它拿到空数据。",
                scope = "管家",
                checked = provider,
                onChange = { provider = it; Settings.set(ctx, Settings.KEY_PROVIDER, it) }
            )
            RowDivider()
            SwitchRow(
                title = "反诈事件静默",
                summary = "拦截管家把可疑涉诈事件打包上报到云端。",
                scope = "管家",
                checked = afb,
                onChange = { afb = it; Settings.set(ctx, Settings.KEY_ANTI_FRAUD, it) }
            )
            RowDivider()
            SwitchRow(
                title = "病毒风险强制安全",
                summary = "病毒查杀页面、病毒计数和病毒模块结果按无风险处理。",
                scope = "管家",
                checked = pmVirus,
                onChange = { pmVirus = it; Settings.set(ctx, Settings.KEY_PM_VIRUS_SAFE, it) }
            )
        }

        Spacer(Modifier.height(14.dp))
        HintText("开关改动后需要重启对应的应用才生效，重启一次管家/管家最省事。")
    }
}

@Composable
private fun SettingsScreen(scroll: ScrollState) {
    val ctx = localContext()
    val ui = LocalPanelController.current
    val prefs = remember { Settings.of(ctx) }
    val rev = ui.revision.value
    val theme = remember(rev) { ui.theme() }
    val blur = remember(rev) { ui.blur() }
    val collapse = remember(rev) { ui.collapseTitle() }
    val hideBar = remember(rev) { ui.hideBar() }
    val hasImage by ui.hasBackgroundImage
    var useImage by remember(rev) { mutableStateOf(UiPrefs.useBgImage(ctx)) }

    var status by remember { mutableStateOf<StatusProbe.Status?>(null) }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun refresh() {
        if (loading) return
        loading = true
        scope.launch {
            try {
                val s = withContext(Dispatchers.IO) { StatusProbe.fetch() }
                status = s
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) { refresh() }

    Column(
        Modifier
            .fillMaxSize()
            .pageScroll(scroll)
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 170.dp)
    ) {
        SectionTitle("外观")
        GlassPanel {
            RowLabel("主题")
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ChoiceChip("跟随系统", theme == ColorSchemeMode.System) { ui.setTheme(ColorSchemeMode.System) }
                ChoiceChip("浅色", theme == ColorSchemeMode.Light) { ui.setTheme(ColorSchemeMode.Light) }
                ChoiceChip("深色", theme == ColorSchemeMode.Dark) { ui.setTheme(ColorSchemeMode.Dark) }
            }
            RowDivider()
            SwitchRow(
                title = "自定义背景图",
                summary = "把一张图片铺在面板最底层，玻璃会透过它折射。图片只保存在本机。",
                checked = useImage,
                onChange = { on ->
                    if (on) {
                        if (ui.hasBackgroundImage.value) {
                            useImage = true
                            UiPrefs.setUseBgImage(ctx, true)
                            ui.reloadBackground()
                    } else {
                            ui.pickBackground()
                        }
                    } else {
                        useImage = false
                        UiPrefs.setUseBgImage(ctx, false)
                        ui.reloadBackground()
                    }
                }
            )
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassCapsuleButton(text = "选择图片", onClick = { ui.pickBackground() })
                if (hasImage) GlassCapsuleButton(text = "移除图片", onClick = {
                    useImage = false
                    ui.removeBackground()
                })
            }
            RowDivider()
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                var sliderBlur by remember { mutableFloatStateOf(blur) }
                var draggingBlur by remember { mutableStateOf(false) }
                LaunchedEffect(blur, draggingBlur) {
                    if (!draggingBlur) sliderBlur = blur
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("玻璃模糊程度", fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Text("${(sliderBlur * 100).roundToInt()}%", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(6.dp))
                Slider(
                    value = sliderBlur,
                    onValueChange = { draggingBlur = true; sliderBlur = it; ui.previewBlur(it) },
                    onValueChangeFinished = { draggingBlur = false; ui.setBlur(sliderBlur) },
                    modifier = Modifier.fillMaxWidth(),
                    valueRange = 0f..1f
                )
            }
            RowDivider()
            SwitchRow(
                title = "下滑收起标题",
                summary = "页面向上滚动时，顶部的大标题收成一行小标题。",
                checked = collapse,
                onChange = { ui.setCollapseTitle(it) }
            )
            RowDivider()
            SwitchRow(
                title = "上滑收起底栏",
                summary = "页面向上滚动时底栏跟着滑走，向下滚动或回到顶部再出现。",
                checked = hideBar,
                onChange = { ui.setHideBar(it) }
            )
        }

        Spacer(Modifier.height(22.dp))
        SectionTitle("组件状态")
        GlassPanel {
            val s = status
            var first = true
            @Composable fun line() {
                if (!first) RowDivider()
                first = false
            }
            when {
                s == null -> { line(); InfoRow("状态", if (loading) "读取中…" else "未读取") }
                s.error != null -> { line(); InfoRow("读取失败", s.error ?: "") }
                !s.rootOk -> {
                    line(); InfoRow("Zygisk 组件", if (s.moduleVersion.isNotEmpty()) s.moduleVersion else "未知")
                    line(); InfoRow("root 权限", "未授权")
                }
                s.logsFound -> {
                    line(); StatusRow("Zygisk 组件", s.nativeActive, if (s.moduleVersion.isNotEmpty()) s.moduleVersion else "未激活")
                    line(); StatusRow("内联 SVC 补丁", s.svcTotal > 0, if (s.svcTotal > 0) "${s.svcPatched}/${s.svcTotal}" else "未触发")
                    line(); StatusRow("statfs / fstatfs 过滤", s.statfsHit, if (s.statfsHit) "已触发" else "未触发")
                    line(); StatusRow("getdents64 过滤", s.direntsHit, if (s.direntsHit) "已触发" else "未触发")
                    line(); StatusRow(
                        "Java 框架隐藏",
                        s.stealthPm && s.stealthAm && s.stealthStack && s.stealthStream && s.stealthCl,
                        "PM/AM/栈/流/类加载器"
                    )
                    line(); StatusRow("手机管家探测项", s.b1 && s.b2 && s.b3, "WCProbe/Normsg/Tinker")
                }
                else -> {
                    line(); InfoRow("Zygisk 组件", if (s.moduleVersion.isNotEmpty()) s.moduleVersion else "未知")
                    line(); InfoRow("管家进程", if (s.wechatRunning) "运行中" else "未运行")
                    line(); InfoRow("钩子日志", "未捕获")
                }
            }
            RowDivider()
            Row(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                GlassCapsuleButton(
                    text = if (loading) "读取中…" else "刷新状态",
                    onClick = { refresh() }
                )
            }
        }

        if (status?.rootOk == false && status?.error == null) {
            Spacer(Modifier.height(12.dp))
            GlassPanel(contentPadding = PaddingValues(16.dp)) {
                Text("需要 root 权限", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                Text(
                    "本面板通过 su 读取模块状态。请打开 KernelSU → 超级用户 → Ohide → 允许，然后点「刷新状态」。",
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
        }

        if (status?.error != null || (status?.rootOk == true && status?.moduleVersion.isNullOrEmpty())) {
            Spacer(Modifier.height(12.dp))
            GlassPanel(contentPadding = PaddingValues(16.dp)) {
                val err = status?.error
                Text(
                    if (err != null) "状态读取失败" else "未检测到 Zygisk 模块",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (err != null) "读取状态时出错：$err" else "未检测到 Zygisk 属性桥模块（normsg_guard_zygisk）。请确认模块已安装并启用，重启后重试。",
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
                Spacer(Modifier.height(10.dp))
                GlassCapsuleButton("重试") { refresh() }
            }
        }
        Spacer(Modifier.height(14.dp))
        HintText("开关改动后需要重启手机管家才生效。")
    }
}

@Composable
private fun AboutScreen(scroll: ScrollState) {
    val ctx = localContext()
    Column(
        Modifier
            .fillMaxSize()
            .pageScroll(scroll)
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 170.dp)
    ) {
        SectionTitle("信息")
        GlassPanel {
            InfoRow("名称", "Ohide")
            RowDivider()
            InfoRow("版本", appVersion(ctx))
            RowDivider()
            InfoRow("框架", "LSPosed / Xposed")
            RowDivider()
            InfoRow("作用范围", "手机管家 · 家庭守护")
        }

        Spacer(Modifier.height(22.dp))
        SectionTitle("功能构成")
        GlassPanel {
            InfoRow("A 组 框架隐藏", "23 项")
            RowDivider()
            InfoRow("B 组 管家探测", "5 类")
            RowDivider()
            InfoRow("Zygisk native", "18 SVC + 3 扩展")
            RowDivider()
            InfoRow("痕迹表", "28 包 / 8 前缀")
        }

        Spacer(Modifier.height(22.dp))
        SectionTitle("界面")
        GlassPanel {
            InfoRow("玻璃材质", "Comma liquid glass")
            RowDivider()
            InfoRow("界面框架", "Jetpack Compose · Miuix")
        }
    }
}

// ---------------------------------------------------------------- 组件

/** "<versionName> (<versionCode>)" of this package, or empty if it cannot be read. */
private fun appVersion(ctx: Context): String = runCatching {
    val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
    "${info.versionName} (${PackageInfoCompat.getLongVersionCode(info)})"
}.getOrDefault("")

@Composable
private fun localContext(): Context = androidx.compose.ui.platform.LocalContext.current

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(start = 6.dp, bottom = 8.dp)
    )
}

@Composable
private fun HintText(text: String) {
    Text(
        text,
        fontSize = 12.sp,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(horizontal = 6.dp)
    )
}

@Composable
private fun RowLabel(text: String) {
    Text(
        text,
        fontSize = 15.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(top = 12.dp, bottom = 10.dp)
    )
}

@Composable
private fun InfoRow(key: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(key, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(value, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun StatusRow(key: String, ok: Boolean, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            if (ok) "●" else "○",
            fontSize = 12.sp,
            color = if (ok) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
        Spacer(Modifier.width(10.dp))
        Text(key, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(
            value,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = if (ok) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
    }
}

@Composable
private fun ScopeChip(text: String) {
    GlassChip(text)
}

/** One of a few choices, as a capsule of glass; the chosen one is in the theme's colour. */
@Composable
private fun ChoiceChip(text: String, isSelected: Boolean, onClick: () -> Unit) {
    GlassPatch(radius = (-1).dp, onClick = onClick) {
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.Center) {
            Text(
                text,
                fontSize = 13.sp,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (isSelected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    summary: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    scope: String? = null
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                if (scope != null) {
                    Spacer(Modifier.width(6.dp))
                    ScopeChip(scope)
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                summary,
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = { onChange(it) })
    }
}

@Composable
private fun StaticRow(
    title: String,
    summary: String,
    scope: String? = null
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                if (scope != null) {
                    Spacer(Modifier.width(6.dp))
                    ScopeChip(scope)
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                summary,
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            "常驻",
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
    }
}
