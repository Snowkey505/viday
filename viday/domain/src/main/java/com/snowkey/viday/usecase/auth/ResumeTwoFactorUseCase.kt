package com.snowkey.viday.usecase.auth

import com.snowkey.viday.model.AuthResult
import com.snowkey.viday.repository.AuthRepository

/** Возобновление 2FA по сохранённой сессии без повторного ввода пароля. */
class ResumeTwoFactorUseCase(
    private val authRepository: AuthRepository
) {
    suspend operator fun invoke(sessionId: String): AuthResult =
        authRepository.resumeTwoFactor(sessionId)
}
