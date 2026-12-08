package com.snowkey.viday.presentation.loginScreen

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.snowkey.viday.R
import com.snowkey.viday.data.PreferencesLocalDataSource
import com.snowkey.viday.mapper.toErrorMessageId
import com.snowkey.viday.model.AuthData
import com.snowkey.viday.model.AuthError
import com.snowkey.viday.usecase.auth.ChangePasswordUseCase
import com.snowkey.viday.usecase.auth.GetCaptchaUseCase
import com.snowkey.viday.usecase.auth.GetTwoFactorCaptchaUseCase
import com.snowkey.viday.usecase.auth.LoginUseCase
import com.snowkey.viday.usecase.auth.ResumeTwoFactorUseCase
import com.snowkey.viday.usecase.auth.ResendTwoFactorUseCase
import com.snowkey.viday.usecase.auth.VerifyTwoFactorUseCase
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class LoginViewModel(
    private val loginUseCase: LoginUseCase,
    private val verifyTwoFactorUseCase: VerifyTwoFactorUseCase,
    private val resendTwoFactorUseCase: ResendTwoFactorUseCase,
    private val getCaptchaUseCase: GetCaptchaUseCase,
    private val changePasswordUseCase: ChangePasswordUseCase,
    private val prefsDataSource: PreferencesLocalDataSource,
    private val getTwoFactorCaptchaUseCase: GetTwoFactorCaptchaUseCase? = null,
    private val resumeTwoFactorUseCase: ResumeTwoFactorUseCase? = null,
) : ViewModel() {
    private val _uiState = MutableStateFlow<LoginUiState>(LoginUiState.Idle)
    val uiState = _uiState.asStateFlow()

    private val _usernameField = MutableStateFlow("")
    val usernameField: StateFlow<String> = _usernameField

    private val _passwordField = MutableStateFlow("")
    val passwordField: StateFlow<String> = _passwordField

    private val _twoFactorCodeField = MutableStateFlow("")
    val twoFactorCodeField: StateFlow<String> = _twoFactorCodeField

    private val _captchaAnswerField = MutableStateFlow("")
    val captchaAnswerField: StateFlow<String> = _captchaAnswerField

    private val _showPasswordDialog = MutableStateFlow(false)
    val showPasswordDialog = _showPasswordDialog.asStateFlow()

    /** Одноразовый идентификатор CAPTCHA для входа по паролю. */
    private var captchaId: String? = null

    /** Непрозрачный токен pre-auth сессии; в БД хранится только его хеш. */
    private var sessionId: String = ""

    private val _softLockSeconds = MutableStateFlow(0)
    val softLockSeconds = _softLockSeconds.asStateFlow()
    private var softLockJob: Job? = null

    /** Сколько секунд осталось до разрешённой повторной отправки кода. */
    private val _resendSeconds = MutableStateFlow(0)
    val resendSeconds = _resendSeconds.asStateFlow()

    /** Короткое сообщение для snackbar (неверный код, письмо отправлено и т.п.). */
    private val _snackbarMessage = MutableStateFlow<Int?>(null)
    val snackbarMessage = _snackbarMessage.asStateFlow()

    private var resendJob: Job? = null

    init {
        // После выхода из приложения подставляем имя пользователя, но не пароль:
        // для аккаунтов с 2FA пароль в открытом виде не хранится.
        viewModelScope.launch {
            prefsDataSource.getAuthData()?.let { saved ->
                if (_usernameField.value.isBlank()) {
                    _usernameField.value = saved.login
                }
                sessionId = saved.sessionId
                if (sessionId.isNotBlank()) resumeTwoFactor()
            }
        }
    }

    fun updateUsername(username: String) {
        _usernameField.value = username
    }

    fun updatePassword(password: String) {
        _passwordField.value = password
    }

    fun updateTwoFactorCode(code: String) {
        _twoFactorCodeField.value = code
    }

    fun updateCaptchaAnswer(answer: String) {
        _captchaAnswerField.value = answer
    }

    fun consumeSnackbarMessage() {
        _snackbarMessage.value = null
    }

    fun togglePasswordDialog() {
        _showPasswordDialog.value = !_showPasswordDialog.value
    }

    fun login() {
        viewModelScope.launch {
            _uiState.value = LoginUiState.Loading
            try {
                // CAPTCHA одноразовая: берём текущий ответ в запрос и сразу
                // очищаем его. Иначе неверный пароль оставил бы в памяти уже
                // использованный captchaId, и следующая попытка упала бы
                // с captchaRequired вместо нормальной проверки пароля.
                val requestCaptchaId = captchaId
                val requestCaptchaAnswer =
                    _captchaAnswerField.value.trim().takeIf { it.isNotEmpty() }
                captchaId = null
                _captchaAnswerField.value = ""

                val response = loginUseCase(
                    username = _usernameField.value.trim(),
                    password = _passwordField.value,
                    captchaId = requestCaptchaId,
                    captchaAnswer = requestCaptchaAnswer,
                    sessionId = sessionId.takeIf { it.isNotBlank() }
                )
                when (response.error) {
                    AuthError.OK -> onAuthenticated(response.userId)
                    AuthError.TWO_FACTOR_REQUIRED -> enterTwoFactor(response)
                    AuthError.CAPTCHA_REQUIRED -> showCaptcha(
                        R.string.captcha_required,
                        response.attemptsRemaining,
                    )
                    AuthError.PASSWORD_CHANGE_REQUIRED -> _uiState.value =
                        LoginUiState.PasswordChangeRequired(
                            token = response.passwordChangeToken.orEmpty()
                        )

                    AuthError.ACCOUNT_LOCKED -> _uiState.value = LoginUiState.AccountLocked(
                        lockedUntil = response.lockedUntil.orEmpty()
                    )

                    AuthError.INVALID_CREDENTIALS -> {
                        _snackbarMessage.value = R.string.access_error
                        _uiState.value = LoginUiState.Idle
                    }

                    else -> _uiState.value = LoginUiState.Error(
                        messageResId = response.error.toErrorMessageId(),
                        onRepeat = { login() }
                    )
                }
            } catch (e: Exception) {
                _uiState.value = LoginUiState.Error(
                    messageResId = R.string.login_error,
                    onRepeat = { login() }
                )
            }
        }
    }

    /** Запрашивает новую CAPTCHA (после 3 ошибок или по кнопке «Обновить»). */
    fun refreshCaptcha() {
        viewModelScope.launch {
            showCaptcha(null)
        }
    }

    fun backToLogin() {
        captchaId = null
        sessionId = ""
        _captchaAnswerField.value = ""
        _twoFactorCodeField.value = ""
        stopResendCountdown()
        stopSoftLockCountdown()
        _uiState.value = LoginUiState.Idle
    }

    private fun stopSoftLockCountdown() {
        softLockJob?.cancel()
        softLockJob = null
        _softLockSeconds.value = 0
    }

    private fun startSoftLockCountdown(seconds: Int) {
        stopSoftLockCountdown()
        _softLockSeconds.value = seconds.coerceAtLeast(0)
        softLockJob = viewModelScope.launch {
            while (_softLockSeconds.value > 0) {
                delay(1_000)
                _softLockSeconds.value -= 1
            }
            if (_uiState.value is LoginUiState.TwoFactorSoftLocked) continueAfterSoftLock()
        }
    }

    /** Продолжение после мягкой паузы: не требует повторного ввода пароля. */
    fun continueAfterSoftLock() {
        if (sessionId.isBlank()) {
            _uiState.value = LoginUiState.Idle
            return
        }
        resumeTwoFactor()
    }

    fun verifyTwoFactor(challengeId: String) {
        val current = _uiState.value as? LoginUiState.TwoFactorRequired
        viewModelScope.launch {
            _uiState.value = LoginUiState.Loading
            try {
                val response = verifyTwoFactorUseCase(
                    challengeId = challengeId,
                    code = _twoFactorCodeField.value.trim(),
                    sessionId = sessionId.takeIf { it.isNotBlank() },
                    captchaId = current?.captchaId,
                    captchaAnswer = _captchaAnswerField.value.trim().takeIf { it.isNotEmpty() },
                )
                handleVerifyResponse(response, current)
            } catch (e: Exception) {
                _snackbarMessage.value = R.string.login_error
                _uiState.value = current ?: LoginUiState.Idle
            }
        }
    }

    // ЛР7: ветка 2FA и разбор ответа verify вынесены (было CC 12 и 10).
    private fun enterTwoFactor(response: com.snowkey.viday.model.AuthResult) {
        captchaId = null
        _captchaAnswerField.value = ""
        _twoFactorCodeField.value = ""
        sessionId = response.sessionId ?: sessionId
        val seconds = response.resendAvailableInSeconds ?: 60
        _uiState.value = LoginUiState.TwoFactorRequired(
            challengeId = response.challengeId.orEmpty(),
            channel = response.channel.orEmpty(),
            emailMasked = response.emailMasked.orEmpty(),
            resendAvailableInSeconds = seconds,
            codeExpiresInSeconds = response.codeExpiresInSeconds ?: 300,
            sessionId = sessionId,
            attemptsRemaining = response.attemptsRemaining ?: 5,
            captchaRequired = response.captchaRequired,
        )
        startResendCountdown(seconds)
        if (response.captchaRequired) refreshTwoFactorCaptcha()
    }

    private fun handleVerifyResponse(
        response: com.snowkey.viday.model.AuthResult,
        current: LoginUiState.TwoFactorRequired?,
    ) {
        when (response.error) {
            AuthError.OK -> onAuthenticated(response.userId)
            AuthError.PASSWORD_CHANGE_REQUIRED -> showPasswordChangeRequired(response)
            AuthError.INVALID_CREDENTIALS -> handleWrongCode(response, current)
            AuthError.TWO_FACTOR_CAPTCHA_REQUIRED -> handleTwoFactorCaptcha(response, current)
            AuthError.CODE_ALREADY_USED -> handleCodeAlreadyUsed(current)
            AuthError.SOFT_LOCKED -> enterSoftLock(response, current)
            AuthError.CHALLENGE_EXPIRED -> handleChallengeExpired()
            else -> handleGenericAuthError(response, current)
        }
    }

    // ЛР7: ветки handleVerifyResponse вынесены в helpers (CC 14 -> 9).
    private fun showPasswordChangeRequired(response: com.snowkey.viday.model.AuthResult) {
        _uiState.value = LoginUiState.PasswordChangeRequired(token = response.passwordChangeToken.orEmpty())
    }

    private fun handleTwoFactorCaptcha(
        response: com.snowkey.viday.model.AuthResult,
        current: LoginUiState.TwoFactorRequired?,
    ) {
        _snackbarMessage.value = R.string.captcha_required
        val state = current?.copy(
            captchaRequired = true,
            captchaId = response.captchaId,
            captchaImageBase64 = response.imageBase64,
            attemptsRemaining = response.attemptsRemaining ?: current.attemptsRemaining,
        ) ?: returnToIdleWithMessage(R.string.captcha_required)
        _uiState.value = state
        if (response.imageBase64 == null) refreshTwoFactorCaptcha()
    }

    private fun handleCodeAlreadyUsed(current: LoginUiState.TwoFactorRequired?) {
        _snackbarMessage.value = R.string.code_already_used
        _uiState.value = current ?: LoginUiState.Idle
    }

    private fun handleChallengeExpired() {
        _snackbarMessage.value = R.string.code_expired
        // Не выкидываем пользователя на экран пароля: сначала пробуем
        // возобновить сессию по сохранённому sessionId.
        resumeTwoFactor()
    }

    private fun handleGenericAuthError(
        response: com.snowkey.viday.model.AuthResult,
        current: LoginUiState.TwoFactorRequired?,
    ) {
        _snackbarMessage.value = response.error.toErrorMessageId()
        _uiState.value = current ?: LoginUiState.Idle
    }

    private fun returnToIdleWithMessage(message: Int): LoginUiState {
        _snackbarMessage.value = message
        return LoginUiState.Idle
    }

    private fun handleWrongCode(
        response: com.snowkey.viday.model.AuthResult,
        current: LoginUiState.TwoFactorRequired?,
    ) {
        _snackbarMessage.value = R.string.invalid_code
        if (current == null) {
            _uiState.value = LoginUiState.Idle
            return
        }
        val needCaptcha = response.captchaRequired
        _uiState.value = current.copy(
            attemptsRemaining = response.attemptsRemaining ?: current.attemptsRemaining,
            captchaRequired = needCaptcha,
        )
        if (needCaptcha) refreshTwoFactorCaptcha()
    }

    private fun enterSoftLock(
        response: com.snowkey.viday.model.AuthResult,
        current: LoginUiState.TwoFactorRequired?,
    ) {
        stopResendCountdown()
        val seconds = response.retryAfterSeconds ?: 10
        _uiState.value = LoginUiState.TwoFactorSoftLocked(
            challengeId = response.challengeId ?: current?.challengeId.orEmpty(),
            sessionId = response.sessionId ?: sessionId,
            retryAfterSeconds = seconds,
        )
        startSoftLockCountdown(seconds)
    }

    fun resendTwoFactor(challengeId: String) {
        if (_resendSeconds.value > 0) return
        val current = _uiState.value as? LoginUiState.TwoFactorRequired
        viewModelScope.launch {
            try {
                val response = resendTwoFactorUseCase(
                    challengeId = challengeId,
                    sessionId = sessionId.takeIf { it.isNotBlank() },
                    captchaId = current?.captchaId,
                    captchaAnswer = _captchaAnswerField.value.trim().takeIf { it.isNotEmpty() },
                )
                handleResendResponse(response, current)
            } catch (e: Exception) {
                _snackbarMessage.value = R.string.network_error
                _uiState.value = current ?: LoginUiState.Idle
            }
        }
    }

    fun changePassword(token: String, newPassword: String) {
        viewModelScope.launch {
            _uiState.value = LoginUiState.Loading
            try {
                val success = changePasswordUseCase(token, newPassword)
                if (success) {
                    _uiState.value = LoginUiState.Idle
                } else {
                    _uiState.value = LoginUiState.Error(
                        messageResId = R.string.login_error,
                        onRepeat = { }
                    )
                }
            } catch (e: Exception) {
                _uiState.value = LoginUiState.Error(
                    messageResId = R.string.login_error,
                    onRepeat = { }
                )
            }
        }
    }

    /** Получаем картинку капчи, привязанную к текущей pre-auth сессии. */
    fun refreshTwoFactorCaptcha() {
        val useCase = getTwoFactorCaptchaUseCase ?: return
        if (sessionId.isBlank()) return
        viewModelScope.launch {
            val result = useCase(_usernameField.value.trim(), sessionId)
            val current = _uiState.value as? LoginUiState.TwoFactorRequired ?: return@launch
            if (result.error == AuthError.OK && result.captchaId != null && result.imageBase64 != null) {
                _uiState.value = current.copy(
                    captchaRequired = true,
                    captchaId = result.captchaId,
                    captchaImageBase64 = result.imageBase64,
                )
            }
        }
    }

    /** Возобновляем состояние 2FA без повторного ввода пароля. */
    fun resumeTwoFactor() {
        val useCase = resumeTwoFactorUseCase ?: return
        if (sessionId.isBlank()) return
        viewModelScope.launch {
            try {
                val response = useCase(sessionId)
                when (response.error) {
                    AuthError.TWO_FACTOR_REQUIRED -> enterTwoFactor(response)
                    AuthError.SOFT_LOCKED -> enterSoftLock(response, null)
                    AuthError.CHALLENGE_EXPIRED -> {
                        sessionId = ""
                        _uiState.value = LoginUiState.Idle
                    }
                    else -> {
                        _snackbarMessage.value = response.error.toErrorMessageId()
                    }
                }
            } catch (e: Exception) {
                _snackbarMessage.value = R.string.network_error
            }
        }
    }

    private suspend fun showCaptcha(
        messageResId: Int? = null,
        attemptsRemaining: Int? = null,
    ) {
        _uiState.value = LoginUiState.Loading
        val result = getCaptchaUseCase(_usernameField.value.trim())
        _captchaAnswerField.value = ""
        val captchaIdValue = result.captchaId
        val imageBase64 = result.imageBase64
        if (result.error == AuthError.OK && captchaIdValue != null && imageBase64 != null) {
            captchaId = captchaIdValue
            _uiState.value = LoginUiState.CaptchaRequired(
                captchaId = captchaIdValue,
                imageBase64 = imageBase64,
                messageResId = messageResId,
                // GET /api/auth/captcha не возвращает счётчик — берём его из
                // ответа login/2fa, который и вызвал требование капчи.
                attemptsRemaining = attemptsRemaining ?: result.attemptsRemaining
            )
        } else {
            captchaId = null
            _uiState.value = LoginUiState.Error(
                messageResId = result.error.toErrorMessageId(),
                onRepeat = { refreshCaptcha() }
            )
        }
    }

    private fun onAuthenticated(userId: Long?) {
        val authData = AuthData(
            login = _usernameField.value.trim(),
            // Пароль не храним: при 2FA каждый вход всё равно требует код из письма.
            password = "",
            sessionId = ""
        )
        viewModelScope.launch { prefsDataSource.setAuthData(authData) }
        stopResendCountdown()
        stopSoftLockCountdown()
        captchaId = null
        sessionId = ""
        _captchaAnswerField.value = ""
        _uiState.value = LoginUiState.Success(userId ?: 0L)
    }

    // ЛР7: успешный resend вынесен в отдельный helper (CC handleResendResponse 11 -> 6).
    private fun applyResendOk(
        response: com.snowkey.viday.model.AuthResult,
        current: LoginUiState.TwoFactorRequired?,
    ) {
        _snackbarMessage.value = R.string.code_resent
        val seconds = response.resendAvailableInSeconds ?: 60
        if (current != null) {
            _uiState.value = current.copy(
                resendAvailableInSeconds = seconds,
                codeExpiresInSeconds = response.codeExpiresInSeconds
                    ?: current.codeExpiresInSeconds,
                sessionId = response.sessionId ?: current.sessionId,
                captchaRequired = false,
                captchaId = null,
                captchaImageBase64 = null,
                attemptsRemaining = response.attemptsRemaining ?: current.attemptsRemaining
            )
        }
        startResendCountdown(seconds)
    }

    // ЛР7: разбор ответа resend вынесен из resendTwoFactor (CC 14 -> 8).
    private fun handleResendResponse(
        response: com.snowkey.viday.model.AuthResult,
        current: LoginUiState.TwoFactorRequired?,
    ) {
        when (response.error) {
            AuthError.OK -> applyResendOk(response, current)
            AuthError.RESEND_TOO_SOON -> handleResendTooSoon(response)
            AuthError.EMAIL_DELIVERY_FAILED -> handleEmailDeliveryFailed(current)
            AuthError.TWO_FACTOR_CAPTCHA_REQUIRED -> handleResendCaptcha(response, current)
            AuthError.SOFT_LOCKED -> enterSoftLock(response, current)
            AuthError.CODE_ALREADY_USED -> handleCodeAlreadyUsed(current)
            else -> handleGenericAuthError(response, current)
        }
    }

    private fun handleResendTooSoon(response: com.snowkey.viday.model.AuthResult) {
        _snackbarMessage.value = R.string.resend_too_soon
        startResendCountdown(response.retryAfterSeconds ?: 60)
    }

    private fun handleEmailDeliveryFailed(current: LoginUiState.TwoFactorRequired?) {
        _snackbarMessage.value = R.string.email_delivery_error
        _uiState.value = current ?: LoginUiState.Idle
    }

    private fun handleResendCaptcha(
        response: com.snowkey.viday.model.AuthResult,
        current: LoginUiState.TwoFactorRequired?,
    ) {
        _snackbarMessage.value = R.string.captcha_required
        val state = current?.copy(
            captchaRequired = true,
            captchaId = response.captchaId,
            captchaImageBase64 = response.imageBase64,
        )
        _uiState.value = state ?: LoginUiState.Idle
        if (response.imageBase64 == null) refreshTwoFactorCaptcha()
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
