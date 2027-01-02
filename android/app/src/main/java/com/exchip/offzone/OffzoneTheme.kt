package com.exchip.offzone

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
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
    val accentLip: Color,
    val accentSoft: Color,
    val accentInk: Color,
    val onAccent: Color,
    val ink: Color,
    val inkMuted: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val surfaceAttention: Color,
    val warning: Color,
    val danger: Color,
    val dangerSoft: Color,
    val pineLine: Color,
    val pineHairline: Color,
    val focusSanctuary: Color,
    val onFocusSanctuary: Color,
    val isDark: Boolean,
)

internal val LightOffzonePalette = OffzonePalette(
    canvas = Color(0xFFF6F7F8),          // Pure studio paper
    accent = Color(0xFF10B981),          // Offzone Emerald
    accentLip = Color(0xFF059669),       // Tactile emerald 3D lip
    accentSoft = Color(0xFFECFDF5),      // Soft emerald tint
    accentInk = Color(0xFF047857),       // High-contrast emerald text
    onAccent = Color(0xFFFFFFFF),
    ink = Color(0xFF111315),
    inkMuted = Color(0xFF667085),
    surface = Color(0xFFFFFFFF),         // Pure white crisp cards
    surfaceElevated = Color(0xFFECEFF2),
    surfaceAttention = Color(0xFFFFFBEB),// Warm warning soft
    warning = Color(0xFFD97706),
    danger = Color(0xFFE11D48),
    dangerSoft = Color(0xFFFFF1F2),
    pineLine = Color(0xFFCDD3DC),        // 1.5dp crisp structural border
    pineHairline = Color(0xFFE4E7EC),
    focusSanctuary = Color(0xFF111315),
    onFocusSanctuary = Color(0xFFFFFFFF),
    isDark = false,
)

internal val DarkOffzonePalette = OffzonePalette(
    canvas = Color(0xFF101214),          // Studio slate dark
    accent = Color(0xFF10B981),          // Offzone Emerald
    accentLip = Color(0xFF047857),       // Tactile emerald 3D lip
    accentSoft = Color(0xFF0D2920),      // Deep emerald tint
    accentInk = Color(0xFF34D399),       // Bright emerald text
    onAccent = Color(0xFFFFFFFF),
    ink = Color(0xFFF4F5F7),
    inkMuted = Color(0xFF98A0AC),
    surface = Color(0xFF181B20),
    surfaceElevated = Color(0xFF23272F),
    surfaceAttention = Color(0xFF2A2112),
    warning = Color(0xFFF59E0B),
    danger = Color(0xFFF43F5E),
    dangerSoft = Color(0xFF2C141B),
    pineLine = Color(0xFF39404C),
    pineHairline = Color(0xFF282D36),
    focusSanctuary = Color(0xFF161A20),
    onFocusSanctuary = Color(0xFFF4F5F7),
    isDark = true,
)

internal val LocalOffzonePalette = staticCompositionLocalOf { LightOffzonePalette }

// Existing token names mapped directly to the Swiss Studio Minimal palette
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

// 4.0 Swiss Studio Minimal semantic tokens
internal val Danger: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.danger
internal val DangerSoft: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.dangerSoft
internal val AccentLip: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.accentLip
internal val AccentSoft: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.accentSoft
internal val AccentInk: Color @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.accentInk
internal val IsDarkTheme: Boolean @Composable @ReadOnlyComposable get() = LocalOffzonePalette.current.isDark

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
    outline = LightOffzonePalette.pineLine,
    outlineVariant = LightOffzonePalette.pineHairline,
    error = LightOffzonePalette.danger,
    onError = Color.White,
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
    outline = DarkOffzonePalette.pineLine,
    outlineVariant = DarkOffzonePalette.pineHairline,
    error = DarkOffzonePalette.danger,
    onError = Color.White,
    scrim = Color.Black.copy(alpha = 0.65f),
)

// small = chips, extraSmall = text fields (rows, radius 16); extraLarge = dialogs (radius 24).
internal val OffzoneShapes = Shapes(
    extraSmall = RoundedCornerShape(16.dp),
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(20.dp),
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

/**
 * Tactile 3D-press button with a solid 4dp darker depth lip beneath a 16dp rounded face.
 * Pressing sinks the face +3dp down into the lip with haptic feedback.
 */
@Composable
internal fun Tactile3DButton(
    onClick: () -> Unit,
    faceColor: Color,
    lipColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    borderColor: Color? = null,
    isPrimaryHaptic: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val motion = LocalMotion.current
    val haptic = LocalHapticFeedback.current
    val pressFraction by animateFloatAsState(
        targetValue = if (enabled && pressed) 1f else 0f,
        animationSpec = if (motion) OffzoneMotion.tactilePressSpring else snap(),
        label = "tactile-3d-press",
    )
    val shape = RoundedCornerShape(16.dp)
    val disabledFace = Mint
    val disabledLip = PineHairline
    val disabledInk = InkMuted.copy(alpha = 0.6f)
    val resolvedFace = if (enabled) faceColor else disabledFace
    val resolvedLip = if (enabled) lipColor else disabledLip
    val resolvedContent = if (enabled) contentColor else disabledInk
    val resolvedBorder = if (enabled) borderColor else PineHairline

    Box(
        modifier = modifier
            .heightIn(min = 52.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    if (isPrimaryHaptic) haptic.confirm() else haptic.segmentTick()
                    onClick()
                },
            )
            .drawBehind {
                val lipPx = 4.dp.toPx()
                val corner = CornerRadius(16.dp.toPx(), 16.dp.toPx())
                drawRoundRect(
                    color = resolvedLip,
                    topLeft = Offset(0f, lipPx),
                    size = Size(size.width, (size.height - lipPx).coerceAtLeast(0f)),
                    cornerRadius = corner,
                )
            }
            .padding(bottom = 4.dp),
        propagateMinConstraints = true,
    ) {
        Row(
            modifier = Modifier
                .graphicsLayer {
                    translationY = 3.dp.toPx() * pressFraction
                }
                .clip(shape)
                .background(resolvedFace, shape)
                .then(
                    if (resolvedBorder != null) Modifier.border(BorderStroke(1.5.dp, resolvedBorder), shape)
                    else Modifier,
                )
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompositionLocalProvider(LocalContentColor provides resolvedContent) {
                ProvideTextStyle(
                    MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                ) {
                    content()
                }
            }
        }
    }
}

@Composable
internal fun PrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = Pine,
    lipColor: Color = AccentLip,
    contentColor: Color = OnPine,
    content: @Composable RowScope.() -> Unit,
) {
    Tactile3DButton(
        onClick = onClick,
        faceColor = containerColor,
        lipColor = lipColor,
        contentColor = contentColor,
        modifier = modifier,
        enabled = enabled,
        borderColor = null,
        isPrimaryHaptic = true,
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
    val palette = LocalOffzonePalette.current
    Tactile3DButton(
        onClick = onClick,
        faceColor = palette.surface,
        lipColor = if (palette.isDark) Color(0xFF282D36) else palette.pineLine,
        contentColor = palette.ink,
        modifier = modifier,
        enabled = enabled,
        borderColor = palette.pineLine,
        isPrimaryHaptic = false,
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
