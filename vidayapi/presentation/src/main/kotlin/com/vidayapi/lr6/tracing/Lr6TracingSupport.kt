package com.vidayapi.lr6.tracing

import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.propagation.ContextPropagators
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor
import io.opentelemetry.sdk.trace.export.SpanExporter
import io.opentelemetry.sdk.trace.samplers.Sampler
import java.time.Duration

/** Ручная сборка OTel SDK — используется тестами и микробенчмарком ЛР6. */
data class Lr6Sdk(val openTelemetry: OpenTelemetrySdk, val tracerProvider: SdkTracerProvider) {
    fun flushAndClose() {
        tracerProvider.forceFlush().join(30, java.util.concurrent.TimeUnit.SECONDS)
        tracerProvider.shutdown().join(30, java.util.concurrent.TimeUnit.SECONDS)
        openTelemetry.close()
    }
}

object Lr6TracingSupport {
    fun build(
        exporter: SpanExporter,
        scheduleDelayMs: Long = 1_000,
        maxBatchSize: Int = 512,
        maxQueueSize: Int = 2_048,
        sampler: Sampler = Sampler.alwaysOn(),
    ): Lr6Sdk {
        val processor = BatchSpanProcessor.builder(exporter)
            .setScheduleDelay(Duration.ofMillis(scheduleDelayMs))
            .setMaxExportBatchSize(maxBatchSize)
            .setMaxQueueSize(maxQueueSize)
            .build()
        val provider = SdkTracerProvider.builder()
            .setSampler(sampler)
            .addSpanProcessor(processor)
            .build()
        val otel = OpenTelemetrySdk.builder()
            .setTracerProvider(provider)
            .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
            .build()
        return Lr6Sdk(otel, provider)
    }

    /** Эквивалент режима «трассировка выключена» для сравнения накладных расходов. */
    fun noop(): OpenTelemetry = OpenTelemetry.noop()
}
