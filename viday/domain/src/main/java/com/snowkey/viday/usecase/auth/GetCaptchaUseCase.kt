package com.snowkey.viday.usecase.auth

import com.snowkey.viday.model.CaptchaResult
import com.snowkey.viday.repository.AuthRepository

/** Запрашивает новую одноразовую CAPTCHA для указанного username. */
class GetCaptchaUseCase(
    private val authRepository: AuthRepository
) {
    suspend operator fun invoke(username: String): CaptchaResult {
        return authRepository.getCaptcha(username)
    }
}
