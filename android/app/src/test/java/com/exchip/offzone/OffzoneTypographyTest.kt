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
        assertEquals(Color(0xFFF6F7F8), LightOffzonePalette.canvas)
        assertEquals(Color(0xFFFFFFFF), LightOffzonePalette.surface)
        assertEquals(Color(0xFF10B981), LightOffzonePalette.accent)
        assertEquals(Color(0xFF059669), LightOffzonePalette.accentLip)
        assertEquals(Color(0xFF111315), LightOffzonePalette.ink)
        assertEquals(Color(0xFF667085), LightOffzonePalette.inkMuted)
        assertEquals(Color(0xFFD97706), LightOffzonePalette.warning)
        assertEquals(Color(0xFFE11D48), LightOffzonePalette.danger)

        assertEquals(Color(0xFF101214), DarkOffzonePalette.canvas)
        assertEquals(Color(0xFF181B20), DarkOffzonePalette.surface)
        assertEquals(Color(0xFF10B981), DarkOffzonePalette.accent)
        assertEquals(Color(0xFF047857), DarkOffzonePalette.accentLip)
        assertEquals(Color(0xFFF4F5F7), DarkOffzonePalette.ink)
        assertEquals(Color(0xFF98A0AC), DarkOffzonePalette.inkMuted)
        assertEquals(Color(0xFFF59E0B), DarkOffzonePalette.warning)
        assertEquals(Color(0xFFF43F5E), DarkOffzonePalette.danger)
        assertTrue(DarkOffzonePalette.isDark)
    }
}
