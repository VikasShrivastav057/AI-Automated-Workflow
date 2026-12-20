package com.example.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Device-local encrypted credential vault backed by Android Keystore AES-256-GCM.
 * Raw API keys and bearer tokens NEVER touch Firestore, SharedPreferences plaintext,
 * logs, or AI model prompts. Only masked metadata is synchronized to Firestore.
 */
class CredentialVault(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val keyStore: KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun getOrCreateKey(): SecretKey {
        val existing = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    fun storeSecret(credentialId: String, secret: String): Result<String> = runCatching {
        require(credentialId.isNotBlank()) { "Credential ID cannot be blank" }
        require(secret.isNotBlank()) { "Secret value cannot be blank" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(secret.toByteArray(Charsets.UTF_8))
        val encoded = "${Base64.encodeToString(iv, Base64.NO_WRAP)}:${Base64.encodeToString(ciphertext, Base64.NO_WRAP)}"
        prefs.edit().putString(entryKey(credentialId), encoded).commit()
        SecretRedactor.maskHint(secret)
    }

    fun readSecret(credentialId: String): String? {
        val stored = prefs.getString(entryKey(credentialId), null) ?: return null
        return try {
            val parts = stored.split(":")
            if (parts.size != 2) return null
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun hasSecret(credentialId: String): Boolean = prefs.contains(entryKey(credentialId))

    fun deleteSecret(credentialId: String) {
        prefs.edit().remove(entryKey(credentialId)).commit()
    }

    fun allStoredSecrets(): List<String> {
        return prefs.all.keys
            .filter { it.startsWith("sec_") }
            .mapNotNull { key -> readSecret(key.removePrefix("sec_")) }
    }

    private fun entryKey(credentialId: String) = "sec_$credentialId"

    companion object {
        private const val PREFS_NAME = "aiflow_vault_encrypted"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "aiflow_vault_master_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
