package com.copland.audiobridge

import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import java.net.InetSocketAddress

class BridgeWebSocketServer(
    port: Int,
    private val onClientCount: (Int) -> Unit,
    private val onErrorMsg: (String) -> Unit
) : WebSocketServer(InetSocketAddress("127.0.0.1", port)) {

    init {
        isReuseAddr = true
        connectionLostTimeout = 10
    }

    override fun onStart() {
        onClientCount(connections.size)
    }

    override fun onOpen(conn: WebSocket?, handshake: ClientHandshake?) {
        onClientCount(connections.size)
    }

    override fun onClose(conn: WebSocket?, code: Int, reason: String?, remote: Boolean) {
        onClientCount(connections.size)
    }

    override fun onMessage(conn: WebSocket?, message: String?) {
        // Widget only consumes outbound JSON frames.
    }

    override fun onError(conn: WebSocket?, ex: Exception?) {
        ex?.message?.let { onErrorMsg(it) }
    }

    fun clientCount(): Int = connections.size

    fun sendFrame(json: String) {
        if (connections.isNotEmpty()) {
            broadcast(json)
        }
    }
}
