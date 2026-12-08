package com.vidayapi.controller

import com.vidayapi.dto.requests.LoginRequest
import com.vidayapi.dto.requests.PasswordChangeRequest
import com.vidayapi.dto.requests.PasswordRecoveryConfirmRequest
import com.vidayapi.dto.requests.PasswordRecoveryRequest
import com.vidayapi.dto.requests.ResendTwoFactorRequest
import com.vidayapi.dto.requests.ResumeTwoFactorRequest
import com.vidayapi.dto.requests.SignUpRequest
import com.vidayapi.dto.requests.VerifyTwoFactorRequest
import com.vidayapi.dto.responses.AccountLockedResponse
import com.vidayapi.dto.responses.CaptchaRequiredResponse
import com.vidayapi.dto.responses.CaptchaResponse
import com.vidayapi.dto.responses.CodeAlreadyUsedResponse
import com.vidayapi.dto.responses.InvalidCredentialsResponse
import com.vidayapi.dto.responses.LoginResponse
import com.vidayapi.dto.responses.MessageResponse
import com.vidayapi.dto.responses.PasswordChangeRequiredResponse
import com.vidayapi.dto.responses.ResendTooSoonResponse
import com.vidayapi.dto.responses.ResendTwoFactorResponse
import com.vidayapi.dto.responses.SoftLockedResponse
import com.vidayapi.dto.responses.TwoFactorChallengeResponse
import com.vidayapi.dto.responses.UserResponse
import com.vidayapi.model.Error
import com.vidayapi.service.AuthenticationService
import com.vidayapi.service.CaptchaService
import com.vidayapi.service.LoginOutcome
import com.vidayapi.service.ResendOutcome
import com.vidayapi.service.TwoFactorOutcome
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Аутентификация (ЛР2 + ЛР5).
 *
 * Все эндпоинты анонимные; RLS-фильтр переключает их на ограниченную роль
 * viday_auth (см. RlsContextResolver), поэтому обработка логина не получает
 * прав администратора стенда.
 *
 * Сценарий входа:
 *  1. POST /api/auth/login — пароль;
 *     * 200 + JWT — успех;
 *     * 202 + challengeId — включён второй фактор, нужен код из письма;
 *     * 200 + passwordChangeToken — пароль просрочен, доступен только его смена;
 *     * 401 + attemptsRemaining — неверный пароль;
 *     * 400 + captchaRequired — после 3 ошибок нужна CAPTCHA;
 *     * 423 + lockedUntil — превышен лимит попыток;
 *  2. GET /api/auth/captcha?username=... — картинка CAPTCHA;
 *  3. POST /api/auth/2fa/verify — код из письма; выдаёт JWT либо
 *     ограниченный токен смены пароля;
 *  4. POST /api/auth/2fa/resend — повторная отправка кода (не чаще 1 раза
 *     в минуту);
 *  5. POST /api/auth/recovery/request|confirm — восстановление после блокировки.
 */
@RestController
@RequestMapping("/api/auth")
class AuthController(
    private val authenticationService: AuthenticationService,
    private val captchaService: CaptchaService,
) {
    private val logger = LoggerFactory.getLogger(AuthController::class.java)

    @PostMapping("/login")
    fun login(@RequestBody request: LoginRequest): ResponseEntity<Any> =
        authenticationService.login(
            username = request.username,
            password = request.password,
            captchaId = request.captchaId,
            captchaAnswer = request.captchaAnswer,
            sessionId = request.sessionId,
        ).fold(
            onSuccess = { outcome ->
                when (outcome) {
                    is LoginOutcome.Authenticated ->
                        ResponseEntity.ok(LoginResponse(token = outcome.token))

                    is LoginOutcome.TwoFactorRequired ->
                        ResponseEntity.accepted().body(
                            twoFactorBody(outcome),
                        )

                    is LoginOutcome.PasswordChangeRequired ->
                        ResponseEntity.ok(
                            PasswordChangeRequiredResponse(passwordChangeToken = outcome.passwordChangeToken),
                        )

                    is LoginOutcome.InvalidCredentials ->
                        ResponseEntity.status(401).body(
                            InvalidCredentialsResponse(
                                attemptsRemaining = outcome.attemptsRemaining,
                                captchaRequired = outcome.captchaRequired,
                            ),
                        )

                    is LoginOutcome.CaptchaRequired ->
                        ResponseEntity.badRequest().body(
                            CaptchaRequiredResponse(
                                attemptsRemaining = outcome.attemptsRemaining,
                                failedAttempts = outcome.failedAttempts,
                            ),
                        )

                    is LoginOutcome.Locked ->
                        ResponseEntity.status(423).body(
                            AccountLockedResponse(lockedUntil = outcome.lockedUntil.toString()),
                        )

                    is LoginOutcome.SoftLocked ->
                        ResponseEntity.status(429)
                            .header("Retry-After", outcome.retryAfterSeconds.toString())
                            .body(
                                SoftLockedResponse(
                                    challengeId = outcome.challengeId,
                                    sessionId = outcome.sessionId,
                                    retryAfterSeconds = outcome.retryAfterSeconds,
                                ),
                            )

                    is LoginOutcome.ChallengeExpired ->
                        ResponseEntity.badRequest().body(mapOf("error" to outcome.reason))
                }
            },
            onFailure = { error -> authFailure("Login failed", error) },
        )

    /**
     * CAPTCHA можно запросить для любого username: endpoint не проверяет
     * существование аккаунта и не раскрывает его.
     */
    @GetMapping("/captcha")
    fun captcha(@RequestParam username: String): ResponseEntity<Any> =
        captchaService.createCaptcha(username).fold(
            onSuccess = { creation ->
                ResponseEntity.ok(
                    CaptchaResponse(
                        captchaId = creation.captchaId,
                        imageBase64 = creation.imageBase64,
                        mimeType = creation.mimeType,
                        expiresInSeconds = creation.expiresInSeconds,
                    ),
                )
            },
            onFailure = { error ->
                when (error) {
                    is Error.ValidationFailed -> ResponseEntity.badRequest().body(
                        mapOf("error" to error.details),
                    )

                    else -> internalError("Captcha generation failed", error)
                }
            },
        )

    @PostMapping("/register")
    fun register(@RequestBody request: SignUpRequest): ResponseEntity<Any> =
        authenticationService.register(request.username, request.password, request.email).fold(
            onSuccess = { user ->
                ResponseEntity.status(201).body(
                    UserResponse(
                        id = user.id?.toLong() ?: 0L,
                        username = user.username,
                        role = user.role.name,
                    ),
                )
            },
            onFailure = { error ->
                when (error) {
                    is Error.AlreadyExists ->
                        ResponseEntity.status(409).body(mapOf("error" to "User already exists"))

                    is Error.ValidationFailed -> ResponseEntity.status(400).body(
                        mapOf("error" to "Invalid input", "details" to error.details),
                    )

                    else -> {
                        logger.error("Registration failed for username='{}'", request.username, error)
                        ResponseEntity.status(500).body(mapOf("error" to "Registration failed"))
                    }
                }
            },
        )

    @PostMapping("/2fa/verify")
    fun verifyTwoFactor(@RequestBody request: VerifyTwoFactorRequest): ResponseEntity<Any> =
        authenticationService.verifyTwoFactor(
            challengeId = request.challengeId,
            code = request.code,
            sessionId = request.sessionId,
            captchaId = request.captchaId,
            captchaAnswer = request.captchaAnswer,
        ).fold(
            onSuccess = { outcome ->
                when (outcome) {
                    is TwoFactorOutcome.Authenticated ->
                        ResponseEntity.ok(LoginResponse(token = outcome.token))

                    is TwoFactorOutcome.PasswordChangeRequired ->
                        ResponseEntity.ok(
                            PasswordChangeRequiredResponse(passwordChangeToken = outcome.passwordChangeToken),
                        )

                    is TwoFactorOutcome.InvalidCode ->
                        ResponseEntity.status(401).body(
                            InvalidCredentialsResponse(
                                error = "Invalid verification code",
                                attemptsRemaining = outcome.attemptsRemaining,
                                captchaRequired = outcome.captchaRequired,
                                canResend = outcome.canResend,
                                resendAvailableInSeconds = outcome.resendAvailableInSeconds,
                                codeExpiresInSeconds = outcome.codeExpiresInSeconds,
                                sessionId = outcome.sessionId,
                            ),
                        )

                    is TwoFactorOutcome.CaptchaRequired ->
                        ResponseEntity.badRequest().body(
                            CaptchaRequiredResponse(
                                attemptsRemaining = outcome.attemptsRemaining,
                                failedAttempts = 0,
                                challengeId = outcome.challengeId,
                                sessionId = outcome.sessionId,
                                captchaId = outcome.captchaId,
                                imageBase64 = outcome.imageBase64,
                                expiresInSeconds = outcome.expiresInSeconds,
                                codeExpiresInSeconds = outcome.codeExpiresInSeconds,
                            ),
                        )

                    is TwoFactorOutcome.CodeAlreadyUsed ->
                        ResponseEntity.status(409).body(
                            CodeAlreadyUsedResponse(
                                challengeId = outcome.challengeId,
                                sessionId = outcome.sessionId,
                            ),
                        )

                    is TwoFactorOutcome.SoftLocked ->
                        ResponseEntity.status(429)
                            .header("Retry-After", outcome.retryAfterSeconds.toString())
                            .body(
                                SoftLockedResponse(
                                    challengeId = outcome.challengeId,
                                    sessionId = outcome.sessionId,
                                    retryAfterSeconds = outcome.retryAfterSeconds,
                                ),
                            )

                    is TwoFactorOutcome.ChallengeExpired ->
                        ResponseEntity.status(400).body(
                            mapOf("error" to "Verification challenge expired", "details" to outcome.reason),
                        )
                }
            },
            onFailure = { error -> internalError("Two-factor verification failed", error) },
        )

    @PostMapping("/2fa/resend")
    fun resendTwoFactor(@RequestBody request: ResendTwoFactorRequest): ResponseEntity<Any> =
        authenticationService.resendTwoFactor(
            challengeId = request.challengeId,
            sessionId = request.sessionId,
            captchaId = request.captchaId,
            captchaAnswer = request.captchaAnswer,
        ).fold(
            onSuccess = { outcome ->
                when (outcome) {
                    is ResendOutcome.Sent ->
                        ResponseEntity.accepted().body(
                            ResendTwoFactorResponse(
                                challengeId = outcome.challengeId,
                                emailMasked = outcome.emailMasked,
                                resendAvailableInSeconds = outcome.resendAvailableInSeconds,
                                codeExpiresInSeconds = outcome.codeExpiresInSeconds,
                                sessionId = outcome.sessionId,
                            ),
                        )

                    is ResendOutcome.TooSoon ->
                        ResponseEntity.status(429)
                            .header("Retry-After", outcome.retryAfterSeconds.toString())
                            .body(ResendTooSoonResponse(retryAfterSeconds = outcome.retryAfterSeconds))

                    is ResendOutcome.LimitExceeded ->
                        ResponseEntity.status(429).body(
                            mapOf("error" to "Resend limit exceeded"),
                        )

                    is ResendOutcome.ChallengeExpired ->
                        ResponseEntity.status(400).body(
                            mapOf("error" to "Verification challenge expired", "details" to outcome.reason),
                        )

                    is ResendOutcome.CaptchaRequired ->
                        ResponseEntity.badRequest().body(
                            CaptchaRequiredResponse(
                                attemptsRemaining = 0,
                                challengeId = outcome.challengeId,
                                sessionId = outcome.sessionId,
                                captchaId = outcome.captchaId,
                                imageBase64 = outcome.imageBase64,
                                expiresInSeconds = outcome.expiresInSeconds,
                            ),
                        )
                }
            },
            onFailure = { error -> authFailure("Two-factor resend failed", error) },
        )

    /** CAPTCHA для 2FA: привязана к сессии, не требует существования аккаунта. */
    @GetMapping("/2fa/captcha")
    fun twoFactorCaptcha(
        @RequestParam username: String,
        @RequestParam sessionId: String,
    ): ResponseEntity<Any> =
        captchaService.createTwoFactorCaptcha(username, authenticationService.hashSessionToken(sessionId)).fold(
            onSuccess = { creation ->
                ResponseEntity.ok(
                    CaptchaResponse(
                        captchaId = creation.captchaId,
                        imageBase64 = creation.imageBase64,
                        mimeType = creation.mimeType,
                        expiresInSeconds = creation.expiresInSeconds,
                    ),
                )
            },
            onFailure = { error -> authFailure("Two-factor captcha failed", error) },
        )

    /** Возобновление 2FA после перезапуска приложения без повторного пароля. */
    @PostMapping("/2fa/resume")
    fun resumeTwoFactor(@RequestBody request: ResumeTwoFactorRequest): ResponseEntity<Any> =
        authenticationService.resumeTwoFactor(request.sessionId).fold(
            onSuccess = { outcome ->
                when (outcome) {
                    is LoginOutcome.TwoFactorRequired -> ResponseEntity.accepted().body(twoFactorBody(outcome))
                    is LoginOutcome.SoftLocked ->
                        ResponseEntity.status(429)
                            .header("Retry-After", outcome.retryAfterSeconds.toString())
                            .body(
                                SoftLockedResponse(
                                    challengeId = outcome.challengeId,
                                    sessionId = outcome.sessionId,
                                    retryAfterSeconds = outcome.retryAfterSeconds,
                                ),
                            )

                    is LoginOutcome.ChallengeExpired ->
                        ResponseEntity.badRequest().body(mapOf("error" to outcome.reason))

                    else -> ResponseEntity.status(500).body(mapOf("error" to "Unexpected resume outcome"))
                }
            },
            onFailure = { error -> authFailure("Two-factor resume failed", error) },
        )

    @PostMapping("/password/change")
    fun changePassword(@RequestBody request: PasswordChangeRequest): ResponseEntity<Any> =
        authenticationService.changePassword(request.passwordChangeToken, request.newPassword).fold(
            onSuccess = { ResponseEntity.ok(MessageResponse("Password changed")) },
            onFailure = { error ->
                when (error) {
                    is Error.Unauthorized ->
                        ResponseEntity.status(401).body(mapOf("error" to "Invalid password change token"))

                    is Error.ValidationFailed -> ResponseEntity.status(400).body(
                        mapOf("error" to "Invalid input", "details" to error.details),
                    )

                    is Error.NotFound -> ResponseEntity.status(404).body(mapOf("error" to "User not found"))
                    else -> internalError("Password change failed", error)
                }
            },
        )

    /**
     * Запрос восстановления всегда отвечает 202, чтобы не раскрывать,
     * существует ли аккаунт с таким именем (защита от перебора пользователей).
     * Ошибку доставки письма логируем, но клиенту не раскрываем.
     */
    @PostMapping("/recovery/request")
    fun requestRecovery(@RequestBody request: PasswordRecoveryRequest): ResponseEntity<Any> =
        authenticationService.requestRecovery(request.username).fold(
            onSuccess = {
                ResponseEntity.accepted().body(
                    MessageResponse("If the account exists, a recovery code has been sent"),
                )
            },
            onFailure = { error ->
                if (error is Error.EmailDeliveryFailed) {
                    logger.error("Recovery email delivery failed for username='{}'", request.username)
                    ResponseEntity.accepted().body(
                        MessageResponse("If the account exists, a recovery code has been sent"),
                    )
                } else {
                    internalError("Recovery request failed", error)
                }
            },
        )

    @PostMapping("/recovery/confirm")
    fun confirmRecovery(@RequestBody request: PasswordRecoveryConfirmRequest): ResponseEntity<Any> =
        authenticationService.confirmRecovery(request.username, request.code, request.newPassword).fold(
            onSuccess = { ResponseEntity.ok(MessageResponse("Password recovered")) },
            onFailure = { error ->
                when (error) {
                    is Error.Unauthorized ->
                        ResponseEntity.status(401).body(mapOf("error" to "Invalid recovery code"))

                    is Error.ValidationFailed -> ResponseEntity.status(400).body(
                        mapOf("error" to "Invalid input", "details" to error.details),
                    )

                    else -> internalError("Recovery failed", error)
                }
            },
        )

    private fun twoFactorBody(outcome: LoginOutcome.TwoFactorRequired): TwoFactorChallengeResponse =
        TwoFactorChallengeResponse(
            challengeId = outcome.challengeId,
            channel = outcome.channel,
            emailMasked = outcome.emailMasked,
            resendAvailableInSeconds = outcome.resendAvailableInSeconds,
            codeExpiresInSeconds = outcome.codeExpiresInSeconds,
            sessionId = outcome.sessionId,
            attemptsRemaining = outcome.attemptsRemaining,
            captchaRequired = outcome.captchaRequired,
            softLockUntil = outcome.softLockUntil,
            captchaCycles = outcome.captchaCycles,
        )

    private fun authFailure(message: String, error: Throwable): ResponseEntity<Any> =
        when (error) {
            is Error.EmailDeliveryFailed -> {
                logger.error("{}: email delivery failed", message)
                ResponseEntity.status(502).body(mapOf("error" to "Email delivery failed"))
            }

            is Error.ValidationFailed -> ResponseEntity.badRequest().body(
                mapOf("error" to "Invalid input", "details" to error.details),
            )

            else -> internalError(message, error)
        }

    private fun internalError(message: String, error: Throwable): ResponseEntity<Any> {
        logger.error("{}: {}", message, error.toString())
        return ResponseEntity.status(500).body(mapOf("error" to message))
    }
}
