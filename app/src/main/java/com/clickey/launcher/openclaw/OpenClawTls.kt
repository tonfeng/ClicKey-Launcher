package com.clickey.launcher.openclaw

import android.annotation.SuppressLint
import androidx.annotation.Keep
import okhttp3.OkHttpClient
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedTrustManager

object OpenClawTls {
    fun normalizeFingerprint(raw: String): String? {
        val stripped = raw.trim().replace(Regex("^sha-?256\\s*:\\s*", RegexOption.IGNORE_CASE), "")
        val compact = stripped.filterNot { it == ':' || it.isWhitespace() }.lowercase(Locale.US)
        return compact.takeIf { value ->
            value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
        }
    }

    fun sha256Fingerprint(cert: X509Certificate): String =
        MessageDigest.getInstance("SHA-256")
            .digest(cert.encoded)
            .joinToString("") { "%02x".format(it) }

    /**
     * Pin-only trust for gateway self-signed certificates advertised by a setup code.
     * Mirrors official Android trust-manager overloads so Conscrypt/OkHttp never fall
     * back to platform CA indexing for a pinned LAN endpoint.
     */
    fun pinnedClient(base: OkHttpClient, expectedFingerprint: String): OkHttpClient {
        val expected = normalizeFingerprint(expectedFingerprint)
            ?: throw CertificateException("invalid gateway TLS fingerprint")

        fun verifyPinned(chain: Array<out X509Certificate>?) {
            if (chain.isNullOrEmpty()) throw CertificateException("empty certificate chain")
            val actual = sha256Fingerprint(chain[0])
            if (actual != expected) throw CertificateException("gateway TLS fingerprint mismatch")
        }

        @SuppressLint("CustomX509TrustManager")
        val trustManager = object : X509ExtendedTrustManager() {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("gateway TLS does not accept client certificates")
            }

            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {
                throw CertificateException("gateway TLS does not accept client certificates")
            }

            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {
                throw CertificateException("gateway TLS does not accept client certificates")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                verifyPinned(chain)
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {
                verifyPinned(chain)
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {
                verifyPinned(chain)
            }

            @Keep
            fun checkServerTrusted(
                chain: Array<out X509Certificate>?,
                authType: String?,
                host: String?
            ): List<X509Certificate> {
                verifyPinned(chain)
                return listOf(chain!!.first())
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(trustManager), SecureRandom())
        return base.newBuilder()
            .sslSocketFactory(context.socketFactory, trustManager)
            .hostnameVerifier { _, _ -> true }
            .build()
    }
}
