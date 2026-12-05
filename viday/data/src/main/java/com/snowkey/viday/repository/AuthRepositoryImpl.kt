package com.snowkey.viday.repository

import com.google.gson.Gson
import com.snowkey.viday.api.ApiService
import com.snowkey.viday.api.TokenManager
import com.snowkey.viday.api.requests.LoginRequest
import com.snowkey.viday.api.requests.PasswordChangeRequest
import com.snowkey.viday.api.requests.PasswordRecoveryConfirmRequest
import com.snowkey.viday.api.requests.PasswordRecoveryRequest
import com.snowkey.viday.api.requests.ResendTwoFactorRequest
import com.snowkey.viday.api.requests.SignUpRequest
import com.snowkey.viday.api.requests.VerifyTwoFactorRequest
import com.snowkey.viday.api.responses.AccountLockedResponse
import com.snowkey.viday.api.responses.InvalidCredentialsResponse
import com.snowkey.viday.api.responses.LoginResponse
import com.snowkey.viday.api.responses.ResendTwoFactorResponse
import com.snowkey.viday.model.AuthError
import com.snowkey.viday.model.AuthResult
import com.snowkey.viday.model.CaptchaResult
import retrofit2.HttpException
import java.io.IOException

class AuthRepositoryImpl(
    private val apiService: ApiService,
    private val tokenManager: TokenManager
) : AuthRepository {
    private val gson = Gson()

    override suspend fun login(
        login: String,
        password: String,
        captchaId: String?,
        captchaAnswer: String?
    ): AuthResult {
        return try {
            val response = apiService.login(
                LoginRequest(
                    username = login,
                    password = password,
                    captchaId = captchaId,
                    captchaAnswer = captchaAnswer
                )
            )
            val body = response.body()
            when (response.code()) {
                200 -> when {
                    !body?.token.isNullOrBlank() -> {
                        tokenManager.saveToken(body!!.token!!)
                        AuthResult(
                            error = AuthError.OK,
                            userId = tokenManager.getUserId(),
                            userName = login
                        )
                    }

                    !body?.passwordChangeToken.isNullOrBlank() -> AuthResult(
                        error = AuthError.PASSWORD_CHANGE_REQUIRED,
                        passwordChangeToken = body!!.passwordChangeToken
                    )

                    else -> AuthResult(error = AuthError.SERVER_ERROR)
                }

                202 -> AuthResult(
                    error = AuthError.TWO_FACTOR_REQUIRED,
                    challengeId = body?.challengeId,
                    channel = body?.channel,
                    emailMasked = body?.emailMasked,
                    resendAvailableInSeconds = body?.resendAvailableInSeconds ?: 60,
                    codeExpiresInSeconds = body?.codeExpiresInSeconds ?: 300
                )

                400 -> parseCaptchaOrValidation(response.errorBody()?.string())
                401 -> parseInvalidCredentials(response.errorBody()?.string())
                423 -> parseLocked(response.errorBody()?.string())
                502 -> AuthResult(error = AuthError.EMAIL_DELIVERY_FAILED)
                else -> AuthResult(error = AuthError.SERVER_ERROR)
            }
        } catch (e: HttpException) {
            handleHttpException(e)
        } catch (e: IOException) {
            AuthResult(error = AuthError.NETWORK_ERROR)
        } catch (e: Exception) {
            AuthResult(error = AuthError.UNKNOWN_ERROR)
        }
    }

    override suspend fun getCaptcha(username: String): CaptchaResult {
        return try {
            val response = apiService.getCaptcha(username)
            val body = response.body()
            if (response.isSuccessful && body != null) {
                CaptchaResult(
                    error = AuthError.OK,
                    captchaId = body.captchaId,
                    imageBase64 = body.imageBase64,
                    expiresInSeconds = body.expiresInSeconds
                )
            } else {
                CaptchaResult(error = AuthError.SERVER_ERROR)
            }
        } catch (e: IOException) {
            CaptchaResult(error = AuthError.NETWORK_ERROR)
        } catch (e: Exception) {
            CaptchaResult(error = AuthError.UNKNOWN_ERROR)
        }
    }

    override suspend fun resendTwoFactor(challengeId: String): AuthResult {
        return try {
            val response = apiService.resendTwoFactor(ResendTwoFactorRequest(challengeId))
            val body = response.body()
            when (response.code()) {
                202 -> AuthResult(
                    error = AuthError.OK,
                    challengeId = body?.challengeId ?: challengeId,
                    emailMasked = body?.emailMasked,
                    resendAvailableInSeconds = body?.resendAvailableInSeconds ?: 60,
                    codeExpiresInSeconds = body?.codeExpiresInSeconds ?: 300
                )

                429 -> {
                    val parsed = parseResendBody(response.errorBody()?.string())
                    AuthResult(
                        error = AuthError.RESEND_TOO_SOON,
                        retryAfterSeconds = parsed?.retryAfterSeconds ?: 60
                    )
                }

                400 -> AuthResult(error = AuthError.CHALLENGE_EXPIRED)
                502 -> AuthResult(error = AuthError.EMAIL_DELIVERY_FAILED)
                else -> AuthResult(error = AuthError.SERVER_ERROR)
            }
        } catch (e: HttpException) {
            handleHttpException(e)
        } catch (e: IOException) {
            AuthResult(error = AuthError.NETWORK_ERROR)
        } catch (e: Exception) {
            AuthResult(error = AuthError.UNKNOWN_ERROR)
        }
    }

    override suspend fun verifyTwoFactor(challengeId: String, code: String): AuthResult {
        return try {
            val response = apiService.verifyTwoFactor(VerifyTwoFactorRequest(challengeId, code))
            val body = response.body()
            when (response.code()) {
                200 -> when {
                    !body?.token.isNullOrBlank() -> {
                        tokenManager.saveToken(body!!.token!!)
                        AuthResult(error = AuthError.OK, userId = tokenManager.getUserId())
                    }

                    !body?.passwordChangeToken.isNullOrBlank() -> AuthResult(
                        error = AuthError.PASSWORD_CHANGE_REQUIRED,
                        passwordChangeToken = body!!.passwordChangeToken
                    )

                    else -> AuthResult(error = AuthError.SERVER_ERROR)
                }

                400 -> AuthResult(error = AuthError.CHALLENGE_EXPIRED)
                401 -> parseInvalidCredentials(response.errorBody()?.string())
                else -> AuthResult(error = AuthError.SERVER_ERROR)
            }
        } catch (e: HttpException) {
            handleHttpException(e)
        } catch (e: IOException) {
            AuthResult(error = AuthError.NETWORK_ERROR)
        } catch (e: Exception) {
            AuthResult(error = AuthError.UNKNOWN_ERROR)
        }
    }

    private fun parseCaptchaOrValidation(errorBody: String?): AuthResult {
        val parsed = errorBody?.let {
            runCatching { gson.fromJson(it, InvalidCredentialsResponse::class.java) }.getOrNull()
        }
        return if (parsed?.captchaRequired == true) {
            AuthResult(
                error = AuthError.CAPTCHA_REQUIRED,
                attemptsRemaining = parsed.attemptsRemaining,
                captchaRequired = true
            )
        } else {
            AuthResult(error = AuthError.VALIDATION_ERROR)
        }
    }

    private fun parseInvalidCredentials(errorBody: String?): AuthResult {
        val parsed = errorBody?.let {
            runCatching { gson.fromJson(it, InvalidCredentialsResponse::class.java) }.getOrNull()
        }
        // Третий неверный пароль backend помечает captchaRequired=true:
        // клиент сразу показывает CAPTCHA, не дожидаясь четвёртой попытки.
        return if (parsed?.captchaRequired == true) {
            AuthResult(
                error = AuthError.CAPTCHA_REQUIRED,
                attemptsRemaining = parsed.attemptsRemaining,
                captchaRequired = true
            )
        } else {
            AuthResult(
                error = AuthError.INVALID_CREDENTIALS,
                attemptsRemaining = parsed?.attemptsRemaining
            )
        }
    }

    private fun parseLocked(errorBody: String?): AuthResult {
        val lockedUntil = errorBody?.let {
            runCatching { gson.fromJson(it, AccountLockedResponse::class.java).lockedUntil }.getOrNull()
        }
        return AuthResult(error = AuthError.ACCOUNT_LOCKED, lockedUntil = lockedUntil)
    }

    private fun parseResendBody(errorBody: String?): ResendTwoFactorResponse? =
        errorBody?.let {
            runCatching { gson.fromJson(it, ResendTwoFactorResponse::class.java) }.getOrNull()
        }

    private fun handleHttpException(e: HttpException): AuthResult {
        val errorBody = e.response()?.errorBody()?.string()
        return when (e.code()) {
            400 -> AuthResult(error = AuthError.CHALLENGE_EXPIRED)
            401 -> parseInvalidCredentials(errorBody)
            423 -> parseLocked(errorBody)
            429 -> AuthResult(
                error = AuthError.RESEND_TOO_SOON,
                retryAfterSeconds = parseResendBody(errorBody)?.retryAfterSeconds ?: 60
            )
            502 -> AuthResult(error = AuthError.EMAIL_DELIVERY_FAILED)
            else -> AuthResult(error = AuthError.SERVER_ERROR)
        }
    }

    override suspend fun changePassword(token: String, newPassword: String): Boolean {
        return try {
            apiService.changePassword(PasswordChangeRequest(token, newPassword))
            true
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun requestRecovery(username: String): Boolean {
        return try {
            apiService.requestRecovery(PasswordRecoveryRequest(username))
            true
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun confirmRecovery(username: String, code: String, newPassword: String): Boolean {
        return try {
            apiService.confirmRecovery(PasswordRecoveryConfirmRequest(username, code, newPassword))
            true
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun signup(username: String, password: String, email: String?): AuthResult {
        return try {
            val registered = apiService.register(SignUpRequest(username, password, email.orEmpty()))
            val loginResult = login(username, password)
            if (loginResult.error == AuthError.OK) {
                loginResult.copy(
                    userId = registered.id,
                    userName = registered.username
                )
            } else {
                loginResult
            }
        } catch (e: HttpException) {
            when (e.code()) {
                409 -> AuthResult(error = AuthError.USER_ALREADY_EXISTS)
                400 -> AuthResult(error = AuthError.VALIDATION_ERROR)
                502 -> AuthResult(error = AuthError.EMAIL_DELIVERY_FAILED)
                else -> AuthResult(error = AuthError.SERVER_ERROR)
            }
        } catch (e: IOException) {
            AuthResult(error = AuthError.NETWORK_ERROR)
        } catch (e: Exception) {
            AuthResult(error = AuthError.UNKNOWN_ERROR)
        }
    }

    override fun logout() {
        tokenManager.clearToken()
    }

    override fun getAuthorizedUserName(): String? {
        return tokenManager.getUsername()
    }
}
