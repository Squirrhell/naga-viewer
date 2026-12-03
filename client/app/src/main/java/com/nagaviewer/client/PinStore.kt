package com.nagaviewer.client

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class PinStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun get(endpointId: String): String? {
        val preferenceKey = preferenceKey(endpointId)
        val encoded = preferences.getString(preferenceKey, null) ?: return null
        return try {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            require(payload.size > IV_LENGTH) { "Données PIN mémorisées invalides." }

            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateKey(),
                GCMParameterSpec(TAG_LENGTH_BITS, payload, 0, IV_LENGTH)
            )
            String(cipher.doFinal(payload, IV_LENGTH, payload.size - IV_LENGTH), StandardCharsets.UTF_8)
        } catch (exception: PinStoreException) {
            discard(preferenceKey)
            throw exception
        } catch (exception: GeneralSecurityException) {
            discard(preferenceKey)
            throw PinStoreException("Impossible de déchiffrer le PIN mémorisé.", exception)
        } catch (exception: IOException) {
            discard(preferenceKey)
            throw PinStoreException("Impossible d'accéder au stockage sécurisé du PIN.", exception)
        } catch (exception: IllegalArgumentException) {
            discard(preferenceKey)
            throw PinStoreException("Le PIN mémorisé est invalide.", exception)
        }
    }

    fun save(endpointId: String, pin: String) {
        val cipher = try {
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            }
        } catch (exception: GeneralSecurityException) {
            throw PinStoreException("Impossible de chiffrer le PIN.", exception)
        } catch (exception: IOException) {
            throw PinStoreException("Impossible d'accéder au stockage sécurisé du PIN.", exception)
        }

        val iv = cipher.iv
            ?: throw PinStoreException("Le chiffrement n'a pas fourni de vecteur d'initialisation.")
        val payload = try {
            iv + cipher.doFinal(pin.toByteArray(StandardCharsets.UTF_8))
        } catch (exception: GeneralSecurityException) {
            throw PinStoreException("Impossible de chiffrer le PIN.", exception)
        }
        val committed = preferences.edit()
            .putString(preferenceKey(endpointId), Base64.encodeToString(payload, Base64.NO_WRAP))
            .commit()
        if (!committed) throw PinStoreException("Impossible d'enregistrer le PIN sur cet appareil.")
    }

    fun remove(endpointId: String) {
        val key = preferenceKey(endpointId)
        if (preferences.contains(key) && !preferences.edit().remove(key).commit()) {
            throw PinStoreException("Impossible d'effacer le PIN mémorisé.")
        }
    }

    private fun getOrCreateKey(): SecretKey {
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
            (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
            keyGenerator.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build()
            )
            return keyGenerator.generateKey()
        } catch (exception: GeneralSecurityException) {
            throw PinStoreException("Impossible d'initialiser le stockage sécurisé du PIN.", exception)
        } catch (exception: IOException) {
            throw PinStoreException("Impossible d'ouvrir le stockage sécurisé du PIN.", exception)
        }
    }

    private fun preferenceKey(endpointId: String): String =
        "pin_" + Base64.encodeToString(
            endpointId.toByteArray(StandardCharsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP
        )

    private fun discard(key: String) {
        preferences.edit().remove(key).apply()
    }

    companion object {
        private const val PREFERENCES_NAME = "remembered_servers"
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "naga-viewer-pin-key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
        private const val TAG_LENGTH_BITS = 128
    }
}

internal class PinStoreException(message: String, cause: Throwable? = null) : Exception(message, cause)
