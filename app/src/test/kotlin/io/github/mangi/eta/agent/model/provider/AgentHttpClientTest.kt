package io.github.mangi.eta.agent.model.provider

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ProtocolException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentHttpClientTest {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    @Test
    fun modelClientUsesDedicatedPoolAndKeepsConnectionFailureRetryDisabled() {
        assertFalse(AgentHttpClient.modelClient.retryOnConnectionFailure)
        assertNotSame(AgentHttpClient.client.connectionPool, AgentHttpClient.modelClient.connectionPool)
        val compaction = AgentHttpClient.modelClient(ProviderRequestPurpose.COMPACTION)
        assertFalse(compaction.retryOnConnectionFailure)
        assertSame(AgentHttpClient.modelClient.connectionPool, compaction.connectionPool)
    }

    @Test
    fun transparentlyReconnectsOnceWhenPooledConnectionIsStale() {
        val connections = AtomicInteger(0)
        withRawServer(
            onConnection = { index, socket ->
                connections.incrementAndGet()
                if (index == 0) {
                    readHttpRequest(socket)
                    writeKeepAliveOk(socket, "first")
                    // 复用同一条连接发送第二个请求时直接断连，模拟对端或 NAT 静默关闭的旧连接。
                    readHttpRequest(socket)
                    socket.close()
                } else {
                    readHttpRequest(socket)
                    writeKeepAliveOk(socket, "recovered")
                }
            },
        ) { baseUrl ->
            val client = AgentHttpClient.createModelClient()
            assertEquals("first", postJson(client, baseUrl, """{"turn":1}"""))
            assertEquals("recovered", postJson(client, baseUrl, """{"turn":2}"""))
            assertEquals(2, connections.get())
        }
    }

    @Test
    fun doesNotSilentlyRetryFreshConnectionFailure() {
        val connections = AtomicInteger(0)
        withRawServer(
            onConnection = { _, socket ->
                connections.incrementAndGet()
                readHttpRequest(socket)
                socket.close()
            },
        ) { baseUrl ->
            val client = AgentHttpClient.createModelClient()
            assertThrows(IOException::class.java) {
                postJson(client, baseUrl, """{"turn":1}""")
            }
            assertEquals(1, connections.get())
        }
    }

    @Test
    fun doesNotSilentlyRetryTimeoutOnPooledConnection() {
        val connections = AtomicInteger(0)
        val releaseServer = CountDownLatch(1)
        withRawServer(
            onConnection = { _, socket ->
                connections.incrementAndGet()
                readHttpRequest(socket)
                writeKeepAliveOk(socket, "first")
                readHttpRequest(socket)
                releaseServer.await(5, TimeUnit.SECONDS)
                socket.close()
            },
        ) { baseUrl ->
            val client = AgentHttpClient.createModelClient()
                .newBuilder()
                .readTimeout(150, TimeUnit.MILLISECONDS)
                .build()
            try {
                assertEquals("first", postJson(client, baseUrl, """{"turn":1}"""))
                assertThrows(SocketTimeoutException::class.java) {
                    postJson(client, baseUrl, """{"turn":2}""")
                }
                assertEquals(1, connections.get())
            } finally {
                releaseServer.countDown()
            }
        }
    }

    @Test
    fun doesNotSilentlyRetrySlowDropAfterStaleResponseWindowOnPooledConnection() {
        val connections = AtomicInteger(0)
        val clockNanos = AtomicLong(1_000_000_000L)
        val awaitingSecondRequestEnd = AtomicBoolean(false)
        val secondRequestEndRecorded = CountDownLatch(1)
        val nanoTime: () -> Long = {
            val now = clockNanos.get()
            if (awaitingSecondRequestEnd.compareAndSet(true, false)) {
                secondRequestEndRecorded.countDown()
            }
            now
        }
        withRawServer(
            onConnection = { index, socket ->
                connections.incrementAndGet()
                if (index == 0) {
                    readHttpRequest(socket)
                    writeKeepAliveOk(socket, "first")
                    readHttpRequest(socket)
                    // 等客户端 requestBodyEnd 记录起算时间后再推进时钟并断连，避免线程调度竞态。
                    if (secondRequestEndRecorded.await(5, TimeUnit.SECONDS)) {
                        clockNanos.addAndGet(TimeUnit.SECONDS.toNanos(5))
                    }
                    socket.close()
                } else {
                    readHttpRequest(socket)
                    socket.close()
                }
            },
        ) { baseUrl ->
            val client = AgentHttpClient.createModelClient(
                stalePoolResponseWindowMs = 2_000L,
                nanoTime = nanoTime,
            )
            assertEquals("first", postJson(client, baseUrl, """{"turn":1}"""))
            awaitingSecondRequestEnd.set(true)
            assertThrows(IOException::class.java) {
                postJson(client, baseUrl, """{"turn":2}""")
            }
            assertEquals(0L, secondRequestEndRecorded.count)
            assertEquals(1, connections.get())
        }
    }

    @Test
    fun doesNotSilentlyRetryProtocolErrorOnPooledConnection() {
        val connections = AtomicInteger(0)
        withRawServer(
            onConnection = { _, socket ->
                connections.incrementAndGet()
                readHttpRequest(socket)
                writeKeepAliveOk(socket, "first")
                readHttpRequest(socket)
                socket.getOutputStream().write("NOT_VALID_HTTP\r\n\r\n".toByteArray())
                socket.getOutputStream().flush()
                socket.close()
            },
        ) { baseUrl ->
            val client = AgentHttpClient.createModelClient()
            assertEquals("first", postJson(client, baseUrl, """{"turn":1}"""))
            assertThrows(ProtocolException::class.java) {
                postJson(client, baseUrl, """{"turn":2}""")
            }
            assertEquals(1, connections.get())
        }
    }

    @Test
    fun capsTransparentStalePoolRetryToSingleAttempt() {
        val connections = AtomicInteger(0)
        withRawServer(
            onConnection = { index, socket ->
                connections.incrementAndGet()
                if (index == 0) {
                    readHttpRequest(socket)
                    writeKeepAliveOk(socket, "first")
                    readHttpRequest(socket)
                    socket.close()
                } else {
                    readHttpRequest(socket)
                    socket.close()
                }
            },
        ) { baseUrl ->
            val client = AgentHttpClient.createModelClient()
            assertEquals("first", postJson(client, baseUrl, """{"turn":1}"""))
            val failure = assertThrows(IOException::class.java) {
                postJson(client, baseUrl, """{"turn":2}""")
            }
            assertEquals(2, connections.get())
            assertTrue(failure.suppressed.isNotEmpty())
        }
    }

    private fun postJson(client: okhttp3.OkHttpClient, url: String, payload: String): String {
        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(jsonMediaType))
            .build()
        return client.newCall(request).execute().use { response ->
            assertEquals(200, response.code)
            response.body.string()
        }
    }

    private fun withRawServer(
        onConnection: (index: Int, socket: Socket) -> Unit,
        block: (baseUrl: String) -> Unit,
    ) {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newCachedThreadPool()
        val acceptIndex = AtomicInteger(0)
        val acceptFuture = executor.submit {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                val idx = acceptIndex.getAndIncrement()
                executor.submit {
                    try {
                        socket.use { onConnection(idx, it) }
                    } catch (_: IOException) {
                        // 测试结束或客户端主动关闭时的正常中断。
                    }
                }
            }
        }
        try {
            block("http://127.0.0.1:${server.localPort}/v1/chat/completions")
        } finally {
            server.close()
            acceptFuture.cancel(true)
            executor.shutdownNow()
        }
    }

    private fun readHttpRequest(socket: Socket) {
        val input = socket.getInputStream()
        var contentLength = 0
        while (true) {
            val line = readLineCrLf(input) ?: break
            if (line.isEmpty()) break
            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
            }
        }
        var remaining = contentLength
        val buffer = ByteArray(1024)
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read < 0) break
            remaining -= read
        }
    }

    private fun readLineCrLf(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') {
                    sb.setLength(sb.length - 1)
                }
                return sb.toString()
            }
            sb.append(b.toChar())
        }
    }

    private fun writeKeepAliveOk(socket: Socket, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val response = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Connection: keep-alive\r\n")
            append("\r\n")
        }.toByteArray(Charsets.US_ASCII)
        val output = socket.getOutputStream()
        output.write(response)
        output.write(bytes)
        output.flush()
    }
}
