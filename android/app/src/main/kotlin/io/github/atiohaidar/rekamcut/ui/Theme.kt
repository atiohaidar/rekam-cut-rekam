package io.github.atiohaidar.rekamcut.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.atiohaidar.rekamcut.R

/** Nilainya sama dengan `src/app.css` di versi web. */
class Palette(
    val bg: Color, val surface: Color, val bg2: Color, val border: Color,
    val text: Color, val body: Color, val muted: Color, val dark: Color, val onDark: Color,
    val recDot: Color, val danger: Color,
) {
    val wave = Color(0xFF8D8D84)
    val rec = Color(0xFF9E4A3B)
    val recBg = Color(0xFFF3DFDA)
    val recInk = Color(0xFF7A3527)
    val warnBg = Color(0xFFF3E9CF)
    val warnInk = Color(0xFF6B4F17)
}

private val Light = Palette(
    Color(0xFFF4F4F0), Color(0xFFFCFCFA), Color(0xFFE9E9E4), Color(0xFFDADAD3),
    Color(0xFF292925), Color(0xFF555650), Color(0xFF6B6B64), Color(0xFF1C1D1B), Color(0xFFF4F4F0),
    Color(0xFFD98A7A), Color(0xFF7A3527),
)
private val Dark = Palette(
    Color(0xFF1A1B19), Color(0xFF222320), Color(0xFF2B2C29), Color(0xFF3A3B37),
    Color(0xFFE6E4DC), Color(0xFFC4C2B9), Color(0xFF9A988F), Color(0xFFE6E4DC), Color(0xFF1C1D1B),
    Color(0xFF9E4A3B), Color(0xFFE3A698),
)

val LocalPalette = staticCompositionLocalOf { Light }
val colors: Palette @Composable get() = LocalPalette.current

/** `night` dipakai saat merekam: semua selain gambar meredup. */
@Composable
fun RekamCutTheme(night: Boolean = false, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalPalette provides if (night || isSystemInDarkTheme()) Dark else Light, content = content)

private val Nunito = FontFamily(Font(R.font.nunito_bold, FontWeight.Bold), Font(R.font.nunito_extrabold, FontWeight.ExtraBold))
private val Inter = FontFamily(Font(R.font.inter_regular))
private val Plex = FontFamily(Font(R.font.plex_mono_medium, FontWeight.Medium))

object Type {
    val logo = TextStyle(fontFamily = Nunito, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
    val title = TextStyle(fontFamily = Nunito, fontWeight = FontWeight.ExtraBold, fontSize = 22.sp, lineHeight = 28.sp)
    val button = TextStyle(fontFamily = Nunito, fontWeight = FontWeight.Bold, fontSize = 15.sp)
    val label = TextStyle(fontFamily = Nunito, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    val body = TextStyle(fontFamily = Inter, fontSize = 15.sp, lineHeight = 23.sp)
    val mono = TextStyle(fontFamily = Plex, fontWeight = FontWeight.Medium, fontSize = 14.sp)
    val small = TextStyle(fontFamily = Plex, fontWeight = FontWeight.Medium, fontSize = 12.sp)
}

val Corner = RoundedCornerShape(10.dp)
val BigCorner = RoundedCornerShape(12.dp)
