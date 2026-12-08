package com.vidayapi.model

import java.time.OffsetDateTime
import java.util.UUID

/**
 * Учётные данные аутентификации (ЛР5), отдельные от профиля [User].
 *
 * Наличие записи [AuthAccount] означает, что для пользователя включён
 * расширенный сценарий входа:
 *  * второй фактор по email;
 *  * лимит неудачных попыток и временная блокировка;
 *  * плановая ротация пароля.
 *
 * Пользователи без такой записи (созданные старым API без email) продолжают
 * входить по паролю — это сохраняет обратную совместимость ЛР2/ЛР4.
 */
data class AuthAccount(
    val userId: Int,
    val username: String,
    val passwordHash: String,
    val role: Role,
    val email: String,
    val twoFactorEnabled: Boolean,
    val failedLoginAttempts: Int,
    val lockedUntil: OffsetDateTime?,
    val passwordChangedAt: OffsetDateTime,
)

/** Назначение одноразового кода. */
enum class AuthChallengePurpose {
    LOGIN_2FA,
    PASSWORD_RECOVERY,
}

/** Назначение CAPTCHA: вход по паролю или подтверждение второго фактора. */
enum class CaptchaPurpose {
    LOGIN_PASSWORD,
    LOGIN_2FA,
}

/**
 * Непрозрачная pre-auth сессия между верным паролем и верным кодом 2FA.
 * В БД хранится только [sessionHash] = SHA-256(raw token).
 */
data class PreAuthSession(
    val sessionHash: String,
    val userId: Int,
    val status: String = "ACTIVE",
    val softLockUntil: OffsetDateTime? = null,
    val createdAt: OffsetDateTime = OffsetDateTime.now(),
    val expiresAt: OffsetDateTime,
    val consumedAt: OffsetDateTime? = null,
) {
    val isActive: Boolean get() = status == "ACTIVE" && consumedAt == null
}

/**
 * Одноразовый код. В БД хранится только [codeHash] (BCrypt); сам код
 * передаётся пользователю письмом и повторно из БД не читается.
 */
data class AuthChallenge(
    val id: UUID,
    val userId: Int,
    val purpose: AuthChallengePurpose,
    val codeHash: String,
    val attempts: Int,
    val maxAttempts: Int,
    val expiresAt: OffsetDateTime,
    val consumedAt: OffsetDateTime? = null,
    /** Когда код был отправлен последний раз (для cooldown повторной отправки). */
    val lastSentAt: OffsetDateTime = OffsetDateTime.now(),
    /** Сколько раз код уже переотправляли (защита от email-спама). */
    val resendCount: Int = 0,
    /** Хеш pre-auth сессии, которой принадлежит код. */
    val sessionHash: String? = null,
    /** Требуется капча перед вводом кода (после 3 неверных попыток). */
    val captchaRequired: Boolean = false,
    /** Пауза для сессии после исчерпания циклов капчи. Аккаунт не блокируется. */
    val softLockUntil: OffsetDateTime? = null,
    /** Сколько раз капча была успешно решена для этого challenge. */
    val captchaCycles: Int = 0,
)

/**
 * CAPTCHA для защиты от перебора паролей.
 *
 * В БД хранится только BCrypt-хеш ответа; картинка генерируется на лету и
 * отдаётся клиенту один раз. CAPTCHA привязана к нормализованному username,
 * поэтому её нельзя переиспользовать для другого аккаунта.
 */
data class AuthCaptcha(
    val id: UUID,
    val usernameNormalized: String,
    val answerHash: String,
    val attempts: Int,
    val maxAttempts: Int,
    val expiresAt: OffsetDateTime,
    val consumedAt: OffsetDateTime? = null,
    val purpose: CaptchaPurpose = CaptchaPurpose.LOGIN_PASSWORD,
    val sessionHash: String? = null,
)

/** Состояние счётчика неудачных попыток после очередной ошибки пароля. */
data class AccountLockState(
    val failedAttempts: Int,
    val lockedUntil: OffsetDateTime?,
) {
    val isLocked: Boolean get() = lockedUntil != null
}
