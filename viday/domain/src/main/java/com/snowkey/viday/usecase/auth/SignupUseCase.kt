package com.snowkey.viday.usecase.auth

import com.snowkey.viday.model.AuthError
import com.snowkey.viday.model.AuthResult
import com.snowkey.viday.repository.AuthRepository

class SignupUseCase(
    private val authRepository: AuthRepository
) {
    suspend operator fun invoke(
        username: String,
        password: String,
        email: String
    ): AuthResult {
        if (username.isBlank() || password.isBlank() || email.isBlank()) {
            return AuthResult(error = AuthError.VALIDATION_ERROR)
        }
        if (password.length < 8) {
            return AuthResult(error = AuthError.VALIDATION_ERROR)
        }
        if (!EMAIL_REGEX.matches(email.trim())) {
            return AuthResult(error = AuthError.VALIDATION_ERROR)
        }
        return authRepository.signup(username.trim(), password, email.trim())
    }

    private companion object {
        val EMAIL_REGEX = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
    }
}
