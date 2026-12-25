package dev.chungjungsoo.gptmobile.studio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import kotlin.random.Random

/** Deterministic offline wallpaper generator. */
object Artwork {
    fun landscape(seed: String): Bitmap {
        val random = Random(seed.hashCode())
        val hue = random.nextInt(360).toFloat()
        val image = Bitmap.createBitmap(1080, 1440, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(Color.HSVToColor(floatArrayOf(hue, 0.32f, 0.97f)))
        ink.color = Color.rgb(255, 240, 195)
        canvas.drawCircle(random.nextInt(200, 880).toFloat(), 420f, 155f, ink)
        repeat(7) { layer ->
            ink.color = Color.HSVToColor(floatArrayOf((hue + layer * 7) % 360f, 0.45f + layer * 0.06f, 0.85f - layer * 0.1f))
            val ridge = Path()
            ridge.moveTo(0f, 1440f)
            val y = 580f + 125f * layer
            ridge.lineTo(0f, y)
            repeat(4) { i ->
                ridge.quadTo(i * 270f + 135f, y - random.nextInt(260), i * 270f + 270f, y - random.nextInt(90))
            }
            ridge.lineTo(1080f, 1440f)
            ridge.close()
            canvas.drawPath(ridge, ink)
        }
        return image
    }
}
