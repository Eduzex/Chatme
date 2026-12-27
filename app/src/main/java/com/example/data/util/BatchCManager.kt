package com.example.data.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.util.Base64
import com.example.R
import com.example.data.model.User
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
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
        prefs(context).getFloat("font_scale", 1.0f).takeIf { it.isFinite() }
            ?.coerceIn(0.8f, 1.6f) ?: 1.0f

    fun setFontScale(context: Context, value: Float) =
        prefs(context).edit()
            .putFloat("font_scale", value.takeIf { it.isFinite() }?.coerceIn(0.8f, 1.6f) ?: 1.0f)
            .apply()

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
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val stored = "pbkdf2:" + PIN_ITERATIONS + ":" +
            Base64.encodeToString(salt, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(pbkdf2(pin, salt, PIN_ITERATIONS), Base64.NO_WRAP)
        prefs(context).edit()
            .putString("pin_hash", stored)
            .remove("pin_fail_count").remove("pin_locked_until")
            .apply()
    }

    /** Milliseconds left in PIN lockout (0 = can try). 5 fails -> 30s, 10+ -> 5min. */
    fun pinLockoutRemainingMs(context: Context): Long {
        val until = prefs(context).getLong("pin_locked_until", 0L)
        return (until - System.currentTimeMillis()).coerceAtLeast(0L)
    }

    fun checkPin(context: Context, pin: String): Boolean {
        if (pinLockoutRemainingMs(context) > 0L) return false
        val stored = prefs(context).getString("pin_hash", null) ?: return false
        val ok = try {
            if (stored.startsWith("pbkdf2:")) {
                val parts = stored.split(":")
                if (parts.size != 4) false else {
                    val iterations = parts[1].toIntOrNull() ?: return false
                    val salt = Base64.decode(parts[2], Base64.NO_WRAP)
                    val expected = Base64.decode(parts[3], Base64.NO_WRAP)
                    MessageDigest.isEqual(expected, pbkdf2(pin, salt, iterations))
                }
            } else {
                // Legacy unsalted-fast SHA-256 (pre-fix): verify, then upgrade.
                val legacyOk = MessageDigest.isEqual(
                    stored.toByteArray(Charsets.UTF_8),
                    legacyHash(pin).toByteArray(Charsets.UTF_8)
                )
                if (legacyOk) setPin(context, pin)
                legacyOk
            }
        } catch (e: Exception) {
            false
        }
        if (ok) {
            prefs(context).edit()
                .remove("pin_fail_count").remove("pin_locked_until").apply()
        } else {
            val fails = prefs(context).getInt("pin_fail_count", 0) + 1
            val lockMs = when {
                fails >= 10 -> 5 * 60_000L
                fails >= 5 -> 30_000L
                else -> 0L
            }
            prefs(context).edit()
                .putInt("pin_fail_count", fails)
                .putLong(
                    "pin_locked_until",
                    if (lockMs > 0) System.currentTimeMillis() + lockMs else 0L
                )
                .apply()
        }
        return ok
    }

    private fun pbkdf2(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).encoded
    }

    private fun legacyHash(pin: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(("chatme-pin-" + pin).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private const val PIN_ITERATIONS = 210_000

    /**
     * Call on logout: drops PIN/locks/privacy so the next account on this
     * phone does not inherit them. Wallpaper/font (cosmetic) are kept.
     */
    fun clearOnLogout(context: Context) {
        val p = prefs(context)
        val editor = p.edit()
        for (key in p.all.keys) {
            if (key == "pin_hash" || key == "pin_fail_count" ||
                key == "pin_locked_until" || key == "app_lock" ||
                key == "hide_seen" || key == "hide_last_seen" ||
                key.startsWith("chat_lock_")
            ) {
                editor.remove(key)
            }
        }
        editor.apply()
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
        var tempFile: File? = null
        try {
            if (password.length < 6) {
                return@withContext Result.failure(
                    IllegalArgumentException("Backup password kam se kam 6 characters ka rakho")
                )
            }
            val json = JSONObject()
                .put("version", 1)
                .put("uid", user.uid)
                .put("fullName", user.fullName)
                .put("userId", user.userId)
                .put("bio", user.bio)
                .put("profileImage", user.profileImage)
                .put("pinnedChatIds", org.json.JSONArray(user.pinnedChatIds))
                .put("archivedChatIds", org.json.JSONArray(user.archivedChatIds))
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
            val file = File.createTempFile("chatme-backup-", ".enc.json", context.cacheDir)
            tempFile = file
            file.writeText(payload)
            val uploaded = AttachmentUploadManager.uploadFile(context, Uri.fromFile(file))
            uploaded.map { it.fileId }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            tempFile?.delete()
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
            val json = JSONObject(plain)
            val currentUid = Firebase.auth.currentUser?.uid
                ?: return@withContext Result.failure(IllegalStateException("Login required"))
            val backupUid = json.optString("uid")
            if (backupUid.isNotBlank() && backupUid != currentUid) {
                return@withContext Result.failure(
                    IllegalStateException("Ye backup doosre account ka hai")
                )
            }
            if (json.optInt("version", 1) > 1) {
                return@withContext Result.failure(
                    IllegalStateException("Backup naye version ka hai, app update karo")
                )
            }
            // Apply settings locally.
            if (json.has("wallpaper")) {
                BatchCPrefs.setWallpaper(context, json.optString("wallpaper", "cream"))
            }
            if (json.has("fontScale")) {
                BatchCPrefs.setFontScale(context, json.optDouble("fontScale", 1.0).toFloat())
            }
            if (json.has("hideSeen")) {
                BatchCPrefs.setHideSeen(context, json.optBoolean("hideSeen"))
            }
            if (json.has("hideLastSeen")) {
                BatchCPrefs.setHideLastSeen(context, json.optBoolean("hideLastSeen"))
            }
            // Apply profile fields server-side (merge; handle/userId is NOT
            // restored — that needs the username-claim transaction).
            val profile = mutableMapOf<String, Any>(
                "updatedAt" to FieldValue.serverTimestamp()
            )
            json.optString("fullName").takeIf { it.isNotBlank() }
                ?.let { profile["fullName"] = it }
            if (json.has("bio")) profile["bio"] = json.optString("bio")
            json.optString("profileImage").takeIf { it.isNotBlank() }
                ?.let { profile["profileImage"] = it }
            fun stringList(key: String): List<String>? {
                val arr = json.optJSONArray(key) ?: return null
                return (0 until arr.length()).mapNotNull {
                    arr.optString(it).takeIf { s -> s.isNotBlank() }
                }
            }
            stringList("pinnedChatIds")?.let { profile["pinnedChatIds"] = it }
            stringList("archivedChatIds")?.let { profile["archivedChatIds"] = it }
            if (json.has("hideSeen")) profile["hideSeen"] = json.optBoolean("hideSeen")
            if (json.has("hideLastSeen")) {
                profile["hideLastSeen"] = json.optBoolean("hideLastSeen")
                if (json.optBoolean("hideLastSeen")) profile["isOnline"] = false
            }
            val db = FirebaseFirestore.getInstance(
                context.applicationContext.getString(R.string.firestore_database_id)
            )
            db.collection("users").document(currentUid)
                .set(profile, SetOptions.merge()).await()
            Result.success(json)
        } catch (e: CancellationException) {
            throw e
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
