package com.lunaplayer.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.animation.core.*
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.AppearancePreferences
import com.lunaplayer.app.data.LibraryRepository
import com.lunaplayer.app.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.abs
import kotlin.math.pow

@Composable
fun LunaTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val appearance = settings.appearance.normalized()
    val dark = settings.theme == "dark" || (settings.theme == "system" && isSystemInDarkTheme())
    val scheme = if (dark) darkColorScheme(
        primary = Color(0xFFE8E8E8), onPrimary = Color(0xFF171717),
        primaryContainer = Color(0xFF303030), onPrimaryContainer = Color(0xFFF2F2F2),
        secondary = Color(0xFFC5C5C5), onSecondary = Color(0xFF171717),
        secondaryContainer = Color(0xFF303030), onSecondaryContainer = Color(0xFFF2F2F2),
        tertiary = Color(0xFFC5C5C5), onTertiary = Color(0xFF171717),
        tertiaryContainer = Color(0xFF303030), onTertiaryContainer = Color(0xFFF2F2F2),
        background = Color(0xFF141414), onBackground = Color(0xFFF2F2F2),
        surface = Color(0xFF141414), onSurface = Color(0xFFF2F2F2),
        surfaceContainerLowest = Color(0xFF0D0D0D), surfaceContainerLow = Color(0xFF1B1B1B),
        surfaceContainer = Color(0xFF212121), surfaceContainerHigh = Color(0xFF292929),
        surfaceContainerHighest = Color(0xFF323232), surfaceVariant = Color(0xFF323232),
        onSurfaceVariant = Color(0xFFADADAD), surfaceTint = Color(0xFFE8E8E8),
        outline = Color(0xFF777777), outlineVariant = Color(0xFF383838),
        inverseSurface = Color(0xFFE8E8E8), inverseOnSurface = Color(0xFF202020),
        inversePrimary = Color(0xFF303030),
    ) else lightColorScheme(
        primary = Color(0xFF252525), onPrimary = Color.White,
        primaryContainer = Color(0xFFE5E5E5), onPrimaryContainer = Color(0xFF202020),
        secondary = Color(0xFF4E4E4E), onSecondary = Color.White,
        secondaryContainer = Color(0xFFE5E5E5), onSecondaryContainer = Color(0xFF202020),
        tertiary = Color(0xFF4E4E4E), onTertiary = Color.White,
        tertiaryContainer = Color(0xFFE5E5E5), onTertiaryContainer = Color(0xFF202020),
        background = Color(0xFFFAFAFA), onBackground = Color(0xFF202020),
        surface = Color(0xFFFAFAFA), onSurface = Color(0xFF202020),
        surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF5F5F5),
        surfaceContainer = Color(0xFFEEEEEE), surfaceContainerHigh = Color(0xFFE8E8E8),
        surfaceContainerHighest = Color(0xFFE1E1E1), surfaceVariant = Color(0xFFE8E8E8),
        onSurfaceVariant = Color(0xFF666666), surfaceTint = Color(0xFF252525),
        outline = Color(0xFF858585), outlineVariant = Color(0xFFD6D6D6),
        inverseSurface = Color(0xFF292929), inverseOnSurface = Color(0xFFF2F2F2),
        inversePrimary = Color(0xFFE8E8E8),
    )
    val accent = appearanceAccent(appearance.accent, dark)
    val styledScheme = if (accent == null) scheme else scheme.copy(primary = accent,
        onPrimary = if (dark) Color(0xFF101118) else Color.White,
        primaryContainer = lerp(scheme.surface, accent, if (dark) .2f else .12f),
        onPrimaryContainer = accent, secondary = accent, surfaceTint = accent)
    val font = when (appearance.font) {
        "condensed" -> FontFamily(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL))
        "serif" -> FontFamily.Serif
        "mono" -> FontFamily.Monospace
        else -> FontFamily.SansSerif
    }
    val density = LocalDensity.current
    val radius = appearance.cornerRadius.dp
    CompositionLocalProvider(LocalAppearance provides appearance,
        LocalDensity provides Density(density.density * appearance.uiScale, density.fontScale * appearance.textScale)) {
    MaterialTheme(
        colorScheme = styledScheme,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(radius * .25f), small = RoundedCornerShape(radius * .5f),
            medium = RoundedCornerShape(radius * .75f), large = RoundedCornerShape(radius),
            extraLarge = RoundedCornerShape(radius * 1.4f),
        ),
        typography = Typography(
            headlineLarge = TextStyle(fontSize = 26.sp, lineHeight = 34.sp, fontWeight = FontWeight.Medium),
            headlineMedium = TextStyle(fontSize = 24.sp, lineHeight = 31.sp, fontWeight = FontWeight.Medium),
            titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 27.sp, fontWeight = FontWeight.Medium),
            titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
            bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
            labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium),
        ).withFont(font),
        content = content,
    )
    }
}

internal val LocalAppearance = staticCompositionLocalOf { AppearancePreferences() }

@Composable
internal fun appearanceAccent(id: String, dark: Boolean): Color? = when (id) {
    "system" -> {
        val context = LocalContext.current
        // Wallpaper palette changes can update resources without changing the theme mode.
        remember(context, LocalConfiguration.current, dark) {
            if (Build.VERSION.SDK_INT >= 31) {
                (if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)).primary
            } else if (dark) Color(0xFF93CFC4) else Color(0xFF2F6F66)
        }
    }
    "teal" -> if (dark) Color(0xFF93CFC4) else Color(0xFF2F6F66)
    "indigo" -> if (dark) Color(0xFFB7C3FF) else Color(0xFF4E5D94)
    "violet" -> if (dark) Color(0xFFCFBCFF) else Color(0xFF6A538F)
    "graphite" -> if (dark) Color(0xFFB7C6CE) else Color(0xFF4F5B62)
    "blue" -> if (dark) Color(0xFFA7C9FF) else Color(0xFF225AB3)
    "mint" -> if (dark) Color(0xFF9FDBC4) else Color(0xFF206C52)
    "amber" -> if (dark) Color(0xFFE6C264) else Color(0xFF7A5900)
    "rose" -> if (dark) Color(0xFFFFB2BC) else Color(0xFF8E4A55)
    else -> null
}

private fun Typography.withFont(font: FontFamily) = copy(
    displayLarge = displayLarge.copy(fontFamily = font), displayMedium = displayMedium.copy(fontFamily = font),
    displaySmall = displaySmall.copy(fontFamily = font), headlineLarge = headlineLarge.copy(fontFamily = font),
    headlineMedium = headlineMedium.copy(fontFamily = font), headlineSmall = headlineSmall.copy(fontFamily = font),
    titleLarge = titleLarge.copy(fontFamily = font), titleMedium = titleMedium.copy(fontFamily = font),
    titleSmall = titleSmall.copy(fontFamily = font), bodyLarge = bodyLarge.copy(fontFamily = font),
    bodyMedium = bodyMedium.copy(fontFamily = font), bodySmall = bodySmall.copy(fontFamily = font),
    labelLarge = labelLarge.copy(fontFamily = font), labelMedium = labelMedium.copy(fontFamily = font),
    labelSmall = labelSmall.copy(fontFamily = font),
)

internal val LocalPlayerBackdropProvided = staticCompositionLocalOf { false }

/** Transparent system bars need the content drawn behind them, not Window.statusBarColor
 * (ignored by edge-to-edge Android). Only icon appearance is a window-side effect. */
@Composable
internal fun StatusBarAppearance(background: Color, alternatives: List<Color> = emptyList(), navigationBackground: Color? = null) {
    val context = LocalContext.current
    val view = LocalView.current
    val window = remember(context) { context.activity()?.window }
    val darkIcons = darkStatusIcons(background, alternatives)
    val controller = remember(window, view) { window?.let { WindowCompat.getInsetsController(it, view) } }
    // This is the activity window's persistent owner. Restoring an old appearance whenever
    // the animated background changes briefly re-applies the system theme's icon color.
    SideEffect {
        if (controller?.isAppearanceLightStatusBars != darkIcons) controller?.isAppearanceLightStatusBars = darkIcons
        navigationBackground?.let { color ->
            val darkNavigationIcons = darkStatusIcons(color)
            if (controller?.isAppearanceLightNavigationBars != darkNavigationIcons)
                controller?.isAppearanceLightNavigationBars = darkNavigationIcons
        }
    }
}

internal fun darkStatusIcons(background: Color, alternatives: List<Color> = emptyList()): Boolean {
    val luminances = (alternatives + background).map { it.luminance() }
    // Pick the better worst-case contrast across the status strip. Animated radial overlays
    // can darken the bright cover stop; using just that stop would pick black too readily.
    val blackContrast = (luminances.min() + .05f) / .05f
    val whiteContrast = 1.05f / (luminances.max() + .05f)
    return blackContrast >= whiteContrast
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/** Bright cover color frames the artwork, then settles into a readable tone beneath controls.
 * Missing artwork uses the selected neutral theme. */
@Composable
internal fun ArtworkPlayerTheme(
    track: Track?, repository: LibraryRepository, enabled: Boolean, animated: Boolean = true,
    systemStatusBar: Boolean = false, appearance: AppearancePreferences = AppearancePreferences(), content: @Composable () -> Unit,
) {
    val base = MaterialTheme.colorScheme
    val imageBackground = enabled && appearance.background in setOf("artwork", "blurred")
    val artwork by produceState<android.graphics.Bitmap?>(null, track?.uri, track?.size, track?.dateAdded,
        track?.artworkRevision, track?.artworkUri, imageBackground, appearance.background, appearance.backgroundBlur) {
        value = if (imageBackground && track != null) repository.thumbnail(track,
            if (appearance.background == "blurred") 256 else 720, allowEmbedded = true)?.let { bitmap ->
                if (appearance.background == "blurred" && appearance.backgroundBlur > 0)
                    withContext(Dispatchers.Default) { blurredBackdrop(bitmap, appearance.backgroundBlur) }
                else bitmap
            } else null
    }
    // Preserve the old cover colors during the next small thumbnail decode, avoiding a neutral
    // flash on each song change. A missing cover still returns to the selected neutral theme.
    val palette by produceState<List<Color>?>(null, track?.uri, track?.size, track?.dateAdded, track?.artworkRevision, track?.artworkUri, enabled, imageBackground) {
        value = if (enabled && !imageBackground && track != null) repository.thumbnail(track, 64, allowEmbedded = true)?.let { bitmap ->
            withContext(Dispatchers.Default) { artworkPalette(bitmap) }
        } else null
    }
    val seed = palette?.firstOrNull()
    val dark = base.background.luminance() < .5f
    val background by animateColorAsState(
        if (!enabled || seed == null) base.background else artworkBackdropColor(seed, dark, base.onSurface),
        tween(400), label = "Cover tone")
    val scheme = if (imageBackground && artwork != null) base.copy(
        background = Color(0xFF111218), surface = Color(0xFF111218), onSurface = Color.White, onBackground = Color.White,
        onSurfaceVariant = Color(0xFFD5D5DB), primary = appearanceAccent(appearance.accent, true) ?: Color.White,
        onPrimary = Color(0xFF15161C), primaryContainer = Color(0xFF35363E), onPrimaryContainer = Color.White,
        secondaryContainer = Color(0xFF35363E), onSecondaryContainer = Color.White,
        surfaceContainerLowest = Color(0xFF0D0E14), surfaceContainerLow = Color(0xFF1B1C22),
        surfaceContainer = Color(0xFF24252B), surfaceContainerHigh = Color(0xFF303138),
        surfaceContainerHighest = Color(0xFF3A3B43), surfaceVariant = Color(0xFF3A3B43),
        outline = Color(0xFF92939C), outlineVariant = Color(0xFF3F4048),
    ) else if (!enabled || seed == null || imageBackground) base else {
        base.copy(
            background = background, surface = background,
            surfaceContainer = lerp(background, base.onSurface, .05f),
            surfaceContainerHigh = lerp(background, base.onSurface, .08f),
            primaryContainer = lerp(background, base.onSurface, .13f),
            onPrimary = background,
            onSurfaceVariant = lerp(base.onSurfaceVariant, base.onSurface, if (dark) .85f else .30f),
        )
    }
    val paletteColors = palette ?: listOf(base.background, base.background, base.background)
    val first by animateColorAsState(artworkBackdropColor(paletteColors[0], dark, base.onSurface),
        tween(450), label = "First cover color")
    val second by animateColorAsState(artworkBackdropColor(paletteColors[1], dark, base.onSurface),
        tween(450), label = "Second cover color")
    val third by animateColorAsState(artworkBackdropColor(paletteColors[2], dark, base.onSurface),
        tween(450), label = "Third cover color")
    val bright by animateColorAsState(lerp(liftArtworkColor(paletteColors[0]), Color.White, if (dark) .18f else .48f),
        tween(450), label = "Bright cover color")
    // Artwork modes keep the neutral background until the image is ready. A separately
    // decoded palette must not briefly introduce a bright gradient (and black status icons).
    val colors = if (enabled && !imageBackground && palette != null) listOf(first, second, third, bright) else null
    // Read animation state only while drawing. Playback controls do not recompose every frame.
    val phase = if (animated && colors != null) {
        rememberInfiniteTransition(label = "Cover background").animateFloat(
            initialValue = 0f, targetValue = (Math.PI * 2).toFloat(),
            animationSpec = infiniteRepeatable(tween(30_000, easing = LinearEasing)),
            label = "Gradient position",
        )
    } else remember { mutableFloatStateOf(0f) }
    MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
        BoxWithConstraints(Modifier.drawWithCache {
            onDrawBehind {
                drawRect(scheme.background)
                if (colors != null) {
                    val angle = phase.value
                    val wide = size.width > size.height * 1.15f
                    // Portrait artwork starts at the top; its frame can carry the bright cover
                    // tone. In landscape, controls also reach the top, so all stops retain contrast.
                    val upper = if (wide) colors[0] else colors[3]
                    val lower = lerp(colors[0], base.background, appearance.backgroundDim)
                    drawRect(Brush.verticalGradient(0f to upper, .44f to colors[0], 1f to lower))
                    val center = Offset(size.width * (.5f + .32f * cos(angle)), size.height * (.22f + .10f * sin(angle)))
                    drawRect(Brush.radialGradient(listOf(colors[1].copy(alpha = .30f), Color.Transparent),
                        center = center, radius = size.maxDimension * .65f))
                    drawRect(Brush.radialGradient(listOf(colors[2].copy(alpha = .16f), Color.Transparent),
                        center = Offset(size.width - center.x, size.height * .7f), radius = size.maxDimension * .6f))
                }
            }
        }) {
            if (imageBackground && artwork != null) {
                val brightness = appearance.backgroundBrightness
                val filter = remember(brightness) { artworkBrightnessFilter(brightness) }
                Image(artwork!!.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                    colorFilter = filter)
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = (.65f + appearance.backgroundDim * .3f).coerceAtMost(.9f)),
                    .45f to Color.Black.copy(alpha = (.65f + appearance.backgroundDim * .3f).coerceAtMost(.95f)),
                    1f to Color.Black.copy(alpha = (.72f + appearance.backgroundDim * .25f).coerceAtMost(.97f)),
                )))
            }
            if (systemStatusBar) {
                val upper = if (imageBackground && artwork != null) Color.Black else if (colors == null) base.background
                    else if (maxWidth > maxHeight * 1.15f) first else bright
                val shades = if (imageBackground || colors == null) emptyList() else {
                    // Cover the small vertical change and both radial overlays at their
                    // strongest/weakest; the icon choice stays stable as the gradient moves.
                    val stops = listOf(upper, lerp(upper, first, .1f))
                    val secondLayer = stops + stops.map { second.copy(alpha = .30f).compositeOver(it) }
                    secondLayer + secondLayer.map { third.copy(alpha = .16f).compositeOver(it) }
                }
                StatusBarAppearance(upper, shades, navigationBackground = scheme.background)
            }
            content()
        }
    }
}

/** Exposure is a draw-time filter: changing brightness never decodes or blurs the cover again. */
internal fun artworkBrightnessFilter(brightness: Float): ColorFilter = ColorFilter.colorMatrix(
    ColorMatrix().apply { setToScale(brightness.coerceIn(.5f, 2f), brightness.coerceIn(.5f, 2f), brightness.coerceIn(.5f, 2f), 1f) })

/** Raise low-value cover colors without averaging their hue with unrelated pixels. */
private fun liftArtworkColor(color: Color): Color {
    val high = maxOf(color.red, color.green, color.blue)
    if (high <= .001f || high >= .80f) return color
    val scale = .80f / high
    return Color(color.red * scale, color.green * scale, color.blue * scale)
}

/** Leave as much actual color as text contrast permits, instead of applying a fixed dark tint. */
internal fun artworkBackdropColor(color: Color, dark: Boolean, foreground: Color): Color {
    var result = liftArtworkColor(color)
    val limit = if (dark) Color.Black else Color.White
    repeat(40) {
        val brighter = maxOf(result.luminance(), foreground.luminance())
        val darker = minOf(result.luminance(), foreground.luminance())
        if ((brighter + .05f) / (darker + .05f) >= 5f) return result
        result = lerp(result, limit, .08f)
    }
    return result
}

/** Select populated color clusters instead of averaging unrelated hues into gray/brown.
 * Only nearby hues and brightness levels share a bucket, so red and blue stay red and blue.
 * Saturated cover details win over neutral borders, while monochrome covers remain monochrome. */
internal fun artworkPalette(bitmap: android.graphics.Bitmap): List<Color>? {
    if (bitmap.width == 0 || bitmap.height == 0) return null
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    val chromatic = Array(72) { ArtworkSwatch() }
    val neutral = Array(8) { ArtworkSwatch() }
    for (pixel in pixels) {
        val alpha = android.graphics.Color.alpha(pixel) / 255f
        if (alpha < .5f) continue
        val red = android.graphics.Color.red(pixel) / 255f
        val green = android.graphics.Color.green(pixel) / 255f
        val blue = android.graphics.Color.blue(pixel) / 255f
        val high = maxOf(red, green, blue)
        val low = minOf(red, green, blue)
        val delta = high - low
        val saturation = if (high > 0f) delta / high else 0f
        if (saturation >= .2f && high >= .15f) {
            val hue = ((when (high) {
                red -> (green - blue) / delta
                green -> (blue - red) / delta + 2f
                else -> (red - green) / delta + 4f
            } * 60f) + 360f) % 360f
            val bucket = (hue / 15f).toInt().coerceIn(0, 23) * 3 + (high * 3f).toInt().coerceIn(0, 2)
            chromatic[bucket].add(red, green, blue, alpha, saturation)
        } else neutral[(high * 8f).toInt().coerceIn(0, 7)].add(red, green, blue, alpha, saturation)
    }
    val candidates = chromatic.filter { it.count > 0 }.ifEmpty { neutral.filter { it.count > 0 } }
        .sortedByDescending { it.score }
    if (candidates.isEmpty()) return null
    val first = candidates.first().color
    val second = candidates.firstOrNull { colorDistance(it.color, first) >= .18f }?.color ?: first
    val third = candidates.firstOrNull { colorDistance(it.color, first) >= .18f && colorDistance(it.color, second) >= .18f }
        ?.color ?: first
    return listOf(first, second, third)
}

private class ArtworkSwatch {
    var count = 0f
    private var red = 0f
    private var green = 0f
    private var blue = 0f
    private var saturation = 0f
    fun add(r: Float, g: Float, b: Float, weight: Float, sat: Float) {
        count += weight; red += r * weight; green += g * weight; blue += b * weight; saturation += sat * weight
    }
    val color: Color get() = Color(red / count, green / count, blue / count)
    val score: Double get() = count.toDouble().pow(.60) * (.15 + saturation / count).pow(1.8) *
        (.25 + maxOf(red, green, blue) / count)
}

private fun colorDistance(a: Color, b: Color): Float = maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))
