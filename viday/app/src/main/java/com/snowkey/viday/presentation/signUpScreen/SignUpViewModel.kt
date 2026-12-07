package com.snowkey.viday.presentation.signUpScreen

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.snowkey.viday.R
import com.snowkey.viday.data.PreferencesLocalDataSource
import com.snowkey.viday.mapper.toErrorMessageId
import com.snowkey.viday.model.AuthData
import com.snowkey.viday.model.AuthError
import com.snowkey.viday.usecase.auth.ResendTwoFactorUseCase
import com.snowkey.viday.usecase.auth.SignupUseCase
import com.snowkey.viday.usecase.auth.VerifyTwoFactorUseCase
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class SignUpViewModel(
    private val signupUseCase: SignupUseCase,
    private val verifyTwoFactorUseCase: VerifyTwoFactorUseCase,
    private val resendTwoFactorUseCase: ResendTwoFactorUseCase,
    private val prefsDataSource: PreferencesLocalDataSource
) : ViewModel() {
    private val _uiState = MutableStateFlow<SignUpUiState>(SignUpUiState.Idle)
    val uiState = _uiState.asStateFlow()

    private val _usernameField = MutableStateFlow("")
    val usernameField: StateFlow<String> = _usernameField

    private val _emailField = MutableStateFlow("")
    val emailField: StateFlow<String> = _emailField

    private val _passwordField = MutableStateFlow("")
    val passwordField: StateFlow<String> = _passwordField

    private val _twoFactorCodeField = MutableStateFlow("")
    val twoFactorCodeField: StateFlow<String> = _twoFactorCodeField

    private val _showPasswordDialog = MutableStateFlow(false)
    val showPasswordDialog = _showPasswordDialog.asStateFlow()

    private val _resendSeconds = MutableStateFlow(0)
    val resendSeconds = _resendSeconds.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<Int?>(null)
    val snackbarMessage = _snackbarMessage.asStateFlow()

    private var resendJob: Job? = null

    fun updateUsername(username: String) {
        _usernameField.value = username
    }

    fun updateEmail(email: String) {
        _emailField.value = email
    }

    fun updatePassword(password: String) {
        _passwordField.value = password
    }

    fun updateTwoFactorCode(code: String) {
        _twoFactorCodeField.value = code
    }

    fun consumeSnackbarMessage() {
        _snackbarMessage.value = null
    }

    fun togglePasswordDialog() {
        _showPasswordDialog.value = !_showPasswordDialog.value
    }

    fun signUp() {
        viewModelScope.launch {
            _uiState.value = SignUpUiState.Loading
            try {
                val response = signupUseCase(
                    username = _usernameField.value.trim(),
                    password = _passwordField.value,
                    email = _emailField.value.trim()
                )
                when (response.error) {
                    AuthError.OK -> onAuthenticated(response.userId)
                    AuthError.TWO_FACTOR_REQUIRED -> {
                        _twoFactorCodeField.value = ""
                        _uiState.value = SignUpUiState.TwoFactorRequired(
                            challengeId = response.challengeId.orEmpty(),
                            emailMasked = response.emailMasked.orEmpty(),
                            resendAvailableInSeconds = response.resendAvailableInSeconds ?: 60,
                            codeExpiresInSeconds = response.codeExpiresInSeconds ?: 300
                        )
                        startResendCountdown(response.resendAvailableInSeconds ?: 60)
                    }

                    else -> _uiState.value = SignUpUiState.Error(
                        messageResId = response.error.toErrorMessageId(),
                        onRepeat = { signUp() }
                    )
                }
            } catch (e: Exception) {
                _uiState.value = SignUpUiState.Error(
                    messageResId = R.string.sign_up_error,
                    onRepeat = { signUp() }
                )
            }
        }
    }

    fun verifyTwoFactor(challengeId: String) {
        val current = _uiState.value as? SignUpUiState.TwoFactorRequired
        viewModelScope.launch {
            _uiState.value = SignUpUiState.Loading
            try {
                val response = verifyTwoFactorUseCase(challengeId, _twoFactorCodeField.value.trim())
                when (response.error) {
                    AuthError.OK -> onAuthenticated(response.userId)
                    AuthError.INVALID_CREDENTIALS -> {
                        _snackbarMessage.value = R.string.invalid_code
                        _uiState.value = current ?: SignUpUiState.Idle
                    }

                    AuthError.CHALLENGE_EXPIRED -> {
                        _snackbarMessage.value = R.string.code_expired
                        stopResendCountdown()
                        _uiState.value = SignUpUiState.Idle
                    }

                    else -> {
                        _snackbarMessage.value = response.error.toErrorMessageId()
                        _uiState.value = current ?: SignUpUiState.Idle
                    }
                }
            } catch (e: Exception) {
                _snackbarMessage.value = R.string.sign_up_error
                _uiState.value = current ?: SignUpUiState.Idle
            }
        }
    }

    fun resendTwoFactor(challengeId: String) {
        if (_resendSeconds.value > 0) return
        val current = _uiState.value as? SignUpUiState.TwoFactorRequired
        viewModelScope.launch {
            try {
                val response = resendTwoFactorUseCase(challengeId)
                handleResendResponse(response, current)
            } catch (e: Exception) {
                _snackbarMessage.value = R.string.network_error
                _uiState.value = current ?: SignUpUiState.Idle
            }
        }
    }

    private fun onAuthenticated(userId: Long?) {
        viewModelScope.launch {
            prefsDataSource.setAuthData(
                AuthData(
                    login = _usernameField.value.trim(),
                    password = ""
                )
            )
        }
        stopResendCountdown()
        _uiState.value = SignUpUiState.Success(userId ?: 0L)
    }

    // ЛР7: успешный resend вынесен в отдельный helper (CC handleResendResponse 11 -> 6).
    private fun applyResendOk(
        response: com.snowkey.viday.model.AuthResult,
        current: SignUpUiState.TwoFactorRequired?,
    ) {

                _snackbarMessage.value = R.string.code_resent
                val seconds = response.resendAvailableInSeconds ?: 60
                if (current != null) {
                    _uiState.value = current.copy(
                        resendAvailableInSeconds = seconds,
                        codeExpiresInSeconds = response.codeExpiresInSeconds
                            ?: current.codeExpiresInSeconds
                    )
                }
                startResendCountdown(seconds)
                }

    // ЛР7: разбор ответа resend вынесен из resendTwoFactor (было CC 14).
    private fun handleResendResponse(
        response: com.snowkey.viday.model.AuthResult,
        current: SignUpUiState.TwoFactorRequired?,
    ) {
        when (response.error) {
            AuthError.OK -> applyResendOk(response, current)
            AuthError.RESEND_TOO_SOON -> {
                _snackbarMessage.value = R.string.resend_too_soon
                startResendCountdown(response.retryAfterSeconds ?: 60)
            }
            AuthError.EMAIL_DELIVERY_FAILED -> {
                _snackbarMessage.value = R.string.email_delivery_error
                _uiState.value = current ?: SignUpUiState.Idle
            }
            else -> {
                _snackbarMessage.value = response.error.toErrorMessageId()
                _uiState.value = current ?: SignUpUiState.Idle
            }
        }
    }

    private fun startResendCountdown(seconds: Int) {
        resendJob?.cancel()
        _resendSeconds.value = seconds.coerceAtLeast(0)
        if (seconds <= 0) return
        resendJob = viewModelScope.launch {
            while (_resendSeconds.value > 0) {
                delay(1_000)
                _resendSeconds.value -= 1
            }
        }
    }

    private fun stopResendCountdown() {
        resendJob?.cancel()
        resendJob = null
        _resendSeconds.value = 0
    }
}
