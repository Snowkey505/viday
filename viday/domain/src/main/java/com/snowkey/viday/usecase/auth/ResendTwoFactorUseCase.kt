package com.snowkey.viday.usecase.auth

import com.snowkey.viday.model.AuthResult
import com.snowkey.viday.repository.AuthRepository

/**
 * Повторная отправка кода 2FA. Реальный cooldown проверяет backend: клиентский
 * таймер нужен только для UX и не является защитой от спама.
 */
class ResendTwoFactorUseCase(
    private val authRepository: AuthRepository
) {
    suspend operator fun invoke(
        challengeId: String,
        sessionId: String? = null,
        captchaId: String? = null,
        captchaAnswer: String? = null
    ): AuthResult {
        return authRepository.resendTwoFactor(challengeId, sessionId, captchaId, captchaAnswer)
    }
}
