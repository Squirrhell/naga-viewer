package com.nagaviewer.client

import android.content.Context
import android.util.Base64
import java.nio.charset.StandardCharsets

internal class CertificateTrustStore(context: Context) {
    private val preferences =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun get(endpointId: String): String? =
        preferences.getString(preferenceKey(endpointId), null)

    fun trust(endpointId: String, fingerprint: String) {
        if (!FINGERPRINT_PATTERN.matches(fingerprint)) {
            throw CertificateTrustStoreException("L'empreinte du certificat n'est pas valide.")
        }
        val saved = preferences.edit()
            .putString(preferenceKey(endpointId), fingerprint.uppercase())
            .commit()
        if (!saved) throw CertificateTrustStoreException("Impossible de mémoriser le certificat.")
    }

    private fun preferenceKey(endpointId: String): String =
        "sha256_" + Base64.encodeToString(
            endpointId.toByteArray(StandardCharsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP
        )

    companion object {
        private const val PREFERENCES_NAME = "trusted_server_certificates"
        private val FINGERPRINT_PATTERN = Regex("[A-Fa-f0-9]{64}")
    }
}

internal class CertificateTrustStoreException(message: String) : Exception(message)
