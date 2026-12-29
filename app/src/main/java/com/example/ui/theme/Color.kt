package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// Core Modern Bright Pop Palette
val PopBackground = Color(0xFFF7F8FC)
val PopSurface = Color(0xFFFFFFFF)
val PopSurfaceVariant = Color(0xFFEEF1F8)
val PopOutline = Color(0xFFDDE2EE)
val PopInkPrimary = Color(0xFF141726)
val PopInkSecondary = Color(0xFF5B627A)

val PopCoral = Color(0xFFFF4D6D)
val PopCoralContainer = Color(0xFFFFE5EA)
val PopCoralDark = Color(0xFFB81D3D)

val PopBlue = Color(0xFF3A86FF)
val PopBlueContainer = Color(0xFFE3EEFF)
val PopBlueDark = Color(0xFF1554C0)

val PopEmerald = Color(0xFF10B981)
val PopEmeraldContainer = Color(0xFFDDF7EC)

val PopGold = Color(0xFFF59E0B)
val PopGoldContainer = Color(0xFFFFF3D6)

// Decade Era Colors (Colorful Era Cards)
val Era1940s = Color(0xFFE06D53) // 1939-1949 Terracotta
val Era1950s = Color(0xFF00B894) // 1950s Mint Turquoise
val Era1960s = Color(0xFFF59E0B) // 1960s Marigold Sun
val Era1970s = Color(0xFFF97316) // 1970s Tangerine Groove
val Era1980s = Color(0xFFEC4899) // 1980s Electric Magenta
val Era1990s = Color(0xFF6366F1) // 1990s Royal Indigo
val Era2000s = Color(0xFF0EA5E9) // 2000s Sky Cyan
val Era2010s = Color(0xFF10B981) // 2010s Vivid Emerald
val Era2020s = Color(0xFF8B5CF6) // 2020-2026 Radiant Violet

fun eraColorForYear(year: Int): Color = when {
    year < 1950 -> Era1940s
    year < 1960 -> Era1950s
    year < 1970 -> Era1960s
    year < 1980 -> Era1970s
    year < 1990 -> Era1980s
    year < 2000 -> Era1990s
    year < 2010 -> Era2000s
    year < 2020 -> Era2010s
    else -> Era2020s
}

fun eraHexForYear(year: Int): String = when {
    year < 1950 -> "#E06D53"
    year < 1960 -> "#00B894"
    year < 1970 -> "#F59E0B"
    year < 1980 -> "#F97316"
    year < 1990 -> "#EC4899"
    year < 2000 -> "#6366F1"
    year < 2010 -> "#0EA5E9"
    year < 2020 -> "#10B981"
    else -> "#8B5CF6"
}

fun eraLabelForYear(year: Int): String = when {
    year < 1950 -> "30er/40er"
    year < 1960 -> "50er"
    year < 1970 -> "60er"
    year < 1980 -> "70er"
    year < 1990 -> "80er"
    year < 2000 -> "90er"
    year < 2010 -> "2000er"
    year < 2020 -> "2010er"
    else -> "2020er"
}
