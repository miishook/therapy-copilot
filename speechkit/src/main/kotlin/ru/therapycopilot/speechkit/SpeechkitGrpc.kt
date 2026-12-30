package ru.therapycopilot.speechkit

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
import java.util.concurrent.TimeUnit

/** One reusable TLS channel. Each RecognizeStreaming call is a separate session. */
class SpeechkitGrpc(
    private val host: String = SpeechkitProto.HOST,
    private val port: Int = SpeechkitProto.PORT,
) {
    private val channel: ManagedChannel = OkHttpChannelBuilder.forAddress(host, port).build()

    fun open(apiKey: String, listener: SpeechkitListener): SpeechkitCall =
        open(apiKey, listener, SpeechkitProto.sessionOptions())

    fun open(apiKey: String, listener: SpeechkitListener, options: ByteArray): SpeechkitCall {
        val headers = Metadata()
        headers.put(AUTH, "Api-Key $apiKey")
        val intercepted = ClientInterceptors.intercept(channel, MetadataUtils.newAttachHeadersInterceptor(headers))
        val call = SpeechkitCall(listener)
        val requests = ClientCalls.asyncBidiStreamingCall(
            intercepted.newCall(METHOD, CallOptions.DEFAULT),
            call.responses,
        )
        call.attach(requests)
        call.send(options)
        return call
    }

    fun shutdown() {
        channel.shutdown()
        channel.awaitTermination(2, TimeUnit.SECONDS)
    }

    companion object {
        private val AUTH = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)
        private val METHOD: MethodDescriptor<ByteArray, ByteArray> = MethodDescriptor.newBuilder<ByteArray, ByteArray>()
            .setType(MethodDescriptor.MethodType.BIDI_STREAMING)
            .setFullMethodName(SpeechkitProto.METHOD)
            .setRequestMarshaller(BytesMarshaller)
            .setResponseMarshaller(BytesMarshaller)
            .build()
    }
}

interface SpeechkitListener {
    fun onEvent(event: SpeechkitEvent)
    fun onClosed(status: Status)
}

class SpeechkitCall(listener: SpeechkitListener) {
    @Volatile private var closed = false
    private lateinit var requests: StreamObserver<ByteArray>

    val responses = object : StreamObserver<ByteArray> {
        override fun onNext(value: ByteArray) {
            listener.onEvent(SpeechkitProto.parseResponse(value))
        }

        override fun onError(error: Throwable) {
            closed = true
            listener.onClosed(Status.fromThrowable(error))
        }

        override fun onCompleted() {
            closed = true
            listener.onClosed(Status.OK)
        }
    }

    fun attach(observer: StreamObserver<ByteArray>) {
        requests = observer
    }

    fun send(message: ByteArray) {
        if (closed) throw SpeechkitException("Поток Yandex SpeechKit уже закрыт.")
        requests.onNext(message)
    }

    fun finish() {
        if (!closed) runCatching { requests.onCompleted() }
    }
}

private object BytesMarshaller : MethodDescriptor.Marshaller<ByteArray> {
    override fun stream(value: ByteArray): InputStream = ByteArrayInputStream(value)
    override fun parse(stream: InputStream): ByteArray = stream.readBytes()
}
