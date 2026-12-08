package com.vidayapi.repository

import com.vidayapi.model.AccountLockState
import com.vidayapi.model.AuthAccount
import com.vidayapi.model.AuthCaptcha
import com.vidayapi.model.AuthChallenge
import com.vidayapi.model.AuthChallengePurpose
import com.vidayapi.model.CaptchaPurpose
import com.vidayapi.model.Error
import com.vidayapi.model.PreAuthSession
import com.vidayapi.model.Result
import com.vidayapi.model.Role
import com.vidayapi.model.left
import com.vidayapi.model.right
import com.vidayapi.port.AuthRepository
import org.springframework.dao.DataAccessException
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.time.Duration
import java.time.OffsetDateTime
import java.util.UUID

/**
 * JDBC-реализация [AuthRepository] (ЛР5).
 *
 * Все запросы идут через общий JdbcTemplate приложения. Для auth-эндпоинтов
 * RLS-фильтр переключает соединение на ограниченную роль viday_auth
 * (см. RlsContextResolver), поэтому анонимный логин не получает прав viday_admin.
 */
@Repository
class JdbcAuthRepository(private val jdbcTemplate: JdbcTemplate) : AuthRepository {

    private val accountMapper = RowMapper { rs: ResultSet, _ ->
        AuthAccount(
            userId = rs.getInt("id"),
            username = rs.getString("username"),
            passwordHash = rs.getString("password"),
            role = Role.valueOf(rs.getString("role_name")),
            email = rs.getString("email"),
            twoFactorEnabled = rs.getBoolean("two_factor_enabled"),
            failedLoginAttempts = rs.getInt("failed_login_attempts"),
            lockedUntil = rs.getObject("locked_until", OffsetDateTime::class.java),
            passwordChangedAt = rs.getObject("password_changed_at", OffsetDateTime::class.java),
        )
    }

    private val challengeMapper = RowMapper { rs: ResultSet, _ ->
        AuthChallenge(
            id = UUID.fromString(rs.getString("id")),
            userId = rs.getInt("user_id"),
            purpose = AuthChallengePurpose.valueOf(rs.getString("purpose")),
            codeHash = rs.getString("code_hash"),
            attempts = rs.getInt("attempts"),
            maxAttempts = rs.getInt("max_attempts"),
            expiresAt = rs.getObject("expires_at", OffsetDateTime::class.java),
            consumedAt = rs.getObject("consumed_at", OffsetDateTime::class.java),
            lastSentAt = rs.getObject("last_sent_at", OffsetDateTime::class.java),
            resendCount = rs.getInt("resend_count"),
            sessionHash = rs.getString("session_hash"),
            captchaRequired = rs.getBoolean("captcha_required"),
            softLockUntil = rs.getObject("soft_lock_until", OffsetDateTime::class.java),
            captchaCycles = rs.getInt("captcha_cycles"),
        )
    }

    private val captchaMapper = RowMapper { rs: ResultSet, _ ->
        AuthCaptcha(
            id = UUID.fromString(rs.getString("id")),
            usernameNormalized = rs.getString("username_normalized"),
            answerHash = rs.getString("answer_hash"),
            attempts = rs.getInt("attempts"),
            maxAttempts = rs.getInt("max_attempts"),
            expiresAt = rs.getObject("expires_at", OffsetDateTime::class.java),
            consumedAt = rs.getObject("consumed_at", OffsetDateTime::class.java),
            purpose = CaptchaPurpose.valueOf(rs.getString("purpose")),
            sessionHash = rs.getString("session_hash"),
        )
    }

    private val sessionMapper = RowMapper { rs: ResultSet, _ ->
        PreAuthSession(
            sessionHash = rs.getString("session_hash"),
            userId = rs.getInt("user_id"),
            status = rs.getString("status"),
            softLockUntil = rs.getObject("soft_lock_until", OffsetDateTime::class.java),
            createdAt = rs.getObject("created_at", OffsetDateTime::class.java),
            expiresAt = rs.getObject("expires_at", OffsetDateTime::class.java),
            consumedAt = rs.getObject("consumed_at", OffsetDateTime::class.java),
        )
    }

    override fun findAccountByUsername(username: String): Result<AuthAccount?> =
        queryAccount(
            """
            SELECT u.id, u.username, u.password, r.name AS role_name,
                   a.email, a.two_factor_enabled, a.failed_login_attempts,
                   a.locked_until, a.password_changed_at
            FROM viday."user" u
            JOIN viday.role r ON r.id = u.role_id
            JOIN viday.user_auth a ON a.user_id = u.id
            WHERE u.username = ?
            """.trimIndent(),
            username,
        )

    override fun findAccountByUserId(userId: Int): Result<AuthAccount?> =
        queryAccount(
            """
            SELECT u.id, u.username, u.password, r.name AS role_name,
                   a.email, a.two_factor_enabled, a.failed_login_attempts,
                   a.locked_until, a.password_changed_at
            FROM viday."user" u
            JOIN viday.role r ON r.id = u.role_id
            JOIN viday.user_auth a ON a.user_id = u.id
            WHERE u.id = ?
            """.trimIndent(),
            userId,
        )

    private fun queryAccount(sql: String, vararg args: Any): Result<AuthAccount?> =
        try {
            jdbcTemplate.query(sql, accountMapper, *args).firstOrNull().right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun isEmailTaken(email: String): Result<Boolean> =
        try {
            val exists = jdbcTemplate.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM viday.user_auth WHERE lower(email) = lower(?))",
                Boolean::class.java,
                email,
            ) ?: false
            exists.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun createAccount(
        userId: Int,
        email: String,
        passwordChangedAt: OffsetDateTime,
    ): Result<Unit> =
        try {
            jdbcTemplate.update(
                """
                INSERT INTO viday.user_auth
                    (user_id, email, two_factor_enabled, failed_login_attempts, password_changed_at)
                VALUES (?, ?, TRUE, 0, ?)
                """.trimIndent(),
                userId,
                email,
                passwordChangedAt,
            )
            Unit.right()
        } catch (e: DuplicateKeyException) {
            Error.AlreadyExists.left()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    @Transactional
    override fun updatePassword(
        userId: Int,
        passwordHash: String,
        passwordChangedAt: OffsetDateTime,
    ): Result<Unit> {
        return try {
            val updated = jdbcTemplate.update(
                "UPDATE viday.\"user\" SET password = ? WHERE id = ?",
                passwordHash,
                userId,
            )
            if (updated == 0) {
                return Error.NotFound.left()
            }
            jdbcTemplate.update(
                """
                UPDATE viday.user_auth
                SET password_changed_at = ?,
                    failed_login_attempts = 0,
                    locked_until = NULL
                WHERE user_id = ?
                """.trimIndent(),
                passwordChangedAt,
                userId,
            )
            Unit.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }
    }

    override fun recordFailedLogin(
        userId: Int,
        maxAttempts: Int,
        lockDuration: Duration,
        now: OffsetDateTime,
    ): Result<AccountLockState> =
        try {
            val lockUntil = now.plus(lockDuration)
            val state = jdbcTemplate.query(
                """
                UPDATE viday.user_auth
                SET failed_login_attempts = failed_login_attempts + 1,
                    locked_until = CASE
                        WHEN failed_login_attempts + 1 >= ? THEN ?
                        ELSE locked_until
                    END
                WHERE user_id = ?
                RETURNING failed_login_attempts, locked_until
                """.trimIndent(),
                { rs, _ ->
                    AccountLockState(
                        failedAttempts = rs.getInt("failed_login_attempts"),
                        lockedUntil = rs.getObject("locked_until", OffsetDateTime::class.java),
                    )
                },
                maxAttempts,
                lockUntil,
                userId,
            ).firstOrNull()
            state?.right() ?: Error.NotFound.left()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun resetLoginAttempts(userId: Int): Result<Unit> =
        try {
            jdbcTemplate.update(
                """
                UPDATE viday.user_auth
                SET failed_login_attempts = 0,
                    locked_until = NULL
                WHERE user_id = ?
                """.trimIndent(),
                userId,
            )
            Unit.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun createChallenge(challenge: AuthChallenge): Result<Unit> =
        try {
            jdbcTemplate.update(
                """
                INSERT INTO viday.auth_challenge
                    (id, user_id, purpose, code_hash, attempts, max_attempts, expires_at,
                     last_sent_at, resend_count, session_hash, captcha_required, captcha_cycles)
                VALUES (?::uuid, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                challenge.id.toString(),
                challenge.userId,
                challenge.purpose.name,
                challenge.codeHash,
                challenge.attempts,
                challenge.maxAttempts,
                challenge.expiresAt,
                challenge.lastSentAt,
                challenge.resendCount,
                challenge.sessionHash,
                challenge.captchaRequired,
                challenge.captchaCycles,
            )
            Unit.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun findChallenge(id: UUID): Result<AuthChallenge?> =
        try {
            jdbcTemplate.query(
                "SELECT * FROM viday.auth_challenge WHERE id = ?::uuid",
                challengeMapper,
                id.toString(),
            ).firstOrNull().right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun findLatestChallenge(
        userId: Int,
        purpose: AuthChallengePurpose,
    ): Result<AuthChallenge?> =
        try {
            jdbcTemplate.query(
                """
                SELECT * FROM viday.auth_challenge
                WHERE user_id = ? AND purpose = ? AND consumed_at IS NULL
                ORDER BY created_at DESC
                LIMIT 1
                """.trimIndent(),
                challengeMapper,
                userId,
                purpose.name,
            ).firstOrNull().right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun incrementChallengeAttempts(id: UUID): Result<Int> {
        return try {
            val attempts = jdbcTemplate.queryForObject(
                """
                UPDATE viday.auth_challenge
                SET attempts = attempts + 1
                WHERE id = ?::uuid
                RETURNING attempts
                """.trimIndent(),
                Int::class.java,
                id.toString(),
            )
            if (attempts == null) Error.NotFound.left() else attempts.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }
    }

    override fun consumeChallenge(id: UUID, consumedAt: OffsetDateTime): Result<Unit> =
        try {
            val updated = jdbcTemplate.update(
                "UPDATE viday.auth_challenge SET consumed_at = ? WHERE id = ?::uuid AND consumed_at IS NULL",
                consumedAt,
                id.toString(),
            )
            if (updated > 0) Unit.right() else Error.NotFound.left()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun updateChallengeCode(
        id: UUID,
        codeHash: String,
        attempts: Int,
        expiresAt: OffsetDateTime,
        lastSentAt: OffsetDateTime,
        resendCount: Int,
        captchaRequired: Boolean,
        softLockUntil: OffsetDateTime?,
    ): Result<Unit> =
        try {
            val updated = jdbcTemplate.update(
                """
                UPDATE viday.auth_challenge
                SET code_hash = ?,
                    attempts = ?,
                    expires_at = ?,
                    last_sent_at = ?,
                    resend_count = ?,
                    captcha_required = ?,
                    soft_lock_until = ?,
                    consumed_at = NULL
                WHERE id = ?::uuid AND consumed_at IS NULL
                """.trimIndent(),
                codeHash,
                attempts,
                expiresAt,
                lastSentAt,
                resendCount,
                captchaRequired,
                softLockUntil,
                id.toString(),
            )
            if (updated > 0) Unit.right() else Error.NotFound.left()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun invalidateActiveChallenges(
        userId: Int,
        purpose: AuthChallengePurpose,
        consumedAt: OffsetDateTime,
    ): Result<Unit> =
        try {
            jdbcTemplate.update(
                """
                UPDATE viday.auth_challenge
                SET consumed_at = ?
                WHERE user_id = ? AND purpose = ? AND consumed_at IS NULL
                """.trimIndent(),
                consumedAt,
                userId,
                purpose.name,
            )
            Unit.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun createCaptcha(captcha: AuthCaptcha): Result<Unit> =
        try {
            jdbcTemplate.update(
                """
                INSERT INTO viday.auth_captcha
                    (id, username_normalized, answer_hash, attempts, max_attempts, expires_at,
                     purpose, session_hash)
                VALUES (?::uuid, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                captcha.id.toString(),
                captcha.usernameNormalized,
                captcha.answerHash,
                captcha.attempts,
                captcha.maxAttempts,
                captcha.expiresAt,
                captcha.purpose.name,
                captcha.sessionHash,
            )
            Unit.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun findCaptcha(id: UUID): Result<AuthCaptcha?> =
        try {
            jdbcTemplate.query(
                "SELECT * FROM viday.auth_captcha WHERE id = ?::uuid",
                captchaMapper,
                id.toString(),
            ).firstOrNull().right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun incrementCaptchaAttempts(id: UUID): Result<Int> =
        try {
            val attempts = jdbcTemplate.queryForObject(
                """
                UPDATE viday.auth_captcha
                SET attempts = attempts + 1
                WHERE id = ?::uuid
                RETURNING attempts
                """.trimIndent(),
                Int::class.java,
                id.toString(),
            )
            if (attempts == null) Error.NotFound.left() else attempts.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun consumeCaptcha(id: UUID, consumedAt: OffsetDateTime): Result<Unit> =
        try {
            val updated = jdbcTemplate.update(
                "UPDATE viday.auth_captcha SET consumed_at = ? WHERE id = ?::uuid AND consumed_at IS NULL",
                consumedAt,
                id.toString(),
            )
            if (updated > 0) Unit.right() else Error.NotFound.left()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun invalidateActiveCaptchas(
        usernameNormalized: String,
        consumedAt: OffsetDateTime,
    ): Result<Unit> =
        try {
            jdbcTemplate.update(
                """
                UPDATE viday.auth_captcha
                SET consumed_at = ?
                WHERE username_normalized = ? AND consumed_at IS NULL
                """.trimIndent(),
                consumedAt,
                usernameNormalized,
            )
            Unit.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    // --- Устойчивость 2FA --------------------------------------------------

    override fun createSession(session: PreAuthSession): Result<Unit> =
        try {
            jdbcTemplate.update(
                """
                INSERT INTO viday.auth_preauth_session
                    (session_hash, user_id, status, soft_lock_until, created_at, expires_at, consumed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                session.sessionHash,
                session.userId,
                session.status,
                session.softLockUntil,
                session.createdAt,
                session.expiresAt,
                session.consumedAt,
            )
            Unit.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun findSessionByHash(sessionHash: String): Result<PreAuthSession?> =
        try {
            jdbcTemplate.query(
                "SELECT * FROM viday.auth_preauth_session WHERE session_hash = ?",
                sessionMapper,
                sessionHash,
            ).firstOrNull().right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun findActiveSession(
        userId: Int,
        sessionHash: String,
        now: OffsetDateTime,
    ): Result<PreAuthSession?> =
        try {
            jdbcTemplate.query(
                """
                SELECT * FROM viday.auth_preauth_session
                WHERE session_hash = ? AND user_id = ? AND status = 'ACTIVE'
                  AND consumed_at IS NULL AND expires_at > ?
                """.trimIndent(),
                sessionMapper,
                sessionHash,
                userId,
                now,
            ).firstOrNull().right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun updateSession(
        sessionHash: String,
        status: String,
        softLockUntil: OffsetDateTime?,
        consumedAt: OffsetDateTime?,
    ): Result<Unit> =
        try {
            jdbcTemplate.update(
                """
                UPDATE viday.auth_preauth_session
                SET status = ?, soft_lock_until = ?, consumed_at = COALESCE(?, consumed_at)
                WHERE session_hash = ?
                """.trimIndent(),
                status,
                softLockUntil,
                consumedAt,
                sessionHash,
            )
            Unit.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun findActiveChallengeBySession(
        sessionHash: String,
        purpose: AuthChallengePurpose,
        now: OffsetDateTime,
    ): Result<AuthChallenge?> =
        try {
            jdbcTemplate.query(
                """
                SELECT * FROM viday.auth_challenge
                WHERE session_hash = ? AND purpose = ? AND consumed_at IS NULL AND expires_at > ?
                ORDER BY created_at DESC LIMIT 1
                """.trimIndent(),
                challengeMapper,
                sessionHash,
                purpose.name,
                now,
            ).firstOrNull().right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun invalidateActiveChallengesForSession(
        userId: Int,
        sessionHash: String,
        purpose: AuthChallengePurpose,
        now: OffsetDateTime,
    ): Result<Unit> =
        try {
            jdbcTemplate.update(
                """
                UPDATE viday.auth_challenge
                SET consumed_at = ?
                WHERE user_id = ? AND session_hash = ? AND purpose = ? AND consumed_at IS NULL
                """.trimIndent(),
                now,
                userId,
                sessionHash,
                purpose.name,
            )
            Unit.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun lockChallengeForUpdate(id: UUID): Result<AuthChallenge?> =
        try {
            jdbcTemplate.query(
                "SELECT * FROM viday.auth_challenge WHERE id = ?::uuid FOR UPDATE",
                challengeMapper,
                id.toString(),
            ).firstOrNull().right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun resetChallengeAttempts(id: UUID): Result<Unit> =
        try {
            jdbcTemplate.update(
                "UPDATE viday.auth_challenge SET attempts = 0 WHERE id = ?::uuid",
                id.toString(),
            )
            Unit.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun setChallengeCaptchaRequired(id: UUID, required: Boolean): Result<Unit> =
        try {
            jdbcTemplate.update(
                "UPDATE viday.auth_challenge SET captcha_required = ? WHERE id = ?::uuid",
                required,
                id.toString(),
            )
            Unit.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun registerCaptchaCycle(
        id: UUID,
        cycles: Int,
        softLockUntil: OffsetDateTime?,
    ): Result<Unit> =
        try {
            jdbcTemplate.update(
                """
                UPDATE viday.auth_challenge
                SET captcha_cycles = ?, attempts = 0, captcha_required = FALSE,
                    soft_lock_until = COALESCE(?, soft_lock_until)
                WHERE id = ?::uuid
                """.trimIndent(),
                cycles,
                softLockUntil,
                id.toString(),
            )
            Unit.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun softLockChallenge(id: UUID, until: OffsetDateTime): Result<Unit> =
        try {
            jdbcTemplate.update(
                "UPDATE viday.auth_challenge SET soft_lock_until = ? WHERE id = ?::uuid",
                until,
                id.toString(),
            )
            Unit.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun reserveCode(
        fingerprint: String,
        userId: Int,
        challengeId: UUID,
        purpose: AuthChallengePurpose,
        expiresAt: OffsetDateTime,
        now: OffsetDateTime,
    ): Result<Boolean> =
        try {
            jdbcTemplate.update(
                "DELETE FROM viday.auth_code_registry WHERE fingerprint = ? AND expires_at <= ?",
                fingerprint,
                now,
            )
            val inserted = jdbcTemplate.update(
                """
                INSERT INTO viday.auth_code_registry
                    (fingerprint, user_id, challenge_id, purpose, expires_at)
                VALUES (?, ?, ?::uuid, ?, ?)
                ON CONFLICT (fingerprint) DO NOTHING
                """.trimIndent(),
                fingerprint,
                userId,
                challengeId.toString(),
                purpose.name,
                expiresAt,
            )
            (inserted > 0).right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun claimCode(
        fingerprint: String,
        challengeId: UUID,
        now: OffsetDateTime,
    ): Result<Boolean> =
        try {
            val owner = jdbcTemplate.query(
                """
                UPDATE viday.auth_code_registry
                SET status = 'USED', used_at = ?, used_challenge_id = ?::uuid
                WHERE fingerprint = ? AND status = 'ACTIVE' AND expires_at > ?
                RETURNING challenge_id
                """.trimIndent(),
                { rs, _ -> rs.getString("challenge_id") },
                now,
                challengeId.toString(),
                fingerprint,
                now,
            ).firstOrNull()
            if (owner == null) false.right() else (owner == challengeId.toString()).right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun voidCodesForChallenge(challengeId: UUID, now: OffsetDateTime): Result<Unit> =
        try {
            jdbcTemplate.update(
                """
                UPDATE viday.auth_code_registry
                SET status = 'VOID', used_at = COALESCE(used_at, ?)
                WHERE challenge_id = ?::uuid AND status = 'ACTIVE'
                """.trimIndent(),
                now,
                challengeId.toString(),
            )
            Unit.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun cleanupExpiredCodes(now: OffsetDateTime): Result<Unit> =
        try {
            jdbcTemplate.update(
                "DELETE FROM viday.auth_code_registry WHERE expires_at <= ?",
                now,
            )
            Unit.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }

    override fun invalidateActiveCaptchasForSession(
        sessionHash: String,
        purpose: CaptchaPurpose,
        now: OffsetDateTime,
    ): Result<Unit> =
        try {
            jdbcTemplate.update(
                """
                UPDATE viday.auth_captcha
                SET consumed_at = ?
                WHERE session_hash = ? AND purpose = ? AND consumed_at IS NULL
                """.trimIndent(),
                now,
                sessionHash,
                purpose.name,
            )
            Unit.right()
        } catch (e: DataAccessException) {
            Error.StorageFailure.left()
        }
}
