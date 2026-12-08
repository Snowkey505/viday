package com.vidayapi.lr6.tracing

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.sdk.common.CompletableResultCode
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SpanExporter
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.lang.management.ManagementFactory
import java.util.concurrent.atomic.AtomicLong

/**
 * Экспортёр OpenTelemetry, который пишет спаны в NDJSON-файл.
 *
 * Это обычный `SpanExporter` из OTel SDK: он подключается к авто-конфигурации
 * Spring Boot 4 (`spring-boot-starter-opentelemetry`) через бин типа
 * `io.opentelemetry.sdk.trace.export.SpanExporter`. Boot сам создаёт
 * `SdkTracerProvider` + `BatchSpanProcessor`, поэтому дисковый I/O происходит
 * в потоке экспортёра, а не в потоке обрабатывающем HTTP-запрос.
 *
 * Каждая строка — один спан с traceId/spanId/родителем, временем, статусом,
 * атрибутами и событиями. Этого достаточно, чтобы разобрать конкретный запрос
 * и связать его со строками логов (MDC traceId/spanId).
 *
 * Побочно экспортёр считает ресурсы, потраченные **непосредственно** на
 * трассировку: процессорное время и поток выделенных байт на операцию export,
 * число спанов и записанных байт. Метрики доступны через `/actuator/prometheus`
 * с префиксом `viday_tracing_`, а также в JSON-отчёте теста/прогона.
 */
class Lr6FileSpanExporter(
    path: String,
    meterRegistry: MeterRegistry? = null,
) : SpanExporter {

    private val output = File(path)
    private val lock = Any()
    private var writer: BufferedWriter? = null

    private val spansLocal = AtomicLong()
    private val bytesLocal = AtomicLong()
    private val cpuNanosLocal = AtomicLong()
    private val allocatedLocal = AtomicLong()
    private val failuresLocal = AtomicLong()
    private val cpuUnavailable = AtomicLong()
    private val allocationUnavailable = AtomicLong()

    private val spansCounter = counter(meterRegistry, "viday_tracing_spans_total", "Spans exported to NDJSON")
    private val bytesCounter = counter(meterRegistry, "viday_tracing_export_bytes_total", "Bytes written by span exporter")
    private val cpuCounter = counter(meterRegistry, "viday_tracing_export_cpu_seconds_total", "Thread CPU time spent in span export")
    private val allocationCounter = counter(meterRegistry, "viday_tracing_export_allocated_bytes_total", "Bytes allocated while exporting spans")
    private val cpuUnavailableCounter = counter(meterRegistry, "viday_tracing_export_cpu_unavailable_total", "Batches without thread CPU measurement")
    private val allocationUnavailableCounter = counter(meterRegistry, "viday_tracing_export_allocation_unavailable_total", "Batches without allocation measurement")
    private val failureCounter = counter(meterRegistry, "viday_tracing_export_failures_total", "Failed span export batches")

    private val threadBean = ManagementFactory.getThreadMXBean()
    private val allocationBean = threadBean as? com.sun.management.ThreadMXBean

    init {
        output.parentFile?.mkdirs()
    }

    override fun export(spans: MutableCollection<SpanData>): CompletableResultCode {
        if (spans.isEmpty()) return CompletableResultCode.ofSuccess()
        val thread = Thread.currentThread()
        val cpuBefore = threadCpuNanos(thread.id)
        val allocatedBefore = allocatedBytes(thread.id)
        return try {
            var written = 0L
            synchronized(lock) {
                val out = openWriter()
                for (span in spans) {
                    val line = spanToJson(span)
                    out.write(line)
                    out.write('\n'.code)
                    written += line.toByteArray(Charsets.UTF_8).size + 1L
                }
                // Фиксируем батч на диске: после прогона/теста файл можно читать сразу,
                // не дожидаясь закрытия приложения.
                out.flush()
            }
            record(cpuBefore, allocatedBefore, spans.size.toLong(), written)
            CompletableResultCode.ofSuccess()
        } catch (e: IOException) {
            failuresLocal.incrementAndGet()
            failureCounter?.increment()
            CompletableResultCode.ofFailure()
        }
    }

    override fun flush(): CompletableResultCode = try {
        synchronized(lock) { writer?.flush() }
        CompletableResultCode.ofSuccess()
    } catch (e: IOException) {
        CompletableResultCode.ofFailure()
    }

    override fun shutdown(): CompletableResultCode = try {
        synchronized(lock) {
            writer?.flush()
            writer?.close()
            writer = null
        }
        CompletableResultCode.ofSuccess()
    } catch (e: IOException) {
        CompletableResultCode.ofFailure()
    }

    /** Снимок счётчиков для отчёта (используется и в unit-тесте). */
    fun stats(): Map<String, Long> = mapOf(
        "spans" to spansLocal.get(),
        "bytes" to bytesLocal.get(),
        "cpu_nanos" to cpuNanosLocal.get(),
        "allocated_bytes" to allocatedLocal.get(),
        // BatchSpanProcessor queue drops are not observable in this exporter.
        "cpu_measurement_available" to (if (cpuUnavailable.get() == 0L) 1L else 0L),
        "allocation_measurement_available" to (if (allocationUnavailable.get() == 0L) 1L else 0L),
        "failures" to failuresLocal.get(),
    )

    fun outputFile(): File = output

    private fun openWriter(): BufferedWriter {
        var out = writer
        if (out == null) {
            output.parentFile?.mkdirs()
            out = output.bufferedWriter(Charsets.UTF_8)
            writer = out
        }
        return out
    }

    private fun record(cpuBefore: Long, allocatedBefore: Long, count: Long, bytes: Long) {
        val cpu = delta(threadCpuNanos(Thread.currentThread().id), cpuBefore)
        val allocated = delta(allocatedBytes(Thread.currentThread().id), allocatedBefore)
        spansLocal.addAndGet(count)
        bytesLocal.addAndGet(bytes)
        if (cpu >= 0) {
            cpuNanosLocal.addAndGet(cpu)
            cpuCounter?.increment(cpu / 1_000_000_000.0)
        } else {
            cpuUnavailable.incrementAndGet()
            cpuUnavailableCounter?.increment()
        }
        if (allocated >= 0) {
            allocatedLocal.addAndGet(allocated)
            allocationCounter?.increment(allocated.toDouble())
        } else {
            allocationUnavailable.incrementAndGet()
            allocationUnavailableCounter?.increment()
        }
        spansCounter?.increment(count.toDouble())
        bytesCounter?.increment(bytes.toDouble())
    }

    private fun delta(now: Long, before: Long): Long =
        if (now >= 0 && before >= 0 && now >= before) now - before else -1

    private fun threadCpuNanos(threadId: Long): Long = try {
        threadBean.getThreadCpuTime(threadId)
    } catch (_: UnsupportedOperationException) {
        -1
    }

    private fun allocatedBytes(threadId: Long): Long = try {
        allocationBean?.getThreadAllocatedBytes(threadId) ?: -1
    } catch (_: UnsupportedOperationException) {
        -1
    }

    private fun counter(registry: MeterRegistry?, name: String, description: String): Counter? =
        registry?.let { Counter.builder(name).description(description).register(it) }

    private fun spanToJson(span: SpanData): String {
        val sb = StringBuilder(512)
        sb.append('{')
        str(sb, "traceId", span.traceId)
        sb.append(',')
        str(sb, "spanId", span.spanId)
        sb.append(',')
        str(sb, "parentSpanId", span.parentSpanId)
        sb.append(',')
        str(sb, "name", span.name)
        sb.append(',')
        str(sb, "kind", span.kind.name)
        sb.append(',')
        str(sb, "status", span.status.statusCode.name)
        sb.append(',')
        num(sb, "startEpochNanos", span.startEpochNanos)
        sb.append(',')
        num(sb, "endEpochNanos", span.endEpochNanos)
        sb.append(',')
        num(sb, "durationMicros", (span.endEpochNanos - span.startEpochNanos) / 1_000L)
        sb.append(',')
        str(sb, "service", span.resource.getAttribute(SERVICE_NAME) ?: "unknown")
        sb.append(',')
        str(sb, "scope", span.instrumentationScopeInfo.name)
        sb.append(',')
        appendAttributes(sb, span)
        appendEvents(sb, span)
        return sb.toString()
    }

    // ЛР7: сериализация attributes/events вынесена из spanToJson (было CC 10).
    private fun appendAttributes(sb: StringBuilder, span: SpanData) {
        sb.append("\"attributes\":{")
        var first = true
        span.attributes.forEach { key, value ->
            if (!first) sb.append(',')
            first = false
            str(sb, key.key, value?.toString() ?: "")
        }
        sb.append('}')
    }

    private fun appendEvents(sb: StringBuilder, span: SpanData) {
        sb.append(",\"events\":[")
        var firstEvent = true
        for (event in span.events) {
            if (!firstEvent) sb.append(',')
            firstEvent = false
            sb.append('{')
            str(sb, "name", event.name)
            sb.append(',')
            num(sb, "epochNanos", event.epochNanos)
            sb.append(',')
            appendAttributes(sb, event.attributes)
            sb.append('}')
        }
        sb.append("]}")
    }

    private fun appendAttributes(sb: StringBuilder, attributes: io.opentelemetry.api.common.Attributes) {
        sb.append("\"attributes\":{")
        var first = true
        attributes.forEach { key, value ->
            if (!first) sb.append(',')
            first = false
            str(sb, key.key, value?.toString() ?: "")
        }
        sb.append('}')
    }

    private fun str(sb: StringBuilder, key: String, value: String) {
        sb.append('"').append(escape(key)).append("\":\"").append(escape(value)).append('"')
    }

    private fun num(sb: StringBuilder, key: String, value: Long) {
        sb.append('"').append(escape(key)).append("\":").append(value)
    }

    private fun escape(value: String): String {
        val sb = StringBuilder(value.length)
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) sb.append(String.format("\\u%04x", ch.code)) else sb.append(ch)
            }
        }
        return sb.toString()
    }

    private companion object {
        val SERVICE_NAME: AttributeKey<String> = AttributeKey.stringKey("service.name")
    }
}
