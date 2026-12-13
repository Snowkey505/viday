package com.snowkey.viday.api.requests

data class LoginRequest(
    val username: String,
    val password: String,
    /** Заполняется только если backend ответил captchaRequired. */
    val captchaId: String? = null,
    val captchaAnswer: String? = null,
    val sessionId: String? = null
)

data class SignUpRequest(
    val username: String,
    val password: String,
    /** Email включает второй фактор: код подтверждения приходит письмом. */
    val email: String
)

data class VerifyTwoFactorRequest(
    val challengeId: String,
    val code: String,
    val sessionId: String? = null,
    val captchaId: String? = null,
    val captchaAnswer: String? = null
)

data class ResendTwoFactorRequest(
    val challengeId: String,
    val sessionId: String? = null,
    val captchaId: String? = null,
    val captchaAnswer: String? = null
)

data class ResumeTwoFactorRequest(
    val sessionId: String
)

data class PasswordChangeRequest(
    val passwordChangeToken: String,
    val newPassword: String
)

data class PasswordRecoveryRequest(
    val username: String
)

data class PasswordRecoveryConfirmRequest(
    val username: String,
    val code: String,
    val newPassword: String
)
