package com.vidayapi.email

import com.vidayapi.model.AuthChallengePurpose
import com.vidayapi.model.Error
import com.vidayapi.model.Result
import com.vidayapi.model.left
import com.vidayapi.model.right
import com.vidayapi.port.EmailSenderPort
import com.vidayapi.port.VerificationEmail
import jakarta.mail.internet.MimeMessage
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.mail.MailException
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.mail.javamail.MimeMessageHelper
import org.springframework.stereotype.Component

/**
 * Реальная отправка кодов 2FA по SMTP.
 *
 * Включается переменной окружения:
 *   VIDAY_AUTH_EMAIL_PROVIDER=smtp
 *
 * SMTP-параметры берутся из стандартных spring.mail.*:
 *   SMTP_HOST, SMTP_PORT, SMTP_USERNAME, SMTP_PASSWORD,
 *   SMTP_AUTH, SMTP_STARTTLS, SMTP_SSL
 *
 * Код в логи не пишется — только метаданные письма. Это важно: логи часто
 * уходят в CI/агрегаторы и не должны содержать второй фактор.
 */
@Component
@ConditionalOnProperty(name = ["viday.auth.email.provider"], havingValue = "smtp")
class SmtpEmailSender(
    private val mailSender: JavaMailSender,
    @Value("\${spring.mail.host:}") private val smtpHost: String,
    @Value("\${viday.auth.email.from:}") private val from: String,
    @Value("\${viday.auth.email.from-name:VIDAY}") private val fromName: String,
) : EmailSenderPort {

    private val logger = LoggerFactory.getLogger(SmtpEmailSender::class.java)

    init {
        require(smtpHost.isNotBlank()) {
            "SMTP_HOST must be set when VIDAY_AUTH_EMAIL_PROVIDER=smtp"
        }
        require(from.isNotBlank()) {
            "VIDAY_AUTH_EMAIL_FROM must be set when VIDAY_AUTH_EMAIL_PROVIDER=smtp"
        }
    }

    override fun sendVerificationCode(message: VerificationEmail): Result<Unit> {
        val subject = when (message.purpose) {
            AuthChallengePurpose.LOGIN_2FA -> "Viday: код подтверждения входа"
            AuthChallengePurpose.PASSWORD_RECOVERY -> "Viday: восстановление доступа"
        }
        val action = when (message.purpose) {
            AuthChallengePurpose.LOGIN_2FA -> "входа в аккаунт"
            AuthChallengePurpose.PASSWORD_RECOVERY -> "восстановления доступа"
        }
        val body = """
            Здравствуйте, ${message.username}!

            Код для $action: ${message.code}

            Код действует ограниченное время. Если вы не запрашивали код,
            просто проигнорируйте письмо. Никому не сообщайте этот код.
        """.trimIndent()

        return try {
            val mime: MimeMessage = mailSender.createMimeMessage()
            val helper = MimeMessageHelper(mime, false, "UTF-8")
            helper.setFrom(from, fromName)
            helper.setTo(message.recipient)
            helper.setSubject(subject)
            helper.setText(body, false)
            mailSender.send(mime)

            logger.info(
                "Auth email sent via SMTP: recipient={}, purpose={}, challenge={}",
                message.recipient,
                message.purpose,
                message.challengeId,
            )
            Unit.right()
        } catch (e: MailException) {
            logger.error(
                "SMTP delivery failed: recipient={}, purpose={}, challenge={}",
                message.recipient,
                message.purpose,
                message.challengeId,
                e,
            )
            Error.EmailDeliveryFailed.left()
        } catch (e: Exception) {
            logger.error(
                "Unexpected email delivery error: recipient={}, purpose={}, challenge={}",
                message.recipient,
                message.purpose,
                message.challengeId,
                e,
            )
            Error.EmailDeliveryFailed.left()
        }
    }
}
