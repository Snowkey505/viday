package com.vidayapi.vk

import tools.jackson.databind.json.JsonMapper
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

sealed interface VkSendResult {
    data class Sent(val messageId: Long) : VkSendResult
    data class Rejected(val code: String, val retryable: Boolean = false) : VkSendResult
}

/** VK method contract: POST form, a single user_id, positive stable random_id. */
class VkMessagesClient(
    baseUrl: String,
    private val token: String,
    private val version: String = "5.199",
    private val timeout: Duration = Duration.ofSeconds(5),
) {
    private val endpoint = URI.create(baseUrl.trimEnd('/') + "/messages.send")
    private val http = HttpClient.newBuilder().connectTimeout(timeout)
        .followRedirects(HttpClient.Redirect.NEVER).build()
    private val json = JsonMapper.builder().build()

    fun send(userId: Long, randomId: Int, message: String): VkSendResult {
        val form = mapOf("user_id" to userId.toString(), "random_id" to randomId.toString(),
            "message" to message, "access_token" to token, "v" to version)
            .entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, StandardCharsets.UTF_8)}" }
        val request = HttpRequest.newBuilder(endpoint).timeout(timeout)
            .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            .POST(HttpRequest.BodyPublishers.ofString(form)).build()
        return try {
            val response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
            if (response.statusCode() != 200) {
                VkSendResult.Rejected("HTTP_${response.statusCode()}",
                    response.statusCode() == 429 || response.statusCode() >= 500)
            } else {
                decode(response.body())
            }
        } catch (_: IOException) {
            VkSendResult.Rejected("NETWORK", true)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            VkSendResult.Rejected("INTERRUPTED", true)
        }
    }

    private fun decode(body: String): VkSendResult = try {
        val root = json.readTree(body)
        val error = root.get("error")
        val response = root.get("response")
        when {
            error != null -> {
                val code = error.path("error_code").asInt(-1)
                VkSendResult.Rejected("VK_$code", code in setOf(1, 6, 9, 10, 29))
            }
            response != null && response.isIntegralNumber && response.asLong() > 0 ->
                VkSendResult.Sent(response.asLong())
            else -> VkSendResult.Rejected("INVALID_RESPONSE", true)
        }
    } catch (_: Exception) {
        // Never log a raw VK response: error.request_params may contain access_token.
        VkSendResult.Rejected("INVALID_RESPONSE", true)
    }
}
