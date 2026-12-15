package com.openjarvis.bridge

import android.content.Context
import com.openjarvis.agent.AgentCore
import com.openjarvis.agent.AgentState
import com.openjarvis.graphify.GraphifyRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Local command bridge for the Termux CLI.
 *
 * Security contract:
 * - Listens on the loopback interface only, never on the LAN.
 * - Disabled unless the user explicitly enables it (see [BridgeAuth]).
 * - Every request must carry the bridge token; unauthenticated requests
 *   get no data and cannot reach the agent.
 * - Request size, command length, connection time, and request rate are
 *   all bounded so a local app cannot exhaust memory or spam the agent.
 */
class SocketServer(
    private val context: Context,
    private val agentCore: AgentCore,
    private val graphifyRepo: GraphifyRepository
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var isRunning = false
    @Volatile private var runningPort = 0

    private val rateLimiter = SocketProtocol.RateLimiter(
        maxRequests = MAX_REQUESTS_PER_WINDOW,
        windowMillis = RATE_WINDOW_MILLIS
    )

    companion object {
        const val SOCKET_NAME = "jarvis.port"
        private const val MAX_REQUESTS_PER_WINDOW = 30
        private const val RATE_WINDOW_MILLIS = 60_000L
        private const val CLIENT_TIMEOUT_MILLIS = 5_000
        private const val COMMAND_TIMEOUT_MILLIS = 120_000L
    }

    fun start() {
        if (isRunning) return
        if (!BridgeAuth.isEnabled(context)) return
        isRunning = true
        scope.launch { acceptConnections() }
    }

    fun stop() {
        isRunning = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        runningPort = 0
        BridgeAuth.setPort(context, 0)
        scope.coroutineContext[Job]?.cancelChildren()
    }

    fun getPort(): Int = runningPort

    private suspend fun acceptConnections() = withContext(Dispatchers.IO) {
        try {
            // Loopback only: other devices on the network cannot connect.
            val socket = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
            serverSocket = socket
            runningPort = socket.localPort
            BridgeAuth.setPort(context, runningPort)

            while (isRunning) {
                try {
                    val client = socket.accept()
                    scope.launch { handleClient(client) }
                } catch (e: Exception) {
                    if (isRunning) delay(100)
                }
            }
        } catch (e: Exception) {
            isRunning = false
        }
    }

    private suspend fun handleClient(clientSocket: Socket) = withContext(Dispatchers.IO) {
        try {
            clientSocket.soTimeout = CLIENT_TIMEOUT_MILLIS
            val reader = BufferedReader(InputStreamReader(clientSocket.getInputStream(), Charsets.UTF_8))
            val writer = PrintWriter(
                OutputStreamWriter(clientSocket.getOutputStream(), Charsets.UTF_8),
                true
            )

            val line = readBoundedLine(reader)
            if (line == null) {
                writer.println(SocketProtocol.errorResponse("", "empty or oversized request"))
                return@withContext
            }

            val request = SocketProtocol.parseRequest(line)
            if (request == null) {
                writer.println(SocketProtocol.errorResponse("", "invalid request"))
                return@withContext
            }

            if (!BridgeAuth.isAuthorized(context, request.token)) {
                writer.println(SocketProtocol.errorResponse(request.requestId, "unauthorized"))
                return@withContext
            }

            if (!rateLimiter.tryAcquire(System.currentTimeMillis())) {
                writer.println(SocketProtocol.errorResponse(request.requestId, "rate limit exceeded"))
                return@withContext
            }

            when (request.command.lowercase()) {
                "status" -> handleStatus(writer, request.requestId)
                "history" -> handleHistory(writer, request.requestId)
                "providers" -> handleProviders(writer, request.requestId)
                "memory" -> handleMemory(writer, request.requestId)
                else -> handleCommand(writer, request.requestId, request.command)
            }
            writer.flush()
        } catch (e: Exception) {
            // Never echo exception details or request content to the client.
        } finally {
            runCatching { clientSocket.close() }
        }
    }

    /** Reads one line, refusing anything beyond the protocol size limit. */
    private fun readBoundedLine(reader: BufferedReader): String? {
        val builder = StringBuilder()
        while (true) {
            val ch = reader.read()
            if (ch == -1) break
            if (ch == '\n'.code) break
            builder.append(ch.toChar())
            if (builder.length > SocketProtocol.MAX_REQUEST_LENGTH) return null
        }
        return builder.toString().trim().ifEmpty { null }
    }

    private fun handleStatus(writer: PrintWriter, requestId: String) {
        val accessibilityEnabled =
            com.openjarvis.accessibility.JarvisAccessibilityService.instance != null
        val provider = runCatching { agentCore.getCurrentProviderName() }.getOrDefault("unknown")
        writer.println(
            SocketProtocol.doneResponse(requestId) {
                put("service", "running")
                put("accessibility", accessibilityEnabled)
                put("provider", provider)
                put("port", runningPort)
            }
        )
    }

    private suspend fun handleHistory(writer: PrintWriter, requestId: String) {
        val tasks = graphifyRepo.getRecentTasks(10)
        val result = buildJsonArray {
            tasks.forEach { task ->
                add(buildJsonObject {
                    put("id", task.id)
                    put("command", task.command)
                    put("result", task.result)
                    put("timestamp", task.timestamp)
                })
            }
        }
        writer.println(SocketProtocol.doneResponse(requestId, result))
    }

    private suspend fun handleProviders(writer: PrintWriter, requestId: String) {
        val providers = graphifyRepo.getProviderStats()
        val result = buildJsonArray {
            providers.forEach { provider ->
                add(buildJsonObject {
                    put("name", provider.name)
                    put("useCount", provider.useCount)
                    put("successRate", provider.successRate)
                })
            }
        }
        writer.println(SocketProtocol.doneResponse(requestId, result))
    }

    private suspend fun handleMemory(writer: PrintWriter, requestId: String) {
        val memory = graphifyRepo.buildMemoryContext("")
        writer.println(SocketProtocol.doneResponse(requestId, memory))
    }

    private suspend fun handleCommand(writer: PrintWriter, requestId: String, command: String) {
        var job: Job? = null
        job = scope.launch {
            agentCore.getStateFlow().collectLatest { state ->
                when (state) {
                    is AgentState.Running -> {
                        writer.println(SocketProtocol.progressResponse(requestId, state.step))
                        writer.flush()
                    }
                    is AgentState.Done -> {
                        writer.println(SocketProtocol.doneResponse(requestId, state.result))
                        writer.flush()
                        job?.cancel()
                    }
                    is AgentState.Error -> {
                        writer.println(SocketProtocol.errorResponse(requestId, state.message))
                        writer.flush()
                        job?.cancel()
                    }
                    is AgentState.Idle -> Unit
                }
            }
        }

        agentCore.executeTask(command)

        val finished = withTimeoutOrNull(COMMAND_TIMEOUT_MILLIS) { job?.join() }
        if (finished == null) {
            job?.cancel()
            writer.println(SocketProtocol.errorResponse(requestId, "command timed out"))
            writer.flush()
        }
    }
}

data class SocketRequest(
    val requestId: String,
    val command: String,
    val token: String?
)

/** Pure Kotlin protocol helpers, safe to exercise in local JVM unit tests. */
internal object SocketProtocol {
    const val MAX_REQUEST_LENGTH = 8_192
    const val MAX_COMMAND_LENGTH = 2_000
    const val MAX_REQUEST_ID_LENGTH = 64
    const val MAX_TOKEN_LENGTH = 256

    private val json = Json { ignoreUnknownKeys = true }

    fun parseRequest(line: String): SocketRequest? {
        if (line.length > MAX_REQUEST_LENGTH) return null
        return runCatching {
            val request = json.parseToJsonElement(line).jsonObject
            val command = request["cmd"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val requestId = request["requestId"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val token = request["token"]?.jsonPrimitive?.contentOrNull
            when {
                command.isBlank() || command.length > MAX_COMMAND_LENGTH -> null
                requestId.length > MAX_REQUEST_ID_LENGTH -> null
                token != null && token.length > MAX_TOKEN_LENGTH -> null
                else -> SocketRequest(requestId = requestId, command = command, token = token)
            }
        }.getOrNull()
    }

    fun doneResponse(requestId: String, result: String): String =
        response(requestId, "done") { put("result", result) }

    fun doneResponse(requestId: String, result: kotlinx.serialization.json.JsonElement): String =
        response(requestId, "done") { put("result", result) }

    fun doneResponse(requestId: String, result: JsonObjectBuilder.() -> Unit): String =
        response(requestId, "done") { put("result", buildJsonObject(result)) }

    fun progressResponse(requestId: String, step: String): String =
        response(requestId, "progress") { put("result", step) }

    fun errorResponse(requestId: String, error: String): String =
        response(requestId, "error") { put("result", error) }

    private fun response(
        requestId: String,
        status: String,
        body: JsonObjectBuilder.() -> Unit
    ): String = buildJsonObject {
        put("requestId", requestId)
        put("status", status)
        body()
    }.toString()

    /** Fixed-window limiter; timestamps are injected for unit tests. */
    class RateLimiter(
        private val maxRequests: Int,
        private val windowMillis: Long
    ) {
        private var windowStart = 0L
        private var count = 0

        @Synchronized
        fun tryAcquire(nowMillis: Long): Boolean {
            if (nowMillis - windowStart >= windowMillis) {
                windowStart = nowMillis
                count = 0
            }
            if (count >= maxRequests) return false
            count++
            return true
        }
    }
}

private typealias JsonObjectBuilder = kotlinx.serialization.json.JsonObjectBuilder
