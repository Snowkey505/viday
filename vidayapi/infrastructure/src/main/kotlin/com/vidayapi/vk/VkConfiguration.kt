package com.vidayapi.vk

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.EnableScheduling

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class VkConfiguration {
    @Bean
    fun vkWorker(
        jdbc: JdbcTemplate,
        @Value("\${viday.vk.mode:disabled}") mode: String,
        @Value("\${viday.vk.base-url:}") baseUrl: String,
        @Value("\${viday.vk.access-token:}") token: String,
        @Value("\${viday.vk.api-version:5.199}") version: String,
    ): VkNotificationWorker? {
        require(mode in setOf("disabled", "mock", "real")) { "Invalid VK mode" }
        if (mode == "disabled") return null
        require(token.isNotBlank()) { "VK access token is required" }
        // Never send the real community key to an arbitrary host.
        if (mode == "real") require(baseUrl.trimEnd('/') == "https://api.vk.com/method") {
            "Real VK mode requires https://api.vk.com/method"
        }
        if (mode == "mock") require(token == "lr8-mock-token" && baseUrl.isNotBlank()) {
            "Mock mode requires the dummy token and a mock URL"
        }
        return VkNotificationWorker(jdbc, VkMessagesClient(baseUrl, token, version))
    }
}
