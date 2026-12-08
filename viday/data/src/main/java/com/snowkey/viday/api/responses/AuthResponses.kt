package com.snowkey.viday.api.responses

import com.google.gson.annotations.SerializedName

/**
 * Unified auth response: backend returns different shapes for login/2fa outcomes.
 * Fields are nullable because only the relevant subset is present per outcome.
 */
data class LoginResponse(
    val token: String? = null,
    val twoFactorRequired: Boolean? = null,
    val challengeId: String? = null,
    val channel: String? = null,
    val emailMasked: String? = null,
    val resendAvailableInSeconds: Int? = null,
    val codeExpiresInSeconds: Int? = null,
    val passwordChangeRequired: Boolean? = null,
    val passwordChangeToken: String? = null,
    val sessionId: String? = null,
    val attemptsRemaining: Int? = null,
    val captchaRequired: Boolean = false,
    val softLockUntil: String? = null
)

data class UserResponse(
    @SerializedName("id")
    val id: Long,

    @SerializedName("username")
    val username: String,

    @SerializedName("role")
    val role: String,

    @SerializedName("createdAt")
    val createdAt: String?
)

data class TwoFactorChallengeResponse(
    val challengeId: String,
    val channel: String,
    val emailMasked: String,
    val resendAvailableInSeconds: Int? = null,
    val codeExpiresInSeconds: Int? = null,
    val sessionId: String? = null,
    val attemptsRemaining: Int? = null,
    val captchaRequired: Boolean = false,
    val softLockUntil: String? = null,
    val captchaCycles: Int = 0
)

data class PasswordChangeRequiredResponse(
    val passwordChangeToken: String
)

data class InvalidCredentialsResponse(
    val error: String? = null,
    val attemptsRemaining: Int = 0,
    val captchaRequired: Boolean = false,
    val failedAttempts: Int? = null,
    val canResend: Boolean = true,
    val resendAvailableInSeconds: Int? = null,
    val codeExpiresInSeconds: Int? = null,
    val sessionId: String? = null
)

/** CAPTCHA для второго фактора приходит вместе с ошибкой verify/resend. */
data class TwoFactorCaptchaResponse(
    val error: String? = null,
    val captchaRequired: Boolean = false,
    val attemptsRemaining: Int = 0,
    val failedAttempts: Int? = null,
    val challengeId: String? = null,
    val sessionId: String? = null,
    val captchaId: String? = null,
    val imageBase64: String? = null,
    val expiresInSeconds: Long? = null,
    val codeExpiresInSeconds: Int? = null
)

data class CodeAlreadyUsedResponse(
    val error: String? = null,
    val challengeId: String? = null,
    val sessionId: String? = null
)

data class SoftLockedResponse(
    val error: String? = null,
    val challengeId: String? = null,
    val sessionId: String? = null,
    val retryAfterSeconds: Int? = null
)

data class AccountLockedResponse(
    val lockedUntil: String
)

/** Одноразовая картинка CAPTCHA. */
data class CaptchaResponse(
    val captchaId: String,
    val imageBase64: String,
    val mimeType: String = "image/png",
    val expiresInSeconds: Long = 120
)

/** Ответ на повторную отправку кода 2FA. */
data class ResendTwoFactorResponse(
    val challengeId: String? = null,
    val emailMasked: String? = null,
    val resendAvailableInSeconds: Int? = null,
    val codeExpiresInSeconds: Int? = null,
    val retryAfterSeconds: Int? = null,
    val error: String? = null,
    val sessionId: String? = null
)

data class MessageResponse(
    val message: String
)
