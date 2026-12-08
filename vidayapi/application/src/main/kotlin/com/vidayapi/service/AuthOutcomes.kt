package com.vidayapi.service

import java.time.OffsetDateTime

/** Результат первой стадии входа (пароль). */
sealed interface LoginOutcome {
    data class Authenticated(val token: String) : LoginOutcome
    data class TwoFactorRequired(
        val challengeId: String,
        val channel: String,
        val emailMasked: String,
        val resendAvailableInSeconds: Int,
        val codeExpiresInSeconds: Int,
        /** Непрозрачный токен pre-auth сессии; хранится клиентом, в БД — только хеш. */
        val sessionId: String = "",
        val attemptsRemaining: Int = 5,
        val captchaRequired: Boolean = false,
        val softLockUntil: OffsetDateTime? = null,
        val captchaCycles: Int = 0,
    ) : LoginOutcome

    data class PasswordChangeRequired(val passwordChangeToken: String) : LoginOutcome
    data class InvalidCredentials(
        val attemptsRemaining: Int,
        val captchaRequired: Boolean = false,
    ) : LoginOutcome

    data class Locked(val lockedUntil: OffsetDateTime) : LoginOutcome

    /**
     * После [captchaAfterAttempts] неверных паролей дальнейшие попытки
     * принимаются только с валидной CAPTCHA.
     */
    data class CaptchaRequired(
        val attemptsRemaining: Int,
        val failedAttempts: Int,
    ) : LoginOutcome

    data class SoftLocked(
        val challengeId: String,
        val sessionId: String,
        val retryAfterSeconds: Int,
        val emailMasked: String,
    ) : LoginOutcome

    data class ChallengeExpired(val reason: String) : LoginOutcome
}

/** Результат проверки одноразового кода из письма. */
sealed interface TwoFactorOutcome {
    data class Authenticated(val token: String) : TwoFactorOutcome
    data class PasswordChangeRequired(val passwordChangeToken: String) : TwoFactorOutcome

    /** Неверный код: challenge остаётся живым, аккаунт не блокируется. */
    data class InvalidCode(
        val attemptsRemaining: Int,
        val captchaRequired: Boolean = false,
        val canResend: Boolean = true,
        val resendAvailableInSeconds: Int = 0,
        val codeExpiresInSeconds: Int = 300,
        val sessionId: String = "",
    ) : TwoFactorOutcome

    /** Нужна CAPTCHA перед следующим вводом кода; вместе с ней приходит картинка. */
    data class CaptchaRequired(
        val challengeId: String,
        val sessionId: String,
        val captchaId: String,
        val imageBase64: String,
        val attemptsRemaining: Int,
        val codeExpiresInSeconds: Int,
        val expiresInSeconds: Long,
    ) : TwoFactorOutcome

    /** Цифры уже были использованы (в том числе другой сессией-коллизией). */
    data class CodeAlreadyUsed(
        val challengeId: String,
        val sessionId: String,
    ) : TwoFactorOutcome

    /** Пауза сессии после исчерпания циклов CAPTCHA. Аккаунт не заблокирован. */
    data class SoftLocked(
        val challengeId: String,
        val sessionId: String,
        val retryAfterSeconds: Int,
    ) : TwoFactorOutcome

    data class ChallengeExpired(val reason: String) : TwoFactorOutcome
}

/** Результат повторной отправки кода 2FA. */
sealed interface ResendOutcome {
    data class Sent(
        val challengeId: String,
        val emailMasked: String,
        val resendAvailableInSeconds: Int,
        val codeExpiresInSeconds: Int,
        val sessionId: String = "",
    ) : ResendOutcome

    data class TooSoon(val retryAfterSeconds: Int) : ResendOutcome
    data object LimitExceeded : ResendOutcome
    data class ChallengeExpired(val reason: String) : ResendOutcome

    data class CaptchaRequired(
        val challengeId: String,
        val sessionId: String,
        val captchaId: String,
        val imageBase64: String,
        val expiresInSeconds: Long,
    ) : ResendOutcome
}
