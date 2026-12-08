package com.snowkey.viday.usecase.auth

import com.snowkey.viday.model.AuthError
import com.snowkey.viday.model.AuthResult
import com.snowkey.viday.repository.AuthRepository

class LoginUseCase(
    private val authRepository: AuthRepository
) {
    suspend operator fun invoke(
        username: String,
        password: String,
        captchaId: String? = null,
        captchaAnswer: String? = null,
        sessionId: String? = null
    ): AuthResult {
        if (username.isBlank() || password.isBlank()) {
            return AuthResult(error = AuthError.INVALID_CREDENTIALS)
        }
        return authRepository.login(username, password, captchaId, captchaAnswer, sessionId)
    }
}
