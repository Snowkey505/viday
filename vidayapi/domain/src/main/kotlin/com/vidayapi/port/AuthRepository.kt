package com.vidayapi.port

import com.vidayapi.model.AuthAccount
import com.vidayapi.model.AuthCaptcha
import com.vidayapi.model.AuthChallenge
import com.vidayapi.model.AuthChallengePurpose
import com.vidayapi.model.AccountLockState
import com.vidayapi.model.CaptchaPurpose
import com.vidayapi.model.PreAuthSession
import com.vidayapi.model.Result
import java.time.Duration
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Хранилище учётных данных ЛР5.
 *
 * Отдельный порт (а не расширение [UserRepository]) выбран осознанно:
 * старые тесты и in-memory реализации профиля не должны знать о 2FA/блокировках.
 */
interface AuthRepository {
    fun findAccountByUsername(username: String): Result<AuthAccount?>
    fun findAccountByUserId(userId: Int): Result<AuthAccount?>
    fun isEmailTaken(email: String): Result<Boolean>

    fun createAccount(userId: Int, email: String, passwordChangedAt: OffsetDateTime): Result<Unit>
    fun updatePassword(userId: Int, passwordHash: String, passwordChangedAt: OffsetDateTime): Result<Unit>

    fun recordFailedLogin(
        userId: Int,
        maxAttempts: Int,
        lockDuration: Duration,
        now: OffsetDateTime,
    ): Result<AccountLockState>

    fun resetLoginAttempts(userId: Int): Result<Unit>

    fun createChallenge(challenge: AuthChallenge): Result<Unit>
    fun findChallenge(id: UUID): Result<AuthChallenge?>
    fun findLatestChallenge(userId: Int, purpose: AuthChallengePurpose): Result<AuthChallenge?>
    fun incrementChallengeAttempts(id: UUID): Result<Int>
    fun consumeChallenge(id: UUID, consumedAt: OffsetDateTime): Result<Unit>

    /**
     * Заменяет код у существующего challenge (повторная отправка).
     * Сбрасывает счётчик неверных вводов и продлевает срок жизни.
     */
    fun updateChallengeCode(
        id: UUID,
        codeHash: String,
        attempts: Int,
        expiresAt: OffsetDateTime,
        lastSentAt: OffsetDateTime,
        resendCount: Int,
        captchaRequired: Boolean,
        softLockUntil: OffsetDateTime?,
    ): Result<Unit>

    /** Помечает все активные challenge пользователя как использованные. */
    fun invalidateActiveChallenges(
        userId: Int,
        purpose: AuthChallengePurpose,
        consumedAt: OffsetDateTime,
    ): Result<Unit>

    fun createCaptcha(captcha: AuthCaptcha): Result<Unit>
    fun findCaptcha(id: UUID): Result<AuthCaptcha?>
    fun incrementCaptchaAttempts(id: UUID): Result<Int>
    fun consumeCaptcha(id: UUID, consumedAt: OffsetDateTime): Result<Unit>
    fun invalidateActiveCaptchas(usernameNormalized: String, consumedAt: OffsetDateTime): Result<Unit>

    // --- Устойчивость 2FA (ЛР5) -------------------------------------------

    fun createSession(session: PreAuthSession): Result<Unit>
    fun findSessionByHash(sessionHash: String): Result<PreAuthSession?>
    fun findActiveSession(userId: Int, sessionHash: String, now: OffsetDateTime): Result<PreAuthSession?>
    fun updateSession(
        sessionHash: String,
        status: String,
        softLockUntil: OffsetDateTime?,
        consumedAt: OffsetDateTime?,
    ): Result<Unit>

    fun findActiveChallengeBySession(
        sessionHash: String,
        purpose: AuthChallengePurpose,
        now: OffsetDateTime,
    ): Result<AuthChallenge?>

    fun invalidateActiveChallengesForSession(
        userId: Int,
        sessionHash: String,
        purpose: AuthChallengePurpose,
        now: OffsetDateTime,
    ): Result<Unit>

    /** Блокирует строку challenge до конца транзакции (SELECT ... FOR UPDATE). */
    fun lockChallengeForUpdate(id: UUID): Result<AuthChallenge?>

    fun resetChallengeAttempts(id: UUID): Result<Unit>
    fun setChallengeCaptchaRequired(id: UUID, required: Boolean): Result<Unit>
    fun registerCaptchaCycle(id: UUID, cycles: Int, softLockUntil: OffsetDateTime?): Result<Unit>
    fun softLockChallenge(id: UUID, until: OffsetDateTime): Result<Unit>

    /**
     * Резервирует отпечаток кода: false, если такие цифры уже выданы другой
     * живой задаче (коллизия 6-значного кода).
     */
    fun reserveCode(
        fingerprint: String,
        userId: Int,
        challengeId: UUID,
        purpose: AuthChallengePurpose,
        expiresAt: OffsetDateTime,
        now: OffsetDateTime,
    ): Result<Boolean>

    /** Атомарно списывает код: false, если он уже был использован/аннулирован. */
    fun claimCode(fingerprint: String, challengeId: UUID, now: OffsetDateTime): Result<Boolean>

    /** Аннулирует предыдущий код challenge при повторной отправке. */
    fun voidCodesForChallenge(challengeId: UUID, now: OffsetDateTime): Result<Unit>

    fun cleanupExpiredCodes(now: OffsetDateTime): Result<Unit>

    fun invalidateActiveCaptchasForSession(
        sessionHash: String,
        purpose: CaptchaPurpose,
        now: OffsetDateTime,
    ): Result<Unit>
}
