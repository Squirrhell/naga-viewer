package com.nagaviewer.client

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

internal object ServerTls {
    fun inspectFingerprint(host: String, port: Int, timeoutMs: Int): String {
        val trustManager = FingerprintCaptureTrustManager()
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(trustManager), SecureRandom())

        val socket = context.socketFactory.createSocket() as SSLSocket
        return socket.use {
            it.connect(InetSocketAddress(host, port), timeoutMs)
            it.soTimeout = timeoutMs
            it.startHandshake()
            trustManager.fingerprint
                ?: throw SSLPeerUnverifiedException("Le serveur n'a présenté aucun certificat.")
        }
    }

    fun pinnedSocketFactory(fingerprint: String): SSLSocketFactory {
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(PinnedCertificateTrustManager(fingerprint)), SecureRandom())
        return context.socketFactory
    }

    private fun fingerprint(certificate: X509Certificate): String =
        MessageDigest.getInstance("SHA-256")
            .digest(certificate.encoded)
            .joinToString("") { byte -> "%02X".format(Locale.ROOT, byte.toInt() and 0xFF) }

    private class FingerprintCaptureTrustManager : X509TrustManager {
        var fingerprint: String? = null
            private set

        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
            throw CertificateException("Les certificats client ne sont pas utilisés.")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            fingerprint = this@ServerTls.fingerprint(chain.firstOrNull()
                ?: throw CertificateException("Le serveur n'a présenté aucun certificat."))
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private class PinnedCertificateTrustManager(
        private val expectedFingerprint: String
    ) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
            throw CertificateException("Les certificats client ne sont pas utilisés.")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            val certificate = chain.firstOrNull()
                ?: throw CertificateException("Le serveur n'a présenté aucun certificat.")
            val actualFingerprint = fingerprint(certificate)
            val expected = expectedFingerprint.toByteArray(StandardCharsets.US_ASCII)
            val actual = actualFingerprint.toByteArray(StandardCharsets.US_ASCII)
            if (!MessageDigest.isEqual(expected, actual)) {
                throw CertificateException("L'empreinte du certificat serveur ne correspond plus.")
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
