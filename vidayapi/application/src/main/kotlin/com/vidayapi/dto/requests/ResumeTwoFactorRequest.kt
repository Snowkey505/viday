package com.vidayapi.dto.requests

/** Возобновление 2FA по сохранённому токену pre-auth сессии (без повторного пароля). */
data class ResumeTwoFactorRequest(
    val sessionId: String,
)
