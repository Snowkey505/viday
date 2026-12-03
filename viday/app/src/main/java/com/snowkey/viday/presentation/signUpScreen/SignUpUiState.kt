package com.snowkey.viday.presentation.signUpScreen

import androidx.annotation.StringRes

sealed class SignUpUiState {
    object Idle : SignUpUiState()
    object Loading : SignUpUiState()

    data class Success(val userId: Long?) : SignUpUiState()

    /** Аккаунт создан с email: нужно подтвердить код из письма. */
    data class TwoFactorRequired(
        val challengeId: String,
        val emailMasked: String,
        val resendAvailableInSeconds: Int = 60,
        val codeExpiresInSeconds: Int = 300
    ) : SignUpUiState()

    data class Error(
        @StringRes val messageResId: Int,
        val onRepeat: () -> Unit = {}
    ) : SignUpUiState()
}
