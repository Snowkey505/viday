package com.snowkey.viday.model

data class VideosResult(
    val error: VideoError = VideoError.NETWORK_ERROR,
    val videos: List<Video>? = null
)

data class AuthResult(
    val error: AuthError = AuthError.OK,
    val userId: Long? = null,
    val userName: String? = null,
    val challengeId: String? = null,
    val channel: String? = null,
    val emailMasked: String? = null,
    val passwordChangeToken: String? = null,
    val attemptsRemaining: Int? = null,
    val lockedUntil: String? = null,
    /** После 3 неверных паролей backend требует CAPTCHA. */
    val captchaRequired: Boolean = false,
    /** Сколько секунд действует текущий код из письма. */
    val codeExpiresInSeconds: Int? = null,
    /** Через сколько секунд разрешена повторная отправка кода. */
    val resendAvailableInSeconds: Int? = null,
    /** Для RESEND_TOO_SOON: сколько секунд осталось ждать. */
    val retryAfterSeconds: Int? = null,
    /** Токен pre-auth сессии; используется для verify/resend/resume. */
    val sessionId: String? = null,
    /** CAPTCHA второго фактора (картинка приходит вместе с ошибкой verify). */
    val captchaId: String? = null,
    val imageBase64: String? = null,
    val softLockUntil: String? = null,
)

/**
 * Одноразовая CAPTCHA.
 *
 * [imageBase64] — PNG без data-URI; декодируется в UI. В БД и логах открытый
 * ответ не хранится.
 */
data class CaptchaResult(
    val error: AuthError = AuthError.OK,
    val captchaId: String? = null,
    val imageBase64: String? = null,
    val expiresInSeconds: Long? = null,
    val attemptsRemaining: Int? = null
)

data class PlaylistResult(
    val error: PlaylistError = PlaylistError.OK,
    val playlists: List<Playlist>? = null
)

data class UserResult(
    val error: UserError = UserError.OK,
    val users: List<User>? = null
)
