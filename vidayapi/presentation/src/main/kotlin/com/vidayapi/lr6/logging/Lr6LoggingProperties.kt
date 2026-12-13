package com.vidayapi.lr6.logging

import org.springframework.boot.context.properties.ConfigurationProperties

/** Режим логирования ЛР6: default (по умолчанию) или extended (расширенный). */
@ConfigurationProperties(prefix = "viday.logging")
class Lr6LoggingProperties {
    var extended: Boolean = false
}
