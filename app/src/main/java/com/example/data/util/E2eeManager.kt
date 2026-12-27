package com.example.data.util

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-end encryption for ChatMe.
 *
 * - Identity key: EC P-256. On Android 12+ the private key lives in the
 *   Android Keystore (PURPOSE_AGREE_KEY) and never leaves the device.
 *   On older versions a software keypair is kept in app-private storage.
 * - Direct chat: ECDH(myPrivate, partnerPublic) -> SHA-256 -> AES-256-GCM
 *   per message with a random IV.
 * - Group chat: random group AES key, wrapped per member with the pairwise
 *   ECDH secret, stored in groups/{id}/keys/{uid}.
 * Only the public key is published (users/{uid}.publicKey).
 */
object E2eeManager {
    private const val ALIAS = "chatme_e2ee_v1"
    private const val PREFS = "chatme_e2ee"
    @Volatile private var cachedPublicKeyB64: String? = null

    @Synchronized
    fun ensureKeyPair(context: Context): String {
        cachedPublicKeyB64?.let { return it }
        val pub = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            keystorePublicKey()
        } else {
            softwareKeyPair(context).second
        }
        val b64 = Base64.encodeToString(pub.encoded, Base64.NO_WRAP)
        cachedPublicKeyB64 = b64
        return b64
    }

    private fun keystorePublicKey(): PublicKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.PrivateKeyEntry)?.let { return it.certificate.publicKey }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_AGREE_KEY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .build()
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        kpg.initialize(spec)
        return kpg.generateKeyPair().public
    }

    private fun softwareKeyPair(context: Context): Pair<PrivateKey, PublicKey> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val privB64 = prefs.getString("priv", null)
        val pubB64 = prefs.getString("pub", null)
        if (privB64 != null && pubB64 != null) {
            try {
                val kf = KeyFactory.getInstance("EC")
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(Base64.decode(privB64, Base64.NO_WRAP)))
                val pub = kf.generatePublic(X509EncodedKeySpec(Base64.decode(pubB64, Base64.NO_WRAP)))
                return priv to pub
            } catch (e: Exception) {
                // Corrupt stored key: fall through and generate a fresh pair
                // (public key republish makes partners re-derive).
                cachedPublicKeyB64 = null
            }
        }
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
        val kp = kpg.generateKeyPair()
        prefs.edit()
            .putString("priv", Base64.encodeToString(kp.private.encoded, Base64.NO_WRAP))
            .putString("pub", Base64.encodeToString(kp.public.encoded, Base64.NO_WRAP))
            .apply()
        return kp.private to kp.public
    }

    private fun myPrivateKey(context: Context): PrivateKey? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ensureKeyPair(context)
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getEntry(ALIAS, null) as? KeyStore.PrivateKeyEntry)?.privateKey
        } else {
            softwareKeyPair(context).first
        }
    }

    fun parsePublicKey(b64: String): PublicKey? = try {
        if (b64.isBlank()) null
        else KeyFactory.getInstance("EC")
            .generatePublic(X509EncodedKeySpec(Base64.decode(b64, Base64.NO_WRAP)))
    } catch (e: Exception) { null }

    /** Shared AES key with a partner, or null if their public key is missing/bad. */
    fun sharedKey(context: Context, partnerPublicKeyB64: String): SecretKeySpec? {
        return try {
        val partnerPub = parsePublicKey(partnerPublicKeyB64) ?: return null
        // Android 12+ Keystore agree-keys are opaque: ECDH MUST come from the
        // AndroidKeyStore provider or init() throws and everything silently
        // falls back to plaintext (audit-2 B1).
        val agreement = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            KeyAgreement.getInstance("ECDH", "AndroidKeyStore")
        } else {
            KeyAgreement.getInstance("ECDH")
        }
        agreement.init(myPrivateKey(context) ?: return null)
        agreement.doPhase(partnerPub, true)
        val secret = agreement.generateSecret()
        SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(secret), "AES")
        } catch (e: Exception) { null }
    }

    data class Encrypted(val cipherB64: String, val ivB64: String)

    fun encrypt(key: SecretKeySpec, plain: String): Encrypted {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Encrypted(
            Base64.encodeToString(ct, Base64.NO_WRAP),
            Base64.encodeToString(iv, Base64.NO_WRAP)
        )
    }

    /**
     * Decrypt, or null on any failure (wrong/rotated key, corrupt or
     * truncated ciphertext/IV). Never throws and never returns partial
     * plaintext: GCM tag verification makes failure all-or-nothing.
     */
    fun decrypt(key: SecretKeySpec, cipherB64: String, ivB64: String): String? = try {
        if (cipherB64.isBlank() || ivB64.isBlank()) {
            null
        } else {
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val ct = Base64.decode(cipherB64, Base64.NO_WRAP)
            if (iv.size != 12 || ct.isEmpty()) {
                null
            } else {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                String(cipher.doFinal(ct), Charsets.UTF_8)
            }
        }
    } catch (e: Exception) { null }

    /** Human-comparable fingerprint of a public key (safety number). */
    fun keyFingerprint(publicKeyB64: String): String {
        if (publicKeyB64.isBlank()) return ""
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(Base64.decode(publicKeyB64, Base64.NO_WRAP))
            digest.take(16).joinToString("") { "%02X".format(it) }
                .chunked(4).joinToString(" ")
        } catch (e: Exception) { "" }
    }

    /**
     * Records the partner public key seen on this device. Returns true
     * when it DIFFERS from the previously recorded key for [partnerUid]
     * (reinstall / new phone / key substitution) so UI can show a
     * "security code changed" notice. First sighting records silently.
     * The changed flag stays set until [acknowledgePartnerKeyChange].
     */
    @Synchronized
    fun notePartnerKey(context: Context, partnerUid: String, publicKeyB64: String): Boolean {
        if (partnerUid.isBlank() || publicKeyB64.isBlank()) return false
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seenKey = "partner_key_$partnerUid"
        val previous = prefs.getString(seenKey, null)
        if (previous == publicKeyB64) {
            return prefs.getBoolean("partner_key_changed_$partnerUid", false)
        }
        val changed = previous != null
        prefs.edit()
            .putString(seenKey, publicKeyB64)
            .putBoolean("partner_key_changed_$partnerUid", changed)
            .apply()
        return changed
    }

    /** True once a partner key has ever been recorded on this device. */
    fun hasRecordedPartnerKey(context: Context, partnerUid: String): Boolean =
        partnerUid.isNotBlank() && context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("partner_key_$partnerUid", null) != null

    fun partnerKeyChanged(context: Context, partnerUid: String): Boolean =
        partnerUid.isNotBlank() && context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("partner_key_changed_$partnerUid", false)

    fun acknowledgePartnerKeyChange(context: Context, partnerUid: String) {
        if (partnerUid.isBlank()) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("partner_key_changed_$partnerUid", false)
            .apply()
    }

    fun newGroupKey(): SecretKeySpec {
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return SecretKeySpec(raw, "AES")
    }

    fun groupKeyFromRawB64(b64: String): SecretKeySpec {
        require(b64.isNotBlank()) { "Bad group key" }
        val raw = Base64.decode(b64, Base64.NO_WRAP)
        require(raw.size == 16 || raw.size == 24 || raw.size == 32) {
            "Bad group key length"
        }
        return SecretKeySpec(raw, "AES")
    }

    fun rawKeyB64(key: SecretKeySpec): String =
        Base64.encodeToString(key.encoded, Base64.NO_WRAP)
}
