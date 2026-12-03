package com.snowkey.viday.repository

import com.snowkey.viday.model.AuthResult
import com.snowkey.viday.model.CaptchaResult

interface AuthRepository {
    suspend fun login(
        login: String,
        password: String,
        captchaId: String? = null,
        captchaAnswer: String? = null
    ): AuthResult

    suspend fun signup(username: String, password: String, email: String? = null): AuthResult
    suspend fun verifyTwoFactor(challengeId: String, code: String): AuthResult
    suspend fun resendTwoFactor(challengeId: String): AuthResult
    suspend fun getCaptcha(username: String): CaptchaResult
    suspend fun changePassword(token: String, newPassword: String): Boolean
    suspend fun requestRecovery(username: String): Boolean
    suspend fun confirmRecovery(username: String, code: String, newPassword: String): Boolean
    fun logout()
    fun getAuthorizedUserName(): String?
}
