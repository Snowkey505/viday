package com.vidayapi.service

import dev.samstevens.totp.code.DefaultCodeGenerator
import dev.samstevens.totp.code.HashingAlgorithm
import dev.samstevens.totp.secret.DefaultSecretGenerator
import dev.samstevens.totp.time.SystemTimeProvider
import org.springframework.stereotype.Component

/**
 * ЛР5: генерация одноразовых кодов подтверждения через реальную OTP-библиотеку
 * (`dev.samstevens.totp`, RFC 6238 / RFC 4226) вместо самописного генератора.
 *
 * Для каждого кода создаётся новый криптостойкий Base32-секрет. Секрет живёт
 * только в памяти вызова и **не сохраняется** — в БД ([AuthChallenge.codeHash])
 * попадает лишь BCrypt-хеш сгенерированного кода. Ни один код не зашит в
 * исходниках, конфигурации или тестах: BDD читает код из доставленного письма.
 *
 * Длина кода фиксирована (6 цифр), что совпадает с форматом письма и с
 * lottery-логикой клиента/тестов.
 */
@Component
class OneTimeCodeService {
    private val secretGenerator = DefaultSecretGenerator()
    private val codeGenerator = DefaultCodeGenerator(HashingAlgorithm.SHA256, CODE_DIGITS)
    private val timeProvider = SystemTimeProvider()

    /** Возвращает свежий 6-значный код, сформированный библиотекой RFC 6238. */
    fun newCode(): String {
        val secret = secretGenerator.generate()
        return codeGenerator.generate(secret, timeProvider.time)
    }

    private companion object {
        const val CODE_DIGITS = 6
    }
}
