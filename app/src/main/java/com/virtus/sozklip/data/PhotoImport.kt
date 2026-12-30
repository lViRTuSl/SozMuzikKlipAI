package com.virtus.sozklip.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import java.io.File

/** Telefondan seçilen görseli (JPG, PNG, WebP, HEIC…) doğru yönde ve en çok 2560 piksellik JPG olarak kaydeder. */
object PhotoImport {
    private const val MAX = 2560

    fun toJpeg(ctx: Context, uri: Uri, out: File) {
        val b = if (Build.VERSION.SDK_INT >= 28) decode(ctx, uri) else decodeOld(ctx, uri)
        out.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        b.recycle()
    }

    @androidx.annotation.RequiresApi(28)
    private fun decode(ctx: Context, uri: Uri): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val k = MAX / maxOf(info.size.width, info.size.height).toFloat()
            if (k < 1) d.setTargetSize((info.size.width * k).toInt().coerceAtLeast(1), (info.size.height * k).toInt().coerceAtLeast(1))
        }

    private fun decodeOld(ctx: Context, uri: Uri): Bitmap {
        val r = ctx.contentResolver
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        r.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, o) }
        var k = 1; while (maxOf(o.outWidth, o.outHeight) / k > MAX) k *= 2
        val b = r.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = k }) } ?: throw java.io.IOException("görsel okunamadı")
        val turn = when (runCatching { r.openInputStream(uri)!!.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } }.getOrDefault(1)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f; ExifInterface.ORIENTATION_ROTATE_180 -> 180f; ExifInterface.ORIENTATION_ROTATE_270 -> 270f; else -> 0f
        }
        return if (turn == 0f) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(turn) }, true)
    }
}
