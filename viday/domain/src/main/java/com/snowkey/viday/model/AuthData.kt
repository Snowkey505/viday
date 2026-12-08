package com.snowkey.viday.model

import kotlinx.serialization.Serializable

@Serializable
data class AuthData(
    val login: String,
    val password: String,
    /** Непрозрачный токен pre-auth сессии 2FA; пароль не хранится. */
    val sessionId: String = ""
)
