package dev.probe.normsg

import android.content.Context
import android.content.SharedPreferences
import top.yukonga.miuix.kmp.theme.ColorSchemeMode

/** Panel UI preferences, kept in the module's own SharedPreferences (see Settings.java). */
object UiPrefs {
    const val KEY_THEME = "ui_theme"                   // "system" | "light" | "dark"
    const val KEY_BG_IMAGE = "ui_bg_image"             // use the user's picture as the page background
    const val KEY_BLUR = "ui_blur"                     // 0..1, default 0.5 -> 20dp
    const val KEY_TOP_BAR_BLUR = "ui_top_bar_blur"     // 0..1, default 0.65 -> frosted top bar
    const val KEY_BG_SCALE = "ui_bg_scale"             // 1.0..3.0 custom bg zoom
    const val KEY_BG_OFFSET_X = "ui_bg_offset_x"       // -1..1 custom bg horizontal pan
    const val KEY_BG_OFFSET_Y = "ui_bg_offset_y"       // -1..1 custom bg vertical pan
    const val KEY_COLLAPSE_TITLE = "ui_collapse_title"
    const val KEY_HIDE_BAR = "ui_hide_bar"
    const val KEY_LIQUID_GLASS = "ui_liquid_glass"         // AFK-surf/Comma liquid glass toggle (default off)
    const val KEY_GLASS_ELASTICITY = "ui_glass_elasticity" // 0..1 spring elasticity for tab lens (default 0.5)
    const val KEY_GLASS_CARDS = "ui_glass_cards"           // translucent specular glass card material (default off)
    const val KEY_BUTTON_GLOW = "ui_button_glow"           // subtle primary bloom on action buttons (default off)

    const val BG_FILE = "panel_bg.jpg"

    /** Unified upper bound for blur slider mapping (0..1 -> 0..40dp). 0 stays 0. */
    const val MAX_BLUR_DP = 40f

    fun prefs(ctx: Context): SharedPreferences = Settings.of(ctx)

    fun theme(ctx: Context): ColorSchemeMode = when (prefs(ctx).getString(KEY_THEME, "system")) {
        "light" -> ColorSchemeMode.Light
        "dark" -> ColorSchemeMode.Dark
        else -> ColorSchemeMode.System
    }

    fun setTheme(ctx: Context, mode: ColorSchemeMode) {
        prefs(ctx).edit().putString(
            KEY_THEME, when (mode) {
                ColorSchemeMode.Light -> "light"
                ColorSchemeMode.Dark -> "dark"
                else -> "system"
            }
        ).apply()
    }

    fun useBgImage(ctx: Context) = prefs(ctx).getBoolean(KEY_BG_IMAGE, false)
    fun setUseBgImage(ctx: Context, value: Boolean) = prefs(ctx).edit().putBoolean(KEY_BG_IMAGE, value).apply()

    /** Blur strength 0..1; 0.5 maps to Comma's default 20dp. */
    fun blur(ctx: Context): Float = prefs(ctx).getFloat(KEY_BLUR, 0.5f).coerceIn(0f, 1f)
    fun setBlur(ctx: Context, value: Float) = prefs(ctx).edit().putFloat(KEY_BLUR, value.coerceIn(0f, 1f)).apply()

    /** Single shared converter used identically on cold start and slider drag. */
    fun blurToPx(value: Float, density: Float): Float = value.coerceIn(0f, 1f) * MAX_BLUR_DP * density

    /** Shared scale for Comma's GlassLayers sigmaDp (0 = crystal clear, 0.5 -> 1.0x default, 1.0 -> 2.0x heavy frost). */
    fun glassBlurScale(value: Float): Float = value.coerceIn(0f, 1f) * 2f

    fun blurRadiusPx(ctx: Context): Float = blurToPx(blur(ctx), ctx.resources.displayMetrics.density)

    /** Top bar frosted blur strength 0..1; default 0.65 so scrolling content reads clearly frosted. */
    fun topBarBlur(ctx: Context): Float = prefs(ctx).getFloat(KEY_TOP_BAR_BLUR, 0.65f).coerceIn(0f, 1f)
    fun setTopBarBlur(ctx: Context, value: Float) =
        prefs(ctx).edit().putFloat(KEY_TOP_BAR_BLUR, value.coerceIn(0f, 1f)).apply()

    /** Custom background zoom & pan (unified "调整图片大小位置"). */
    fun bgScale(ctx: Context): Float = prefs(ctx).getFloat(KEY_BG_SCALE, 1f).coerceIn(1f, 3f)
    fun setBgScale(ctx: Context, value: Float) =
        prefs(ctx).edit().putFloat(KEY_BG_SCALE, value.coerceIn(1f, 3f)).apply()

    fun bgOffsetX(ctx: Context): Float = prefs(ctx).getFloat(KEY_BG_OFFSET_X, 0f).coerceIn(-1f, 1f)
    fun setBgOffsetX(ctx: Context, value: Float) =
        prefs(ctx).edit().putFloat(KEY_BG_OFFSET_X, value.coerceIn(-1f, 1f)).apply()

    fun bgOffsetY(ctx: Context): Float = prefs(ctx).getFloat(KEY_BG_OFFSET_Y, 0f).coerceIn(-1f, 1f)
    fun setBgOffsetY(ctx: Context, value: Float) =
        prefs(ctx).edit().putFloat(KEY_BG_OFFSET_Y, value.coerceIn(-1f, 1f)).apply()

    fun collapseTitle(ctx: Context) = prefs(ctx).getBoolean(KEY_COLLAPSE_TITLE, true)
    fun setCollapseTitle(ctx: Context, value: Boolean) = prefs(ctx).edit().putBoolean(KEY_COLLAPSE_TITLE, value).apply()

    fun hideBar(ctx: Context) = prefs(ctx).getBoolean(KEY_HIDE_BAR, true)
    fun setHideBar(ctx: Context, value: Boolean) = prefs(ctx).edit().putBoolean(KEY_HIDE_BAR, value).apply()

    /** Default OFF: pure Miuix mode with zero glass overhead. */
    fun liquidGlass(ctx: Context) = prefs(ctx).getBoolean(KEY_LIQUID_GLASS, false)
    fun setLiquidGlass(ctx: Context, value: Boolean) = prefs(ctx).edit().putBoolean(KEY_LIQUID_GLASS, value).apply()

    /** Spring elasticity 0..1 for the bottom-bar lens (0 = soft, 0.5 = standard, 1 = bouncy). */
    fun glassElasticity(ctx: Context): Float = prefs(ctx).getFloat(KEY_GLASS_ELASTICITY, 0.5f).coerceIn(0f, 1f)
    fun setGlassElasticity(ctx: Context, value: Float) =
        prefs(ctx).edit().putFloat(KEY_GLASS_ELASTICITY, value.coerceIn(0f, 1f)).apply()

    /** Translucent glass-styled cards when enabled (default OFF for solid Miuix cards). */
    fun glassCards(ctx: Context) = prefs(ctx).getBoolean(KEY_GLASS_CARDS, false)
    fun setGlassCards(ctx: Context, value: Boolean) = prefs(ctx).edit().putBoolean(KEY_GLASS_CARDS, value).apply()

    /** Soft bloom / glow around capsule action buttons. */
    fun buttonGlow(ctx: Context) = prefs(ctx).getBoolean(KEY_BUTTON_GLOW, false)
    fun setButtonGlow(ctx: Context, value: Boolean) = prefs(ctx).edit().putBoolean(KEY_BUTTON_GLOW, value).apply()
}
