package com.vidayapi.vk

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

class VkMessagesClientTest {
    private lateinit var server: HttpServer
    private lateinit var client: VkMessagesClient
    private var response = """{"response":42}"""
    private var status = 200
    private var received = mapOf<String, String>()

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/method/messages.send") { exchange ->
            assertEquals("POST", exchange.requestMethod)
            received = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
                .split('&').associate { field ->
                    val (key, value) = field.split('=', limit = 2)
                    key to URLDecoder.decode(value, StandardCharsets.UTF_8)
                }
            val bytes = response.toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        client = VkMessagesClient("http://127.0.0.1:${server.address.port}/method", "lr8-mock-token")
    }

    @AfterEach
    fun stop() {
        server.stop(0)
    }

    @Test
    fun `encodes request and parses positive message id`() {
        val text = "У автора новое видео: A&B + C"
        assertEquals(VkSendResult.Sent(42), client.send(123L, 456, text))
        assertEquals(
            mapOf(
                "user_id" to "123",
                "random_id" to "456",
                "message" to text,
                "v" to "5.199",
                "access_token" to "lr8-mock-token",
            ),
            received,
        )
    }

    @Test
    fun `VK errors arrive with HTTP 200`() {
        response = """{"error":{"error_code":901,"error_msg":"denied"}}"""
        assertEquals(VkSendResult.Rejected("VK_901"), client.send(123, 456, "test"))
        response = """{"error":{"error_code":6,"error_msg":"rate limit"}}"""
        assertEquals(VkSendResult.Rejected("VK_6", true), client.send(123, 456, "test"))
    }

    @Test
    fun `temporary HTTP and invalid responses are retryable`() {
        status = 503
        assertEquals(VkSendResult.Rejected("HTTP_503", true), client.send(123, 456, "test"))
        status = 200
        response = "not json"
        assertEquals(VkSendResult.Rejected("INVALID_RESPONSE", true), client.send(123, 456, "test"))
    }
}
