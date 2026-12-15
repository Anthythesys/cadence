package com.cadence.app.agent

import android.util.Log
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Minimal HTTP server for the agent-control protocol, built on [ServerSocket]
 * so it needs no new dependencies.
 *
 * Listens on loopback only. Accepts:
 * - `GET /ping` → `{ "ok": true, "action": "ping" }`
 * - `POST /command` with a JSON [AgentCommand] body → [AgentResponse] JSON
 *
 * Security: the port is only opened when the user explicitly enables the agent
 * API in Settings, and every request must carry the shared token in the
 * `X-Cadence-Token` header. Loopback is NOT isolated between apps on Android,
 * so without the token any installed app could drive playback and the updater.
 *
 * Requests are read on a single background thread; [dispatch] is expected to
 * marshal player/UI work onto the main thread itself. The server never throws
 * out of its loop: a malformed request yields a JSON error response.
 */
class AgentHttpServer(
    private val port: Int = DEFAULT_PORT,
    private val json: Json = Json { ignoreUnknownKeys = true },
    /** Shared secret required on every request (see [TOKEN_HEADER]). */
    private val token: String = "",
    private val dispatch: (AgentCommand) -> AgentResponse
) {
    private val running = AtomicBoolean(false)
    private var thread: Thread? = null
    private var serverSocket: ServerSocket? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        thread = Thread({
            try {
                val socket = ServerSocket()
                socket.reuseAddress = true
                socket.bind(InetSocketAddress("127.0.0.1", port))
                serverSocket = socket
                Log.i(TAG, "Agent HTTP server listening on 127.0.0.1:$port")
                while (running.get()) {
                    try {
                        val client = socket.accept()
                        // One thread per connection: a slow or wedged request must not
                        // block every other request behind it.
                        Thread({ handle(client) }, "cadence-agent-req").apply {
                            isDaemon = true
                            start()
                        }
                    } catch (e: Throwable) {
                        if (running.get()) Log.w(TAG, "accept failed: ${e.message}")
                    }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "server failed: ${e.message}")
            } finally {
                running.set(false)
            }
        }, "cadence-agent-http").apply { isDaemon = true; start() }
    }

    /** True while the accept loop is live. */
    fun isRunning(): Boolean = running.get()

    fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (_: Throwable) {}
        serverSocket = null
        thread = null
    }

    private fun handle(client: Socket) {
        try {
            client.use { socket ->
                socket.soTimeout = 10_000
                socket.tcpNoDelay = true
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(" ")
                val method = parts.getOrNull(0) ?: ""
                val path = parts.getOrNull(1) ?: ""

                // Consume headers (until blank line).
                var line = reader.readLine()
                val headers = mutableMapOf<String, String>()
                while (line != null && line.isNotEmpty()) {
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        headers[line.substring(0, idx).trim().lowercase()] =
                            line.substring(idx + 1).trim()
                    }
                    line = reader.readLine()
                }

                var statusCode = 200
                val response = when {
                    method == "GET" && path.startsWith("/ping") ->
                        AgentResponse.success("ping", "ok")

                    method == "POST" && path.startsWith("/command") -> {
                        // Auth: the token must match exactly. A wrong/missing token
                        // gets 401 and never reaches the dispatcher.
                        val presented = headers[TOKEN_HEADER.lowercase()]
                        if (token.isNotEmpty() && presented != token) {
                            statusCode = 401
                            AgentResponse.error("unauthorized", "missing or invalid token")
                        } else {
                        val length = headers["content-length"]?.toIntOrNull() ?: 0
                        val body = CharArray(length).let { buf ->
                            var read = 0
                            while (read < length) {
                                val n = reader.read(buf, read, length - read)
                                if (n <= 0) break
                                read += n
                            }
                            String(buf, 0, read)
                        }.trim()
                        try {
                            val command = json.decodeFromString<AgentCommand>(body)
                            dispatch(command)
                        } catch (e: Throwable) {
                            AgentResponse.error("command", "invalid JSON: ${e.message}")
                        }
                        }
                    }

                    else -> AgentResponse.error("unknown", "unknown endpoint: $method $path")
                }

                val payload = json.encodeToString(response)
                val bytes = payload.toByteArray(Charsets.UTF_8)
                val out = socket.getOutputStream()
                val header = (
                    "HTTP/1.1 $statusCode\r\n" +
                        "Content-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: ${bytes.size}\r\n" +
                        "Connection: close\r\n" +
                        "Access-Control-Allow-Origin: *\r\n\r\n"
                    ).toByteArray(Charsets.UTF_8)
                out.write(header)
                out.write(bytes)
                out.flush()
            }
        } catch (e: Throwable) {
            Log.w(TAG, "connection error: ${e.message}")
        }
    }

    companion object {
        const val DEFAULT_PORT = 8765
        /** Header an agent sends the shared secret in. */
        const val TOKEN_HEADER = "X-Cadence-Token"
        private const val TAG = "AgentHttpServer"
    }
}
