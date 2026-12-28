package dev.hydra.soulofmuse.network

import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/**
 * Replaceable outbound WebSocket transport interface.
 *
 * Keeps the blind relay completely swappable and enables deterministic JVM
 * tests with a fake/in-memory relay that asserts only ciphertext crosses it.
 */
interface RelayTransport {
    fun connect(url: String, listener: Listener)
    fun sendText(text: String): Boolean
    fun sendBinary(bytes: ByteArray): Boolean
    fun close(code: Int = 1000, reason: String = "closed")

    interface Listener {
        fun onOpen()
        fun onText(text: String)
        fun onBinary(bytes: ByteArray)
        fun onClosed(code: Int, reason: String)
        fun onFailure(error: Throwable)
    }
}

/**
 * Production outbound `wss://` WebSocket client backed by OkHttp with TLS
 * verification and periodic ping/pong heartbeats (no wake-lock abuse).
 */
class OkHttpRelayTransport(
    heartbeatSeconds: Long = 25L,
) : RelayTransport {
    private val client: OkHttpClient = OkHttpClient.Builder()
        .pingInterval(heartbeatSeconds, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // Long-lived WebSocket
        .build()

    @Volatile
    private var socket: WebSocket? = null

    override fun connect(url: String, listener: RelayTransport.Listener) {
        val request = Request.Builder().url(url).build()
        socket = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    listener.onOpen()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    listener.onText(text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    listener.onBinary(bytes.toByteArray())
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    listener.onClosed(code, reason)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    listener.onFailure(t)
                }
            },
        )
    }

    override fun sendText(text: String): Boolean = socket?.send(text) ?: false

    override fun sendBinary(bytes: ByteArray): Boolean = socket?.send(bytes.toByteString()) ?: false

    override fun close(code: Int, reason: String) {
        val ws = socket
        socket = null
        ws?.close(code, reason)
    }
}
