package com.openjarvis.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SocketServerTest {
    @Test
    fun requestJsonCanBeParsed() {
        val request = SocketProtocol.parseRequest(
            """{"cmd":"open chrome","requestId":"abc123","token":"secret"}"""
        )
        assertEquals(SocketRequest("abc123", "open chrome", "secret"), request)
    }

    @Test
    fun missingCommandIsRejectedByContract() {
        val request = SocketProtocol.parseRequest("""{"requestId":"abc123"}""")
        assertNull(request)
    }

    @Test
    fun malformedJsonIsRejected() {
        assertNull(SocketProtocol.parseRequest("""{"cmd":"""))
    }

    @Test
    fun oversizedCommandIsRejected() {
        val command = "x".repeat(SocketProtocol.MAX_COMMAND_LENGTH + 1)
        assertNull(SocketProtocol.parseRequest("""{"cmd":"$command"}"""))
    }

    @Test
    fun oversizedRequestIsRejected() {
        val padding = "x".repeat(SocketProtocol.MAX_REQUEST_LENGTH)
        assertNull(SocketProtocol.parseRequest("""{"cmd":"status","pad":"$padding"}"""))
    }

    @Test
    fun tokenComparisonRejectsMissingAndWrongTokens() {
        assertFalse(BridgeAuth.isAuthorized(null, "expected"))
        assertFalse(BridgeAuth.isAuthorized("", "expected"))
        assertFalse(BridgeAuth.isAuthorized("wrong", "expected"))
        assertTrue(BridgeAuth.isAuthorized("expected", "expected"))
    }

    @Test
    fun rateLimiterBlocksAfterWindowBudget() {
        val limiter = SocketProtocol.RateLimiter(maxRequests = 2, windowMillis = 1_000)
        assertTrue(limiter.tryAcquire(0))
        assertTrue(limiter.tryAcquire(100))
        assertFalse(limiter.tryAcquire(200))
        assertTrue(limiter.tryAcquire(1_000))
    }

    @Test
    fun responsesEscapeUserContent() {
        val response = SocketProtocol.doneResponse("id\"1", "line\nbreak")
        assertTrue(response.contains("\\\""))
        assertTrue(response.contains("\\n"))
    }
}
