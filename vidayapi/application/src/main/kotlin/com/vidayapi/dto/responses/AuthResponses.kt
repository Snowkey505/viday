package com.vidayapi.dto.responses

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
)

/** Пароль просрочен: выдан ограниченный токен только для смены пароля. */
data class PasswordChangeRequiredResponse(
    val passwordChangeRequired: Boolean = true,
    val passwordChangeToken: String,
)

/** Ответ на неверный пароль: сколько попыток осталось до блокировки. */
data class InvalidCredentialsResponse(
    val error: String = "Invalid credentials",
    val attemptsRemaining: Int,
    /** true — следующий ввод пароля принимается только вместе с CAPTCHA. */
    val captchaRequired: Boolean = false,
)

/** После 3 неверных паролей нужна CAPTCHA. */
data class CaptchaRequiredResponse(
    val error: String = "Captcha required",
    val captchaRequired: Boolean = true,
    val attemptsRemaining: Int,
    val failedAttempts: Int,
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
