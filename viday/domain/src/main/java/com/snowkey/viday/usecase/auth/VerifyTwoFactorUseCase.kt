package com.snowkey.viday.usecase.auth

import com.snowkey.viday.model.AuthResult
import com.snowkey.viday.repository.AuthRepository

class VerifyTwoFactorUseCase(
    private val authRepository: AuthRepository
) {
    suspend operator fun invoke(
        challengeId: String,
        code: String,
        sessionId: String? = null,
        captchaId: String? = null,
        captchaAnswer: String? = null
    ): AuthResult {
        return authRepository.verifyTwoFactor(challengeId, code, sessionId, captchaId, captchaAnswer)
    }
}
