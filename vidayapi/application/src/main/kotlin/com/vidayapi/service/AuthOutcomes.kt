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
    ) : LoginOutcome

    data class PasswordChangeRequired(val passwordChangeToken: String) : LoginOutcome
    data class InvalidCredentials(
        val attemptsRemaining: Int,
        val captchaRequired: Boolean = false,
    ) : LoginOutcome

    data class Locked(val lockedUntil: OffsetDateTime) : LoginOutcome

    /**
     * После [captchaAfterAttempts] неверных паролей дальнейшие попытки
     * принимаются только с валидной CAPTCHA. Это отдельный исход, чтобы
     * клиент показал картинку и поле ввода, а не просто «неверный пароль».
     */
    data class CaptchaRequired(
        val attemptsRemaining: Int,
        val failedAttempts: Int,
    ) : LoginOutcome
}

/** Результат проверки одноразового кода из письма. */
sealed interface TwoFactorOutcome {
    data class Authenticated(val token: String) : TwoFactorOutcome
    data class PasswordChangeRequired(val passwordChangeToken: String) : TwoFactorOutcome
    data class InvalidCode(val attemptsRemaining: Int) : TwoFactorOutcome
    data class ChallengeExpired(val reason: String) : TwoFactorOutcome
}

/** Результат повторной отправки кода 2FA. */
sealed interface ResendOutcome {
    data class Sent(
        val challengeId: String,
        val emailMasked: String,
        val resendAvailableInSeconds: Int,
        val codeExpiresInSeconds: Int,
    ) : ResendOutcome

    data class TooSoon(val retryAfterSeconds: Int) : ResendOutcome
    data object LimitExceeded : ResendOutcome
    data class ChallengeExpired(val reason: String) : ResendOutcome
}
