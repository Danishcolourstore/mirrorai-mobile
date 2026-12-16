package com.mirrorai.studio.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mirrorai.studio.R

/** MirrorAI design system: noir / ivory / gold, Cormorant display, DM Sans UI, square corners, no shadows, no blue. */
object Mirror {
    val Noir = Color(0xFF0E0D0B)
    val Ink = Color(0xFF181613)
    val Line = Color(0xFF2C2925)
    val Ivory = Color(0xFFF3EEE4)
    val Muted = Color(0xFF9C958A)
    val Gold = Color(0xFFB8975A)
    val Held = Color(0xFFD9C9A3)
    val Alert = Color(0xFFC9705A)

    val Display = FontFamily(
        Font(R.font.cormorant_light_italic, FontWeight.Light, FontStyle.Italic),
        Font(R.font.cormorant_light, FontWeight.Light, FontStyle.Normal),
    )
    val Sans = FontFamily(
        Font(R.font.dmsans_regular, FontWeight.Normal),
        Font(R.font.dmsans_medium, FontWeight.Medium),
    )

    val Title = TextStyle(fontFamily = Display, fontWeight = FontWeight.Light, fontStyle = FontStyle.Italic, fontSize = 40.sp, lineHeight = 44.sp, color = Ivory)
    val Heading = TextStyle(fontFamily = Display, fontWeight = FontWeight.Light, fontStyle = FontStyle.Italic, fontSize = 26.sp, lineHeight = 30.sp, color = Ivory)
    val Body = TextStyle(fontFamily = Sans, fontSize = 15.sp, lineHeight = 22.sp, color = Ivory)
    val Small = TextStyle(fontFamily = Sans, fontSize = 13.sp, lineHeight = 18.sp, color = Muted)
    val Label = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 11.sp, letterSpacing = 1.6.sp, color = Muted)
    val Value = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 20.sp, letterSpacing = 0.5.sp, color = Ivory)
}

@Composable
fun MirrorTheme(content: @Composable () -> Unit) {
    val square = RoundedCornerShape(0.dp)
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Mirror.Gold, onPrimary = Mirror.Noir,
            secondary = Mirror.Ivory, onSecondary = Mirror.Noir,
            background = Mirror.Noir, onBackground = Mirror.Ivory,
            surface = Mirror.Noir, onSurface = Mirror.Ivory,
            surfaceVariant = Mirror.Ink, onSurfaceVariant = Mirror.Muted,
            outline = Mirror.Line, error = Mirror.Alert,
        ),
        typography = Typography(bodyLarge = Mirror.Body, bodyMedium = Mirror.Body, labelLarge = Mirror.Label),
        shapes = Shapes(extraSmall = square, small = square, medium = square, large = square, extraLarge = square),
        content = content,
    )
}
