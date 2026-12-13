package com.vidayapi.lr6.tracing

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Настройки трассировки ЛР6. Включается только явным значением
 * `VIDAY_TRACING_ENABLED=true` (или `viday.tracing.enabled=true`), чтобы
 * режим "без трассировки" был честной точкой сравнения.
 *
 * Размер батча, очереди и период флаша задаются стандартными свойствами
 * `management.opentelemetry.tracing.export.*`, сэмплинг — `management.tracing.sampling.probability`.
 */
@ConfigurationProperties(prefix = "viday.tracing")
class Lr6TracingProperties {
    /** Включить экспорт спанов. При false бин экспортёра не создаётся. */
    var enabled: Boolean = false

    /** Куда писать NDJSON со спанами (относительно рабочего каталога процесса). */
    var file: String = "logs/traces.ndjson"
}
