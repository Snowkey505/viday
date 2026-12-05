package com.snowkey.viday.presentation.loginScreen

import androidx.annotation.StringRes

sealed class LoginUiState {
    object Idle : LoginUiState()
    object Loading : LoginUiState()
    data class Success(val userId: Long) : LoginUiState()

    data class TwoFactorRequired(
        val challengeId: String,
        val channel: String,
        val emailMasked: String,
        val resendAvailableInSeconds: Int = 60,
        val codeExpiresInSeconds: Int = 300
    ) : LoginUiState()

    /**
     * После трёх неверных паролей backend требует CAPTCHA.
     * [imageBase64] — PNG без data-URI, декодируется в UI.
     */
    data class CaptchaRequired(
        val captchaId: String,
        val imageBase64: String,
        @StringRes val messageResId: Int? = null,
        val attemptsRemaining: Int? = null
    ) : LoginUiState()

    data class PasswordChangeRequired(
        val token: String
    ) : LoginUiState()

    data class AccountLocked(
        val lockedUntil: String
    ) : LoginUiState()

    data class InvalidCredentials(
        val attemptsRemaining: Int
    ) : LoginUiState()

    data class Error(
        @StringRes val messageResId: Int,
        val onRepeat: () -> Unit = {}
    ) : LoginUiState()
}
