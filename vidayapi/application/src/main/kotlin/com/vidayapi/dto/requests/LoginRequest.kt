package com.vidayapi.dto.requests

data class LoginRequest(
    val username: String,
    val password: String,
    /** Заполняется, если backend ответил captchaRequired. */
    val captchaId: String? = null,
    val captchaAnswer: String? = null,
    /** Токен pre-auth сессии при повторном входе/после перезапуска приложения. */
    val sessionId: String? = null,
)
