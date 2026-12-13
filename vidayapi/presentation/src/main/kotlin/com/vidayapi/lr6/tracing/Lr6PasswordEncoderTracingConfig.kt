package com.vidayapi.lr6.tracing

import com.vidayapi.port.PasswordEncoder
import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationRegistry
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Primary

/**
 * Дочерний спан вокруг BCrypt-проверки пароля — самая дорогая операция сценария
 * ЛР4 (`login`, p95 до 6 с под нагрузкой). Спан позволяет увидеть в трассировке,
 * сколько времени ушло именно на проверку пароля, а не на БД/сеть.
 *
 * Включён только вместе с трассировкой; пароль и хеш НЕ попадают в атрибуты.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "viday.tracing", name = ["enabled"], havingValue = "true")
class Lr6PasswordEncoderTracingConfig {

    @Bean
    @Primary
    fun tracedPasswordEncoder(
        @Qualifier("passwordEncoder") delegate: PasswordEncoder,
        observationRegistry: ObservationRegistry,
    ): PasswordEncoder = object : PasswordEncoder {
        override fun encode(rawPassword: String): String = delegate.encode(rawPassword)

        override fun matches(rawPassword: String, encodedPassword: String): Boolean {
            val observation = Observation.createNotStarted("lr6.password.check", observationRegistry)
                .lowCardinalityKeyValue("password.operation", "matches")
            observation.start()
            val scope = observation.openScope()
            try {
                val matched = delegate.matches(rawPassword, encodedPassword)
                observation.lowCardinalityKeyValue("password.matched", matched.toString())
                return matched
            } catch (t: Throwable) {
                observation.error(t)
                throw t
            } finally {
                scope.close()
                observation.stop()
            }
        }
    }
}
