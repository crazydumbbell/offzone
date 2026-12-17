package com.exchip.offzone

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri

internal val LocalMotion = staticCompositionLocalOf { true }

@Immutable
internal data class OffzonePalette(
    val canvas: Color,
    val accent: Color,
    val onAccent: Color,
    val ink: Color,
    val inkMuted: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val surfaceAttention: Color,
    val warning: Color,
    val pineLine: Color,
    val pineHairline: Color,
    val focusSanctuary: Color,
    val onFocusSanctuary: Color,
    val isDark: Boolean,
)

internal val LightOffzonePalette = OffzonePalette(
    canvas = Color(0xFFF7F0C7),          // Butter
    accent = Color(0xFF3D5B3F),          // Pine
    onAccent = Color(0xFFFAF7E8),        // Warm Ivory
    ink = Color(0xFF1F2A22),
    inkMuted = Color(0xFF525B54),        // 5.6:1+ contrast on Butter/Ivory
    surface = Color(0xFFFAF7E8),         // Warm Ivory
    surfaceElevated = Color(0xFFE8EEDD), // Mint
    surfaceAttention = Color(0xFFEFE5AB),// Soft Butter
    warning = Color(0xFF735324),         // 5.7:1+ contrast (fixed from #896839)
    pineLine = Color(0xFF3D5B3F).copy(alpha = 0.28f),
    pineHairline = Color(0xFF3D5B3F).copy(alpha = 0.14f),
    focusSanctuary = Color(0xFF2F4A32),  // Deep Pine
    onFocusSanctuary = Color(0xFFFAF7E8),
    isDark = false,
)

internal val DarkOffzonePalette = OffzonePalette(
    canvas = Color(0xFF111713),          // Deep Moss
    accent = Color(0xFF9BC29E),          // Soft Sage
    onAccent = Color(0xFF101A12),
    ink = Color(0xFFF2EFE4),
    inkMuted = Color(0xFFA3AFA5),
    surface = Color(0xFF1A231D),         // Pine Charcoal
    surfaceElevated = Color(0xFF233227), // Muted Pine
    surfaceAttention = Color(0xFF252B1E),// Muted Moss Amber (harmonizes with Night Sanctuary)
    warning = Color(0xFFE2B56D),         // 8.0:1+ on Deep Moss
    pineLine = Color(0xFF9BC29E).copy(alpha = 0.34f),
    pineHairline = Color(0xFF9BC29E).copy(alpha = 0.18f),
    focusSanctuary = Color(0xFF1F3322),  // Sanctuary Pine
    onFocusSanctuary = Color(0xFFF2EFE4),
    isDark = true,
)

internal val LocalOffzonePalette = staticCompositionLocalOf { LightOffzonePalette }

internal val Butter: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.canvas
internal val Pine: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.accent
internal val OnPine: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.onAccent
internal val Ink: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.ink
internal val InkMuted: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.inkMuted
internal val WarmIvory: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.surface
internal val Mint: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.surfaceElevated
internal val SoftButter: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.surfaceAttention
internal val Warning: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.warning
internal val PineLine: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.pineLine
internal val PineHairline: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.pineHairline
internal val FocusSanctuary: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.focusSanctuary
internal val OnFocusSanctuary: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.onFocusSanctuary

/** Multi-weight system sans hierarchy (Roboto / Noto Sans CJK) with tabular hero timer figures. */
internal val OffzoneFontFamily: FontFamily = FontFamily.SansSerif

internal val HeroTimerTextStyle: TextStyle = TextStyle(
    fontFamily = OffzoneFontFamily,
    fontWeight = FontWeight.Bold,
    fontSize = 44.sp,
    lineHeight = 48.sp,
    letterSpacing = (-0.88).sp,
    fontFeatureSettings = "tnum",
)

internal fun offzoneTypography(family: FontFamily = OffzoneFontFamily): Typography = Typography().let { base ->
    base.copy(
        displayLarge = base.displayLarge.copy(fontFamily = family, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp, lineBreak = LineBreak.Heading),
        displayMedium = base.displayMedium.copy(fontFamily = family, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp, lineBreak = LineBreak.Heading),
        displaySmall = base.displaySmall.copy(fontFamily = family, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp, lineBreak = LineBreak.Heading),
        headlineLarge = base.headlineLarge.copy(fontFamily = family, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.6).sp, lineBreak = LineBreak.Heading),
        headlineMedium = base.headlineMedium.copy(fontFamily = family, fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 32.sp, letterSpacing = (-0.4).sp, lineBreak = LineBreak.Heading),
        headlineSmall = base.headlineSmall.copy(fontFamily = family, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-0.25).sp, lineBreak = LineBreak.Heading),
        titleLarge = base.titleLarge.copy(fontFamily = family, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = (-0.3).sp, lineBreak = LineBreak.Heading),
        titleMedium = base.titleMedium.copy(fontFamily = family, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 23.sp, lineBreak = LineBreak.Heading),
        titleSmall = base.titleSmall.copy(fontFamily = family, fontWeight = FontWeight.SemiBold, lineBreak = LineBreak.Heading),
        bodyLarge = base.bodyLarge.copy(fontFamily = family, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 23.sp, lineBreak = LineBreak.Paragraph),
        bodyMedium = base.bodyMedium.copy(fontFamily = family, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 21.sp, lineBreak = LineBreak.Paragraph),
        bodySmall = base.bodySmall.copy(fontFamily = family, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp, lineBreak = LineBreak.Paragraph),
        labelLarge = base.labelLarge.copy(fontFamily = family, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp),
        labelMedium = base.labelMedium.copy(fontFamily = family, fontWeight = FontWeight.Medium),
        labelSmall = base.labelSmall.copy(fontFamily = family, fontWeight = FontWeight.Medium),
    )
}

internal val OffzoneTypography: Typography = offzoneTypography()

// Every Material default that would otherwise show purple or grey is mapped to the palette here.
internal val OffzoneColors = lightColorScheme(
    primary = LightOffzonePalette.accent,
    onPrimary = LightOffzonePalette.onAccent,
    secondaryContainer = LightOffzonePalette.surfaceElevated,
    onSecondaryContainer = LightOffzonePalette.ink,
    background = LightOffzonePalette.canvas,
    onBackground = LightOffzonePalette.ink,
    surface = LightOffzonePalette.canvas,
    onSurface = LightOffzonePalette.ink,
    onSurfaceVariant = LightOffzonePalette.inkMuted,
    surfaceContainerLowest = LightOffzonePalette.surface,
    surfaceContainerLow = LightOffzonePalette.surface,
    surfaceContainer = LightOffzonePalette.surface,
    surfaceContainerHigh = LightOffzonePalette.surface,
    surfaceContainerHighest = LightOffzonePalette.surface,
    outline = LightOffzonePalette.inkMuted,
    outlineVariant = LightOffzonePalette.pineHairline,
    error = LightOffzonePalette.warning,
    onError = LightOffzonePalette.onAccent,
    scrim = LightOffzonePalette.ink.copy(alpha = 0.55f),
)

internal val OffzoneDarkColors = darkColorScheme(
    primary = DarkOffzonePalette.accent,
    onPrimary = DarkOffzonePalette.onAccent,
    secondaryContainer = DarkOffzonePalette.surfaceElevated,
    onSecondaryContainer = DarkOffzonePalette.ink,
    background = DarkOffzonePalette.canvas,
    onBackground = DarkOffzonePalette.ink,
    surface = DarkOffzonePalette.canvas,
    onSurface = DarkOffzonePalette.ink,
    onSurfaceVariant = DarkOffzonePalette.inkMuted,
    surfaceContainerLowest = DarkOffzonePalette.surface,
    surfaceContainerLow = DarkOffzonePalette.surface,
    surfaceContainer = DarkOffzonePalette.surface,
    surfaceContainerHigh = DarkOffzonePalette.surface,
    surfaceContainerHighest = DarkOffzonePalette.surface,
    outline = DarkOffzonePalette.inkMuted,
    outlineVariant = DarkOffzonePalette.pineHairline,
    error = DarkOffzonePalette.warning,
    onError = DarkOffzonePalette.onAccent,
    scrim = Color.Black.copy(alpha = 0.65f),
)

// small = chips, extraSmall = text fields (rows, radius 16); extraLarge = dialogs (radius 24).
internal val OffzoneShapes = Shapes(
    extraSmall = RoundedCornerShape(16.dp),
    small = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
internal fun OffzoneTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val palette = if (darkTheme) DarkOffzonePalette else LightOffzonePalette
    val colorScheme = if (darkTheme) OffzoneDarkColors else OffzoneColors
    CompositionLocalProvider(LocalOffzonePalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = OffzoneTypography,
            shapes = OffzoneShapes,
            content = content,
        )
    }
}

@Composable
internal fun StepProgress(progress: Float, modifier: Modifier = Modifier) =
    LinearProgressIndicator(
        progress = { progress },
        modifier = modifier.fillMaxWidth(),
        color = Pine,
        trackColor = PineHairline,
        gapSize = 0.dp,
        drawStopIndicator = {},
    )

@Composable
internal fun PrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberTactileScale(interaction, enabled)
    val haptic = LocalHapticFeedback.current
    Button(
        onClick = {
            haptic.confirm()
            onClick()
        },
        modifier = modifier.heightIn(min = 56.dp).tactilePress(scale),
        enabled = enabled,
        interactionSource = interaction,
        content = content,
    )
}

@Composable
internal fun SecondaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberTactileScale(interaction, enabled)
    val haptic = LocalHapticFeedback.current
    OutlinedButton(
        onClick = {
            haptic.segmentTick()
            onClick()
        },
        modifier = modifier.heightIn(min = 56.dp).tactilePress(scale),
        enabled = enabled,
        interactionSource = interaction,
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = WarmIvory,
            contentColor = Ink,
            disabledContainerColor = WarmIvory.copy(alpha = 0.5f),
        ),
        border = BorderStroke(1.dp, if (enabled) PineLine else Ink.copy(alpha = 0.10f)),
        content = content,
    )
}

@Composable
internal fun OffzoneChip(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberTactileScale(interaction, enabled)
    val haptic = LocalHapticFeedback.current
    FilterChip(
        selected = selected,
        onClick = {
            haptic.segmentTick()
            onClick()
        },
        label = label,
        modifier = modifier.heightIn(min = 48.dp).tactilePress(scale),
        enabled = enabled,
        interactionSource = interaction,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = WarmIvory,
            labelColor = Ink,
            selectedContainerColor = Pine,
            selectedLabelColor = OnPine,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = enabled,
            selected = selected,
            borderColor = PineLine,
            selectedBorderColor = Pine,
            selectedBorderWidth = 1.5.dp,
        ),
    )
}

internal object OffzoneIcons {
    private fun strokeIcon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(block).build()

    val Focus: ImageVector by lazy {
        strokeIcon("Focus") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3f)
                arcToRelative(9f, 9f, 0f, true, true, 0f, 18f)
                arcToRelative(9f, 9f, 0f, true, true, 0f, -18f)
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 9f)
                arcToRelative(3f, 3f, 0f, true, true, 0f, 6f)
                arcToRelative(3f, 3f, 0f, true, true, 0f, -6f)
            }
        }
    }

    val Rules: ImageVector by lazy {
        strokeIcon("Rules") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 6f)
                lineTo(13f, 6f)
                moveTo(17f, 6f)
                lineTo(20f, 6f)
                moveTo(15f, 4f)
                lineTo(15f, 8f)
                moveTo(4f, 12f)
                lineTo(7f, 12f)
                moveTo(11f, 12f)
                lineTo(20f, 12f)
                moveTo(9f, 10f)
                lineTo(9f, 14f)
                moveTo(4f, 18f)
                lineTo(13f, 18f)
                moveTo(17f, 18f)
                lineTo(20f, 18f)
                moveTo(15f, 16f)
                lineTo(15f, 20f)
            }
        }
    }

    val Insights: ImageVector by lazy {
        strokeIcon("Insights") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5f, 20f)
                lineTo(5f, 14f)
                moveTo(12f, 20f)
                lineTo(12f, 5f)
                moveTo(19f, 20f)
                lineTo(19f, 10f)
            }
        }
    }

    val Schedule: ImageVector by lazy {
        strokeIcon("Schedule") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3f)
                arcToRelative(9f, 9f, 0f, true, true, 0f, 18f)
                arcToRelative(9f, 9f, 0f, true, true, 0f, -18f)
                moveTo(12f, 7f)
                lineTo(12f, 12f)
                lineTo(15.5f, 14f)
            }
        }
    }

    val DailyLimit: ImageVector by lazy {
        strokeIcon("DailyLimit") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(7f, 4f)
                lineTo(17f, 4f)
                moveTo(7f, 20f)
                lineTo(17f, 20f)
                moveTo(8f, 4f)
                lineTo(8f, 7.5f)
                lineTo(12f, 12f)
                lineTo(16f, 7.5f)
                lineTo(16f, 4f)
                moveTo(8f, 20f)
                lineTo(8f, 16.5f)
                lineTo(12f, 12f)
                lineTo(16f, 16.5f)
                lineTo(16f, 20f)
            }
        }
    }

    val Place: ImageVector by lazy {
        strokeIcon("Place") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 21f)
                reflectiveCurveTo(6f, 14.5f, 6f, 10f)
                arcToRelative(6f, 6f, 0f, true, true, 12f, 0f)
                curveToRelative(0f, 4.5f, -6f, 11f, -6f, 11f)
                close()
                moveTo(12f, 8f)
                arcToRelative(2f, 2f, 0f, true, true, 0f, 4f)
                arcToRelative(2f, 2f, 0f, true, true, 0f, -4f)
            }
        }
    }

    val Lock: ImageVector by lazy {
        strokeIcon("Lock") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 11f)
                lineTo(18f, 11f)
                lineTo(18f, 20f)
                lineTo(6f, 20f)
                close()
                moveTo(8f, 11f)
                lineTo(8f, 7f)
                arcToRelative(4f, 4f, 0f, true, true, 8f, 0f)
                lineTo(16f, 11f)
            }
        }
    }

    val Minus: ImageVector by lazy {
        strokeIcon("Minus") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(5f, 12f)
                lineTo(19f, 12f)
            }
        }
    }

    val OpenCount: ImageVector by lazy {
        strokeIcon("OpenCount") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5f, 8f)
                lineTo(19f, 8f)
                moveTo(5f, 16f)
                lineTo(19f, 16f)
                moveTo(9.5f, 4f)
                lineTo(7.5f, 20f)
                moveTo(16.5f, 4f)
                lineTo(14.5f, 20f)
            }
        }
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

internal fun Context.openExternalUrl(url: String) {
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
}
