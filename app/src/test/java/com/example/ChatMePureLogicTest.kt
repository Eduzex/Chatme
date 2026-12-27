package com.example

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.User
import com.example.data.util.BackupManager
import com.example.data.util.BatchCPrefs
import com.example.data.util.E2eeManager
import com.example.ui.components.ErrorLog
import com.example.ui.components.attemptClientMessageId
import com.example.ui.components.isTypingFresh
import com.example.ui.components.lockoutRemainingMs
import com.example.ui.components.pinLockoutMs
import com.example.ui.components.streakAliveUtc
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-logic unit tests: crypto round-trips, PIN lockout, backup
 * password guard, idempotency attempt ids, typing/streak/lockout
 * helpers and the error log cap. No network/Firebase: repo-level
 * idempotency (validatedClientMessageId) is private in the
 * repositories, so the UI attempt-id contract is tested here instead.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatMePureLogicTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPrefs() {
        listOf("chatme_e2ee", "chatme_batchc_prefs", "chatme_error_log")
            .forEach {
                context.getSharedPreferences(it, Context.MODE_PRIVATE)
                    .edit().clear().commit()
            }
        ErrorLog.install(context)
        ErrorLog.clear()
    }

    // ---- Crypto (E2eeManager) ----

    @Test
    fun encryptDecrypt_roundTrip() {
        val key = E2eeManager.newGroupKey()
        val enc = E2eeManager.encrypt(key, "namaste 🔒 duniya")
        assertNotEquals("namaste 🔒 duniya", enc.cipherB64)
        assertEquals(
            "namaste 🔒 duniya",
            E2eeManager.decrypt(key, enc.cipherB64, enc.ivB64)
        )
    }

    @Test
    fun decrypt_wrongKeyOrCorrupt_returnsNull() {
        val key = E2eeManager.newGroupKey()
        val other = E2eeManager.newGroupKey()
        val enc = E2eeManager.encrypt(key, "secret")
        assertNull(E2eeManager.decrypt(other, enc.cipherB64, enc.ivB64))
        assertNull(E2eeManager.decrypt(key, "not-base64!!", enc.ivB64))
        assertNull(E2eeManager.decrypt(key, "", enc.ivB64))
        assertNull(E2eeManager.decrypt(key, enc.cipherB64, ""))
        // Truncated IV is rejected, never partial plaintext.
        val shortIv = Base64.encodeToString(ByteArray(4), Base64.NO_WRAP)
        assertNull(E2eeManager.decrypt(key, enc.cipherB64, shortIv))
    }

    @Test
    fun groupKey_rawRoundTrip_andBadLengthRejected() {
        val key = E2eeManager.newGroupKey()
        val restored = E2eeManager.groupKeyFromRawB64(
            E2eeManager.rawKeyB64(key)
        )
        val enc = E2eeManager.encrypt(key, "group msg")
        assertEquals(
            "group msg",
            E2eeManager.decrypt(restored, enc.cipherB64, enc.ivB64)
        )
        try {
            E2eeManager.groupKeyFromRawB64(
                Base64.encodeToString(ByteArray(10), Base64.NO_WRAP)
            )
            fail("10-byte group key must be rejected")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun keyFingerprint_stableFormattedAndBlankSafe() {
        val pub = Base64.encodeToString(ByteArray(65) { it.toByte() },
            Base64.NO_WRAP)
        val fp = E2eeManager.keyFingerprint(pub)
        assertEquals(fp, E2eeManager.keyFingerprint(pub))
        // 16 bytes hex, chunked by 4: "XXXX XXXX ..." (8 groups).
        assertEquals(8, fp.split(" ").size)
        assertEquals("", E2eeManager.keyFingerprint(""))
        assertEquals("", E2eeManager.keyFingerprint("%%%"))
    }

    @Test
    fun partnerKeyChange_firstSightSilent_thenFlaggedUntilAck() {
        assertFalse(E2eeManager.notePartnerKey(context, "u1", "keyA"))
        assertFalse(E2eeManager.partnerKeyChanged(context, "u1"))
        assertTrue(E2eeManager.notePartnerKey(context, "u1", "keyB"))
        assertTrue(E2eeManager.partnerKeyChanged(context, "u1"))
        // Same key again: flag stays until acknowledged.
        assertTrue(E2eeManager.notePartnerKey(context, "u1", "keyB"))
        E2eeManager.acknowledgePartnerKeyChange(context, "u1")
        assertFalse(E2eeManager.partnerKeyChanged(context, "u1"))
        assertTrue(E2eeManager.hasRecordedPartnerKey(context, "u1"))
        assertFalse(E2eeManager.hasRecordedPartnerKey(context, "nobody"))
    }

    // ---- PIN (BatchCPrefs) ----

    @Test
    fun pin_correctAccepted_wrongRejected() {
        BatchCPrefs.setPin(context, "1234")
        assertTrue(BatchCPrefs.hasPin(context))
        assertTrue(BatchCPrefs.checkPin(context, "1234"))
        assertFalse(BatchCPrefs.checkPin(context, "9999"))
        assertFalse(BatchCPrefs.checkPin(context, ""))
    }

    @Test
    fun pin_lockoutAfterFiveFails_blocksEvenCorrectPin() {
        BatchCPrefs.setPin(context, "1234")
        repeat(5) { assertFalse(BatchCPrefs.checkPin(context, "0000")) }
        assertTrue(BatchCPrefs.pinLockoutRemainingMs(context) > 0)
        assertFalse(BatchCPrefs.checkPin(context, "1234"))
    }

    @Test
    fun pinLockoutMs_exponentialCapped() {
        assertEquals(0L, pinLockoutMs(4))
        assertEquals(30_000L, pinLockoutMs(5))
        assertEquals(60_000L, pinLockoutMs(6))
        assertEquals(15 * 60_000L, pinLockoutMs(50))
    }

    @Test
    fun lockoutRemaining_monotonicAndRebootRestarts() {
        // Same boot: deadline on elapsedRealtime, wall clock irrelevant.
        assertEquals(
            20_000L,
            lockoutRemainingMs(100_000, 80_000, 7, 7, 30_000)
        )
        assertEquals(
            0L,
            lockoutRemainingMs(100_000, 100_001, 7, 7, 30_000)
        )
        // Reboot (boot count changed): full duration restarts instead
        // of trusting a possibly-moved wall clock.
        assertEquals(
            30_000L,
            lockoutRemainingMs(100_000, 5_000, 7, 8, 30_000)
        )
        assertEquals(0L, lockoutRemainingMs(0, 5_000, 7, 7, 30_000))
    }

    // ---- Backup guard ----

    @Test
    fun backup_shortPasswordRejectedBeforeUpload() = runBlocking {
        val res = BackupManager.createBackup(
            context, User(uid = "u1"), "12345"
        )
        assertTrue(res.isFailure)
    }

    // ---- Idempotency attempt ids (forward/poll/sticker) ----

    @Test
    fun attemptId_sameAttemptReuses_newAttemptFresh() {
        var counter = 0
        val newId = { "id-${++counter}" }
        val first = attemptClientMessageId(null, "", "msg|chat", newId)
        assertEquals("id-1", first.second)
        // Retry of the same attempt (double-tap/timeout): same id.
        val retry = attemptClientMessageId(
            first.first, first.second, "msg|chat", newId
        )
        assertEquals("id-1", retry.second)
        // Different target/content: fresh id.
        val other = attemptClientMessageId(
            retry.first, retry.second, "msg|other", newId
        )
        assertEquals("id-2", other.second)
        // Blank stored id never reused.
        val blank = attemptClientMessageId("k", "", "k", newId)
        assertEquals("id-3", blank.second)
    }

    // ---- Typing / streak helpers ----

    @Test
    fun typingFresh_windowAndSkew() {
        val now = 1_000_000L
        assertTrue(isTypingFresh(now, now))
        assertTrue(isTypingFresh(now - 6_000, now))
        assertFalse(isTypingFresh(now - 6_001, now))
        assertTrue(isTypingFresh(now + 3_000, now)) // small clock skew
        assertFalse(isTypingFresh(now + 60_000, now)) // far future: no stick
        assertFalse(isTypingFresh(0, now))
    }

    @Test
    fun streakAlive_utcTodayYesterdayOnly() {
        // 2026-12-27 00:30 IST = 2026-12-26 19:00 UTC. Repo stores UTC
        // dates; a 2026-12-26 streak is alive (today UTC), 2026-12-25
        // is yesterday UTC, 2026-12-24 is dead — device-local IST
        // would have called 2026-12-25 dead already.
        val nowUtc = java.util.Calendar.getInstance(
            java.util.TimeZone.getTimeZone("UTC")
        ).apply {
            set(2026, 11, 26, 19, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        assertTrue(streakAliveUtc("2026-12-26", nowUtc))
        assertTrue(streakAliveUtc("2026-12-25", nowUtc))
        assertFalse(streakAliveUtc("2026-12-24", nowUtc))
        assertFalse(streakAliveUtc("", nowUtc))
        assertFalse(streakAliveUtc("garbage", nowUtc))
    }

    // ---- ErrorLog ----

    @Test
    fun errorLog_capsAt50NewestFirstAndClears() {
        repeat(55) { ErrorLog.log("TEST", "entry-$it") }
        val entries = ErrorLog.entries()
        assertEquals(ErrorLog.MAX_ENTRIES, entries.size)
        assertTrue(entries.first().contains("entry-54"))
        assertTrue(entries.last().contains("entry-5"))
        ErrorLog.clear()
        assertTrue(ErrorLog.entries().isEmpty())
    }

    @Test
    fun errorLog_recordsThrowableStack() {
        ErrorLog.log("TEST", "boom", IllegalStateException("kaput"))
        val entry = ErrorLog.entries().first()
        assertTrue(entry.contains("boom"))
        assertTrue(entry.contains("kaput"))
    }

    @Test
    fun aesKeySpec_sanityForCryptoTests() {
        // Guards the test setup itself: 32-byte AES key encrypts.
        val key = SecretKeySpec(ByteArray(32) { 1 }, "AES")
        val enc = E2eeManager.encrypt(key, "x")
        assertEquals("x", E2eeManager.decrypt(key, enc.cipherB64, enc.ivB64))
    }
}
