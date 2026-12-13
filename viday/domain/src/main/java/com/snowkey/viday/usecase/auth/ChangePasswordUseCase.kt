package com.snowkey.viday.usecase.auth

import com.snowkey.viday.repository.AuthRepository

class ChangePasswordUseCase(
    private val authRepository: AuthRepository
) {
    suspend operator fun invoke(token: String, newPassword: String): Boolean {
        return authRepository.changePassword(token, newPassword)
    }
}
