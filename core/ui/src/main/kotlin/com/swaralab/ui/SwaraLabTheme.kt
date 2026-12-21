package com.swaralab.ui

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

enum class SwaraThemeId(val tag: String, val label: String, val body: String) {
    RAGA(
        tag = "raga",
        label = "Raga Light",
        body = "Warm rag paper, peacock teal, and kundan gold. Best in daylight practice.",
    ),
    MIDNIGHT(
        tag = "midnight",
        label = "Midnight Stage",
        body = "Concert black and cyan spots. Lyrics and pitch stay clear after dark.",
    ),
    VINYL(
        tag = "vinyl",
        label = "Vinyl Amber",
        body = "Walnut booth and lamp amber. Soft for long mix nights.",
    ),
    SAFFRON(
        tag = "saffron",
        label = "Saffron Riyaz",
        body = "Temple saffron and vermillion on deep ink. A classical practice room.",
    ),
    INDIGO(
        tag = "indigo",
        label = "Indigo Booth",
        body = "Cool indigo and champagne. Easy on the eyes for late edits.",
    ),
    SYSTEM(
        tag = "system",
        label = "Wallpaper colors",
        body = "Material You: follow this phone's wallpaper and dark mode (Android 12+).",
    ),
    ;

    companion object {
        fun fromTag(tag: String?): SwaraThemeId =
            entries.firstOrNull { it.tag.equals(tag, ignoreCase = true) } ?: RAGA
    }
}

data class SwaraPalette(
    val ink: Color,
    val teal: Color,
    val tealWash: Color,
    val gold: Color,
    val goldWash: Color,
    val rose: Color,
    val roseWash: Color,
    val paper: Color,
    val card: Color,
    val line: Color,
    val muted: Color,
    val clay: Color,
    val glow: Color,
    val isDark: Boolean,
) {
    fun colorScheme(): ColorScheme {
        val onPrimaryColor = SwaraColors.onFill(teal, Color(0xFF0E1618))
        val onSecondaryColor = SwaraColors.onFill(gold, Color(0xFF141008))
        val onTertiaryColor = SwaraColors.onFill(rose, Color(0xFF1A0B12))
        val scheme = if (isDark) {
            darkColorScheme(
                primary = teal,
                onPrimary = onPrimaryColor,
                primaryContainer = tealWash,
                onPrimaryContainer = teal,
                secondary = gold,
                onSecondary = onSecondaryColor,
                secondaryContainer = goldWash,
                onSecondaryContainer = gold,
                tertiary = rose,
                onTertiary = onTertiaryColor,
                tertiaryContainer = roseWash,
                onTertiaryContainer = rose,
                background = paper,
                onBackground = ink,
                surface = card,
                onSurface = ink,
                surfaceVariant = card,
                onSurfaceVariant = muted,
                surfaceTint = teal,
                outline = line,
                outlineVariant = line.copy(alpha = 0.7f),
                error = clay,
            )
        } else {
            lightColorScheme(
                primary = teal,
                onPrimary = onPrimaryColor,
                primaryContainer = tealWash,
                onPrimaryContainer = teal,
                secondary = gold,
                onSecondary = onSecondaryColor,
                secondaryContainer = goldWash,
                onSecondaryContainer = gold,
                tertiary = rose,
                onTertiary = onTertiaryColor,
                tertiaryContainer = roseWash,
                onTertiaryContainer = rose,
                background = paper,
                onBackground = ink,
                surface = card,
                onSurface = ink,
                surfaceVariant = tealWash,
                onSurfaceVariant = muted,
                surfaceTint = teal,
                outline = line,
                outlineVariant = line.copy(alpha = 0.8f),
                error = clay,
            )
        }
        return scheme
    }

    companion object {
        val RagaLight = SwaraPalette(
            ink = Color(0xFF1A3034),
            teal = Color(0xFF0A6E6A),
            tealWash = Color(0xFFDCEFED),
            gold = Color(0xFFB07A12),
            goldWash = Color(0xFFF6E7C4),
            rose = Color(0xFFB03D5C),
            roseWash = Color(0xFFF8E0E7),
            paper = Color(0xFFF4EDE3),
            card = Color(0xFFFFF9F2),
            line = Color(0xFFDCCFBE),
            muted = Color(0xFF4A5C60),
            clay = Color(0xFFC44B3C),
            glow = Color(0x3326A69A),
            isDark = false,
        )

        val MidnightStage = SwaraPalette(
            ink = Color(0xFFE8E8F0),
            teal = Color(0xFF00E5FF),
            tealWash = Color(0xFF004F54),
            gold = Color(0xFFBB86FC),
            goldWash = Color(0xFF4A148C),
            rose = Color(0xFFFF80AB),
            roseWash = Color(0xFF3A1C2A),
            paper = Color(0xFF0A0A0F),
            card = Color(0xFF14141C),
            line = Color(0xFF3A3A4A),
            muted = Color(0xFFB0B0C0),
            clay = Color(0xFFCF6679),
            glow = Color(0x5500E5FF),
            isDark = true,
        )

        val VinylAmber = SwaraPalette(
            ink = Color(0xFFF6E8D4),
            teal = Color(0xFFD4893A),
            tealWash = Color(0xFF3A2816),
            gold = Color(0xFFF5D08A),
            goldWash = Color(0xFF403018),
            rose = Color(0xFFC96B4A),
            roseWash = Color(0xFF3A2218),
            paper = Color(0xFF16100B),
            card = Color(0xFF241A13),
            line = Color(0xFF3E2E22),
            muted = Color(0xFFB39A82),
            clay = Color(0xFFE07A6C),
            glow = Color(0x33D4893A),
            isDark = true,
        )

        val SaffronRiyaz = SwaraPalette(
            ink = Color(0xFFF8EFE2),
            teal = Color(0xFFF07828),
            tealWash = Color(0xFF3C1C10),
            gold = Color(0xFFFFD36A),
            goldWash = Color(0xFF3F2A0E),
            rose = Color(0xFFE85A4F),
            roseWash = Color(0xFF3A1614),
            paper = Color(0xFF160C08),
            card = Color(0xFF24140E),
            line = Color(0xFF4A2C1C),
            muted = Color(0xFFC4A882),
            clay = Color(0xFFE25A4A),
            glow = Color(0x33F07828),
            isDark = true,
        )

        val IndigoBooth = SwaraPalette(
            ink = Color(0xFFE8EAF6),
            teal = Color(0xFF8B9BFF),
            tealWash = Color(0xFF1C2240),
            gold = Color(0xFFE8D5A3),
            goldWash = Color(0xFF3A3220),
            rose = Color(0xFFC084FC),
            roseWash = Color(0xFF2C1A40),
            paper = Color(0xFF0C0E1A),
            card = Color(0xFF16182A),
            line = Color(0xFF2C3050),
            muted = Color(0xFF9AA3C4),
            clay = Color(0xFFE07A6C),
            glow = Color(0x338B9BFF),
            isDark = true,
        )

        fun preview(themeId: SwaraThemeId): SwaraPalette = when (themeId) {
            SwaraThemeId.RAGA -> RagaLight
            SwaraThemeId.MIDNIGHT -> MidnightStage
            SwaraThemeId.VINYL -> VinylAmber
            SwaraThemeId.SAFFRON -> SaffronRiyaz
            SwaraThemeId.INDIGO -> IndigoBooth
            SwaraThemeId.SYSTEM -> RagaLight
        }

        fun fromDynamic(scheme: ColorScheme, dark: Boolean) = SwaraPalette(
            ink = scheme.onBackground,
            teal = scheme.primary,
            tealWash = scheme.primaryContainer,
            gold = scheme.secondary,
            goldWash = scheme.secondaryContainer,
            rose = scheme.tertiary,
            roseWash = scheme.tertiaryContainer,
            paper = scheme.background,
            card = scheme.surface,
            line = scheme.outline,
            muted = scheme.onSurfaceVariant,
            clay = scheme.error,
            glow = scheme.primary.copy(alpha = 0.2f),
            isDark = dark,
        )
    }
}

val LocalSwaraPalette = staticCompositionLocalOf { SwaraPalette.RagaLight }
private var ActiveSwaraPalette: SwaraPalette = SwaraPalette.RagaLight

object SwaraColors {
    val Ink get() = ActiveSwaraPalette.ink
    val Teal get() = ActiveSwaraPalette.teal
    val TealWash get() = ActiveSwaraPalette.tealWash
    val Gold get() = ActiveSwaraPalette.gold
    val GoldWash get() = ActiveSwaraPalette.goldWash
    val Rose get() = ActiveSwaraPalette.rose
    val RoseWash get() = ActiveSwaraPalette.roseWash
    val Paper get() = ActiveSwaraPalette.paper
    val Card get() = ActiveSwaraPalette.card
    val Line get() = ActiveSwaraPalette.line
    val Muted get() = ActiveSwaraPalette.muted
    val Clay get() = ActiveSwaraPalette.clay
    val Glow get() = ActiveSwaraPalette.glow
    val Dark get() = ActiveSwaraPalette.isDark
    val OnTeal get() = onFill(ActiveSwaraPalette.teal)

    /**
     * Picks whichever of [darkInk] or [Color.White] yields the higher WCAG
     * contrast ratio against [fill], guaranteeing >= 4.25:1 on every color.
     */
    fun onFill(fill: Color, darkInk: Color = Color(0xFF0E1618)): Color {
        val fillLum = fill.luminance()
        val darkLum = darkInk.luminance()
        val contrastWithDark = (fillLum + 0.05f) / (darkLum + 0.05f)
        val contrastWithWhite = 1.05f / (fillLum + 0.05f)
        return if (contrastWithDark >= contrastWithWhite) darkInk else Color.White
    }
}

enum class SwaraMark {
    SING,
    BOOTH,
    EXPLORE,
    SONGS,
    PROFILE,
    TRENDING,
    MENTORS,
}

@Composable
fun SwaraLabTheme(
    themeId: SwaraThemeId = SwaraThemeId.RAGA,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val palette = remember(themeId, systemDark) {
        when (themeId) {
            SwaraThemeId.RAGA -> SwaraPalette.RagaLight
            SwaraThemeId.MIDNIGHT -> SwaraPalette.MidnightStage
            SwaraThemeId.VINYL -> SwaraPalette.VinylAmber
            SwaraThemeId.SAFFRON -> SwaraPalette.SaffronRiyaz
            SwaraThemeId.INDIGO -> SwaraPalette.IndigoBooth
            SwaraThemeId.SYSTEM -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val scheme = if (systemDark) {
                    dynamicDarkColorScheme(context)
                } else {
                    dynamicLightColorScheme(context)
                }
                SwaraPalette.fromDynamic(scheme, systemDark)
            } else if (systemDark) {
                SwaraPalette.MidnightStage
            } else {
                SwaraPalette.RagaLight
            }
        }
    }
    ActiveSwaraPalette = palette

    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        window.decorView.setBackgroundColor(palette.paper.toArgb())
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !palette.isDark
            isAppearanceLightNavigationBars = !palette.isDark
        }
    }

    val base = Typography()
    CompositionLocalProvider(
        LocalSwaraPalette provides palette,
        LocalContentColor provides palette.ink,
    ) {
    MaterialTheme(
        colorScheme = palette.colorScheme(),
        shapes = androidx.compose.material3.Shapes(
            extraSmall = RoundedCornerShape(10.dp),
            small = RoundedCornerShape(14.dp),
            medium = RoundedCornerShape(20.dp),
            large = RoundedCornerShape(24.dp),
            extraLarge = RoundedCornerShape(28.dp),
        ),
        typography = Typography(
            displayLarge = base.displayLarge.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 40.sp,
                letterSpacing = (-1).sp,
                lineHeight = 44.sp,
            ),
            displayMedium = base.displayMedium.copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = 40.sp,
                lineHeight = 48.sp,
                letterSpacing = (-0.8).sp,
            ),
            headlineLarge = base.headlineLarge.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 32.sp,
                letterSpacing = (-0.5).sp,
            ),
            headlineMedium = base.headlineMedium.copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = 26.sp,
            ),
            titleLarge = base.titleLarge.copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = 22.sp,
            ),
            titleMedium = base.titleMedium.copy(
                fontWeight = FontWeight.Medium,
                fontSize = 18.sp,
            ),
            bodyLarge = base.bodyLarge.copy(
                fontSize = 16.sp,
                lineHeight = 24.sp,
                letterSpacing = 0.15.sp,
            ),
            bodyMedium = base.bodyMedium.copy(
                fontSize = 14.sp,
                lineHeight = 20.sp,
            ),
            labelLarge = base.labelLarge.copy(
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
                letterSpacing = 0.1.sp,
            ),
        ),
        content = content,
    )
    }
}

@Composable
fun SwaraWordmark(modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "Swara",
            color = SwaraColors.Teal,
            style = MaterialTheme.typography.headlineLarge,
        )
        Surface(
            modifier = Modifier
                .padding(horizontal = 8.dp)
                .size(8.dp),
            shape = CircleShape,
            color = SwaraColors.Rose,
        ) {}
        Text(
            text = "Lab",
            color = SwaraColors.Gold,
            style = MaterialTheme.typography.headlineLarge,
        )
    }
}

@Composable
fun SwaraMarkIcon(
    mark: SwaraMark,
    selected: Boolean,
    modifier: Modifier = Modifier,
    selectedColor: Color = SwaraColors.Teal,
) {
    val color = if (selected) selectedColor else SwaraColors.Muted
    Canvas(modifier.size(28.dp)) {
        val stroke = 2.dp.toPx()
        when (mark) {
            SwaraMark.BOOTH -> {
                val cx = size.width / 2
                val cy = size.height / 2
                drawCircle(color, radius = 3.dp.toPx(), center = Offset(cx, cy))
                drawCircle(
                    color = color,
                    radius = 7.dp.toPx(),
                    center = Offset(cx, cy),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(stroke),
                )
                drawCircle(
                    color = color,
                    radius = 10.5.dp.toPx(),
                    center = Offset(cx, cy),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(stroke * 0.85f),
                )
            }
            SwaraMark.EXPLORE -> {
                val cx = size.width / 2
                val cy = size.height / 2
                drawCircle(
                    color = color,
                    radius = 9.dp.toPx(),
                    center = Offset(cx, cy),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(stroke),
                )
                drawLine(color, Offset(cx, 4.dp.toPx()), Offset(cx, size.height - 4.dp.toPx()), stroke, StrokeCap.Round)
                drawLine(color, Offset(4.dp.toPx(), cy), Offset(size.width - 4.dp.toPx(), cy), stroke, StrokeCap.Round)
            }
            SwaraMark.SING -> {
                val centerX = size.width / 2
                drawRoundRect(
                    color = color,
                    topLeft = Offset(centerX - 3.5.dp.toPx(), 3.dp.toPx()),
                    size = androidx.compose.ui.geometry.Size(7.dp.toPx(), 10.dp.toPx()),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.5.dp.toPx()),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(stroke),
                )
                drawArc(
                    color = color,
                    startAngle = 0f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(centerX - 6.dp.toPx(), 6.dp.toPx()),
                    size = androidx.compose.ui.geometry.Size(12.dp.toPx(), 11.dp.toPx()),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = StrokeCap.Round),
                )
                drawLine(color, Offset(centerX, 17.dp.toPx()), Offset(centerX, 21.dp.toPx()), stroke, StrokeCap.Round)
            }
            SwaraMark.SONGS -> {
                val left = 4.dp.toPx()
                val right = size.width - 4.dp.toPx()
                listOf(0.28f, 0.5f, 0.72f).forEach { fraction ->
                    val y = size.height * fraction
                    drawLine(color, Offset(left, y), Offset(right, y), stroke, StrokeCap.Round)
                }
            }
            SwaraMark.PROFILE -> {
                drawCircle(color, radius = 3.5.dp.toPx(), center = Offset(size.width / 2, 7.dp.toPx()))
                drawArc(
                    color = color,
                    startAngle = 200f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(4.dp.toPx(), 12.dp.toPx()),
                    size = androidx.compose.ui.geometry.Size(size.width - 8.dp.toPx(), 16.dp.toPx()),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = StrokeCap.Round),
                )
            }
            SwaraMark.TRENDING -> {
                // Rising equalizer bars: the trending mark.
                val baseY = size.height - 5.dp.toPx()
                val xs = listOf(7.dp.toPx(), 14.dp.toPx(), 21.dp.toPx())
                val heights = listOf(7.dp.toPx(), 12.dp.toPx(), 17.dp.toPx())
                xs.forEachIndexed { index, x ->
                    drawLine(
                        color = color,
                        start = Offset(x, baseY),
                        end = Offset(x, baseY - heights[index]),
                        strokeWidth = stroke * 1.25f,
                        cap = StrokeCap.Round,
                    )
                }
            }
            SwaraMark.MENTORS -> {
                // Mentor and student side by side.
                drawCircle(color, radius = 3.4.dp.toPx(), center = Offset(size.width * 0.34f, 8.5.dp.toPx()))
                drawArc(
                    color = color,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(size.width * 0.34f - 5.4.dp.toPx(), 13.dp.toPx()),
                    size = androidx.compose.ui.geometry.Size(10.8.dp.toPx(), 8.dp.toPx()),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = StrokeCap.Round),
                )
                drawCircle(color, radius = 2.7.dp.toPx(), center = Offset(size.width * 0.70f, 11.5.dp.toPx()))
                drawArc(
                    color = color,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(size.width * 0.70f - 4.2.dp.toPx(), 15.dp.toPx()),
                    size = androidx.compose.ui.geometry.Size(8.4.dp.toPx(), 6.dp.toPx()),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(stroke * 0.9f, cap = StrokeCap.Round),
                )
            }
        }
    }
}

@Composable
fun ChoiceCard(
    title: String,
    body: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    accent: Color = SwaraColors.Teal,
    accentWash: Color = SwaraColors.TealWash,
) {
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction)
    val view = LocalView.current
    Surface(
        onClick = {
            view.boothHaptic()
            onClick()
        },
        modifier = modifier.fillMaxWidth().graphicsLayer { scaleX = scale; scaleY = scale },
        shape = RoundedCornerShape(22.dp),
        color = if (selected) {
            accentWash.copy(alpha = 0.9f)
        } else if (SwaraColors.Dark) {
            Color.White.copy(alpha = 0.08f)
        } else {
            SwaraColors.Card.copy(alpha = 0.88f)
        },
        tonalElevation = if (selected) 3.dp else 1.dp,
        shadowElevation = if (selected) 6.dp else 2.dp,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) accent else SwaraColors.Line.copy(alpha = 0.7f)),
        interactionSource = interaction,
    ) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            Box(
                Modifier
                    .width(5.dp)
                    .fillMaxHeight()
                    .padding(vertical = 10.dp),
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(5.dp),
                    color = accent,
                    shape = RoundedCornerShape(topEnd = 6.dp, bottomEnd = 6.dp),
                ) {}
            }
            Column(Modifier.padding(start = 13.dp, end = 18.dp, top = 16.dp, bottom = 16.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = if (selected) accent else SwaraColors.Ink,
                )
                Spacer(Modifier.height(4.dp))
                Text(text = body, style = MaterialTheme.typography.bodyMedium, color = SwaraColors.Muted)
            }
        }
    }
}

@Composable
fun ThemePickCard(
    theme: SwaraThemeId,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val preview = SwaraPalette.preview(theme)
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = preview.card,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) preview.teal else preview.line),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                listOf(preview.paper, preview.teal, preview.gold, preview.rose).forEach { swatch ->
                    Box(
                        Modifier
                            .size(22.dp)
                            .border(1.dp, preview.line, CircleShape)
                            .background(swatch, CircleShape),
                    )
                }
            }
            Column(Modifier.padding(start = 16.dp).weight(1f)) {
                Text(
                    text = theme.label,
                    style = MaterialTheme.typography.titleLarge,
                    color = preview.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = theme.body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = preview.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

enum class BoothRoom {
    HOME,
    SONGS,
    STAGE,
    MIX,
    PROFILE,
}

@Composable
fun ThemeSwatchGrid(
    selected: SwaraThemeId,
    onSelect: (SwaraThemeId) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SwaraThemeId.entries.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { theme ->
                    ThemeSwatchCell(
                        theme = theme,
                        selected = theme == selected,
                        onClick = { onSelect(theme) },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(3 - row.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ThemeSwatchCell(
    theme: SwaraThemeId,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val preview = SwaraPalette.preview(theme)
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = preview.card,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) preview.teal else preview.line),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy((-5).dp)) {
                listOf(preview.paper, preview.teal, preview.gold, preview.rose).forEach { swatch ->
                    Box(
                        Modifier
                            .size(16.dp)
                            .border(1.dp, preview.line, CircleShape)
                            .background(swatch, CircleShape),
                    )
                }
            }
            Text(
                text = theme.label,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = preview.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

@Composable
fun CompactChoiceCard(
    title: String,
    body: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = SwaraColors.Teal,
    @Suppress("UNUSED_PARAMETER") accentWash: Color = SwaraColors.TealWash,
) {
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction)
    val view = LocalView.current
    Surface(
        onClick = {
            view.boothHaptic()
            onClick()
        },
        modifier = modifier.graphicsLayer { scaleX = scale; scaleY = scale },
        shape = RoundedCornerShape(20.dp),
        color = if (SwaraColors.Dark) Color.White.copy(alpha = 0.08f) else SwaraColors.Card.copy(alpha = 0.88f),
        tonalElevation = 1.dp,
        shadowElevation = 3.dp,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
        interactionSource = interaction,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 14.dp)) {
            Box(
                Modifier
                    .width(22.dp)
                    .height(3.dp)
                    .background(accent, RoundedCornerShape(4.dp)),
            )
            Spacer(Modifier.height(8.dp))
            Text(text = title, style = MaterialTheme.typography.titleMedium, color = accent)
            Spacer(Modifier.height(4.dp))
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = SwaraColors.Muted,
                // Room for large system font sizes without cutting a sentence mid-word.
                maxLines = 5,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

fun Modifier.studioAtmosphere(
    room: BoothRoom = BoothRoom.HOME,
    dim: Boolean = false,
): Modifier = composed {
    val paper = SwaraColors.Paper
    val tealWash = SwaraColors.TealWash
    val goldWash = SwaraColors.GoldWash
    val glow = SwaraColors.Glow
    val roseWash = SwaraColors.RoseWash
    val resources = LocalResources.current
    val mark = remember { ImageBitmap.imageResource(resources, R.drawable.swaralab_mark) }
    val infinite = rememberInfiniteTransition(label = "booth-air")
    val drift by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(18_000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "booth-drift",
    )
    drawBehind {
        drawRect(paper)
        val wash = when (room) {
            BoothRoom.HOME -> Brush.verticalGradient(
                0f to tealWash.copy(alpha = 0.88f),
                0.28f to goldWash.copy(alpha = 0.42f),
                0.58f to paper,
                1f to paper,
            )
            BoothRoom.SONGS -> Brush.verticalGradient(
                0f to goldWash.copy(alpha = 0.78f),
                0.36f to paper,
                1f to paper,
            )
            BoothRoom.STAGE -> Brush.verticalGradient(
                0f to tealWash.copy(alpha = if (dim) 0.35f else 0.55f),
                0.22f to paper,
                1f to paper,
            )
            BoothRoom.MIX -> Brush.verticalGradient(
                0f to tealWash.copy(alpha = 0.72f),
                0.2f to roseWash.copy(alpha = 0.12f),
                0.55f to paper,
                1f to paper,
            )
            BoothRoom.PROFILE -> Brush.verticalGradient(
                0f to roseWash.copy(alpha = 0.7f),
                0.34f to goldWash.copy(alpha = 0.28f),
                1f to paper,
            )
        }
        drawRect(brush = wash)
        val glowAlpha = if (dim) 0.18f else 1f
        drawCircle(
            color = glow.copy(alpha = glow.alpha * glowAlpha),
            radius = size.minDimension * if (room == BoothRoom.STAGE) 0.48f else 0.62f,
            center = Offset(size.width * (0.90f + drift * 0.06f), size.height * (-0.04f + drift * 0.05f)),
        )
        if (room != BoothRoom.MIX) {
            drawCircle(
                color = roseWash.copy(alpha = if (dim) 0.12f else 0.35f),
                radius = size.minDimension * 0.34f,
                center = Offset(size.width * (0.06f + drift * 0.05f), size.height * (0.16f + drift * 0.04f)),
            )
        }
        if (dim) {
            drawRect(Color(0x99000000))
        }
        val markAlpha = when {
            dim -> 0.10f
            room == BoothRoom.HOME -> 0.22f
            room == BoothRoom.STAGE -> 0.14f
            else -> 0.16f
        }
        val destW = (size.minDimension * if (room == BoothRoom.HOME) 0.58f else 0.46f)
            .toInt()
            .coerceAtLeast(1)
        val destH = (destW * (mark.height.toFloat() / mark.width.toFloat()))
            .toInt()
            .coerceAtLeast(1)
        val pad = 12.dp.toPx()
        val x = (size.width - destW - pad).toInt().coerceAtLeast(0)
        val y = (size.height - destH - 56.dp.toPx()).toInt().coerceAtLeast((size.height * 0.42f).toInt())
        drawImage(
            image = mark,
            dstOffset = IntOffset(x, y),
            dstSize = IntSize(destW, destH),
            alpha = markAlpha,
        )
    }
}

@Composable
fun PageHero(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    accent: Color = SwaraColors.Teal,
) {
    GlassCard(modifier = modifier.fillMaxWidth()) {
        Column {
            Box(
                Modifier
                    .padding(bottom = 10.dp)
                    .width(36.dp)
                    .height(4.dp)
                    .background(accent, RoundedCornerShape(4.dp)),
            )
            Text(text = title, style = MaterialTheme.typography.headlineLarge, color = SwaraColors.Ink)
            Spacer(Modifier.height(6.dp))
            Text(text = body, style = MaterialTheme.typography.bodyLarge, color = SwaraColors.Muted)
        }
    }
}
