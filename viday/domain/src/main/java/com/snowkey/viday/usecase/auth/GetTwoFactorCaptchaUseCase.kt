package com.snowkey.viday.usecase.auth

import com.snowkey.viday.model.CaptchaResult
import com.snowkey.viday.repository.AuthRepository

/** CAPTCHA второго фактора, привязанная к pre-auth сессии. */
class GetTwoFactorCaptchaUseCase(
    private val authRepository: AuthRepository
) {
    suspend operator fun invoke(username: String, sessionId: String): CaptchaResult =
        authRepository.getTwoFactorCaptcha(username, sessionId)
}
