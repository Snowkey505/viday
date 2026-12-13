package com.snowkey.viday.usecase.auth

import com.snowkey.viday.repository.AuthRepository

class PasswordRecoveryUseCase(
    private val authRepository: AuthRepository
) {
    suspend fun requestRecovery(username: String): Boolean {
        return authRepository.requestRecovery(username)
    }

    suspend fun confirmRecovery(username: String, code: String, newPassword: String): Boolean {
        return authRepository.confirmRecovery(username, code, newPassword)
    }
}
