package com.example.data.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.util.Base64
import com.example.data.model.User
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Batch C local settings: wallpaper, font scale, app/chat lock PIN. */
object BatchCPrefs {
    private fun prefs(context: Context) =
        context.getSharedPreferences("chatme_batchc_prefs", Context.MODE_PRIVATE)

    fun wallpaper(context: Context): String =
        prefs(context).getString("wallpaper", "cream") ?: "cream"

    fun setWallpaper(context: Context, value: String) =
        prefs(context).edit().putString("wallpaper", value).apply()

    fun fontScale(context: Context): Float =
        prefs(context).getFloat("font_scale", 1.0f)

    fun setFontScale(context: Context, value: Float) =
        prefs(context).edit().putFloat("font_scale", value).apply()

    fun appLockEnabled(context: Context): Boolean =
        prefs(context).getBoolean("app_lock", false)

    fun setAppLockEnabled(context: Context, on: Boolean) =
        prefs(context).edit().putBoolean("app_lock", on).apply()

    fun chatLocked(context: Context, chatId: String): Boolean =
        prefs(context).getBoolean("chat_lock_$chatId", false)

    fun setChatLocked(context: Context, chatId: String, on: Boolean) =
        prefs(context).edit().putBoolean("chat_lock_$chatId", on).apply()

    fun hasPin(context: Context): Boolean =
        !prefs(context).getString("pin_hash", null).isNullOrBlank()

    fun setPin(context: Context, pin: String) {
        prefs(context).edit().putString("pin_hash", hash(pin)).apply()
    }

    fun checkPin(context: Context, pin: String): Boolean =
        prefs(context).getString("pin_hash", null) == hash(pin)

    private fun hash(pin: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(("chatme-pin-" + pin).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun hideSeen(context: Context): Boolean =
        prefs(context).getBoolean("hide_seen", false)

    fun setHideSeen(context: Context, on: Boolean) =
        prefs(context).edit().putBoolean("hide_seen", on).apply()

    fun hideLastSeen(context: Context): Boolean =
        prefs(context).getBoolean("hide_last_seen", false)

    fun setHideLastSeen(context: Context, on: Boolean) =
        prefs(context).edit().putBoolean("hide_last_seen", on).apply()
}

fun qrBitmap(content: String, sizePx: Int = 640): Bitmap? = try {
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    for (x in 0 until sizePx) {
        for (y in 0 until sizePx) {
            bmp.setPixel(x, y, if (matrix[x, y]) AndroidColor.BLACK else AndroidColor.WHITE)
        }
    }
    bmp
} catch (e: Exception) {
    null
}

/**
 * Encrypted backup: profile + settings JSON, password-encrypted on-device
 * (PBKDF2 + AES-GCM), uploaded through the hidden vault Worker. Only the
 * fileId is stored on the user doc; no link is ever shown.
 */
object BackupManager {

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, 120_000, 256)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded
        return SecretKeySpec(raw, "AES")
    }

    suspend fun createBackup(
        context: Context, user: User, password: String
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val json = JSONObject()
                .put("version", 1)
                .put("uid", user.uid)
                .put("fullName", user.fullName)
                .put("userId", user.userId)
                .put("bio", user.bio)
                .put("profileImage", user.profileImage)
                .put("pinnedChatIds", org.json.JSONArray(user.pinnedChatIds))
                .put("wallpaper", BatchCPrefs.wallpaper(context))
                .put("fontScale", BatchCPrefs.fontScale(context).toDouble())
                .put("hideSeen", BatchCPrefs.hideSeen(context))
                .put("hideLastSeen", BatchCPrefs.hideLastSeen(context))
                .toString()
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, deriveKey(password, salt), GCMParameterSpec(128, iv))
            val encrypted = cipher.doFinal(json.toByteArray(Charsets.UTF_8))
            val payload = JSONObject()
                .put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
                .put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
                .put("data", Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .toString()
            val file = File(context.cacheDir, "chatme-backup.enc.json")
            file.writeText(payload)
            val uploaded = AttachmentUploadManager.uploadFile(context, Uri.fromFile(file))
            file.delete()
            uploaded.map { it.fileId }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun restoreBackup(
        context: Context, fileId: String, password: String
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        try {
            val token = ChatMeCloudClient.getFirebaseToken()
                ?: return@withContext Result.failure(IllegalStateException("Login required"))
            val request = Request.Builder()
                .url(ChatMeCloudClient.fileUrl(fileId))
                .addHeader("Authorization", "Bearer $token")
                .build()
            val body = OkHttpClient().newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Backup download failed (${resp.code})")
                resp.body?.string() ?: throw IllegalStateException("Backup empty hai")
            }
            val payload = JSONObject(body)
            val salt = Base64.decode(payload.getString("salt"), Base64.NO_WRAP)
            val iv = Base64.decode(payload.getString("iv"), Base64.NO_WRAP)
            val data = Base64.decode(payload.getString("data"), Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, deriveKey(password, salt), GCMParameterSpec(128, iv))
            val plain = cipher.doFinal(data).toString(Charsets.UTF_8)
            Result.success(JSONObject(plain))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun cacheSizeBytes(context: Context): Long =
        dirSize(context.cacheDir) + dirSize(context.externalCacheDir)

    fun clearCache(context: Context) {
        deleteChildren(context.cacheDir)
        deleteChildren(context.externalCacheDir)
    }

    private fun dirSize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun deleteChildren(dir: File?) {
        dir?.listFiles()?.forEach { it.deleteRecursively() }
    }
}
