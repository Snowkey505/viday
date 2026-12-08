package com.vidayapi.lr6

import com.vidayapi.lr6.tracing.Lr6FileSpanExporter
import com.vidayapi.lr6.tracing.Lr6Sdk
import com.vidayapi.lr6.tracing.Lr6TracingSupport
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.opentelemetry.api.OpenTelemetry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.lang.management.ManagementFactory

/**
 * ЛР6, требование 2: отдельно считаем процессорное время и память,
 * необходимые непосредственно для операций трассировки.
 *
 * Тест создаёт одинаковое число спанов с реальным OTel SDK + NDJSON-экспортёром
 * и с `OpenTelemetry.noop()`, замеряя CPU-время потока, wall time и выделенные
 * байты. Результат пишется в `presentation/build/lr6/tracing-overhead.json` —
 * в CI файл уходит артефактом вместе с самим NDJSON со спанами.
 */
class TracingOverheadTest {

    @Test
    fun `spans are exported to NDJSON and overhead is measured separately`() {
        val outDir = File(System.getenv("VIDAY_LR6_OUT_DIR") ?: "build/lr6")
        outDir.mkdirs()
        val traceFile = File(System.getenv("VIDAY_TRACING_FILE") ?: File(outDir, "traces-unit.ndjson").path)
        val reportFile = File(outDir, "tracing-overhead.json")
        traceFile.parentFile?.mkdirs()
        if (traceFile.exists()) traceFile.writeText("")

        val registry = SimpleMeterRegistry()
        val exporter = Lr6FileSpanExporter(traceFile.absolutePath, registry)
        val sdk = Lr6TracingSupport.build(exporter, scheduleDelayMs = 100, maxQueueSize = 32_768)

        val warmup = 2_000
        val iterations = 10_000
        val rounds = 4
        val noop = Lr6TracingSupport.noop()
        createSpans(sdk, warmup)
        createSpans(noop, warmup)
        var on = Measurement(0, 0, 0)
        var off = Measurement(0, 0, 0)
        repeat(rounds) { round ->
            val count = iterations / rounds
            if (round % 2 == 0) {
                on += measure { createSpans(sdk, count) }
                off += measure { createSpans(noop, count) }
            } else {
                off += measure { createSpans(noop, count) }
                on += measure { createSpans(sdk, count) }
            }
        }
        sdk.flushAndClose()

        val lines = traceFile.readLines().filter { it.startsWith("{") }
        assertEquals(warmup + iterations, lines.size, "каждый созданный спан должен попасть в NDJSON")
        assertTrue(lines.first().contains("\"traceId\":\""), "в спане должен быть W3C traceId")
        assertTrue(lines.first().contains("lr6.benchmark.span"), "имя спана должно сохраняться")

        val stats = exporter.stats()
        val json = buildJson(
            iterations = iterations,
            warmup = warmup,
            on = on,
            off = off,
            stats = stats,
            spanLines = lines.size,
            traceFile = traceFile.absolutePath,
        )
        reportFile.writeText(json)

        assertEquals(0L, stats.getValue("failures"))
        assertEquals(traceFile.length(), stats.getValue("bytes"))
        assertEquals(1L, stats.getValue("cpu_measurement_available"))
        assertEquals(1L, stats.getValue("allocation_measurement_available"))
        assertTrue(stats.getValue("cpu_nanos") >= 0, "CPU экспортёра учитывается отдельно")
        assertTrue(on.cpuNanos >= 0 && off.cpuNanos >= 0)
    }

    private fun createSpans(otel: OpenTelemetry, count: Int) {
        val tracer = otel.getTracer("lr6-overhead-test", "1.0.0")
        repeat(count) { i ->
            val span = tracer.spanBuilder("lr6.benchmark.span").startSpan()
            span.setAttribute("lr6.iteration", i.toLong())
            span.end()
        }
    }

    private fun createSpans(sdk: Lr6Sdk, count: Int) = createSpans(sdk.openTelemetry, count)

    private data class Measurement(
        val cpuNanos: Long,
        val wallNanos: Long,
        val allocatedBytes: Long,
    ) {
        operator fun plus(other: Measurement) = Measurement(
            cpuNanos + other.cpuNanos, wallNanos + other.wallNanos, allocatedBytes + other.allocatedBytes,
        )
    }

    private fun measure(block: () -> Unit): Measurement {
        val thread = Thread.currentThread()
        val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        check(bean.isThreadCpuTimeSupported && bean.isThreadAllocatedMemorySupported) {
            "ThreadMXBean CPU/allocation measurement is unavailable"
        }
        if (!bean.isThreadCpuTimeEnabled) bean.isThreadCpuTimeEnabled = true
        if (!bean.isThreadAllocatedMemoryEnabled) bean.isThreadAllocatedMemoryEnabled = true
        val cpu0 = bean.getThreadCpuTime(thread.id)
        val alloc0 = bean.getThreadAllocatedBytes(thread.id)
        check(cpu0 >= 0 && alloc0 >= 0)
        val wall0 = System.nanoTime()
        block()
        val wall = System.nanoTime() - wall0
        val cpu = bean.getThreadCpuTime(thread.id) - cpu0
        val allocated = bean.getThreadAllocatedBytes(thread.id) - alloc0
        check(cpu >= 0 && allocated >= 0)
        return Measurement(cpu, wall, allocated)
    }

    private fun buildJson(
        iterations: Int,
        warmup: Int,
        on: Measurement,
        off: Measurement,
        stats: Map<String, Long>,
        spanLines: Int,
        traceFile: String,
    ): String = buildString {
        append("{\n")
        append("  \"iterations\": $iterations,\n")
        append("  \"warmup\": $warmup,\n")
        append("  \"span_lines\": $spanLines,\n")
        append("  \"trace_file\": \"").append(escape(traceFile)).append("\",\n")
        append("  \"tracing_on\": {\n")
        append("    \"cpu_nanos_total\": ").append(on.cpuNanos).append(",\n")
        append("    \"cpu_nanos_per_span\": ").append(on.cpuNanos / iterations).append(",\n")
        append("    \"wall_nanos_per_span\": ").append(on.wallNanos / iterations).append(",\n")
        append("    \"allocated_bytes_per_span\": ").append(on.allocatedBytes / iterations).append("\n")
        append("  },\n")
        append("  \"tracing_off_noop\": {\n")
        append("    \"cpu_nanos_total\": ").append(off.cpuNanos).append(",\n")
        append("    \"cpu_nanos_per_span\": ").append(off.cpuNanos / iterations).append(",\n")
        append("    \"wall_nanos_per_span\": ").append(off.wallNanos / iterations).append(",\n")
        append("    \"allocated_bytes_per_span\": ").append(off.allocatedBytes / iterations).append("\n")
        append("  },\n")
        append("  \"exporter\": {\n")
        var first = true
        for ((key, value) in stats) {
            if (!first) append(",\n")
            first = false
            append("    \"").append(key).append("\": ").append(value)
        }
        append("\n  },\n")
        append("  \"units\": {\"cpu\": \"nanoseconds\", \"memory\": \"allocated bytes\"},\n")
        append("  \"measured_with\": \"ThreadMXBean.getThreadCpuTime / getThreadAllocatedBytes\"\n")
        append("}\n")
    }

    private fun escape(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")
}
