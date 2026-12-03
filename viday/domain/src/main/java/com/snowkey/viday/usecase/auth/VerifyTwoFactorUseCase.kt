package com.snowkey.viday.usecase.auth

import com.snowkey.viday.model.AuthResult
import com.snowkey.viday.repository.AuthRepository

class VerifyTwoFactorUseCase(
    private val authRepository: AuthRepository
) {
    suspend operator fun invoke(challengeId: String, code: String): AuthResult {
        return authRepository.verifyTwoFactor(challengeId, code)
    }
}
