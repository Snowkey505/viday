package com.vidayapi.dto.requests

data class ResendTwoFactorRequest(
    val challengeId: String,
)
