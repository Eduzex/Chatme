package com.example.data.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

object ImageUtils {

    suspend fun compressImageUri(
        context: Context,
        uri: Uri,
        maxDimension: Int = 1600,
        quality: Int = 82
    ): ByteArray? {
        return withContext(Dispatchers.IO) {
            var bitmap: Bitmap? = null
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { input ->
                    BitmapFactory.decodeStream(input, null, bounds)
                } ?: return@withContext null
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

                // Power-of-two sample size (decoder requirement for real downscale).
                var sampleSize = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / (sampleSize * 2) >= maxDimension) {
                    sampleSize *= 2
                }
                val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                bitmap = context.contentResolver.openInputStream(uri)?.use { input ->
                    BitmapFactory.decodeStream(input, null, decodeOptions)
                } ?: return@withContext null

                // EXIF orientation incl. flips; re-encode below strips EXIF/GPS.
                val orientation = try {
                    context.contentResolver.openInputStream(uri)?.use { exifStream ->
                        ExifInterface(exifStream).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION,
                            ExifInterface.ORIENTATION_NORMAL
                        )
                    } ?: ExifInterface.ORIENTATION_NORMAL
                } catch (e: Exception) {
                    ExifInterface.ORIENTATION_NORMAL
                }
                val matrix = Matrix()
                when (orientation) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                    ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                    ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                    ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                    ExifInterface.ORIENTATION_TRANSPOSE -> {
                        matrix.postRotate(90f); matrix.postScale(-1f, 1f)
                    }
                    ExifInterface.ORIENTATION_TRANSVERSE -> {
                        matrix.postRotate(270f); matrix.postScale(-1f, 1f)
                    }
                }
                val src = bitmap
                if (!matrix.isIdentity && src != null) {
                    val transformed = Bitmap.createBitmap(
                        src, 0, 0, src.width, src.height, matrix, true
                    )
                    if (transformed != src) {
                        src.recycle()
                        bitmap = transformed
                    }
                }

                // Final exact cap if sampling left it oversized.
                val current = bitmap ?: return@withContext null
                if (maxOf(current.width, current.height) > maxDimension) {
                    val scale = maxDimension.toFloat() / maxOf(current.width, current.height)
                    val scaled = Bitmap.createScaledBitmap(
                        current,
                        (current.width * scale).toInt().coerceAtLeast(1),
                        (current.height * scale).toInt().coerceAtLeast(1),
                        true
                    )
                    if (scaled != current) {
                        current.recycle()
                        bitmap = scaled
                    }
                }

                val outputStream = ByteArrayOutputStream()
                val finalBitmap = bitmap ?: return@withContext null
                // Note: PNG transparency/GIF animation are lost in JPEG; callers
                // should only route still photos (not GIF/PNG-with-alpha) here.
                if (!finalBitmap.compress(
                        Bitmap.CompressFormat.JPEG,
                        quality.coerceIn(1, 100),
                        outputStream
                    )
                ) {
                    return@withContext null
                }
                outputStream.toByteArray()
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                null
            } catch (e: Exception) {
                null
            } finally {
                try { bitmap?.recycle() } catch (_: Exception) {}
            }
        }
    }
}
