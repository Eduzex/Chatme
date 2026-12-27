package com.example.ui.components

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun FullScreenImageViewer(
    imageUrl: String,
    onDismiss: () -> Unit,
    // View-once: no save button at all + FLAG_SECURE while open, for
    // sender and receiver alike. Defaults false for existing callers.
    viewOnce: Boolean = false
) {
    // Hooks first: an early return before them breaks hook order if the
    // URL toggles blank <-> non-blank in place.
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isSaving by remember { mutableStateOf(false) }
    var isLoading by remember(imageUrl) { mutableStateOf(true) }
    var loadFailed by remember(imageUrl) { mutableStateOf(false) }
    var scale by remember(imageUrl) { mutableFloatStateOf(1f) }
    var offset by remember(imageUrl) { mutableStateOf(Offset.Zero) }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        scale = (scale * zoomChange).coerceIn(1f, 5f)
        // Clamp pan so the photo cannot be dragged completely off-screen.
        val maxPan = 1200f * scale
        offset = if (scale <= 1f) Offset.Zero else Offset(
            (offset.x + panChange.x).coerceIn(-maxPan, maxPan),
            (offset.y + panChange.y).coerceIn(-maxPan, maxPan)
        )
    }
    // FLAG_SECURE on the dialog's own window while a view-once photo is
    // open (blocks screenshots + Recents thumbnail of the dialog).
    val dialogView = LocalView.current
    DisposableEffect(viewOnce, dialogView) {
        val window = (dialogView.parent as? DialogWindowProvider)?.window
        if (viewOnce) {
            window?.addFlags(
                android.view.WindowManager.LayoutParams.FLAG_SECURE
            )
        }
        onDispose {
            if (viewOnce) {
                window?.clearFlags(
                    android.view.WindowManager.LayoutParams.FLAG_SECURE
                )
            }
        }
    }

    if (imageUrl.isBlank()) return

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { if (scale <= 1f) onDismiss() }
                )
                .testTag("fullscreen_image_viewer")
        ) {
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(imageUrl)
                    .crossfade(true)
                    .build(),
                contentDescription = "Full screen image",
                contentScale = ContentScale.Fit,
                onLoading = { isLoading = true; loadFailed = false },
                onSuccess = { isLoading = false; loadFailed = false },
                onError = { isLoading = false; loadFailed = true },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y
                    )
                    .transformable(state = transformState)
            )

            if (isLoading) {
                CircularProgressIndicator(
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center)
                )
            }
            if (loadFailed) {
                Text(
                    "Photo load nahi hui — net check karke dobara try karo",
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp)
                )
            }

            // Top action bar with close and download buttons
            Surface(
                color = Color.Black.copy(alpha = 0.5f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
                    .clip(CircleShape)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (!viewOnce) IconButton(
                        onClick = {
                            if (!isSaving) {
                                isSaving = true
                                scope.launch {
                                    try {
                                        saveImageToGallery(context, imageUrl)
                                    } finally {
                                        isSaving = false
                                    }
                                }
                            }
                        },
                        modifier = Modifier
                            .padding(end = 48.dp)
                            .testTag("save_image_button")
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = Color.White,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = "Save Image",
                                tint = Color.White
                            )
                        }
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .testTag("close_image_viewer_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = Color.White
                        )
                    }
                }
            }
        }
    }
}

private suspend fun saveImageToGallery(context: Context, imageUrl: String) {
    // Pre-Q MediaStore insert needs WRITE_EXTERNAL_STORAGE; route those
    // devices through the download path instead of failing silently.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        downloadMediaToPhone(context, imageUrl, "chatme_${System.currentTimeMillis()}.jpg")
        return
    }
    withContext(Dispatchers.IO) {
        var pendingUri: Uri? = null
        try {
            val loader = coil.Coil.imageLoader(context) // global loader carries storage auth header
            val request = ImageRequest.Builder(context)
                .data(imageUrl)
                .allowHardware(false)
                // Cap decode size so a huge original cannot OOM the save.
                .size(2048, 2048)
                .build()
            val result = loader.execute(request)
            if (result !is SuccessResult) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Failed to download image", Toast.LENGTH_SHORT).show()
                }
                return@withContext
            }

            val bitmap = (result.drawable as? BitmapDrawable)?.bitmap
            if (bitmap == null) {
                // GIF / animated drawable: save the original file instead of
                // failing to decode a bitmap that does not exist.
                withContext(Dispatchers.Main) {
                    downloadMediaToPhone(
                        context, imageUrl,
                        "chatme_${System.currentTimeMillis()}.gif", "image/gif"
                    )
                }
                return@withContext
            }

            // Keep transparency: PNG for alpha bitmaps, JPEG otherwise.
            val usePng = bitmap.hasAlpha()
            val filename = "chatMe_${System.currentTimeMillis()}." +
                if (usePng) "png" else "jpg"
            val resolver = context.contentResolver
            val contentValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                put(
                    MediaStore.MediaColumns.MIME_TYPE,
                    if (usePng) "image/png" else "image/jpeg"
                )
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/chatMe"
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }

            val imageUri = resolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues
            )
            if (imageUri == null) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Failed to create gallery entry", Toast.LENGTH_SHORT)
                        .show()
                }
                return@withContext
            }
            pendingUri = imageUri

            val stream = resolver.openOutputStream(imageUri)
            val written = stream?.use {
                bitmap.compress(
                    if (usePng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,
                    95, it
                )
            } ?: false
            if (!written) {
                // Do not clear IS_PENDING / claim success on a failed write;
                // remove the orphan pending row.
                try { resolver.delete(imageUri, null, null) } catch (_: Exception) {}
                pendingUri = null
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Image save nahi hui", Toast.LENGTH_SHORT).show()
                }
                return@withContext
            }

            contentValues.clear()
            contentValues.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(imageUri, contentValues, null, null)
            pendingUri = null
            withContext(Dispatchers.Main) {
                Toast.makeText(context, "Image saved to Pictures/chatMe", Toast.LENGTH_SHORT)
                    .show()
            }
        } catch (e: CancellationException) {
            pendingUri?.let { uri ->
                try { context.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
            }
            throw e
        } catch (e: OutOfMemoryError) {
            // Large original on a low-RAM phone must not crash the app.
            pendingUri?.let { uri ->
                try { context.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    context, "Photo bahut badi hai, save nahi hui", Toast.LENGTH_SHORT
                ).show()
            }
        } catch (e: Exception) {
            pendingUri?.let { uri ->
                try { context.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    context, "Error saving image: ${e.message}", Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
}
