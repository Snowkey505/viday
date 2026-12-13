package com.snowkey.viday.model

enum class VideoError {
    OK,
    SERVER_ERROR,
    NETWORK_ERROR,
    ACCESS_ERROR,
    UNKNOWN_ERROR
}

enum class AuthError {
    OK,
    INVALID_CREDENTIALS,
    TWO_FACTOR_REQUIRED,
    CAPTCHA_REQUIRED,
    RESEND_TOO_SOON,
    CHALLENGE_EXPIRED,
    EMAIL_DELIVERY_FAILED,
    USER_ALREADY_EXISTS,
    VALIDATION_ERROR,
    PASSWORD_CHANGE_REQUIRED,
    ACCOUNT_LOCKED,
    /** Код уже использован — нужно запросить новый. */
    CODE_ALREADY_USED,
    /** Пауза сессии после перебора кодов; аккаунт не заблокирован. */
    SOFT_LOCKED,
    /** Нужна капча именно для второго фактора. */
    TWO_FACTOR_CAPTCHA_REQUIRED,
    NETWORK_ERROR,
    SERVER_ERROR,
    UNKNOWN_ERROR
}

enum class PlaylistError {
    OK,
    ACCESS_ERROR,
    FORBIDDEN,
    NETWORK_ERROR,
    SERVER_ERROR,
    NOT_FOUND,
    CONTENT_ALREADY_EXISTS,
    UNKNOWN_ERROR
}

enum class UserError {
    OK,
    ACCESS_ERROR,
    NETWORK_ERROR,
    SERVER_ERROR,
    NOT_FOUND,
    ALREADY_FOLLOWING,
    ALREADY_CREATOR,
    UNKNOWN_ERROR
}
