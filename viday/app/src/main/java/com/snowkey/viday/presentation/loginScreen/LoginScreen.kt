package com.snowkey.viday.presentation.loginScreen

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.snowkey.viday.R
import com.snowkey.viday.model.Navigation
import com.snowkey.viday.presentation.signUpScreen.components.PasswordInputField
import com.snowkey.viday.presentation.signUpScreen.components.PasswordRequirementsDialog
import com.snowkey.viday.presentation.signUpScreen.components.UsernameInputField
import com.snowkey.viday.ui.theme.VidayTheme
import org.koin.androidx.compose.koinViewModel

@Composable
fun LoginScreen(
    vm: LoginViewModel = koinViewModel(),
    navController: NavController
) {
    val state by vm.uiState.collectAsState()
    val username by vm.usernameField.collectAsStateWithLifecycle()
    val password by vm.passwordField.collectAsStateWithLifecycle()
    val twoFactorCode by vm.twoFactorCodeField.collectAsStateWithLifecycle()
    val captchaAnswer by vm.captchaAnswerField.collectAsStateWithLifecycle()
    val showPasswordDialog by vm.showPasswordDialog.collectAsStateWithLifecycle()
    val resendSeconds by vm.resendSeconds.collectAsStateWithLifecycle()
    val snackbarMessage by vm.snackbarMessage.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val actionLabelText = stringResource(R.string.repeat)

    val errorState = state as? LoginUiState.Error
    val errorMessage = errorState?.let { stringResource(it.messageResId) }

    LaunchedEffect(errorState, errorMessage) {
        if (errorState != null && errorMessage != null) {
            val result = snackbarHostState.showSnackbar(
                message = errorMessage,
                actionLabel = actionLabelText,
                duration = SnackbarDuration.Short
            )

            when (result) {
                SnackbarResult.ActionPerformed -> errorState.onRepeat.invoke()
                SnackbarResult.Dismissed -> {}
            }
        }
    }

    val transientMessage = snackbarMessage?.let { stringResource(it) }
    LaunchedEffect(snackbarMessage, transientMessage) {
        if (transientMessage != null) {
            snackbarHostState.showSnackbar(
                message = transientMessage,
                duration = SnackbarDuration.Short
            )
            vm.consumeSnackbarMessage()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onBackground,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { snackbarData ->
                Snackbar(
                    snackbarData = snackbarData,
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                    actionColor = MaterialTheme.colorScheme.primary
                )
            }
        }
    ) { contentPadding ->
        Box(modifier = Modifier.padding(contentPadding)) {
            LoginScreenContent(
                state = state,
                username = username,
                password = password,
                twoFactorCode = twoFactorCode,
                captchaAnswer = captchaAnswer,
                resendSeconds = resendSeconds,
                showPasswordDialog = showPasswordDialog,
                onUsernameChange = vm::updateUsername,
                onPasswordChange = vm::updatePassword,
                onTwoFactorCodeChange = vm::updateTwoFactorCode,
                onCaptchaAnswerChange = vm::updateCaptchaAnswer,
                onLoginClick = vm::login,
                onVerifyTwoFactorClick = vm::verifyTwoFactor,
                onResendTwoFactorClick = vm::resendTwoFactor,
                onRefreshCaptchaClick = vm::refreshCaptcha,
                onBackToLoginClick = vm::backToLogin,
                onChangePasswordClick = vm::changePassword,
                onTogglePasswordDialog = vm::togglePasswordDialog,
                toSignUp = { navController.navigate(Navigation.SIGNUP.route) },
                onDone = { userId ->
                    val route = Navigation.createVideosRoute(
                        userId = userId,
                        playlistId = null
                    )
                    navController.navigate(route) {
                        popUpTo(Navigation.LOGIN.route) { inclusive = true }
                    }
                }
            )
        }
    }
}

@Composable
fun LoginScreenContent(
    state: LoginUiState,
    username: String,
    password: String,
    twoFactorCode: String,
    captchaAnswer: String,
    resendSeconds: Int,
    showPasswordDialog: Boolean,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onTwoFactorCodeChange: (String) -> Unit,
    onCaptchaAnswerChange: (String) -> Unit,
    onLoginClick: () -> Unit,
    onVerifyTwoFactorClick: (String) -> Unit,
    onResendTwoFactorClick: (String) -> Unit,
    onRefreshCaptchaClick: () -> Unit,
    onBackToLoginClick: () -> Unit,
    onChangePasswordClick: (String, String) -> Unit,
    onTogglePasswordDialog: () -> Unit,
    toSignUp: () -> Unit,
    onDone: (Long) -> Unit
) {
    when (state) {
        is LoginUiState.Loading -> LoginLoading()

        is LoginUiState.Success -> {
            LaunchedEffect(Unit) {
                onDone(state.userId)
            }
        }

        is LoginUiState.TwoFactorRequired -> {
            TwoFactorForm(
                emailMasked = state.emailMasked,
                code = twoFactorCode,
                resendSeconds = resendSeconds,
                onCodeChange = onTwoFactorCodeChange,
                onVerifyClick = { onVerifyTwoFactorClick(state.challengeId) },
                onResendClick = { onResendTwoFactorClick(state.challengeId) },
                onBackClick = onBackToLoginClick,
                isLoading = false
            )
        }

        is LoginUiState.CaptchaRequired -> {
            CaptchaForm(
                imageBase64 = state.imageBase64,
                answer = captchaAnswer,
                message = state.messageResId?.let { stringResource(it) },
                attemptsRemaining = state.attemptsRemaining,
                onAnswerChange = onCaptchaAnswerChange,
                onLoginClick = onLoginClick,
                onRefreshClick = onRefreshCaptchaClick,
                onBackClick = onBackToLoginClick,
                isLoading = false
            )
        }

        is LoginUiState.PasswordChangeRequired -> {
            PasswordChangeForm(
                token = state.token,
                onPasswordChange = { newPassword -> onChangePasswordClick(state.token, newPassword) }
            )
        }

        is LoginUiState.AccountLocked -> {
            AccountLockedForm(
                lockedUntil = state.lockedUntil,
                onBackToLogin = onBackToLoginClick
            )
        }

        else -> {
            LoginForm(
                username = username,
                password = password,
                showPasswordDialog = showPasswordDialog,
                isLoading = state is LoginUiState.Loading,
                onUsernameChange = onUsernameChange,
                onPasswordChange = onPasswordChange,
                onLoginClick = onLoginClick,
                toSignUp = toSignUp,
                onTogglePasswordDialog = onTogglePasswordDialog
            )
        }
    }
}

@Composable
fun TwoFactorForm(
    emailMasked: String,
    code: String,
    resendSeconds: Int,
    onCodeChange: (String) -> Unit,
    onVerifyClick: () -> Unit,
    onResendClick: () -> Unit,
    onBackClick: () -> Unit,
    isLoading: Boolean
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(color = MaterialTheme.colorScheme.surface)
            .padding(horizontal = 40.dp, vertical = 80.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = stringResource(R.string.two_factor_title),
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.two_factor_sent, emailMasked),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(40.dp))
        UsernameInputField(
            username = code,
            onUsernameChange = onCodeChange,
            isLoading = isLoading,
            label = stringResource(R.string.two_factor_code)
        )
        Spacer(modifier = Modifier.height(32.dp))
        Button(
            onClick = onVerifyClick,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            enabled = code.isNotBlank() && !isLoading,
            shape = RoundedCornerShape(12.dp)
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    color = MaterialTheme.colorScheme.onPrimary,
                    strokeWidth = 2.dp
                )
            } else {
                Text(
                    text = stringResource(R.string.confirm),
                    style = MaterialTheme.typography.titleLarge
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        TextButton(
            onClick = onResendClick,
            enabled = resendSeconds == 0 && !isLoading
        ) {
            Text(
                text = if (resendSeconds > 0) {
                    stringResource(R.string.resend_code_in, resendSeconds)
                } else {
                    stringResource(R.string.resend_code)
                },
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center
            )
        }
        TextButton(onClick = onBackClick, enabled = !isLoading) {
            Text(
                text = stringResource(R.string.back_to_login),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun CaptchaForm(
    imageBase64: String,
    answer: String,
    message: String?,
    attemptsRemaining: Int?,
    onAnswerChange: (String) -> Unit,
    onLoginClick: () -> Unit,
    onRefreshClick: () -> Unit,
    onBackClick: () -> Unit,
    isLoading: Boolean
) {
    val captchaBitmap = remember(imageBase64) {
        runCatching {
            val bytes = Base64.decode(imageBase64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(color = MaterialTheme.colorScheme.surface)
            .padding(horizontal = 40.dp, vertical = 80.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = stringResource(R.string.captcha_title),
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = message ?: stringResource(R.string.captcha_hint),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (attemptsRemaining != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.attempts_remaining, attemptsRemaining),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.height(24.dp))
        if (captchaBitmap != null) {
            Image(
                bitmap = captchaBitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.captcha_title),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(80.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentScale = ContentScale.Fit
            )
        } else {
            Text(
                text = stringResource(R.string.captcha_load_error),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.error
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        UsernameInputField(
            username = answer,
            onUsernameChange = onAnswerChange,
            isLoading = isLoading,
            label = stringResource(R.string.captcha_answer)
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = onLoginClick,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            enabled = answer.isNotBlank() && !isLoading,
            shape = RoundedCornerShape(12.dp)
        ) {
            Text(
                text = stringResource(R.string.login),
                style = MaterialTheme.typography.titleLarge
            )
        }
        TextButton(onClick = onRefreshClick, enabled = !isLoading) {
            Text(
                text = stringResource(R.string.captcha_refresh),
                color = MaterialTheme.colorScheme.primary
            )
        }
        TextButton(onClick = onBackClick, enabled = !isLoading) {
            Text(
                text = stringResource(R.string.back_to_login),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun PasswordChangeForm(
    token: String,
    onPasswordChange: (String) -> Unit
) {
    var newPassword by remember { mutableStateOf("") }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(color = MaterialTheme.colorScheme.surface)
            .padding(horizontal = 60.dp, vertical = 120.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = stringResource(R.string.password_change_title),
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.password_change_hint),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(40.dp))
        PasswordInputField(
            password = newPassword,
            onPasswordChange = { newPassword = it },
            isLoading = false
        )
        Spacer(modifier = Modifier.height(40.dp))
        Button(
            onClick = { onPasswordChange(newPassword) },
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            enabled = newPassword.length >= 8,
            shape = RoundedCornerShape(12.dp)
        ) {
            Text(
                text = stringResource(R.string.change_password),
                style = MaterialTheme.typography.titleLarge
            )
        }
    }
}

@Composable
fun AccountLockedForm(
    lockedUntil: String,
    onBackToLogin: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(color = MaterialTheme.colorScheme.surface)
            .padding(horizontal = 60.dp, vertical = 120.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = stringResource(R.string.account_locked_title),
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.error
        )
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.account_locked_hint, lockedUntil),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(40.dp))
        Button(
            onClick = onBackToLogin,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text(
                text = stringResource(R.string.back_to_login),
                style = MaterialTheme.typography.titleLarge
            )
        }
    }
}

@Composable
fun LoginLoading() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator()
    }
}

@Composable
fun LoginForm(
    username: String,
    password: String,
    showPasswordDialog: Boolean = false,
    isLoading: Boolean = false,
    onUsernameChange: (String) -> Unit = {},
    onPasswordChange: (String) -> Unit = {},
    onLoginClick: () -> Unit = {},
    toSignUp: () -> Unit = {},
    onTogglePasswordDialog: () -> Unit = {}
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(color = MaterialTheme.colorScheme.surface)
            .padding(horizontal = 60.dp, vertical = 120.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 100.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(60.dp)
        ) {

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(30.dp)
            ) {
                Image(
                    modifier = Modifier.size(120.dp),
                    painter = painterResource(id = R.drawable.logo),
                    contentDescription = stringResource(R.string.app_name)
                )
                Text(
                    text = "VIDAY",
                    style = MaterialTheme.typography.displayLarge,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }

            Column() {
                UsernameInputField(
                    username = username,
                    onUsernameChange = onUsernameChange,
                    isLoading = isLoading
                )

                PasswordInputField(
                    password = password,
                    onPasswordChange = onPasswordChange,
                    isLoading = isLoading
                )

                TextButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onTogglePasswordDialog,
                    enabled = !isLoading
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Spacer(modifier = Modifier.size(16.dp))
                    }
                }

                Button(
                    onClick = onLoginClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    enabled = username.isNotBlank() && password.length >= 6 && !isLoading,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.login),
                            style = MaterialTheme.typography.titleLarge
                        )
                    }
                }
                TextButton(
                    onClick = { toSignUp() },
                    enabled = !isLoading
                ) {
                    Text(
                        text = stringResource(R.string.create_account),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.titleSmall,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }

    if (showPasswordDialog) {
        PasswordRequirementsDialog(onDismiss = onTogglePasswordDialog)
    }
}

@Preview
@Composable
fun LoginEmptyFormPreview() {
    VidayTheme(dynamicColor = false, darkTheme = false) {
        LoginForm(username = "", password = "")
    }
}

@Preview
@Composable
fun LoginEmptyFormPreviewDark() {
    VidayTheme(dynamicColor = false, darkTheme = true) {
        LoginForm(username = "", password = "")
    }
}

@Preview
@Composable
fun LoginFormPreview() {
    VidayTheme(dynamicColor = false, darkTheme = false) {
        LoginForm(username = "ps", password = "12345678")
    }
}

@Preview
@Composable
fun LoginFormPreviewDark() {
    VidayTheme(dynamicColor = false, darkTheme = true) {
        LoginForm(username = "ps", password = "12345678")
    }
}
