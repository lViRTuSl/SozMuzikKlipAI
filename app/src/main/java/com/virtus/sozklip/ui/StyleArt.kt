package com.virtus.sozklip.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope

private class Pal(val top: Long, val bottom: Long, val sun: Long, val far: Long, val near: Long)

/** STYLES ile aynı sıra: her stil aynı küçük manzarayı kendi havasında çizer (dosya boyutu artmasın diye resim yok). */
private val PALS = listOf(
    Pal(0xFF0E2A3B, 0xFFE08A3C, 0xFFFFD9A0, 0xFF20303C, 0xFF0A1218), // Sinematik
    Pal(0xFF6FB1E0, 0xFFDDEFF8, 0xFFFFF7D0, 0xFF6F9B6A, 0xFF2F5A3A), // Gerçekçi
    Pal(0xFF5B7BFF, 0xFFFFB3DA, 0xFFFFFFFF, 0xFF8A78E8, 0xFF3C2F8F), // Anime
    Pal(0xFF12022E, 0xFFFF2E9A, 0xFFFF9AF2, 0xFF3A0F7A, 0xFF08021A), // Neon
    Pal(0xFFF7E9D7, 0xFFCFE3E8, 0xFFF2A7A0, 0xFFA9C6B8, 0xFF7FA8A0), // Sulu boya
    Pal(0xFFFFB25E, 0xFFD9486E, 0xFFFFE7A8, 0xFF7A2E5D, 0xFF3E1B45), // Retro
    Pal(0xFF8FE3FF, 0xFFE9FFD9, 0xFFFFD84D, 0xFF6FD36B, 0xFF3BA55C), // 3D
    Pal(0xFFE9E6E1, 0xFFB9B5AF, 0xFFF7F5F2, 0xFF6B6763, 0xFF2E2C2A), // Karakalem
)

@Composable
fun StyleArt(index: Int, modifier: Modifier) {
    val p = PALS[index % PALS.size]
    Canvas(modifier) {
        val w = size.width; val h = size.height
        drawRect(Brush.verticalGradient(listOf(Color(p.top), Color(p.bottom))))
        val sun = Offset(w * 0.66f, h * 0.40f); val r = w * 0.17f
        if (index != 7) drawCircle(Color(p.sun).copy(alpha = 0.28f), r * 1.7f, sun)
        drawCircle(Color(p.sun), r, sun)
        if (index == 5) for (k in 0..3) drawRect(Color(p.bottom), Offset(sun.x - r, sun.y + r * (0.1f + k * 0.24f)), Size(r * 2, h * 0.016f))
        if (index == 6) { // yuvarlak, oyuncak gibi tepeler
            drawCircle(Color(p.far), w * 0.42f, Offset(w * 0.22f, h * 1.02f))
            drawCircle(Color(p.near), w * 0.5f, Offset(w * 0.85f, h * 1.18f))
        } else {
            hill(Color(p.far), listOf(0f to 0.70f, 0.24f to 0.46f, 0.42f to 0.64f, 0.60f to 0.52f, 1f to 0.74f))
            hill(Color(p.near), listOf(0f to 0.84f, 0.30f to 0.72f, 0.62f to 0.86f, 0.84f to 0.70f, 1f to 0.80f))
        }
        when (index) {
            0 -> { drawRect(Color.Black, size = Size(w, h * 0.09f)); drawRect(Color.Black, Offset(0f, h * 0.91f), Size(w, h * 0.09f)) }
            3 -> { // ışıklı zemin çizgileri
                val c = Color(0xFF35F0FF)
                for (k in 0..3) drawLine(c.copy(alpha = 0.75f), Offset(0f, h * (0.86f + k * 0.045f)), Offset(w, h * (0.86f + k * 0.045f)), w * 0.008f)
                for (k in -3..3) drawLine(c.copy(alpha = 0.5f), Offset(w * (0.5f + k * 0.1f), h * 0.86f), Offset(w * (0.5f + k * 0.28f), h), w * 0.008f)
            }
            4 -> for ((x, y) in listOf(0.2f to 0.25f, 0.45f to 0.6f, 0.8f to 0.72f)) drawCircle(Color(0xFFE58F8A).copy(alpha = 0.18f), w * 0.2f, Offset(w * x, h * y))
            7 -> for (k in 0..13) drawLine(Color(0xFF2E2C2A).copy(alpha = 0.35f), Offset(w * k * 0.1f - w * 0.3f, h * 0.34f), Offset(w * k * 0.1f - w * 0.45f, h * 0.6f), w * 0.01f)
        }
    }
}

private fun DrawScope.hill(color: Color, points: List<Pair<Float, Float>>) {
    val path = Path().apply {
        moveTo(0f, size.height)
        points.forEach { (x, y) -> lineTo(size.width * x, size.height * y) }
        lineTo(size.width, size.height); close()
    }
    drawPath(path, color)
}
