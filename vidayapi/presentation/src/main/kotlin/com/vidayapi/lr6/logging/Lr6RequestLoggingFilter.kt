package com.vidayapi.lr6.logging

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import mu.KotlinLogging
import org.slf4j.MDC
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.web.filter.OncePerRequestFilter

private val log = KotlinLogging.logger {}

/**
 * Расширенное логирование: одна структурированная строка на запрос с корреляцией
 * traceId/spanId. Тела запросов НЕ логируются (там пароли и коды 2FA).
 */
class Lr6RequestLoggingFilter : OncePerRequestFilter(), Ordered {

    override fun getOrder(): Int = Ordered.HIGHEST_PRECEDENCE + 20

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val started = System.nanoTime()
        try {
            filterChain.doFilter(request, response)
        } finally {
            val elapsedMs = (System.nanoTime() - started) / 1_000_000.0
            val traceId = MDC.get("traceId") ?: "-"
            val spanId = MDC.get("spanId") ?: "-"
            // kotlin-logging не поддерживает {} placeholders — собираем строку явно.
            log.info {
                "lr6.request method=${request.method} uri=${request.requestURI} " +
                    "status=${response.status} duration_ms=${"%.3f".format(elapsedMs)} " +
                    "traceId=$traceId spanId=$spanId"
            }
        }
    }
}

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(Lr6LoggingProperties::class)
@ConditionalOnProperty(prefix = "viday.logging", name = ["extended"], havingValue = "true")
class Lr6RequestLoggingConfiguration {
    @Bean
    fun lr6RequestLoggingFilter() = Lr6RequestLoggingFilter()
}
