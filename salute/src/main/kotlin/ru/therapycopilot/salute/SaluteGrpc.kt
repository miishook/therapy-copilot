package ru.therapycopilot.salute

import io.grpc.CallOptions
import io.grpc.ClientInterceptors
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.MethodDescriptor
import io.grpc.Status
import io.grpc.okhttp.OkHttpChannelBuilder
import io.grpc.stub.ClientCalls
import io.grpc.stub.MetadataUtils
import io.grpc.stub.StreamObserver
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

class SaluteGrpc(
    private val trustPem: List<ByteArray>,
    private val host: String = SaluteProto.HOST,
    private val port: Int = SaluteProto.PORT,
) {
    fun open(accessToken: String, listener: SaluteListener): SaluteCall {
        val channel = OkHttpChannelBuilder.forAddress(host, port)
            .sslSocketFactory(sslContext().socketFactory)
            .build()
        val headers = Metadata()
        headers.put(AUTH, "Bearer $accessToken")
        val intercepted = ClientInterceptors.intercept(channel, MetadataUtils.newAttachHeadersInterceptor(headers))
        val call = SaluteCall(channel, listener)
        val requests = ClientCalls.asyncBidiStreamingCall(
            intercepted.newCall(METHOD, CallOptions.DEFAULT),
            call.responses,
        )
        call.attach(requests)
        call.send(SaluteProto.optionsRequest())
        return call
    }

    private fun sslContext(): SSLContext {
        val store = KeyStore.getInstance(KeyStore.getDefaultType())
        store.load(null)
        val factory = CertificateFactory.getInstance("X.509")
        trustPem.forEachIndexed { index, pem ->
            store.setCertificateEntry("ca$index", factory.generateCertificate(pem.inputStream()))
        }
        val system = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        system.init(null as KeyStore?)
        val extra = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        extra.init(store)
        val managers = system.trustManagers.filterIsInstance<X509TrustManager>() +
            extra.trustManagers.filterIsInstance<X509TrustManager>()
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(CombinedTrust(managers)), null) }
    }

    companion object {
        private val AUTH = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)
        private val METHOD: MethodDescriptor<ByteArray, ByteArray> = MethodDescriptor.newBuilder<ByteArray, ByteArray>()
            .setType(MethodDescriptor.MethodType.BIDI_STREAMING)
            .setFullMethodName(SaluteProto.METHOD)
            .setRequestMarshaller(Bytes)
            .setResponseMarshaller(Bytes)
            .build()
    }
}

interface SaluteListener {
    fun onResponse(response: SaluteResponse)
    fun onClosed(status: Status)
}

class SaluteCall(
    private val channel: ManagedChannel,
    listener: SaluteListener,
) {
    @Volatile private var closed = false
    private lateinit var requests: StreamObserver<ByteArray>

    val responses = object : StreamObserver<ByteArray> {
        override fun onNext(value: ByteArray) {
            listener.onResponse(SaluteProto.parseResponse(value))
        }

        override fun onError(error: Throwable) {
            closed = true
            listener.onClosed(Status.fromThrowable(error))
            channel.shutdownNow()
        }

        override fun onCompleted() {
            closed = true
            listener.onClosed(Status.OK)
            channel.shutdown()
        }
    }

    fun attach(observer: StreamObserver<ByteArray>) {
        requests = observer
    }

    fun send(message: ByteArray) {
        if (closed) throw SaluteException("Поток SaluteSpeech уже закрыт.")
        requests.onNext(message)
    }

    fun finish() {
        if (!closed) runCatching { requests.onCompleted() }
        channel.shutdown()
        channel.awaitTermination(3, TimeUnit.SECONDS)
    }

    fun cancel() {
        closed = true
        channel.shutdownNow()
    }
}

private object Bytes : MethodDescriptor.Marshaller<ByteArray> {
    override fun stream(value: ByteArray): InputStream = ByteArrayInputStream(value)
    override fun parse(stream: InputStream): ByteArray = stream.readBytes()
}

private class CombinedTrust(private val managers: List<X509TrustManager>) : X509TrustManager {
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
