package com.capstone.snapspot.net

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * `Call.await()` must leave nothing on the socket for its caller: callers resume on the main thread, where Android
 * forbids network I/O. Reading or closing a response that still held the connection there crashed the app.
 */
class HttpAwaitTest {
    private lateinit var server: MockWebServer
    private val client = OkHttpClient()

    @BeforeEach
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @AfterEach
    fun tearDown() = server.shutdown()

    private fun call() = client.newCall(Request.Builder().url(server.url("/")).build())

    @Test
    fun `the body is in memory when await returns`() = runBlocking {
        // Slow enough that the body is still on its way when the headers arrive.
        server.enqueue(MockResponse().setBody("가".repeat(40_000)).throttleBody(8_192, 20, TimeUnit.MILLISECONDS))
        val res = call().await()
        assertTrue(res.body!!.source() is Buffer, "the body still reads from the connection")
        assertEquals(40_000, res.body!!.string().length)
        res.close()
    }

    @Test
    fun `an error answer keeps its code and body`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"errorType":"AccessDeniedError"}"""))
        val res = call().await()
        assertEquals(401, res.code)
        assertTrue(res.body!!.source() is Buffer)
        assertEquals("""{"errorType":"AccessDeniedError"}""", res.body!!.string())
    }

    @Test
    fun `a body that breaks off is an IOException`() {
        server.enqueue(MockResponse().setBody("x".repeat(40_000)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        assertThrows<IOException> { runBlocking { call().await() } }
        Unit
    }

    @Test
    fun `cancelling the coroutine cancels the request`() = runBlocking {
        // Short enough that the test server is done with it before it shuts down.
        server.enqueue(MockResponse().setBody("late").setHeadersDelay(1, TimeUnit.SECONDS))
        val call = call()
        assertNull(withTimeoutOrNull(200) { call.await() })
        assertTrue(call.isCanceled())
    }

    @Test
    fun `a request cancelled while its body arrives is cancelled, not answered`() = runBlocking {
        // Headers at once, body over about two seconds: the cancel lands while the body is being read.
        server.enqueue(MockResponse().setBody("x".repeat(400_000)).throttleBody(4_096, 20, TimeUnit.MILLISECONDS))
        val call = call()
        assertNull(withTimeoutOrNull(300) { call.await() })
        assertTrue(call.isCanceled())
    }
}
