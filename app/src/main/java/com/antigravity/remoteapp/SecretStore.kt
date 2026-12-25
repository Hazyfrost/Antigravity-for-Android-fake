package com.antigravity.remoteapp

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec

/**
 * Minimal AndroidKeyStore AES/GCM helper for the bridge access token.
 * No androidx.security-crypto dependency (which is deprecated and heavyweight).
 */
object SecretStore {
    private const val TAG = "SecretStore"
    private const val KEY_ALIAS = "com.antigravity.remoteapp.bridge_token_key"
    private const val PREFIX = "v1:"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val IV_SIZE = 12
    private const val TAG_BITS = 128

    fun encrypt(plain: String): String? {
        if (plain.isEmpty()) return null
        return try {
            val key = getOrCreateKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + ct.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ct, 0, combined, iv.size, ct.size)
            PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.w(TAG, "encrypt failed: ${e.javaClass.simpleName}")
            null
        }
    }

    fun decrypt(blob: String): String? {
        if (!blob.startsWith(PREFIX)) return null
        return try {
            val combined = Base64.decode(blob.removePrefix(PREFIX), Base64.NO_WRAP)
            if (combined.size <= IV_SIZE) return null
            val iv = combined.copyOfRange(0, IV_SIZE)
            val ct = combined.copyOfRange(IV_SIZE, combined.size)
            val key = getOrCreateKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "decrypt failed: ${e.javaClass.simpleName}")
            null
        }
    }

    sealed class DecryptResult {
        data class Ok(val value: String) : DecryptResult()
        /** Blob can never be decrypted (bad tag, key gone, malformed): safe to delete. */
        object Permanent : DecryptResult()
        /** Keystore hiccup (busy, provider error): keep the stored blob and retry later. */
        object Transient : DecryptResult()
    }

    /** Like [decrypt] but distinguishes permanent from transient failures. */
    fun decryptChecked(blob: String): DecryptResult {
        if (!blob.startsWith(PREFIX)) return DecryptResult.Permanent
        val combined = try {
            Base64.decode(blob.removePrefix(PREFIX), Base64.NO_WRAP)
        } catch (_: IllegalArgumentException) {
            return DecryptResult.Permanent
        }
        if (combined.size <= IV_SIZE) return DecryptResult.Permanent
        return try {
            val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            // Do not create a key here: a missing key means the blob is unrecoverable.
            val key = (store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
                ?: return DecryptResult.Permanent
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, combined.copyOfRange(0, IV_SIZE)))
            DecryptResult.Ok(String(cipher.doFinal(combined.copyOfRange(IV_SIZE, combined.size)), Charsets.UTF_8))
        } catch (e: javax.crypto.AEADBadTagException) {
            DecryptResult.Permanent
        } catch (e: android.security.keystore.KeyPermanentlyInvalidatedException) {
            DecryptResult.Permanent
        } catch (e: Exception) {
            Log.w(TAG, "decrypt transient failure: ${e.javaClass.simpleName}")
            DecryptResult.Transient
        }
    }

    fun resetKey() {
        try {
            val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (store.containsAlias(KEY_ALIAS)) store.deleteEntry(KEY_ALIAS)
        } catch (e: Exception) {
            Log.w(TAG, "resetKey failed: ${e.javaClass.simpleName}")
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
