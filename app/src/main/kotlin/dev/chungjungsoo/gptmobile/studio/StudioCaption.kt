package dev.chungjungsoo.gptmobile.studio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File

/** Typeset approved lettering after inference. Keep one mutable bitmap and never encode it into the provider request. */
internal fun writeStudioCaption(file: File, text: String) {
    require(text.length in 1..240)
    val bitmap = checkNotNull(BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inMutable = true }))
    try {
        val canvas = Canvas(bitmap)
        val w = bitmap.width
        val h = bitmap.height
        val inset = (w / 25).coerceAtLeast(1)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        fun layout(size: Float): StaticLayout {
            paint.textSize = size
            return StaticLayout.Builder.obtain(text, 0, text.length, paint, (w - 2 * inset).coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_CENTER).build()
        }
        var block = layout(minOf(w, h) * 0.044f)
        while (block.height > h * .32f && paint.textSize > 8f) block = layout(paint.textSize * .9f)
        check(block.height + 2 * inset < h) { "Caption is too long for this image size." }
        val y = h - block.height - inset
        canvas.drawRect(0f, (y - inset).toFloat(), w.toFloat(), h.toFloat(), Paint().apply { color = Color.argb(198, 5, 13, 18) })
        canvas.translate(inset.toFloat(), y.toFloat())
        block.draw(canvas)
        file.outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            it.fd.sync()
        }
    } finally {
        bitmap.recycle()
    }
}
