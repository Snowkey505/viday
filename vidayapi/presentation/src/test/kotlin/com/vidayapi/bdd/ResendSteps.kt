package com.vidayapi.bdd

import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import org.assertj.core.api.Assertions.assertThat
import org.springframework.beans.factory.annotation.Autowired

/** Повторная отправка кода 2FA и серверный cooldown. */
class ResendSteps {

    @Autowired
    lateinit var context: ScenarioContext

    @Autowired
    lateinit var http: BddHttpClient

    @Autowired
    lateinit var support: BddSupport

    @When("пользователь запрашивает повторную отправку кода")
    fun requestResend() {
        requestResendOnce()
    }

    @When("пользователь повторно запрашивает код")
    fun requestResendAgain() {
        requestResendOnce()
    }

    @When("пользователь ждёт {int} секунды")
    fun waitSeconds(seconds: Int) {
        Thread.sleep(seconds * 1000L)
    }

    @Then("сервер отклоняет повторную отправку и сообщает, что нужно подождать")
    fun resendRejectedByCooldown() {
        val response = context.requireResponse()
        assertThat(response.status).isEqualTo(429)
        assertThat(response.body.get("retryAfterSeconds")?.intValue()).isGreaterThanOrEqualTo(1)
    }

    @Then("сервер отправляет новый код")
    fun newCodeSent() {
        val response = context.requireResponse()
        assertThat(response.status).isEqualTo(202)
        val challengeId = response.body.get("challengeId")?.stringValue()
        assertThat(challengeId).isEqualTo(context.challengeId)
        assertThat(response.body.get("emailMasked")?.stringValue()).contains("***", "@")
        assertThat(support.countEmails(challengeId!!)).isGreaterThanOrEqualTo(2)
    }

    private fun requestResendOnce() {
        val challengeId = context.challengeId
            ?: error("Challenge второго фактора не создан")
        val body = mutableMapOf<String, Any>("challengeId" to challengeId)
        context.sessionId?.let { body["sessionId"] = it }
        context.twoFactorCaptchaId?.let { body["captchaId"] = it }
        context.twoFactorCaptchaAnswer?.let { body["captchaAnswer"] = it }
        context.twoFactorCaptchaId = null
        context.twoFactorCaptchaAnswer = null
        context.lastResponse = http.post("/api/auth/2fa/resend", body)
    }
}
