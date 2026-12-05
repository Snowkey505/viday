package com.snowkey.viday.presentation.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.snowkey.viday.R
import com.snowkey.viday.data.PreferencesLocalDataSource
import com.snowkey.viday.model.AuthError
import com.snowkey.viday.model.AuthResult
import com.snowkey.viday.model.CaptchaResult
import com.snowkey.viday.presentation.loginScreen.LoginUiState
import com.snowkey.viday.presentation.loginScreen.LoginViewModel
import com.snowkey.viday.usecase.auth.ChangePasswordUseCase
import com.snowkey.viday.usecase.auth.GetCaptchaUseCase
import com.snowkey.viday.usecase.auth.LoginUseCase
import com.snowkey.viday.usecase.auth.PasswordRecoveryUseCase
import com.snowkey.viday.usecase.auth.ResendTwoFactorUseCase
import com.snowkey.viday.usecase.auth.VerifyTwoFactorUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * JVM-тесты CAPTCHA на клиенте: после трёх неверных паролей экран реально
 * переводится в состояние CaptchaRequired (которое показывает картинку), а
 * одноразовый ответ не переиспользуется после неудачной попытки.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LoginViewModelCaptchaTest {

    @get:Rule
    val instantExecutorRule = InstantTaskExecutorRule()

    private val mainDispatcher = UnconfinedTestDispatcher()

    private val loginUseCase = mockk<LoginUseCase>()
    private val verifyTwoFactorUseCase = mockk<VerifyTwoFactorUseCase>(relaxed = true)
    private val resendTwoFactorUseCase = mockk<ResendTwoFactorUseCase>(relaxed = true)
    private val getCaptchaUseCase = mockk<GetCaptchaUseCase>()
    private val changePasswordUseCase = mockk<ChangePasswordUseCase>(relaxed = true)
    private val passwordRecoveryUseCase = mockk<PasswordRecoveryUseCase>(relaxed = true)
    private val prefs = mockk<PreferencesLocalDataSource>(relaxed = true)

    private lateinit var vm: LoginViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        coEvery { prefs.getAuthData() } returns null
        vm = LoginViewModel(
            loginUseCase = loginUseCase,
            verifyTwoFactorUseCase = verifyTwoFactorUseCase,
            resendTwoFactorUseCase = resendTwoFactorUseCase,
            getCaptchaUseCase = getCaptchaUseCase,
            changePasswordUseCase = changePasswordUseCase,
            passwordRecoveryUseCase = passwordRecoveryUseCase,
            prefsDataSource = prefs,
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `third wrong password shows captcha screen with image and attempts`() = runTest {
        coEvery { loginUseCase.invoke(any(), any(), any(), any()) } returns AuthResult(
            error = AuthError.CAPTCHA_REQUIRED,
            attemptsRemaining = 2,
        )
        coEvery { getCaptchaUseCase.invoke(any()) } returns CaptchaResult(
            captchaId = "cap-1",
            imageBase64 = "PNG_BASE64",
            expiresInSeconds = 120,
        )

        vm.updateUsername("user")
        vm.updatePassword("wrong")
        vm.login()

        val state = vm.uiState.value as? LoginUiState.CaptchaRequired
        assertTrue(state != null)
        assertEquals("PNG_BASE64", state!!.imageBase64)
        assertEquals(2, state.attemptsRemaining)
        assertEquals(R.string.captcha_required, state.messageResId)
        coVerify(exactly = 1) { getCaptchaUseCase.invoke("user") }
    }

    @Test
    fun `captcha is consumed and not reused after a wrong password`() = runTest {
        coEvery { loginUseCase.invoke(any(), any(), any(), any()) } returnsMany listOf(
            AuthResult(error = AuthError.CAPTCHA_REQUIRED, attemptsRemaining = 2),
            AuthResult(error = AuthError.INVALID_CREDENTIALS, attemptsRemaining = 1),
            AuthResult(error = AuthError.INVALID_CREDENTIALS, attemptsRemaining = 0),
        )
        coEvery { getCaptchaUseCase.invoke(any()) } returns CaptchaResult(
            captchaId = "cap-1",
            imageBase64 = "PNG_BASE64",
        )

        vm.updateUsername("user")
        vm.updatePassword("wrong")

        vm.login()                       // 1-я: сервер требует капчу
        vm.updateCaptchaAnswer("ABCD12")
        vm.login()                       // 2-я: капча верная, пароль неверный
        vm.login()                       // 3-я: captchaId/answer уже должны быть пустыми

        coVerify(exactly = 1) {
            loginUseCase.invoke("user", "wrong", "cap-1", "ABCD12")
        }
        // Первый и третий вызовы уходят без капчи — иначе 3-й снова получил бы
        // captchaRequired вместо обычной проверки пароля.
        coVerify(exactly = 2) {
            loginUseCase.invoke("user", "wrong", null, null)
        }
    }
}
