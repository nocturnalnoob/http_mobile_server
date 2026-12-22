package com.example.http_server.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.example.http_server.R

val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
)

/** Film titles and the address, like the credits on a poster. */
val Poster = FontFamily(Font(R.font.barlow_condensed_bold, FontWeight.Bold))

private fun poster(size: TextUnit, line: TextUnit) =
    TextStyle(fontFamily = Poster, fontWeight = FontWeight.Bold, fontSize = size, lineHeight = line)

private fun inter(size: TextUnit, line: TextUnit, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = Inter, fontWeight = weight, fontSize = size, lineHeight = line)

val Typography = Typography(
    displayMedium = poster(48.sp, 50.sp),
    headlineLarge = poster(38.sp, 40.sp),
    headlineMedium = poster(30.sp, 34.sp),
    titleLarge = inter(19.sp, 26.sp, FontWeight.SemiBold),
    titleMedium = inter(16.sp, 23.sp, FontWeight.Medium),
    titleSmall = inter(14.sp, 20.sp, FontWeight.Medium),
    bodyLarge = inter(16.sp, 24.sp),
    bodyMedium = inter(14.sp, 21.sp),
    bodySmall = inter(13.sp, 19.sp),
    labelLarge = inter(16.sp, 22.sp, FontWeight.SemiBold),
    labelMedium = inter(13.sp, 18.sp, FontWeight.Medium),
    labelSmall = inter(12.sp, 16.sp, FontWeight.Medium),
)
