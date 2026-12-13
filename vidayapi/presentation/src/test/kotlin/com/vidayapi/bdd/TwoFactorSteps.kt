package com.vidayapi.bdd

import com.vidayapi.service.AuthenticationService
import com.vidayapi.service.CaptchaService
import io.cucumber.java.en.Then
import io.cucumber.java.en.When
import org.assertj.core.api.Assertions.assertThat
import org.springframework.beans.factory.annotation.Autowired

/** Шаги проверки одноразового кода из письма и устойчивости второго фактора. */
class TwoFactorSteps {

    @Autowired
    lateinit var context: ScenarioContext

    @Autowired
    lateinit var http: BddHttpClient

    @Autowired
    lateinit var support: BddSupport

    @Autowired
    lateinit var captchaService: CaptchaService

    @Autowired
    lateinit var authenticationService: AuthenticationService

    @When("пользователь вводит код из последнего письма")
    fun enterCodeFromLastEmail() {
        verify(validCode(context.challengeId))
    }

    @When("пользователь вводит код из первого письма")
    fun enterCodeFromFirstEmail() {
        verify(validCode(context.challengeId))
    }

    @When("пользователь вводит код из второго письма")
    fun enterCodeFromSecondEmail() {
        verify(validCode(context.challengeId2), context.challengeId2, context.sessionId2)
    }

    @When("пользователь вводит код из предыдущего письма")
    fun enterPreviousEmailCode() {
        val id = context.challengeId ?: error("Challenge второго фактора не создан")
        verify(support.readFirstChallengeCode(id))
    }

    @When("пользователь вводит неверный код из письма")
    fun enterWrongCodeOnce() {
        verify(Passwords.wrongCode(validCode(context.challengeId)))
    }

    @When("^пользователь вводит неверный код из письма (\\d+) раз(?:а)? подряд$")
    fun enterWrongCodeRepeatedly(times: Int) {
        repeat(times) { verify(Passwords.wrongCode(validCode(context.challengeId))) }
    }

    @When("пользователь вводит код из письма с капчей")
    fun enterCodeWithCaptcha() {
        verify(validCode(context.challengeId), useCaptcha = true)
    }

    @When("пользователь вводит неверный код с капчей")
    fun enterWrongCodeWithCaptcha() {
        verify(Passwords.wrongCode(validCode(context.challengeId)), useCaptcha = true)
    }

    @When("пользователь повторно вводит тот же код")
    fun enterSameCodeAgain() {
        verify(context.lastCode ?: error("Код не был введён"), useCaptcha = false)
    }

    /** Код первого challenge подан во второй — должен быть отклонён. */
    @When("пользователь вводит код первого challenge во второй")
    fun enterFirstCodeIntoSecondChallenge() {
        val firstCode = validCode(context.challengeId)
        verify(firstCode, context.challengeId2, context.sessionId2)
    }

    /** Обвязка знает ответ капчи (в BDD не используется OCR). */
    @When("обвязка решает капчу второго фактора")
    fun solveTwoFactorCaptcha() {
        val sessionId = context.sessionId ?: error("Сессия 2FA не создана")
        val creation = captchaService.createTwoFactorCaptcha(
            context.requireUser().username,
            authenticationService.hashSessionToken(sessionId),
        ).getOrThrow()
        context.twoFactorCaptchaId = creation.captchaId
        context.twoFactorCaptchaAnswer = creation.answer
    }

    @When("пользователь запрашивает капчу второго фактора через API")
    fun requestTwoFactorCaptchaThroughApi() {
        val sessionId = context.sessionId ?: error("Сессия 2FA не создана")
        val username = context.requireUser().username
        context.lastResponse = http.get(
            "/api/auth/2fa/captcha?username=$username&sessionId=$sessionId",
        )
    }

    @When("пользователь возобновляет второй фактор по сессии")
    fun resumeTwoFactor() {
        val sessionId = context.sessionId ?: error("Сессия 2FA не создана")
        context.lastResponse = http.post("/api/auth/2fa/resume", mapOf("sessionId" to sessionId))
    }

    @Then("^сервер отклоняет код и сообщает, что осталось (\\d+) попыт(?:ка|ки|ок)$")
    fun codeRejectedWithAttempts(attemptsRemaining: Int) {
        val response = context.requireResponse()
        assertThat(response.status).isEqualTo(401)
        assertThat(response.body.get("attemptsRemaining")?.intValue()).isEqualTo(attemptsRemaining)
    }

    /** После 5 неверных кодов challenge остаётся живым: это уже не "expired". */
    @Then("сервер отклоняет код, так как лимит попыток исчерпан")
    fun codeRejectedBecauseAttemptsExhausted() {
        val response = context.requireResponse()
        assertThat(response.status).isIn(400, 401, 409, 429)
    }

    @Then("сервер требует капчу после неверного кода")
    fun captchaRequiredAfterWrongCode() {
        val response = context.requireResponse()
        assertThat(response.status).isEqualTo(401)
        assertThat(response.body.get("captchaRequired")?.booleanValue()).isTrue()
    }

    @Then("сервер возвращает тот же challenge")
    fun sameChallengeReturned() {
        val response = context.requireResponse()
        assertThat(response.body.get("challengeId")?.stringValue()).isEqualTo(context.challengeId)
    }

    @Then("сервер требует капчу для второго фактора")
    fun twoFactorCaptchaRequired() {
        val response = context.requireResponse()
        assertThat(response.status).isEqualTo(400)
        assertThat(response.body.get("captchaRequired")?.booleanValue()).isTrue()
        assertThat(response.body.get("captchaId")?.stringValue()).isNotBlank()
        assertThat(response.body.get("imageBase64")?.stringValue()).isNotBlank()
        context.twoFactorCaptchaId = response.body.get("captchaId")?.stringValue()
    }

    @Then("сервер отдаёт картинку капчи второго фактора")
    fun twoFactorCaptchaImageReturned() {
        val response = context.requireResponse()
        assertThat(response.status).isEqualTo(200)
        assertThat(response.body.get("captchaId")?.stringValue()).isNotBlank()
        assertThat(response.body.get("imageBase64")?.stringValue()).isNotBlank()
    }

    @Then("сервер сообщает, что код уже использован")
    fun codeAlreadyUsed() {
        val response = context.requireResponse()
        assertThat(response.status).isEqualTo(409)
        assertThat(response.body.get("error")?.stringValue()).containsIgnoringCase("already")
    }

    @Then("сервер делает паузу сессии")
    fun softLocked() {
        val response = context.requireResponse()
        assertThat(response.status).isEqualTo(429)
        assertThat(response.body.get("retryAfterSeconds")?.intValue()).isGreaterThanOrEqualTo(1)
    }

    @Then("аккаунт не заблокирован")
    fun accountNotLocked() {
        assertThat(support.isAccountLocked(context.requireUser().username)).isFalse()
    }

    @Then("сервер возвращает второй фактор без пароля")
    fun twoFactorResumed() {
        val response = context.requireResponse()
        assertThat(response.status).isEqualTo(202)
        assertThat(response.body.get("challengeId")?.stringValue()).isNotBlank()
        assertThat(response.body.get("sessionId")?.stringValue()).isNotBlank()
    }

    @Then("старый код отклоняется")
    fun oldCodeRejected() {
        val response = context.requireResponse()
        assertThat(response.status).isIn(400, 401, 409)
    }

    private fun verify(
        code: String,
        challengeId: String? = context.challengeId,
        sessionId: String? = context.sessionId,
        useCaptcha: Boolean = false,
    ) {
        val id = challengeId ?: error("Challenge второго фактора не создан")
        val body = mutableMapOf<String, Any>(
            "challengeId" to id,
            "code" to code,
        )
        sessionId?.let { body["sessionId"] = it }
        if (useCaptcha) {
            context.twoFactorCaptchaId?.let { body["captchaId"] = it }
            context.twoFactorCaptchaAnswer?.let { body["captchaAnswer"] = it }
            context.twoFactorCaptchaId = null
            context.twoFactorCaptchaAnswer = null
        }
        context.lastCode = code
        context.lastResponse = http.post("/api/auth/2fa/verify", body)
        context.lastResponse?.body?.get("token")?.stringValue()?.let { context.accessToken = it }
        context.lastResponse?.body?.get("passwordChangeToken")?.stringValue()?.let {
            context.passwordChangeToken = it
        }
    }

    private fun validCode(challengeId: String?): String =
        support.readChallengeCode(challengeId ?: error("Challenge второго фактора не создан"))
}
