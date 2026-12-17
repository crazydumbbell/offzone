package com.exchip.offzone

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OffzoneTypographyTest {
    @Test
    fun usesMultiWeightSystemSansHierarchyAndTabularTimer() {
        val typography = offzoneTypography()
        val styles = listOf(
            typography.displayLarge, typography.displayMedium, typography.displaySmall,
            typography.headlineLarge, typography.headlineMedium, typography.headlineSmall,
            typography.titleLarge, typography.titleMedium, typography.titleSmall,
            typography.bodyLarge, typography.bodyMedium, typography.bodySmall,
            typography.labelLarge, typography.labelMedium, typography.labelSmall,
        )
        assertTrue(styles.all { it.fontFamily == FontFamily.SansSerif })
        // True 4-tier weight hierarchy: Bold > SemiBold > Medium > Normal.
        assertEquals(FontWeight.Bold, typography.headlineLarge.fontWeight)
        assertEquals(FontWeight.SemiBold, typography.titleLarge.fontWeight)
        assertEquals(FontWeight.Medium, typography.bodySmall.fontWeight)
        assertEquals(FontWeight.Normal, typography.bodyLarge.fontWeight)
        assertTrue(typography.headlineLarge.fontWeight!!.weight > typography.titleLarge.fontWeight!!.weight)
        assertTrue(typography.titleLarge.fontWeight!!.weight > typography.bodySmall.fontWeight!!.weight)
        assertTrue(typography.bodySmall.fontWeight!!.weight > typography.bodyLarge.fontWeight!!.weight)
        assertTrue(typography.titleMedium.fontSize > typography.bodyLarge.fontSize)

        // Hero timer uses bold tabular numerals so seconds never jitter horizontally.
        assertEquals(FontFamily.SansSerif, HeroTimerTextStyle.fontFamily)
        assertEquals(FontWeight.Bold, HeroTimerTextStyle.fontWeight)
        assertEquals("tnum", HeroTimerTextStyle.fontFeatureSettings)
    }

    @Test
    fun definesHighContrastLightAndNightSanctuaryPalettes() {
        assertEquals(Color(0xFF735324), LightOffzonePalette.warning)
        assertEquals(Color(0xFF525B54), LightOffzonePalette.inkMuted)
        assertEquals(Color(0xFF111713), DarkOffzonePalette.canvas)
        assertEquals(Color(0xFF1A231D), DarkOffzonePalette.surface)
        assertEquals(Color(0xFF9BC29E), DarkOffzonePalette.accent)
        assertEquals(Color(0xFFF2EFE4), DarkOffzonePalette.ink)
        assertEquals(Color(0xFFE2B56D), DarkOffzonePalette.warning)
        assertTrue(DarkOffzonePalette.isDark)
    }
}
