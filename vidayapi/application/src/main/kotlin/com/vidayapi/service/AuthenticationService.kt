package com.vidayapi.service

import com.vidayapi.model.AccountLockState
import com.vidayapi.model.AuthAccount
import com.vidayapi.model.AuthChallenge
import com.vidayapi.model.AuthChallengePurpose
import com.vidayapi.model.CaptchaPurpose
import com.vidayapi.model.Error
import com.vidayapi.model.PreAuthSession
import com.vidayapi.model.Result
import com.vidayapi.model.User
import com.vidayapi.model.flatMap
import com.vidayapi.model.fold as eitherFold
import com.vidayapi.model.left
import com.vidayapi.model.right
import com.vidayapi.port.AuthRepository
import com.vidayapi.port.EmailSenderPort
import com.vidayapi.port.PasswordEncoder
import com.vidayapi.port.UserRepository
import com.vidayapi.port.VerificationEmail
import com.vidayapi.usecase.RegisterUserUseCase
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration
import java.time.OffsetDateTime
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Аутентификация ЛР5:
 *  * пароль + второй фактор по email;
 *  * после 3 неверных паролей — CAPTCHA (защита от перебора и блокировки
 *    чужих аккаунтов простым перебором);
 *  * ограниченное число попыток и временная блокировка;
 *  * повторная отправка кода 2FA не чаще одного раза в минуту;
 *  * восстановление доступа по коду из email после блокировки;
 *  * плановая смена пароля (ротация по password_changed_at).
 *
 * Пользователи без записи user_auth входят по одному паролю (обратная
 * совместимость ЛР2/ЛР4).
 */
@Service
class AuthenticationService(
    private val authRepository: AuthRepository,
    private val userRepository: UserRepository,
    private val emailSender: EmailSenderPort,
    private val jwtService: JwtService,
    private val registerUserUseCase: RegisterUserUseCase,
    private val passwordEncoder: PasswordEncoder,
    private val captchaService: CaptchaService,
    private val oneTimeCodeService: OneTimeCodeService,
    private val jwtSecretProvider: JwtSecretProvider,
    @Value("\${viday.auth.max-login-attempts:5}") private val maxLoginAttempts: Int,
    @Value("\${viday.auth.captcha-after-attempts:3}") private val captchaAfterAttempts: Int,
    @Value("\${viday.auth.lock-duration-minutes:15}") private val lockDurationMinutes: Long,
    @Value("\${viday.auth.password-rotation-days:90}") private val passwordRotationDays: Long,
    @Value("\${viday.auth.two-factor-code-ttl-minutes:5}") private val codeTtlMinutes: Long,
    @Value("\${viday.auth.two-factor-max-attempts:5}") private val maxCodeAttempts: Int,
    @Value("\${viday.auth.two-factor-resend-cooldown-seconds:60}")
    private val resendCooldownSeconds: Long,
    @Value("\${viday.auth.two-factor-max-resends:5}") private val maxResends: Int,
    @Value("\${viday.auth.two-factor-captcha-after-attempts:3}") private val codeCaptchaAfterAttempts: Int,
    @Value("\${viday.auth.two-factor-max-captcha-cycles:2}") private val maxCaptchaCycles: Int,
    @Value("\${viday.auth.two-factor-soft-lock-seconds:600}") private val softLockSeconds: Long,
    @Value("\${viday.auth.preauth-session-ttl-minutes:10}") private val sessionTtlMinutes: Long,
) {

    /**
     * Регистрация с необязательным email. Если email передан, создаётся
     * запись user_auth (2FA + ротация + лимит попыток). При ошибке создания
     * учётных данных пользователь откатывается, чтобы не оставлять сироту.
     */
    fun register(username: String, password: String, email: String?): Result<User> {
        val normalizedEmail = normalizeEmail(email)
        validateRegistrationEmail(normalizedEmail)?.let { return it.left() }
        if (normalizedEmail != null) {
            checkEmailAvailable(normalizedEmail)?.let { return it.left() }
        }
        return registerUserUseCase.execute(username, password)
            .flatMap { user -> provisionAuthAccount(user, normalizedEmail) }
    }

    // ЛР7: из register выделены проверки email и provisioning — у исходной
    // функции Cyclomatic Complexity была 10 (порог ЛР7 тоже 10).
    private fun normalizeEmail(email: String?): String? =
        email?.trim()?.takeIf { it.isNotEmpty() }

    private fun validateRegistrationEmail(email: String?): Error? = when {
        email == null -> null
        !EMAIL_REGEX.matches(email) -> Error.ValidationFailed("Invalid email")
        else -> null
    }

    private fun checkEmailAvailable(email: String): Error? {
        val taken = authRepository.isEmailTaken(email)
        if (taken.isFailure) return Error.StorageFailure
        return if (taken.getOrNull() == true) Error.AlreadyExists else null
    }

    private fun provisionAuthAccount(user: User, email: String?): Result<User> {
        if (email == null) return user.right()
        val userId = user.id ?: return Error.StorageFailure.left()
        val provisioned = authRepository.createAccount(userId, email, OffsetDateTime.now())
        if (provisioned.isFailure) {
            // Регистрация идёт под ролью viday_auth, у которой есть DELETE
            // на viday."user": откатываем частично созданного пользователя.
            userRepository.deleteById(userId)
            return Result.failure(provisioned.exceptionOrNull() ?: Error.StorageFailure)
        }
        return user.right()
    }

    /**
     * Первая стадия входа. [captchaId]/[captchaAnswer] обязательны, если
     * пользователь уже исчерпал [captchaAfterAttempts] попыток.
     */
    fun login(
        username: String,
        password: String,
        captchaId: String? = null,
        captchaAnswer: String? = null,
        sessionId: String? = null,
    ): Result<LoginOutcome> {
        val now = OffsetDateTime.now()
        val accountResult = authRepository.findAccountByUsername(username)
        if (accountResult.isFailure) return Error.StorageFailure.left()
        val account = accountResult.getOrNull() ?: return legacyLogin(username, password)
        return authenticate(account, password, captchaId, captchaAnswer, sessionId, now)
    }

    private fun legacyLogin(username: String, password: String): Result<LoginOutcome> {
        val userResult = userRepository.findByUsername(username)
        if (userResult.isFailure) return Error.StorageFailure.left()
        val user = userResult.getOrNull()
            ?: return LoginOutcome.InvalidCredentials(maxLoginAttempts).right()
        if (!passwordEncoder.matches(password, user.passwordHash)) {
            return LoginOutcome.InvalidCredentials(maxLoginAttempts).right()
        }
        val userId = user.id ?: return Error.StorageFailure.left()
        return LoginOutcome.Authenticated(
            jwtService.generateToken(userId, user.username, user.role),
        ).right()
    }

    private fun authenticate(
        account: AuthAccount,
        password: String,
        captchaId: String?,
        captchaAnswer: String?,
        sessionId: String?,
        now: OffsetDateTime,
    ): Result<LoginOutcome> {
        val attemptsResult = currentAttempts(account, now)
        if (attemptsResult.isFailure) {
            return Result.failure(attemptsResult.exceptionOrNull() ?: Error.StorageFailure)
        }
        val failedAttempts = attemptsResult.getOrNull()
            ?: return LoginOutcome.Locked(account.lockedUntil!!).right()

        captchaGate(account.username, failedAttempts, captchaId, captchaAnswer).eitherFold(
            ifLeft = { return Result.failure(it) },
            ifRight = { outcome -> if (outcome != null) return outcome.right() },
        )
        wrongPasswordGate(account, password, now).eitherFold(
            ifLeft = { return Result.failure(it) },
            ifRight = { outcome -> if (outcome != null) return outcome.right() },
        )

        val reset = authRepository.resetLoginAttempts(account.userId)
        if (reset.isFailure) return Error.StorageFailure.left()

        if (!account.twoFactorEnabled || account.email.isBlank()) {
            return afterPassword(account, now).right()
        }
        return twoFactorEntry(account, sessionId, now)
    }

    /**
     * Пароль уже верен. Находим/создаём pre-auth сессию и возвращаем состояние
     * второго фактора. Повторный вход с тем же sessionId не шлёт второе письмо
     * и не убивает чужой код: Challenge ищется только внутри этой сессии.
     */
    private fun twoFactorEntry(
        account: AuthAccount,
        sessionId: String?,
        now: OffsetDateTime,
    ): Result<LoginOutcome> {
        val rawSession = sessionId?.takeIf { it.isNotBlank() }?.let { findOrCreateSession(account, it, now) }
            ?: newSession(account, now)
        if (rawSession.isFailure) return Result.failure(rawSession.exceptionOrNull() ?: Error.StorageFailure)
        val session = rawSession.getOrNull() ?: return Error.StorageFailure.left()
        val sessionHash = session.session.sessionHash
        val rawToken = session.rawToken

        val challenge = resolveChallengeForSession(account, sessionHash, now)
            ?: return Error.StorageFailure.left()
        return twoFactorOutcome(account, challenge, rawToken, now).right()
    }

    // ЛР7: выбор/создание challenge вынесен из twoFactorEntry (CC 10 -> 8).
    // Мягко заблокированный/просроченный код заменяется новым, но в той же сессии.
    private fun resolveChallengeForSession(
        account: AuthAccount,
        sessionHash: String,
        now: OffsetDateTime,
    ): AuthChallenge? {
        val found = authRepository.findActiveChallengeBySession(
            sessionHash,
            AuthChallengePurpose.LOGIN_2FA,
            now,
        )
        if (found.isFailure) return null
        val existing = found.getOrNull()
        val reusable = existing?.takeIf {
            it.softLockUntil == null || !it.softLockUntil!!.isAfter(now)
        }
        return reusable ?: createChallenge(account, AuthChallengePurpose.LOGIN_2FA, now, sessionHash)
            .getOrNull()
    }

    private data class SessionWithToken(val session: PreAuthSession, val rawToken: String)

    private fun newSession(account: AuthAccount, now: OffsetDateTime): Result<SessionWithToken> {
        val rawToken = UUID.randomUUID().toString() + UUID.randomUUID().toString()
        val session = PreAuthSession(
            sessionHash = hashSession(rawToken),
            userId = account.userId,
            createdAt = now,
            expiresAt = now.plusMinutes(sessionTtlMinutes),
        )
        val saved = authRepository.createSession(session)
        if (saved.isFailure) return Result.failure(saved.exceptionOrNull() ?: Error.StorageFailure)
        return SessionWithToken(session, rawToken).right()
    }

    private fun findOrCreateSession(
        account: AuthAccount,
        rawToken: String,
        now: OffsetDateTime,
    ): Result<SessionWithToken> {
        val found = authRepository.findActiveSession(account.userId, hashSession(rawToken), now)
        if (found.isFailure) return Result.failure(found.exceptionOrNull() ?: Error.StorageFailure)
        val existing = found.getOrNull()
        return if (existing != null) {
            SessionWithToken(existing, rawToken).right()
        } else {
            newSession(account, now)
        }
    }

    // ЛР7: каждая стадия входа — отдельный helper. Исходная функция имела
    // Cyclomatic Complexity 20, теперь у неё 7, а побочные эффекты идут в том
    // же порядке: блокировка → сброс → captcha → пароль → сброс → 2FA → токен.
    private fun currentAttempts(account: AuthAccount, now: OffsetDateTime): Result<Int?> {
        val lockedUntil = account.lockedUntil
        if (lockedUntil != null && lockedUntil.isAfter(now)) return null.right()
        if (lockedUntil == null) return account.failedLoginAttempts.right()
        val reset = authRepository.resetLoginAttempts(account.userId)
        if (reset.isFailure) return Error.StorageFailure.left()
        return 0.right()
    }

    private fun captchaGate(
        username: String,
        failedAttempts: Int,
        captchaId: String?,
        captchaAnswer: String?,
    ): Result<LoginOutcome?> {
        if (failedAttempts < captchaAfterAttempts) return null.right()
        val verificationResult = captchaService.verify(username, captchaId, captchaAnswer)
        if (verificationResult.isFailure) {
            return Result.failure(verificationResult.exceptionOrNull() ?: Error.StorageFailure)
        }
        return when (verificationResult.getOrNull()) {
            is CaptchaVerification.Valid -> null.right()
            is CaptchaVerification.Invalid,
            is CaptchaVerification.Expired -> LoginOutcome.CaptchaRequired(
                attemptsRemaining = (maxLoginAttempts - failedAttempts).coerceAtLeast(0),
                failedAttempts = failedAttempts,
            ).right()
            null -> Error.StorageFailure.left()
        }
    }

    private fun wrongPasswordGate(
        account: AuthAccount,
        password: String,
        now: OffsetDateTime,
    ): Result<LoginOutcome?> {
        if (passwordEncoder.matches(password, account.passwordHash)) return null.right()
        val stateResult = authRepository.recordFailedLogin(
            userId = account.userId,
            maxAttempts = maxLoginAttempts,
            lockDuration = Duration.ofMinutes(lockDurationMinutes),
            now = now,
        )
        if (stateResult.isFailure) return Error.StorageFailure.left()
        val state = stateResult.getOrNull() ?: return Error.StorageFailure.left()
        return failedPasswordOutcome(state).right()
    }

    private fun twoFactorOutcome(
        account: AuthAccount,
        challenge: AuthChallenge,
        rawSession: String,
        now: OffsetDateTime,
    ): LoginOutcome.TwoFactorRequired =
        LoginOutcome.TwoFactorRequired(
            challengeId = challenge.id.toString(),
            channel = "EMAIL",
            emailMasked = maskEmail(account.email),
            resendAvailableInSeconds = cooldownRemaining(challenge, now),
            codeExpiresInSeconds = secondsUntil(challenge.expiresAt, now),
            sessionId = rawSession,
            attemptsRemaining = (challenge.maxAttempts - challenge.attempts).coerceAtLeast(0),
            captchaRequired = challenge.captchaRequired,
            softLockUntil = challenge.softLockUntil,
            captchaCycles = challenge.captchaCycles,
        )

    private fun cooldownRemaining(challenge: AuthChallenge, now: OffsetDateTime): Int {
        val availableAt = challenge.lastSentAt.plusSeconds(resendCooldownSeconds)
        if (!now.isBefore(availableAt)) return 0
        return ((Duration.between(now, availableAt).toMillis() + 999) / 1000).toInt().coerceAtLeast(1)
    }

    private fun secondsUntil(until: OffsetDateTime, now: OffsetDateTime): Int =
        Duration.between(now, until).toSeconds().coerceAtLeast(0).toInt()

    private fun failedPasswordOutcome(state: AccountLockState): LoginOutcome =
        if (state.isLocked) {
            LoginOutcome.Locked(state.lockedUntil!!)
        } else {
            LoginOutcome.InvalidCredentials(
                attemptsRemaining = (maxLoginAttempts - state.failedAttempts).coerceAtLeast(0),
                captchaRequired = state.failedAttempts >= captchaAfterAttempts,
            )
        }

    /**
     * Проверка кода. Вся операция идёт в одной транзакции под блокировкой строки
     * challenge: два параллельных запроса с одним кодом не могут выдать два JWT.
     * Неверный код НЕ трогает user_auth и НЕ убивает challenge.
     */
    @Transactional
    fun verifyTwoFactor(
        challengeId: String,
        code: String,
        sessionId: String? = null,
        captchaId: String? = null,
        captchaAnswer: String? = null,
    ): Result<TwoFactorOutcome> {
        val id = parseChallengeId(challengeId)
            ?: return TwoFactorOutcome.ChallengeExpired("Invalid challenge id").right()
        val rawSession = sessionId?.takeIf { it.isNotBlank() }
            ?: return TwoFactorOutcome.ChallengeExpired("Session is required").right()
        val sessionHash = hashSession(rawSession)
        val now = OffsetDateTime.now()

        val locked = authRepository.lockChallengeForUpdate(id)
        if (locked.isFailure) return Error.StorageFailure.left()
        val challenge = locked.getOrNull()
            ?: return TwoFactorOutcome.ChallengeExpired("Challenge is expired or already used").right()

        preVerifyChecks(challenge, sessionHash, rawSession, now)?.let { return it }

        val active = when (val captchaResult = captchaGate(challenge, rawSession, captchaId, captchaAnswer, now)) {
            is CaptchaGate.Fail -> return captchaResult.outcome
            is CaptchaGate.Passed -> captchaResult.challenge
        }
        return completeTwoFactor(active, rawSession, code, now)
    }

    // ЛР7: пре-проверки challenge вынесены из verifyTwoFactor (CC 13 -> 8).
    // Возвращает early-return outcome или null, если можно продолжать.
    private fun preVerifyChecks(
        challenge: AuthChallenge,
        sessionHash: String,
        rawSession: String,
        now: OffsetDateTime,
    ): Result<TwoFactorOutcome>? {
        if (challenge.consumedAt != null && challenge.purpose == AuthChallengePurpose.LOGIN_2FA &&
            challenge.sessionHash == sessionHash
        ) {
            return TwoFactorOutcome.CodeAlreadyUsed(challenge.id.toString(), rawSession).right()
        }
        if (!isUsableChallenge(challenge, sessionHash, now)) {
            return TwoFactorOutcome.ChallengeExpired("Challenge is expired or already used").right()
        }
        val softUntil = challenge.softLockUntil
        if (softUntil != null && softUntil.isAfter(now)) {
            return TwoFactorOutcome.SoftLocked(
                challenge.id.toString(),
                rawSession,
                secondsUntil(softUntil, now),
            ).right()
        }
        return null
    }

    private fun isUsableChallenge(
        challenge: AuthChallenge,
        sessionHash: String,
        now: OffsetDateTime,
    ): Boolean =
        challenge.purpose == AuthChallengePurpose.LOGIN_2FA &&
            challenge.consumedAt == null &&
            challenge.expiresAt.isAfter(now) &&
            challenge.sessionHash == sessionHash

    private sealed interface CaptchaGate {
        data class Passed(val challenge: AuthChallenge) : CaptchaGate
        data class Fail(val outcome: Result<TwoFactorOutcome>) : CaptchaGate
    }

    private fun captchaGate(
        challenge: AuthChallenge,
        rawSession: String,
        captchaId: String?,
        captchaAnswer: String?,
        now: OffsetDateTime,
    ): CaptchaGate {
        if (!challenge.captchaRequired) return CaptchaGate.Passed(challenge)
        val account = accountFor(challenge.userId)
            ?: return CaptchaGate.Fail(Error.NotFound.left())
        val sessionHash = hashSession(rawSession)
        val verification = captchaService.verifyTwoFactorCaptcha(
            account.username,
            sessionHash,
            captchaId,
            captchaAnswer,
        ).getOrNull()
        if (verification !is CaptchaVerification.Valid) {
            return CaptchaGate.Fail(captchaRequiredOutcome(account.username, sessionHash, challenge, rawSession, now))
        }

        val cycles = challenge.captchaCycles + 1
        val lockUntil = if (cycles >= maxCaptchaCycles) now.plusSeconds(softLockSeconds) else null
        val updated = authRepository.registerCaptchaCycle(challenge.id, cycles, lockUntil)
        if (updated.isFailure) return CaptchaGate.Fail(Error.StorageFailure.left())
        if (lockUntil != null) {
            return CaptchaGate.Fail(
                TwoFactorOutcome.SoftLocked(
                    challenge.id.toString(),
                    rawSession,
                    softLockSeconds.toInt(),
                ).right(),
            )
        }
        return CaptchaGate.Passed(
            challenge.copy(attempts = 0, captchaRequired = false, captchaCycles = cycles),
        )
    }

    private fun captchaRequiredOutcome(
        username: String,
        sessionHash: String,
        challenge: AuthChallenge,
        rawSession: String,
        now: OffsetDateTime,
    ): Result<TwoFactorOutcome> {
        val creation = captchaService.createTwoFactorCaptcha(username, sessionHash)
        if (creation.isFailure) return Result.failure(creation.exceptionOrNull() ?: Error.StorageFailure)
        val captcha = creation.getOrNull() ?: return Error.StorageFailure.left()
        return TwoFactorOutcome.CaptchaRequired(
            challengeId = challenge.id.toString(),
            sessionId = rawSession,
            captchaId = captcha.captchaId,
            imageBase64 = captcha.imageBase64,
            attemptsRemaining = (challenge.maxAttempts - challenge.attempts).coerceAtLeast(0),
            codeExpiresInSeconds = secondsUntil(challenge.expiresAt, now),
            expiresInSeconds = captcha.expiresInSeconds,
        ).right()
    }

    private fun completeTwoFactor(
        challenge: AuthChallenge,
        rawSession: String,
        code: String,
        now: OffsetDateTime,
    ): Result<TwoFactorOutcome> {
        if (!passwordEncoder.matches(code, challenge.codeHash)) {
            return wrongTwoFactorCode(challenge, rawSession, now)
        }
        val claimed = authRepository.claimCode(codeFingerprint(code), challenge.id, now)
        if (claimed.isFailure) return Error.StorageFailure.left()
        if (claimed.getOrNull() != true) {
            return TwoFactorOutcome.CodeAlreadyUsed(challenge.id.toString(), rawSession).right()
        }
        val consumed = authRepository.consumeChallenge(challenge.id, now)
        if (consumed.isFailure) return Error.StorageFailure.left()
        challenge.sessionHash?.let {
            authRepository.updateSession(it, "CONSUMED", null, now)
        }
        val account = accountFor(challenge.userId) ?: return Error.NotFound.left()
        return mapAfterPassword(afterPassword(account, now))
    }

    private fun parseChallengeId(challengeId: String): UUID? =
        runCatching { UUID.fromString(challengeId) }.getOrNull()

    private fun accountFor(userId: Int): AuthAccount? =
        authRepository.findAccountByUserId(userId).getOrNull()

    private fun wrongTwoFactorCode(
        challenge: AuthChallenge,
        rawSession: String,
        now: OffsetDateTime,
    ): Result<TwoFactorOutcome> {
        val incremented = authRepository.incrementChallengeAttempts(challenge.id)
        if (incremented.isFailure) return Error.StorageFailure.left()
        val attempts = incremented.getOrNull() ?: (challenge.attempts + 1)
        val id = challenge.id.toString()
        if (attempts >= challenge.maxAttempts && challenge.captchaCycles >= maxCaptchaCycles) {
            authRepository.softLockChallenge(challenge.id, now.plusSeconds(softLockSeconds))
            return TwoFactorOutcome.SoftLocked(id, rawSession, softLockSeconds.toInt()).right()
        }
        val needCaptcha = challenge.captchaRequired || attempts >= codeCaptchaAfterAttempts
        if (needCaptcha && !challenge.captchaRequired) {
            val updated = authRepository.setChallengeCaptchaRequired(challenge.id, true)
            if (updated.isFailure) return Error.StorageFailure.left()
        }
        return TwoFactorOutcome.InvalidCode(
            attemptsRemaining = (challenge.maxAttempts - attempts).coerceAtLeast(0),
            captchaRequired = needCaptcha,
            canResend = true,
            resendAvailableInSeconds = cooldownRemaining(challenge, now),
            codeExpiresInSeconds = secondsUntil(challenge.expiresAt, now),
            sessionId = rawSession,
        ).right()
    }

    private fun mapAfterPassword(outcome: LoginOutcome): Result<TwoFactorOutcome> = when (outcome) {
        is LoginOutcome.Authenticated -> TwoFactorOutcome.Authenticated(outcome.token).right()
        is LoginOutcome.PasswordChangeRequired ->
            TwoFactorOutcome.PasswordChangeRequired(outcome.passwordChangeToken).right()
        else -> Error.StorageFailure.left()
    }

    /**
     * Повторная отправка кода 2FA. Backend сам держит cooldown (по умолчанию
     * 60 секунд), поэтому клиентский таймер — только UX, а не защита.
     */
    @Transactional
    fun resendTwoFactor(
        challengeId: String,
        sessionId: String? = null,
        captchaId: String? = null,
        captchaAnswer: String? = null,
    ): Result<ResendOutcome> {
        val id = runCatching { UUID.fromString(challengeId) }.getOrNull()
            ?: return ResendOutcome.ChallengeExpired("Invalid challenge id").right()
        val rawSession = sessionId?.takeIf { it.isNotBlank() }
            ?: return ResendOutcome.ChallengeExpired("Session is required").right()
        val sessionHash = hashSession(rawSession)
        val now = OffsetDateTime.now()
        val challenge = findChallengeForResend(id).eitherFold(
            ifLeft = { return Result.failure(it) },
            ifRight = { it },
        ) ?: return ResendOutcome.ChallengeExpired("Challenge not found").right()

        resendPreconditions(challenge, sessionHash, now)?.let { return it.right() }

        val account = accountForResend(challenge).eitherFold(
            ifLeft = { return Result.failure(it) },
            ifRight = { it },
        )
        if (account is ResendAccount.Stop) return account.outcome.right()
        val resolved = account as ResendAccount.Found
        if (challenge.captchaRequired) {
            resendCaptchaGate(challenge, rawSession, resolved.account, captchaId, captchaAnswer, now)
                .eitherFold(
                    ifLeft = { return Result.failure(it) },
                    ifRight = { outcome -> if (outcome != null) return outcome.right() },
                )
        }
        return sendResendCode(id, challenge, resolved.account, rawSession, now)
    }

    // ЛР7: валидация challenge + cooldown + session match вынесены из
    // resendTwoFactor (CC 10 -> 8). Возвращает early-return или null.
    private fun resendPreconditions(
        challenge: AuthChallenge,
        sessionHash: String,
        now: OffsetDateTime,
    ): ResendOutcome? {
        if (challenge.sessionHash != sessionHash) {
            return ResendOutcome.ChallengeExpired("Challenge not found")
        }
        validateResendChallenge(challenge, now)?.let { return it }
        return resendCooldownSeconds(challenge, now)?.let { ResendOutcome.TooSoon(it) }
    }

    private fun resendCaptchaGate(
        challenge: AuthChallenge,
        rawSession: String,
        account: AuthAccount,
        captchaId: String?,
        captchaAnswer: String?,
        now: OffsetDateTime,
    ): Result<ResendOutcome?> {
        val sessionHash = hashSession(rawSession)
        val verification = captchaService.verifyTwoFactorCaptcha(
            account.username,
            sessionHash,
            captchaId,
            captchaAnswer,
        ).getOrNull()
        if (verification is CaptchaVerification.Valid) return null.right()
        val creation = captchaService.createTwoFactorCaptcha(account.username, sessionHash)
        if (creation.isFailure) return Result.failure(creation.exceptionOrNull() ?: Error.StorageFailure)
        val captcha = creation.getOrNull() ?: return Error.StorageFailure.left()
        return ResendOutcome.CaptchaRequired(
            challengeId = challenge.id.toString(),
            sessionId = rawSession,
            captchaId = captcha.captchaId,
            imageBase64 = captcha.imageBase64,
            expiresInSeconds = captcha.expiresInSeconds,
        ).right()
    }

    /**
     * Возобновление 2FA по сохранённому токену сессии: без повторного ввода
     * пароля и без отправки нового письма.
     */
    fun resumeTwoFactor(sessionId: String): Result<LoginOutcome> {
        val rawSession = sessionId.takeIf { it.isNotBlank() }
            ?: return LoginOutcome.ChallengeExpired("Session is required").right()
        val now = OffsetDateTime.now()
        val found = authRepository.findSessionByHash(hashSession(rawSession))
        if (found.isFailure) return Error.StorageFailure.left()
        val session = found.getOrNull() ?: return LoginOutcome.ChallengeExpired("Unknown session").right()

        // ЛР7: валидация сессии + поиск challenge вынесены (CC 11 -> 7).
        val resumeState = resolveResumeState(session, now)
        if (resumeState is ResumeState.Expired) {
            return LoginOutcome.ChallengeExpired(resumeState.reason).right()
        }
        if (resumeState is ResumeState.SoftLocked) {
            return LoginOutcome.SoftLocked(
                resumeState.challengeId,
                rawSession,
                resumeState.retryAfterSeconds,
                "",
            ).right()
        }
        val challenge = (resumeState as ResumeState.Active).challenge
        val account = accountFor(session.userId)
            ?: return LoginOutcome.ChallengeExpired("Account not found").right()
        return twoFactorOutcome(account, challenge, rawSession, now).right()
    }

    private sealed interface ResumeState {
        data class Active(val challenge: AuthChallenge) : ResumeState
        data class SoftLocked(val challengeId: String, val retryAfterSeconds: Int) : ResumeState
        data class Expired(val reason: String) : ResumeState
    }

    // ЛР7: валидация сессии + поиск challenge + soft-lock вынесены из
    // resumeTwoFactor.
    private fun resolveResumeState(
        session: PreAuthSession,
        now: OffsetDateTime,
    ): ResumeState {
        if (!session.isActive || !session.expiresAt.isAfter(now)) {
            return ResumeState.Expired("Session expired")
        }
        val challengeResult = authRepository.findActiveChallengeBySession(
            session.sessionHash,
            AuthChallengePurpose.LOGIN_2FA,
            now,
        )
        if (challengeResult.isFailure) return ResumeState.Expired("Challenge expired")
        val challenge = challengeResult.getOrNull() ?: return ResumeState.Expired("Challenge expired")
        val softUntil = challenge.softLockUntil
        if (softUntil != null && softUntil.isAfter(now)) {
            return ResumeState.SoftLocked(challenge.id.toString(), secondsUntil(softUntil, now))
        }
        return ResumeState.Active(challenge)
    }

    // ЛР7: поиск, валидация, cooldown и поиск аккаунта вынесены, чтобы
    // resendTwoFactor уложился в порог Cyclomatic Complexity 10.
    private fun findChallengeForResend(id: UUID): Result<AuthChallenge?> {
        val found = authRepository.findChallenge(id)
        if (found.isFailure) return Error.StorageFailure.left()
        return found.getOrNull().right()
    }

    private fun validateResendChallenge(
        challenge: AuthChallenge,
        now: OffsetDateTime,
    ): ResendOutcome? {
        // Просроченный challenge нельзя «оживить» повторной отправкой.
        if (challenge.purpose != AuthChallengePurpose.LOGIN_2FA ||
            challenge.consumedAt != null ||
            !challenge.expiresAt.isAfter(now)
        ) {
            return ResendOutcome.ChallengeExpired("Challenge is expired or already used")
        }
        if (challenge.resendCount >= maxResends) return ResendOutcome.LimitExceeded
        return null
    }

    private fun resendCooldownSeconds(challenge: AuthChallenge, now: OffsetDateTime): Int? {
        val availableAt = challenge.lastSentAt.plusSeconds(resendCooldownSeconds)
        if (!now.isBefore(availableAt)) return null
        val remainingMillis = Duration.between(now, availableAt).toMillis()
        return ((remainingMillis + 999) / 1000).toInt().coerceAtLeast(1)
    }

    private sealed interface ResendAccount {
        data class Found(val account: AuthAccount) : ResendAccount
        data class Stop(val outcome: ResendOutcome) : ResendAccount
    }

    private fun accountForResend(challenge: AuthChallenge): Result<ResendAccount> {
        val found = authRepository.findAccountByUserId(challenge.userId)
        if (found.isFailure) return Error.StorageFailure.left()
        val account = found.getOrNull()
            ?: return ResendAccount.Stop(
                ResendOutcome.ChallengeExpired("Account not found"),
            ).right()
        return ResendAccount.Found(account).right()
    }

    // ЛР7: resendTwoFactor имел Cyclomatic Complexity 13; генерация кода,
    // обновление challenge и отправка письма вынесены в helper без изменения
    // последовательности операций и типов ошибок.
    private fun sendResendCode(
        id: UUID,
        challenge: AuthChallenge,
        account: AuthAccount,
        rawSession: String,
        now: OffsetDateTime,
    ): Result<ResendOutcome> {
        val expiresAt = now.plusMinutes(codeTtlMinutes)
        // Сначала аннулируем старый код, потом резервируем новый: иначе
        // voidCodesForChallenge задел бы и свежий отпечаток.
        val voided = authRepository.voidCodesForChallenge(id, now)
        if (voided.isFailure) return Error.StorageFailure.left()
        var code = oneTimeCodeService.newCode()
        var attempt = 0
        while (attempt < CODE_GENERATION_ATTEMPTS) {
            val reserved = authRepository.reserveCode(
                codeFingerprint(code),
                account.userId,
                id,
                AuthChallengePurpose.LOGIN_2FA,
                expiresAt,
                now,
            )
            if (reserved.isFailure) return Error.StorageFailure.left()
            if (reserved.getOrNull() == true) break
            code = oneTimeCodeService.newCode()
            attempt++
        }
        if (attempt >= CODE_GENERATION_ATTEMPTS) return Error.StorageFailure.left()

        val updated = authRepository.updateChallengeCode(
            id = id,
            codeHash = passwordEncoder.encode(code),
            attempts = 0,
            expiresAt = expiresAt,
            lastSentAt = now,
            resendCount = challenge.resendCount + 1,
            captchaRequired = false,
            softLockUntil = null,
        )
        if (updated.isFailure) return Error.StorageFailure.left()

        val sent = emailSender.sendVerificationCode(
            VerificationEmail(
                recipient = account.email,
                username = account.username,
                code = code,
                purpose = AuthChallengePurpose.LOGIN_2FA,
                challengeId = id,
            ),
        )
        if (sent.isFailure) return Error.EmailDeliveryFailed.left()

        return ResendOutcome.Sent(
            challengeId = id.toString(),
            emailMasked = maskEmail(account.email),
            resendAvailableInSeconds = resendCooldownSeconds.toInt(),
            codeExpiresInSeconds = (codeTtlMinutes * 60).toInt(),
            sessionId = rawSession,
        ).right()
    }

    fun changePassword(passwordChangeToken: String, newPassword: String): Result<Unit> {
        val userId = jwtService.validatePasswordChangeToken(passwordChangeToken).getOrNull()
            ?: return Error.Unauthorized.left()
        validatePassword(newPassword)?.let { return it.left() }

        val accountResult = authRepository.findAccountByUserId(userId)
        if (accountResult.isFailure) return Error.StorageFailure.left()
        if (accountResult.getOrNull() == null) return Error.NotFound.left()

        val now = OffsetDateTime.now()
        val updated = authRepository.updatePassword(
            userId = userId,
            passwordHash = passwordEncoder.encode(newPassword),
            passwordChangedAt = now,
        )
        if (updated.isFailure) return Error.StorageFailure.left()
        authRepository.invalidateActiveChallenges(userId, AuthChallengePurpose.LOGIN_2FA, now)
        return Unit.right()
    }

    /**
     * Запрос восстановления. Ответ всегда одинаков, чтобы не раскрывать
     * существование аккаунта. Код создаётся только для email-аккаунта.
     */
    fun requestRecovery(username: String): Result<Unit> {
        val accountResult = authRepository.findAccountByUsername(username)
        if (accountResult.isFailure) return Error.StorageFailure.left()
        val account = accountResult.getOrNull() ?: return Unit.right()
        if (!account.twoFactorEnabled || account.email.isBlank()) return Unit.right()

        val challengeResult = createChallenge(
            account,
            AuthChallengePurpose.PASSWORD_RECOVERY,
            OffsetDateTime.now(),
        )
        if (challengeResult.isFailure) {
            return Result.failure(challengeResult.exceptionOrNull() ?: Error.StorageFailure)
        }
        return Unit.right()
    }

    /**
     * Подтверждение восстановления: проверяет код, снимает блокировку,
     * задаёт новый пароль и сбрасывает счётчик попыток.
     */
    fun confirmRecovery(username: String, code: String, newPassword: String): Result<Unit> {
        val accountResult = authRepository.findAccountByUsername(username)
        if (accountResult.isFailure) return Error.StorageFailure.left()
        val account = accountResult.getOrNull() ?: return Error.Unauthorized.left()

        val challengeResult =
            authRepository.findLatestChallenge(account.userId, AuthChallengePurpose.PASSWORD_RECOVERY)
        if (challengeResult.isFailure) return Error.StorageFailure.left()
        val challenge = challengeResult.getOrNull() ?: return Error.Unauthorized.left()

        val now = OffsetDateTime.now()
        validateRecoveryCode(challenge, code, now)?.let { return it.left() }

        validatePassword(newPassword)?.let { return it.left() }

        val updated = authRepository.updatePassword(
            userId = account.userId,
            passwordHash = passwordEncoder.encode(newPassword),
            passwordChangedAt = now,
        )
        if (updated.isFailure) return Error.StorageFailure.left()
        authRepository.consumeChallenge(challenge.id, now)
        authRepository.resetLoginAttempts(account.userId)
        authRepository.invalidateActiveChallenges(account.userId, AuthChallengePurpose.LOGIN_2FA, now)
        return Unit.right()
    }

    // ЛР7: confirmRecovery имел Cyclomatic Complexity 13; проверка кода
    // (включая increment/consume) вынесена в helper.
    private fun validateRecoveryCode(
        challenge: AuthChallenge,
        code: String,
        now: OffsetDateTime,
    ): Error? {
        if (!challenge.expiresAt.isAfter(now) || challenge.attempts >= challenge.maxAttempts) {
            return Error.Unauthorized
        }
        if (passwordEncoder.matches(code, challenge.codeHash)) {
            val claimed = authRepository.claimCode(codeFingerprint(code), challenge.id, now)
            return if (claimed.getOrNull() == true) null else Error.Unauthorized
        }
        val incremented = authRepository.incrementChallengeAttempts(challenge.id)
        if (incremented.isFailure) return Error.StorageFailure
        if ((incremented.getOrNull() ?: 0) >= challenge.maxAttempts) {
            authRepository.consumeChallenge(challenge.id, now)
        }
        return Error.Unauthorized
    }

    private fun createChallenge(
        account: AuthAccount,
        purpose: AuthChallengePurpose,
        now: OffsetDateTime,
        sessionHash: String? = null,
    ): Result<AuthChallenge> {
        // Код 2FA живёт внутри своей сессии: вход злоумышленника не аннулирует
        // свежий код законного владельца. Восстановление по-прежнему сбрасывает
        // все активные коды аккаунта.
        prepareChallengeCreation(account, purpose, sessionHash, now)
            .let { if (it.isFailure) return Error.StorageFailure.left() }

        val id = UUID.randomUUID()
        val expiresAt = now.plusMinutes(codeTtlMinutes)
        val challenge = AuthChallenge(
            id = id,
            userId = account.userId,
            purpose = purpose,
            codeHash = passwordEncoder.encode(oneTimeCodeService.newCode()),
            attempts = 0,
            maxAttempts = maxCodeAttempts,
            expiresAt = expiresAt,
            lastSentAt = now,
            resendCount = 0,
            sessionHash = sessionHash,
        )
        val saved = authRepository.createChallenge(challenge)
        if (saved.isFailure) return Error.StorageFailure.left()

        // Challenge уже существует — теперь можно безопасно резервировать
        // отпечаток кода (в реестре есть FK на auth_challenge).
        val code = reserveCodeForChallenge(challenge.codeHash, account, id, purpose, expiresAt, now)
            ?: return Error.StorageFailure.left()

        val sent = emailSender.sendVerificationCode(
            VerificationEmail(
                recipient = account.email,
                username = account.username,
                code = code,
                purpose = purpose,
                challengeId = challenge.id,
            ),
        )
        return if (sent.isFailure) Error.EmailDeliveryFailed.left() else challenge.right()
    }

    // ЛР7: инвалидация + cleanup вынесены из createChallenge (CC 13 -> 8).
    private fun prepareChallengeCreation(
        account: AuthAccount,
        purpose: AuthChallengePurpose,
        sessionHash: String?,
        now: OffsetDateTime,
    ): Result<Unit> {
        val invalidated = if (purpose == AuthChallengePurpose.LOGIN_2FA && sessionHash != null) {
            authRepository.invalidateActiveChallengesForSession(account.userId, sessionHash, purpose, now)
        } else {
            authRepository.invalidateActiveChallenges(account.userId, purpose, now)
        }
        if (invalidated.isFailure) return Error.StorageFailure.left()

        val cleanup = authRepository.cleanupExpiredCodes(now)
        if (cleanup.isFailure) return Error.StorageFailure.left()
        return Unit.right()
    }

    // ЛР7: цикл резервирования кода вынесен из createChallenge.
    // Возвращает открытый код (для email) или null при исчерпании попыток.
    private fun reserveCodeForChallenge(
        initialCodeHash: String,
        account: AuthAccount,
        id: UUID,
        purpose: AuthChallengePurpose,
        expiresAt: OffsetDateTime,
        now: OffsetDateTime,
    ): String? {
        var code = oneTimeCodeService.newCode()
        var attempt = 0
        while (attempt < CODE_GENERATION_ATTEMPTS) {
            val reserved = authRepository.reserveCode(
                codeFingerprint(code),
                account.userId,
                id,
                purpose,
                expiresAt,
                now,
            )
            if (reserved.isFailure) return null
            if (reserved.getOrNull() == true) return code
            code = oneTimeCodeService.newCode()
            val updated = authRepository.updateChallengeCode(
                id = id,
                codeHash = passwordEncoder.encode(code),
                attempts = 0,
                expiresAt = expiresAt,
                lastSentAt = now,
                resendCount = 0,
                captchaRequired = false,
                softLockUntil = null,
            )
            if (updated.isFailure) return null
            attempt++
        }
        return null
    }

    private fun afterPassword(account: AuthAccount, now: OffsetDateTime): LoginOutcome =
        if (isPasswordExpired(account, now)) {
            LoginOutcome.PasswordChangeRequired(
                jwtService.generatePasswordChangeToken(account.userId, account.username),
            )
        } else {
            LoginOutcome.Authenticated(
                jwtService.generateToken(account.userId, account.username, account.role),
            )
        }

    private fun isPasswordExpired(account: AuthAccount, now: OffsetDateTime): Boolean =
        account.passwordChangedAt.plusDays(passwordRotationDays).isBefore(now)

    private fun validatePassword(password: String): Error? = when {
        password.length < 8 -> Error.ValidationFailed("Password must be at least 8 characters")
        !password.any { it.isLetter() } || !password.any { it.isDigit() } ->
            Error.ValidationFailed("Password must contain at least one letter and one digit")
        else -> null
    }

    private fun maskEmail(email: String): String {
        val at = email.indexOf('@')
        if (at <= 0) return "***"
        return "${email.first()}***${email.substring(at)}"
    }

    /** Хеш токена сессии, общий для сервиса и контроллера (CAPTCHA). */
    fun hashSessionToken(rawToken: String): String = hashSession(rawToken)

    /** В БД попадает только хеш непрозрачного токена сессии. */
    private fun hashSession(rawToken: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(rawToken.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * HMAC-отпечаток цифр кода: по нему нельзя подобрать код без серверного
     * секрета, но можно гарантировать, что одни и те же цифры не выданы дважды.
     */
    private fun codeFingerprint(code: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(jwtSecretProvider.secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(code.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private companion object {
        val EMAIL_REGEX = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
        const val CODE_GENERATION_ATTEMPTS = 5
    }
}
