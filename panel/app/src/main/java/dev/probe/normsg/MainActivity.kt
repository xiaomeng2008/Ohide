package dev.probe.normsg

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

private val TAB_TITLES = listOf("环境伪装", "设置", "关于")
private val TAB_SUBS = listOf("微信 · 手机管家", "外观 · 诊断 · 兼容", "模块信息")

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

    var rootScan by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_ROOT_SCAN, true)) }
    var provider by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PROVIDER, true)) }
    var orim by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_ORIM, true)) }
    var afb by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_ANTI_FRAUD, true)) }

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
            InfoRow("作用范围", "微信 · 手机管家")
            RowDivider()
            InfoRow("版本", appVersion(ctx))
        }

        Spacer(Modifier.height(22.dp))
        SectionTitle("微信 · 接管项")
        GlassPanel {
            SwitchRow(
                title = "环境反检测",
                summary = "微信启动时会检查手机是否 root、有没有被改机。开启后它只会看到“没 root、没改动”。",
                scope = "微信",
                checked = rootScan,
                onChange = { rootScan = it; Settings.set(ctx, Settings.KEY_ROOT_SCAN, it) }
            )
            RowDivider()
            StaticRow(
                title = "原生痕迹隐藏",
                summary = "系统调用层的痕迹（隐藏模块文件、进程、挂载信息）由原生组件常驻接管，不需要开关。",
                scope = "微信"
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
                title = "风险广播拦截",
                summary = "拦截管家内部发出的应用风险广播，把这条通道彻底关掉。",
                scope = "管家",
                checked = orim,
                onChange = { orim = it; Settings.set(ctx, Settings.KEY_ORIM, it) }
            )
        }

        Spacer(Modifier.height(14.dp))
        HintText("开关改动后需要重启对应的应用才生效，重启一次微信/管家最省事。")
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

    var nativeLog by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_NATIVE_LOG, false)) }
    var coexist by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_COEXIST, false)) }
    var status by remember { mutableStateOf<StatusProbe.Status?>(null) }
    var loading by remember { mutableStateOf(false) }

    fun refresh() {
        if (loading) return
        loading = true
        kotlin.concurrent.thread {
            val s = StatusProbe.fetch()
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                status = s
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
                    useImage = on
                    if (on) {
                        if (ui.hasBackgroundImage.value) {
                            UiPrefs.setUseBgImage(ctx, true)
                        } else {
                            UiPrefs.setUseBgImage(ctx, true)
                            ui.pickBackground()
                        }
                    } else {
                        UiPrefs.setUseBgImage(ctx, false)
                    }
                    ui.reloadBackground()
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("玻璃模糊程度", fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Text("${(blur * 100).roundToInt()}%", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(6.dp))
                Slider(
                    value = blur,
                    onValueChange = { ui.setBlur(it) },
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
        SectionTitle("反检测状态")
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
                    line(); StatusRow("微信探测项", s.b1 && s.b2 && s.b3, "WCProbe/Normsg/Tinker")
                }
                else -> {
                    line(); InfoRow("Zygisk 组件", if (s.moduleVersion.isNotEmpty()) s.moduleVersion else "未知")
                    line(); InfoRow("微信进程", if (s.wechatRunning) "运行中" else "未运行")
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
                    "本面板通过 su 读取模块状态。请打开 KernelSU → 超级用户 → 环境伪装 → 允许，然后点「刷新状态」。",
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
        }

        Spacer(Modifier.height(22.dp))
        SectionTitle("兼容")
        GlassPanel {
            SwitchRow(
                title = "与其他模块共存",
                summary = "同时装了作者的 WxHelper 时打开：关掉会冲突的堆栈过滤，只隐藏自己，避免两边打架。",
                scope = "微信",
                checked = coexist,
                onChange = {
                    coexist = it
                    Settings.set(ctx, Settings.KEY_COEXIST, it)
                    refresh()
                }
            )
        }

        Spacer(Modifier.height(22.dp))
        SectionTitle("调试")
        GlassPanel {
            SwitchRow(
                title = "记录原生调用",
                summary = "把微信反检测模块的 63 个原生调用打到日志里，排查问题时才需要开。",
                scope = "微信",
                checked = nativeLog,
                onChange = {
                    nativeLog = it
                    Settings.set(ctx, Settings.KEY_NATIVE_LOG, it)
                }
            )
        }

        Spacer(Modifier.height(14.dp))
        HintText("statfs / getdents64 只在微信执行风控检测时触发，未触发属正常")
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
            InfoRow("名称", "环境伪装")
            RowDivider()
            InfoRow("版本", appVersion(ctx))
            RowDivider()
            InfoRow("框架", "LSPosed / Xposed")
            RowDivider()
            InfoRow("作用范围", "微信 · 手机管家")
        }

        Spacer(Modifier.height(22.dp))
        SectionTitle("反检测构成")
        GlassPanel {
            InfoRow("A 组 框架隐藏", "23 项")
            RowDivider()
            InfoRow("B 组 微信探测", "5 类")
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
