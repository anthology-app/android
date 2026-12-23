package com.vysp3r.anthology.ui

import android.content.res.Configuration
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext

enum class AppLayout { Phone, Compact, Tablet, Tv }
enum class AppearanceMode { Automatic, Light, Dark, Oled }
val AppearanceMode.displayName: String get() = if (this == AppearanceMode.Oled) "OLED" else name

data class AppearancePreferences(
    val mode: AppearanceMode = AppearanceMode.Automatic,
    val reducedMotion: Boolean = false,
    val reducedEffects: Boolean = false,
    val highContrast: Boolean = false,
    val textScale: String = "normal"
)

/** Pure policy: rotation of a phone cannot promote it to a tablet. */
fun resolveAppLayout(isTelevision: Boolean, widthDp: Int, shortestScreenDp: Int): AppLayout = when {
    isTelevision -> AppLayout.Tv
    widthDp <= 320 -> AppLayout.Compact
    widthDp >= 600 && shortestScreenDp >= 600 -> AppLayout.Tablet
    else -> AppLayout.Phone
}

fun availableAppearanceModes(dynamicSupported: Boolean): List<AppearanceMode> =
    if (dynamicSupported) listOf(AppearanceMode.Automatic, AppearanceMode.Light, AppearanceMode.Dark)
    else AppearanceMode.entries.toList()

internal fun flipWindow(width: Int, height: Int) = width in 1..400 && height in width..540
@Composable
internal fun useFlipLayout(): Boolean {
    val size = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    val density = LocalDensity.current.density
    val width = (size.width / density).toInt()
    val height = (size.height / density).toInt()
    val prefs = LocalContext.current.getSharedPreferences("display", android.content.Context.MODE_PRIVATE)
    val forced = androidx.compose.runtime.remember(prefs) { androidx.compose.runtime.mutableStateOf(prefs.getBoolean("flip",false)) }
    androidx.compose.runtime.DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { source, key ->
            if (key == "flip") forced.value = source.getBoolean("flip",false)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return flipWindow(width,height) || (forced.value && width in 1..599 && width <= height)
}

internal val LocalFlip = staticCompositionLocalOf { false }
val LocalAppLayout = staticCompositionLocalOf { AppLayout.Phone }
val LocalReducedMotion = staticCompositionLocalOf { false }

@Composable
fun currentAppLayout(): AppLayout {
    val configuration = LocalConfiguration.current
    return resolveAppLayout(
        configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION,
        if (useFlipLayout()) 320 else configuration.screenWidthDp, configuration.smallestScreenWidthDp
    )
}

private val StaticDark = darkColorScheme(
    primary = Color(0xffb4ccff), onPrimary = Color(0xff002e68),
    primaryContainer = Color(0xff084680), onPrimaryContainer = Color(0xffd6e3ff),
    secondary = Color(0xffbec6dc), onSecondary = Color(0xff283141),
    secondaryContainer = Color(0xff3e4759), onSecondaryContainer = Color(0xffdae2f9),
    tertiary = Color(0xffc8bfe5), onTertiary = Color(0xff302b4a),
    tertiaryContainer = Color(0xff474161), onTertiaryContainer = Color(0xffe5deff),
    background = Color(0xff111318), surface = Color(0xff111318),
    surfaceContainerLowest = Color(0xff0c0e13), surfaceContainerLow = Color(0xff191c22),
    surfaceContainer = Color(0xff1d2026), surfaceContainerHigh = Color(0xff282a31),
    surfaceContainerHighest = Color(0xff33353c), surfaceVariant = Color(0xff43474f),
    onSurfaceVariant = Color(0xffc3c6d0), outline = Color(0xff8d919a), outlineVariant = Color(0xff43474f),
    onBackground = Color(0xffe2e2e9), onSurface = Color(0xffe2e2e9), surfaceTint = Color(0xffb4ccff)
)
private val StaticLight = lightColorScheme(
    primary = Color(0xff245fa6), onPrimary = Color.White,
    primaryContainer = Color(0xffd6e3ff), onPrimaryContainer = Color(0xff001c3b),
    secondary = Color(0xff565f71), onSecondary = Color.White,
    secondaryContainer = Color(0xffdae2f9), onSecondaryContainer = Color(0xff131c2b),
    tertiary = Color(0xff5f587a), onTertiary = Color.White,
    tertiaryContainer = Color(0xffe5deff), onTertiaryContainer = Color(0xff1c1634),
    background = Color(0xfff9f9ff), surface = Color(0xfff9f9ff),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xfff2f3fa),
    surfaceContainer = Color(0xffeceef5), surfaceContainerHigh = Color(0xffe6e8ef),
    surfaceContainerHighest = Color(0xffe0e2e9), surfaceVariant = Color(0xffdfe2eb),
    onSurfaceVariant = Color(0xff43474f), outline = Color(0xff737780), outlineVariant = Color(0xffc3c6d0),
    onBackground = Color(0xff191c22), onSurface = Color(0xff191c22), surfaceTint = Color(0xff245fa6)
)
private val Oled = darkColorScheme(
    primary = Color.White, onPrimary = Color.Black,
    primaryContainer = Color(0xff303030), onPrimaryContainer = Color.White,
    secondary = Color(0xffdedede), onSecondary = Color.Black,
    secondaryContainer = Color(0xff303030), onSecondaryContainer = Color.White,
    tertiary = Color(0xffdedede), onTertiary = Color.Black,
    background = Color.Black, onBackground = Color.White,
    surface = Color.Black, onSurface = Color.White,
    surfaceVariant = Color(0xff252525), onSurfaceVariant = Color(0xffdedede),
    outline = Color(0xffa0a0a0)
)

/** Keep wallpaper hues while making secondary text and control boundaries readable. */
internal fun ColorScheme.withClearContrast(highContrast: Boolean): ColorScheme {
    val surfaces = listOf(background, surface, surfaceVariant, surfaceContainerLowest,
        surfaceContainerLow, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest)
    fun adjusted(color: Color, backgrounds: List<Color>, minimum: Float): Color {
        fun score(candidate: Color) = backgrounds.minOf { backdrop ->
            (maxOf(candidate.luminance(), backdrop.luminance()) + .05f) /
                (minOf(candidate.luminance(), backdrop.luminance()) + .05f)
        }
        if (score(color) >= minimum) return color
        val ink = if (score(Color.Black) > score(Color.White)) Color.Black else Color.White
        // Bounded steps preserve as much of the supplied wallpaper color as possible.
        for (step in 1..100) {
            val candidate = lerp(color, ink, step / 100f)
            if (score(candidate) >= minimum) return candidate
        }
        return ink
    }
    val textMinimum = if (highContrast) 7f else 4.5f
    return copy(
        onSurface = adjusted(onSurface, surfaces, textMinimum),
        onSurfaceVariant = adjusted(onSurfaceVariant, surfaces, if (highContrast) 7f else 5f),
        outline = adjusted(outline, surfaces, if (highContrast) 4.5f else 3f),
        outlineVariant = adjusted(outlineVariant, surfaces, if (highContrast) 3f else 1.6f)
    )
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun AnthologyTheme(
    preferences: AppearancePreferences = AppearancePreferences(),
    layout: AppLayout = currentAppLayout(),
    content: @Composable () -> Unit
) {
    CompactStatusBar(layout == AppLayout.Compact)
    val dynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    // A legacy OLED preference must not disable supported system tonal resources.
    val mode = if (dynamic && preferences.mode == AppearanceMode.Oled) AppearanceMode.Automatic else preferences.mode
    val dark = mode == AppearanceMode.Dark || mode == AppearanceMode.Oled ||
        (mode == AppearanceMode.Automatic && isSystemInDarkTheme())
    val context = LocalContext.current
    val colors = when {
        dynamic && dark -> dynamicDarkColorScheme(context)
        dynamic -> dynamicLightColorScheme(context)
        mode == AppearanceMode.Oled -> Oled
        dark -> StaticDark
        else -> StaticLight
    }
    fun ink(background: Color) = if (background.luminance() > 0.179f) Color.Black else Color.White
    val accessible = (if (preferences.highContrast) colors.copy(
        onPrimary = ink(colors.primary), onPrimaryContainer = ink(colors.primaryContainer),
        onSecondary = ink(colors.secondary), onSecondaryContainer = ink(colors.secondaryContainer),
        onTertiary = ink(colors.tertiary), onTertiaryContainer = ink(colors.tertiaryContainer),
        onBackground = ink(colors.background), onSurface = ink(colors.surface),
        onSurfaceVariant = ink(colors.surfaceVariant), onError = ink(colors.error),
        onErrorContainer = ink(colors.errorContainer), outline = ink(colors.surface), outlineVariant = ink(colors.surface)
    ) else colors).withClearContrast(preferences.highContrast)
    val platformReducedMotion = systemReducedMotion()
    val reducedMotion = preferences.reducedMotion || preferences.reducedEffects || platformReducedMotion || layout == AppLayout.Compact
    androidx.compose.runtime.SideEffect {
        com.vysp3r.anthology.NativeDialogs.appearance = com.vysp3r.anthology.NativeDialogs.Appearance(
            dark, accessible.surface.toArgb(), accessible.onSurface.toArgb(), accessible.primary.toArgb(), reducedMotion, accessible.surfaceContainerLow.toArgb(),
            accessible.outlineVariant.toArgb(), accessible.onPrimary.toArgb(), appearanceTextMultiplier(preferences.textScale), accessible.background.toArgb())
    }
    val inputMode = androidx.compose.ui.platform.LocalInputModeManager.current
    androidx.compose.runtime.LaunchedEffect(layout) {
        if (layout == AppLayout.Compact || layout == AppLayout.Tv) inputMode.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard)
    }
    val ambientScrolling = androidx.compose.foundation.gestures.LocalBringIntoViewSpec.current
    val scrolling = when (layout) {
        AppLayout.Compact -> CompactBringIntoViewSpec
        AppLayout.Tv -> androidx.compose.runtime.remember(ambientScrolling) { TvBringIntoViewSpec(ambientScrolling) }
        else -> ambientScrolling
    }
    val density = LocalDensity.current
    val multiplier = appearanceTextMultiplier(preferences.textScale)
    val baseTypography = androidx.compose.material3.Typography()
    val typography = if (layout == AppLayout.Tv) baseTypography.copy(
        bodyLarge = baseTypography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 26.sp),
        bodyMedium = baseTypography.bodyMedium.copy(fontSize = 16.sp, lineHeight = 24.sp),
        bodySmall = baseTypography.bodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp),
        labelLarge = baseTypography.labelLarge.copy(fontSize = 16.sp, lineHeight = 22.sp),
        labelMedium = baseTypography.labelMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
        labelSmall = baseTypography.labelSmall.copy(fontSize = 13.sp, lineHeight = 18.sp)
    ) else baseTypography
    val focusReturn = androidx.compose.runtime.remember { DirectionalFocusReturn() }
    val focusReturnScope = androidx.compose.runtime.rememberCoroutineScope()
    CompositionLocalProvider(
        LocalDirectionalFocusReturn provides focusReturn,
        LocalFocusReturnScope provides focusReturnScope,
        LocalDensity provides Density(density.density, density.fontScale * multiplier),
        LocalAppLayout provides layout,
        LocalFlip provides (layout == AppLayout.Compact && useFlipLayout()),
        androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides scrolling,
        LocalReducedMotion provides reducedMotion
    ) { MaterialTheme(colorScheme = accessible, typography = typography) {
        CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides accessible.onSurface, content = content)
    } }
}

/** Additional device preference; Android accessibility font scaling remains intact. */
fun appearanceTextMultiplier(value: String): Float = when (value) { "large" -> 1.15f; "extra-large" -> 1.3f; else -> 1f }
