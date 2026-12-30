package ru.therapycopilot.app.hearing

import android.content.Context
import okhttp3.OkHttpClient
import ru.therapycopilot.app.R
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

object SaluteTls {
    fun pem(context: Context): List<ByteArray> = listOf(
        context.resources.openRawResource(R.raw.russian_trusted_root_ca).use { it.readBytes() },
        context.resources.openRawResource(R.raw.russian_trusted_sub_ca).use { it.readBytes() },
    )

    fun httpClient(context: Context): OkHttpClient {
        val trust = trustManager(context)
        val ssl = SSLContext.getInstance("TLS")
        ssl.init(null, arrayOf(trust), null)
        return OkHttpClient.Builder()
            .sslSocketFactory(ssl.socketFactory, trust)
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private fun trustManager(context: Context): X509TrustManager {
        val store = KeyStore.getInstance(KeyStore.getDefaultType())
        store.load(null)
        val factory = CertificateFactory.getInstance("X.509")
        pem(context).forEachIndexed { index, bytes ->
            store.setCertificateEntry("ca$index", factory.generateCertificate(bytes.inputStream()))
        }
        val extra = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        val system = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
        val managers = system.trustManagers.filterIsInstance<X509TrustManager>() +
            extra.trustManagers.filterIsInstance<X509TrustManager>()
        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                managers.first().checkClientTrusted(chain, authType)
            }

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                var last: Exception? = null
                for (manager in managers) {
                    try {
                        manager.checkServerTrusted(chain, authType)
                        return
                    } catch (error: Exception) {
                        last = error
                    }
                }
                throw last ?: java.security.cert.CertificateException("certificate")
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> =
                managers.flatMap { it.acceptedIssuers.toList() }.toTypedArray()
        }
    }
}
