package com.copland.audiobridge

import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import org.json.JSONObject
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
        if (conn == null || message.isNullOrBlank()) return
        runCatching {
            val req = JSONObject(message)
            when (req.optString("cmd")) {
                "get_config" -> {
                    conn.send(statusReply("config").toString())
                }
                "get_status" -> {
                    conn.send(statusReply("status").toString())
                }
                "set_config" -> {
                    val patch = req.optJSONObject("config") ?: JSONObject()
                    ConfigStore.updateConfig(patch)
                    conn.send(statusReply("config_ok").toString())
                }
                "reset_config" -> {
                    ConfigStore.resetConfig()
                    conn.send(statusReply("config_ok").toString())
                }
                "set_shader" -> {
                    val code = req.optString("code", "")
                    if (code.isNotBlank()) {
                        ConfigStore.setCustomShader(code)
                        conn.send(statusReply("shader_updated").toString())
                    } else {
                        conn.send(JSONObject().put("type", "error").put("err", "empty code").toString())
                    }
                }
                "reset_shader" -> {
                    ConfigStore.clearCustomShader()
                    conn.send(statusReply("shader_reset").toString())
                }
            }
        }.onFailure { ex ->
            conn.send(JSONObject().put("type", "error").put("err", ex.message ?: "bad json").toString())
        }
    }

    private fun statusReply(type: String): JSONObject {
        return JSONObject().apply {
            put("type", type)
            put("config", ConfigStore.config.toJson())
            put("audioRunning", AudioBridgeService.currentState.running)
            put("clients", connections.size)
            put("level", AudioBridgeService.liveLevel.toDouble())
            put("bass", AudioBridgeService.liveBass.toDouble())
            put("mid", AudioBridgeService.liveMid.toDouble())
            put("high", AudioBridgeService.liveHigh.toDouble())
            put("wallVisible", ConfigStore.wallVisible)
            put("wallWidth", ConfigStore.wallWidth)
            put("wallHeight", ConfigStore.wallHeight)
            put("wallUsingShader", ConfigStore.wallUsingShader)
            put("wallShaderErr", ConfigStore.wallShaderErr)
            put("wallLastErr", ConfigStore.wallLastErr)
            put("hasCustomShader", ConfigStore.customShader != null)
        }
    }

    override fun onError(conn: WebSocket?, ex: Exception?) {
        ex?.message?.let { onErrorMsg(it) }
    }

    fun hasClients(): Boolean = connections.isNotEmpty()

    fun sendFrame(json: String) {
        if (hasClients()) {
            broadcast(json)
        }
    }
}
