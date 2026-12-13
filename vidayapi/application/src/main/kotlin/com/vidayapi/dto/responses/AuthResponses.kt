package com.vidayapi.dto.responses

import java.time.OffsetDateTime

/** Второй фактор включён: JWT ещё не выдан, нужен код из письма. */
data class TwoFactorChallengeResponse(
    val twoFactorRequired: Boolean = true,
    val challengeId: String,
    val channel: String = "EMAIL",
    val emailMasked: String,
    /** Через сколько секунд можно запросить повторную отправку. */
    val resendAvailableInSeconds: Int = 60,
    /** Сколько секунд действует текущий код. */
    val codeExpiresInSeconds: Int = 300,
    val sessionId: String = "",
    val attemptsRemaining: Int = 5,
    val captchaRequired: Boolean = false,
    val softLockUntil: OffsetDateTime? = null,
    val captchaCycles: Int = 0,
)

/** Пароль просрочен: выдан ограниченный токен только для смены пароля. */
data class PasswordChangeRequiredResponse(
    val passwordChangeRequired: Boolean = true,
    val passwordChangeToken: String,
)

/** Ответ на неверный пароль или неверный код: сколько попыток осталось. */
data class InvalidCredentialsResponse(
    val error: String = "Invalid credentials",
    val attemptsRemaining: Int,
    /** true — следующий ввод принимается только вместе с CAPTCHA. */
    val captchaRequired: Boolean = false,
    val canResend: Boolean = true,
    val resendAvailableInSeconds: Int = 0,
    val codeExpiresInSeconds: Int = 300,
    val challengeId: String? = null,
    val sessionId: String? = null,
)

/** После 3 неверных паролей/кодов нужна CAPTCHA. */
data class CaptchaRequiredResponse(
    val error: String = "Captcha required",
    val captchaRequired: Boolean = true,
    val attemptsRemaining: Int,
    val failedAttempts: Int = 0,
    val challengeId: String? = null,
    val sessionId: String? = null,
    val captchaId: String? = null,
    val imageBase64: String? = null,
    val expiresInSeconds: Long = 0,
    val codeExpiresInSeconds: Int = 300,
)

/** Код уже использован: повторить нельзя, нужно запросить новый. */
data class CodeAlreadyUsedResponse(
    val error: String = "Code already used",
    val challengeId: String,
    val sessionId: String,
    val canResend: Boolean = true,
)

/** Мягкая пауза сессии после перебора. Аккаунт не заблокирован. */
data class SoftLockedResponse(
    val error: String = "Too many code attempts",
    val challengeId: String,
    val sessionId: String,
    val retryAfterSeconds: Int,
)

/** Одноразовая картинка CAPTCHA. */
data class CaptchaResponse(
    val captchaId: String,
    val imageBase64: String,
    val mimeType: String = "image/png",
    val expiresInSeconds: Long,
)

/** Ответ на успешную повторную отправку кода. */
data class ResendTwoFactorResponse(
    val challengeId: String,
    val emailMasked: String,
    val resendAvailableInSeconds: Int,
    val codeExpiresInSeconds: Int,
    val sessionId: String = "",
)

/** Повторная отправка запрошена слишком рано. */
data class ResendTooSoonResponse(
    val error: String = "Resend is available later",
    val retryAfterSeconds: Int,
)

/** Аккаунт временно заблокирован после превышения лимита попыток. */
data class AccountLockedResponse(
    val error: String = "Account locked",
    val lockedUntil: String,
    val attemptsRemaining: Int = 0,
)

data class MessageResponse(
    val message: String,
)
