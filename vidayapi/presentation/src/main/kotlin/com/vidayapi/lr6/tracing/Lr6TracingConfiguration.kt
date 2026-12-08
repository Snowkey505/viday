package com.vidayapi.lr6.tracing

import io.micrometer.core.instrument.MeterRegistry
import io.opentelemetry.sdk.trace.export.SpanExporter
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * Трассировка ЛР6 поверх OpenTelemetry.
 *
 * Достаточно объявить бин `SpanExporter`: авто-конфигурация Spring Boot 4
 * (`OpenTelemetryTracingAutoConfiguration`) сама создаёт `SdkTracerProvider`,
 * `Sampler` (из `management.tracing.sampling.probability`) и `BatchSpanProcessor`.
 * Micrometer bridge превращает HTTP-observation в OpenTelemetry-спаны, а
 * `LogCorrelationEnvironmentPostProcessor` кладёт traceId/spanId в MDC —
 * поэтому логи и спаны можно сопоставить.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(Lr6TracingProperties::class)
@ConditionalOnProperty(prefix = "viday.tracing", name = ["enabled"], havingValue = "true")
class Lr6TracingConfiguration {

    @Bean
    fun lr6SpanExporter(properties: Lr6TracingProperties, meterRegistry: MeterRegistry): SpanExporter =
        Lr6FileSpanExporter(properties.file, meterRegistry)
}
