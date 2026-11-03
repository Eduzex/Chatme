package com.example.data.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream

object ImageUtils {

    suspend fun compressImageUri(context: Context, uri: Uri, maxDimension: Int = 1600, quality: Int = 82): ByteArray? {
        return withContext(Dispatchers.IO) {
            try {
                var inputStream: InputStream? = context.contentResolver.openInputStream(uri) ?: return@withContext null
                val options = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                BitmapFactory.decodeStream(inputStream, null, options)
                inputStream?.close()

                var sampleSize = 1
                val (width, height) = options.outWidth to options.outHeight
                if (width > maxDimension || height > maxDimension) {
                    val maxOriginal = maxOf(width, height)
                    sampleSize = (maxOriginal / maxDimension).coerceAtLeast(1)
                }

                val decodeOptions = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                }
                inputStream = context.contentResolver.openInputStream(uri) ?: return@withContext null
                var bitmap = BitmapFactory.decodeStream(inputStream, null, decodeOptions)
                inputStream?.close()

                if (bitmap == null) return@withContext null

                // Fix orientation from EXIF
                val exifStream = context.contentResolver.openInputStream(uri)
                if (exifStream != null) {
                    try {
                        val exif = ExifInterface(exifStream)
                        val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                        val matrix = Matrix()
                        when (orientation) {
                            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                        }
                        if (!matrix.isIdentity) {
                            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                            if (rotated != bitmap) {
                                bitmap.recycle()
                                bitmap = rotated
                            }
                        }
                    } catch (e: Exception) {
                        // ignore exif errors
                    } finally {
                        exifStream.close()
                    }
                }

                val outputStream = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, outputStream)
                bitmap.recycle()
                outputStream.toByteArray()
            } catch (e: Exception) {
                e.printStackTrace()
                null
            }
        }
    }
}
