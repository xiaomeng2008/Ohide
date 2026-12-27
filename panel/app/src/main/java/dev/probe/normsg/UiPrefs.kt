package dev.probe.normsg

import android.content.Context
import android.content.SharedPreferences
import top.yukonga.miuix.kmp.theme.ColorSchemeMode

/** Panel UI preferences, kept in the module's own SharedPreferences (see Settings.java). */
object UiPrefs {
    const val KEY_THEME = "ui_theme"                   // "system" | "light" | "dark"
    const val KEY_BG_IMAGE = "ui_bg_image"             // use the user's picture as the page background
    const val KEY_BLUR = "ui_blur"                     // 0..1, 0.5 maps to Qyin default frost = 1f
    const val KEY_COLLAPSE_TITLE = "ui_collapse_title"
    const val KEY_HIDE_BAR = "ui_hide_bar"
    const val KEY_LIQUID_GLASS = "ui_liquid_glass"     // Qyin liquid glass (default on for 1.0 feel)
    const val KEY_GLASS_MATERIAL = "ui_glass_material" // 0 = crystal, 1 = soft matte

    const val BG_FILE = "panel_bg.jpg"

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

    /** Blur strength 0..1; 0.5 maps to Qyin default frost (1.0). */
    fun blur(ctx: Context): Float = prefs(ctx).getFloat(KEY_BLUR, 0.5f)
    fun setBlur(ctx: Context, value: Float) = prefs(ctx).edit().putFloat(KEY_BLUR, value.coerceIn(0f, 1f)).apply()

    fun collapseTitle(ctx: Context) = prefs(ctx).getBoolean(KEY_COLLAPSE_TITLE, true)
    fun setCollapseTitle(ctx: Context, value: Boolean) = prefs(ctx).edit().putBoolean(KEY_COLLAPSE_TITLE, value).apply()

    fun hideBar(ctx: Context) = prefs(ctx).getBoolean(KEY_HIDE_BAR, true)
    fun setHideBar(ctx: Context, value: Boolean) = prefs(ctx).edit().putBoolean(KEY_HIDE_BAR, value).apply()

    /** Liquid glass defaults to enabled to match 1.0 (1)'s visual design. */
    fun liquidGlass(ctx: Context) = prefs(ctx).getBoolean(KEY_LIQUID_GLASS, true)
    fun setLiquidGlass(ctx: Context, value: Boolean) = prefs(ctx).edit().putBoolean(KEY_LIQUID_GLASS, value).apply()

    /** 0 is clear crystal, 1 is soft matte. */
    fun glassMaterial(ctx: Context): Float = prefs(ctx).getFloat(KEY_GLASS_MATERIAL, 1f)
    fun setGlassMaterial(ctx: Context, value: Float) =
        prefs(ctx).edit().putFloat(KEY_GLASS_MATERIAL, value.coerceIn(0f, 1f)).apply()
}