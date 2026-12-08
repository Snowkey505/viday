package com.vidayapi.service

import com.vidayapi.model.AuthCaptcha
import com.vidayapi.model.CaptchaPurpose
import com.vidayapi.model.Error
import com.vidayapi.model.Result
import com.vidayapi.model.left
import com.vidayapi.model.right
import com.vidayapi.port.AuthRepository
import com.vidayapi.port.PasswordEncoder
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.time.OffsetDateTime
import java.util.Base64
import java.util.UUID
import javax.imageio.ImageIO

/**
 * Одноразовая CAPTCHA для защиты от перебора паролей.
 *
 * Правила:
 *  * картинка генерируется на лету, в БД хранится только BCrypt-хеш ответа;
 *  * CAPTCHA привязана к нормализованному username;
 *  * живёт ограниченное время и имеет лимит неверных вводов;
 *  * после успешного ввода или исчерпания попыток помечается использованной.
 *
 * [CaptchaCreation.answer] возвращается только внутреннему коду (контроллер
 * его не отдаёт клиенту). Это же значение использует BDD-обвязка, чтобы
 * пройти CAPTCHA без OCR.
 */
@Service
class CaptchaService(
    private val authRepository: AuthRepository,
    private val passwordEncoder: PasswordEncoder,
    @Value("\${viday.auth.captcha-ttl-seconds:120}") private val ttlSeconds: Long,
    @Value("\${viday.auth.captcha-max-attempts:3}") private val maxAttempts: Int,
) {
    private val random = SecureRandom()

    fun createCaptcha(username: String): Result<CaptchaCreation> =
        createCaptchaInternal(username, CaptchaPurpose.LOGIN_PASSWORD, null)

    /** CAPTCHA для второго фактора, жёстко привязанная к pre-auth сессии. */
    fun createTwoFactorCaptcha(username: String, sessionHash: String): Result<CaptchaCreation> =
        createCaptchaInternal(username, CaptchaPurpose.LOGIN_2FA, sessionHash)

    private fun createCaptchaInternal(
        username: String,
        purpose: CaptchaPurpose,
        sessionHash: String?,
    ): Result<CaptchaCreation> {
        val normalized = normalizeUsername(username)
        if (normalized.isEmpty()) {
            return Error.ValidationFailed("Username is required for captcha").left()
        }

        val now = OffsetDateTime.now()
        if (sessionHash != null) {
            val invalidated = authRepository.invalidateActiveCaptchasForSession(
                sessionHash,
                CaptchaPurpose.LOGIN_2FA,
                now,
            )
            if (invalidated.isFailure) return Error.StorageFailure.left()
        } else {
            val invalidated = authRepository.invalidateActiveCaptchas(normalized, now)
            if (invalidated.isFailure) return Error.StorageFailure.left()
        }

        val answer = generateAnswer()
        val captcha = AuthCaptcha(
            id = UUID.randomUUID(),
            usernameNormalized = normalized,
            answerHash = passwordEncoder.encode(answer),
            attempts = 0,
            maxAttempts = maxAttempts,
            expiresAt = now.plusSeconds(ttlSeconds),
            purpose = purpose,
            sessionHash = sessionHash,
        )
        val saved = authRepository.createCaptcha(captcha)
        if (saved.isFailure) return Error.StorageFailure.left()

        return CaptchaCreation(
            captchaId = captcha.id.toString(),
            answer = answer,
            imageBase64 = renderImage(answer),
            mimeType = "image/png",
            expiresInSeconds = ttlSeconds,
        ).right()
    }

    fun verify(username: String, captchaId: String?, answer: String?): Result<CaptchaVerification> =
        verifyInternal(username, null, CaptchaPurpose.LOGIN_PASSWORD, captchaId, answer)

    fun verifyTwoFactorCaptcha(
        username: String,
        sessionHash: String,
        captchaId: String?,
        answer: String?,
    ): Result<CaptchaVerification> =
        verifyInternal(username, sessionHash, CaptchaPurpose.LOGIN_2FA, captchaId, answer)

    private fun verifyInternal(
        username: String,
        sessionHash: String?,
        purpose: CaptchaPurpose,
        captchaId: String?,
        answer: String?,
    ): Result<CaptchaVerification> {
        val normalized = normalizeUsername(username)
        val id = parseCaptchaId(captchaId) ?: return CaptchaVerification.Expired.right()
        val submitted = normalizeAnswer(answer) ?: return CaptchaVerification.Invalid(0).right()

        val now = OffsetDateTime.now()
        val found = authRepository.findCaptcha(id)
        if (found.isFailure) return Error.StorageFailure.left()
        val captcha = found.getOrNull() ?: return CaptchaVerification.Expired.right()
        if (!isUsable(captcha, normalized, purpose, sessionHash, now)) {
            return CaptchaVerification.Expired.right()
        }

        if (!passwordEncoder.matches(submitted, captcha.answerHash)) {
            return wrongAnswer(id, captcha, now)
        }

        val consumed = authRepository.consumeCaptcha(id, now)
        if (consumed.isFailure) return Error.StorageFailure.left()
        return CaptchaVerification.Valid.right()
    }

    // ЛР7: helper'ы снижают CyclomaticComplexity verify с 15 до 8, не меняя
    // порядок побочных эффектов (increment/consume вызываются в тех же местах).
    private fun parseCaptchaId(captchaId: String?): UUID? =
        captchaId?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    private fun normalizeAnswer(answer: String?): String? =
        answer?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }

    private fun isUsable(
        captcha: AuthCaptcha,
        normalized: String,
        purpose: CaptchaPurpose,
        sessionHash: String?,
        now: OffsetDateTime,
    ): Boolean =
        captcha.usernameNormalized == normalized &&
            captcha.purpose == purpose &&
            captcha.sessionHash == sessionHash &&
            captcha.consumedAt == null &&
            captcha.expiresAt.isAfter(now) &&
            captcha.attempts < captcha.maxAttempts

    private fun wrongAnswer(
        id: UUID,
        captcha: AuthCaptcha,
        now: OffsetDateTime,
    ): Result<CaptchaVerification> {
        val incremented = authRepository.incrementCaptchaAttempts(id)
        if (incremented.isFailure) return Error.StorageFailure.left()
        val attempts = incremented.getOrNull() ?: (captcha.attempts + 1)
        if (attempts >= captcha.maxAttempts) {
            authRepository.consumeCaptcha(id, now)
            return CaptchaVerification.Expired.right()
        }
        return CaptchaVerification.Invalid(
            attemptsRemaining = (captcha.maxAttempts - attempts).coerceAtLeast(0),
        ).right()
    }

    private fun generateAnswer(): String =
        (1..CAPTCHA_LENGTH)
            .map { ALPHABET[random.nextInt(ALPHABET.length)] }
            .joinToString("")

    /**
     * Рисует PNG с шумом и наклоном символов. Возвращает base64 без data-URI:
     * клиент сам знает MIME-тип из ответа API.
     */
    private fun renderImage(answer: String): String {
        val width = 220
        val height = 80
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            graphics.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON,
            )
            graphics.color = Color(246, 246, 246)
            graphics.fillRect(0, 0, width, height)

            // Шумовые линии.
            repeat(10) {
                graphics.color = Color(
                    random.nextInt(120, 220),
                    random.nextInt(120, 220),
                    random.nextInt(120, 220),
                )
                graphics.drawLine(
                    random.nextInt(width),
                    random.nextInt(height),
                    random.nextInt(width),
                    random.nextInt(height),
                )
            }

            // Символы с небольшим наклоном и случайным сдвигом.
            graphics.font = Font("SansSerif", Font.BOLD, 42)
            answer.forEachIndexed { index, char ->
                val angle = random.nextInt(-16, 17)
                val x = 20 + index * 38
                val y = 54 + random.nextInt(-6, 7)
                graphics.color = Color(
                    random.nextInt(20, 90),
                    random.nextInt(20, 90),
                    random.nextInt(20, 90),
                )
                val original = graphics.transform
                graphics.rotate(Math.toRadians(angle.toDouble()), x.toDouble(), y.toDouble())
                graphics.drawString(char.toString(), x, y)
                graphics.transform = original
            }

            // Шумовые точки поверх текста.
            repeat(120) {
                graphics.color = Color(
                    random.nextInt(80, 220),
                    random.nextInt(80, 220),
                    random.nextInt(80, 220),
                )
                graphics.fillOval(random.nextInt(width), random.nextInt(height), 2, 2)
            }
        } finally {
            graphics.dispose()
        }

        val output = ByteArrayOutputStream()
        ImageIO.write(image, "png", output)
        return Base64.getEncoder().encodeToString(output.toByteArray())
    }

    private fun normalizeUsername(username: String): String = username.trim().lowercase()

    private companion object {
        private const val CAPTCHA_LENGTH = 5

        // Без похожих символов 0/O, 1/I/L.
        private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    }
}

/** Результат создания CAPTCHA. [answer] никогда не сериализуется в HTTP-ответ. */
data class CaptchaCreation(
    val captchaId: String,
    val answer: String,
    val imageBase64: String,
    val mimeType: String,
    val expiresInSeconds: Long,
)

/** Результат проверки CAPTCHA. */
sealed interface CaptchaVerification {
    data object Valid : CaptchaVerification
    data class Invalid(val attemptsRemaining: Int) : CaptchaVerification
    data object Expired : CaptchaVerification
}
