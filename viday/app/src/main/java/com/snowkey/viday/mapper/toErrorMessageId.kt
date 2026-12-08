package com.snowkey.viday.mapper

import com.snowkey.viday.R
import com.snowkey.viday.model.AuthError
import com.snowkey.viday.model.PlaylistError
import com.snowkey.viday.model.UserError
import com.snowkey.viday.model.VideoError

// ЛР7: таблица соответствий вместо `when` на 12 ветвей (CC 13 -> 1).
private val AUTH_ERROR_MESSAGES = mapOf(
    AuthError.OK to R.string.success,
    AuthError.INVALID_CREDENTIALS to R.string.invalid_credentials,
    AuthError.NETWORK_ERROR to R.string.network_error,
    AuthError.SERVER_ERROR to R.string.server_error,
    AuthError.UNKNOWN_ERROR to R.string.unknown_error,
    AuthError.CAPTCHA_REQUIRED to R.string.captcha_required,
    AuthError.RESEND_TOO_SOON to R.string.resend_too_soon,
    AuthError.CHALLENGE_EXPIRED to R.string.code_expired,
    AuthError.EMAIL_DELIVERY_FAILED to R.string.email_delivery_error,
    AuthError.USER_ALREADY_EXISTS to R.string.user_already_exists,
    AuthError.VALIDATION_ERROR to R.string.validation_error,
    AuthError.TWO_FACTOR_REQUIRED to R.string.unknown_error,
    AuthError.PASSWORD_CHANGE_REQUIRED to R.string.unknown_error,
    AuthError.ACCOUNT_LOCKED to R.string.unknown_error,
    AuthError.CODE_ALREADY_USED to R.string.code_already_used,
    AuthError.SOFT_LOCKED to R.string.soft_locked,
    AuthError.TWO_FACTOR_CAPTCHA_REQUIRED to R.string.two_factor_captcha_hint,
)

fun AuthError.toErrorMessageId(): Int = AUTH_ERROR_MESSAGES[this] ?: R.string.unknown_error

fun VideoError.toErrorMessageId(): Int =
    when (this) {
        VideoError.SERVER_ERROR -> R.string.server_error
        VideoError.ACCESS_ERROR -> R.string.access_error
        VideoError.NETWORK_ERROR -> R.string.network_error
        else -> R.string.unknown_error
    }

fun PlaylistError.toErrorMessageId(): Int =
    when (this) {
        PlaylistError.OK -> R.string.success
        PlaylistError.ACCESS_ERROR -> R.string.access_error
        PlaylistError.FORBIDDEN -> R.string.playlist_forbidden_error
        PlaylistError.NOT_FOUND -> R.string.unknown_error
        PlaylistError.CONTENT_ALREADY_EXISTS -> R.string.playlist_conflict_error
        PlaylistError.NETWORK_ERROR -> R.string.network_error
        PlaylistError.SERVER_ERROR -> R.string.server_error
        PlaylistError.UNKNOWN_ERROR -> R.string.unknown_error
    }

fun UserError.toErrorMessageId(): Int =
    when (this) {
        UserError.OK -> R.string.success
        UserError.ACCESS_ERROR -> R.string.access_error
        UserError.ALREADY_FOLLOWING -> R.string.already_following_error
        UserError.NOT_FOUND -> R.string.unknown_error
        UserError.NETWORK_ERROR -> R.string.network_error
        UserError.SERVER_ERROR -> R.string.server_error
        UserError.UNKNOWN_ERROR -> R.string.unknown_error
        UserError.ALREADY_CREATOR -> R.string.unknown_error
    }
