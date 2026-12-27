package com.example.data.util

import android.content.Context
import android.graphics.Bitmap
import android.view.Window
import android.view.WindowManager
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
import java.util.Collections
import java.util.WeakHashMap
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
                    // Bound stored parameters: a tampered huge iteration
                    // count must not hang PIN verification.
                    if (iterations !in 10_000..600_000) return false
                    val salt = Base64.decode(parts[2], Base64.NO_WRAP)
                    val expected = Base64.decode(parts[3], Base64.NO_WRAP)
                    if (salt.size !in 8..64 || expected.size != 32) {
                        false
                    } else {
                        MessageDigest.isEqual(
                            expected, pbkdf2(pin, salt, iterations)
                        )
                    }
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
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun legacyHash(pin: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(("chatme-pin-" + pin).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private const val PIN_ITERATIONS = 210_000

    // ---- Re-lock after backgrounding (audit: lock never re-locked) ----
    //
    // Flow for the UI layer:
    //   onStop/background  -> BatchCPrefs.markBackgrounded(context)
    //   onStart/foreground -> if (BatchCPrefs.shouldRelock(context))
    //                             show the PIN gate again
    //   PIN/biometric OK   -> BatchCPrefs.markUnlocked(context)
    // Per-chat gates use markChatUnlocked / isChatUnlockExpired instead.

    /** Default: re-lock after 1 minute in the background. */
    const val DEFAULT_RELOCK_TIMEOUT_MS = 60_000L

    /** Configured re-lock timeout; 0 = re-lock immediately on background. */
    fun relockTimeoutMs(context: Context): Long =
        prefs(context).getLong("relock_timeout_ms", DEFAULT_RELOCK_TIMEOUT_MS)
            .coerceIn(0L, 60 * 60_000L)

    fun setRelockTimeoutMs(context: Context, timeoutMs: Long) =
        prefs(context).edit()
            .putLong("relock_timeout_ms", timeoutMs.coerceIn(0L, 60 * 60_000L))
            .apply()

    /** Records when the app went to background (call from onStop). */
    fun markBackgrounded(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ) {
        prefs(context).edit().putLong("lock_backgrounded_at", nowMs).apply()
    }

    fun backgroundedAtMs(context: Context): Long =
        prefs(context).getLong("lock_backgrounded_at", 0L)

    /** Records a successful app unlock and clears the background stamp. */
    fun markUnlocked(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ) {
        prefs(context).edit()
            .putLong("lock_last_unlocked_at", nowMs)
            .remove("lock_backgrounded_at")
            .apply()
    }

    fun lastUnlockedAtMs(context: Context): Long =
        prefs(context).getLong("lock_last_unlocked_at", 0L)

    /**
     * True when the app lock must be shown again: a lock is configured,
     * the app was backgrounded after the last unlock, and the background
     * time reached [timeoutMs] (default: configured timeout).
     */
    fun shouldRelock(
        context: Context,
        timeoutMs: Long = relockTimeoutMs(context),
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!hasPin(context)) return false
        if (!appLockEnabled(context)) return false
        val backgroundedAt = backgroundedAtMs(context)
        if (backgroundedAt <= 0L) return false
        if (backgroundedAt < lastUnlockedAtMs(context)) return false
        return nowMs - backgroundedAt >= timeoutMs.coerceAtLeast(0L)
    }

    /** Forces re-lock on next foreground check (e.g. "Lock now" button). */
    fun lockNow(context: Context) {
        val timeout = relockTimeoutMs(context)
        markBackgrounded(context, System.currentTimeMillis() - timeout - 1L)
    }

    /** Records a successful unlock of one locked chat. */
    fun markChatUnlocked(
        context: Context,
        chatId: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        prefs(context).edit()
            .putLong("chat_unlocked_at_$chatId", nowMs)
            .apply()
    }

    /**
     * True when a previously unlocked locked-chat must be gated again
     * because the app spent at least [timeoutMs] in the background after
     * that unlock. Chats never unlocked in this install count as expired.
     */
    fun isChatUnlockExpired(
        context: Context,
        chatId: String,
        timeoutMs: Long = relockTimeoutMs(context),
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!chatLocked(context, chatId) || !hasPin(context)) return false
        val unlockedAt = prefs(context).getLong("chat_unlocked_at_$chatId", 0L)
        if (unlockedAt <= 0L) return true
        val backgroundedAt = backgroundedAtMs(context)
        if (backgroundedAt <= unlockedAt) return false
        return nowMs - backgroundedAt >= timeoutMs.coerceAtLeast(0L)
    }

    // ---- FLAG_SECURE with reference counting ----
    //
    // Several screens toggle FLAG_SECURE independently and clear each
    // other's flag (audit: chat screen clearing it leaks Recents). All
    // owners should acquire through here: the flag is set on first
    // acquire and cleared only when the last handle is released (and
    // only if it was not already set before the first acquire).

    /** Handle for one FLAG_SECURE acquisition; release exactly once. */
    class FlagSecureHandle internal constructor(
        private val onRelease: () -> Unit
    ) {
        @Volatile private var released: Boolean = false
        fun release() {
            if (released) return
            released = true
            onRelease()
        }
    }

    private class SecureWindowState(var count: Int, val wasSecure: Boolean)

    private val secureWindows: MutableMap<Window, SecureWindowState> =
        Collections.synchronizedMap(WeakHashMap())

    /**
     * Acquires FLAG_SECURE on [window] (null-safe). Keep the returned
     * handle for as long as the secure content is visible, then call
     * [FlagSecureHandle.release] (e.g. from DisposableEffect onDispose).
     */
    fun acquireFlagSecure(window: Window?): FlagSecureHandle {
        if (window == null) return FlagSecureHandle {}
        synchronized(secureWindows) {
            val existing = secureWindows[window]
            if (existing == null) {
                val wasSecure = (window.attributes.flags and
                    WindowManager.LayoutParams.FLAG_SECURE) != 0
                secureWindows[window] = SecureWindowState(1, wasSecure)
                if (!wasSecure) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            } else {
                existing.count++
            }
        }
        return FlagSecureHandle {
            synchronized(secureWindows) {
                val state = secureWindows[window] ?: return@FlagSecureHandle
                state.count--
                if (state.count <= 0) {
                    secureWindows.remove(window)
                    if (!state.wasSecure) {
                        try {
                            window.clearFlags(
                                WindowManager.LayoutParams.FLAG_SECURE
                            )
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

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
                key == "lock_backgrounded_at" ||
                key == "lock_last_unlocked_at" ||
                key == "pending_fcm_token" ||
                key.startsWith("chat_lock_") ||
                key.startsWith("chat_unlocked_at_")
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
    val size = sizePx.coerceIn(64, 2048)
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    for (x in 0 until size) {
        for (y in 0 until size) {
            bmp.setPixel(x, y, if (matrix[x, y]) AndroidColor.BLACK else AndroidColor.WHITE)
        }
    }
    bmp
} catch (e: OutOfMemoryError) {
    null
} catch (e: Exception) {
    null
}

/**
 * Encrypted backup: profile + settings JSON, password-encrypted on-device
 * (PBKDF2 + AES-GCM), uploaded through the hidden vault Worker. Only the
 * fileId is stored, in the owner-only users/{uid}/private/data doc
 * (UserRepository.setBackupFileId); no link is ever shown.
 */
object BackupManager {

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, 120_000, 256)
        try {
            val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded
            return SecretKeySpec(raw, "AES")
        } finally {
            spec.clearPassword()
        }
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
            val backupUrl = ChatMeCloudClient.fileUrl(fileId)
            // Token goes only to the exact storage host (audit S8).
            if (!ChatMeCloudClient.isStorageUrl(backupUrl)) {
                return@withContext Result.failure(
                    IllegalStateException("Backup download failed")
                )
            }
            val request = Request.Builder()
                .url(backupUrl)
                .addHeader("Authorization", "Bearer $token")
                .build()
            val body = OkHttpClient().newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Backup download failed (${resp.code})")
                // Bounded read: a backup is small JSON, never unbounded.
                val stream = resp.body?.byteStream()
                    ?: throw IllegalStateException("Backup empty hai")
                stream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (total < 2 * 1024 * 1024) {
                        val n = input.read(
                            buffer, 0,
                            minOf(buffer.size, 2 * 1024 * 1024 - total)
                        )
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        total += n
                    }
                    out.toString(Charsets.UTF_8.name())
                }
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
