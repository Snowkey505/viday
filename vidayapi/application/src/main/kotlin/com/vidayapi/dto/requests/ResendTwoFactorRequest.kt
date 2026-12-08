package com.vidayapi.dto.requests

data class ResendTwoFactorRequest(
    val challengeId: String,
    val sessionId: String? = null,
    val captchaId: String? = null,
    val captchaAnswer: String? = null,
)
