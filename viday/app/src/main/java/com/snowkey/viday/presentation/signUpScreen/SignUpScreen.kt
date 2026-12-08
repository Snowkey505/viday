package com.snowkey.viday.presentation.signUpScreen

import android.util.Patterns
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.snowkey.viday.R
import com.snowkey.viday.model.Navigation
import com.snowkey.viday.presentation.loginScreen.TwoFactorForm
import com.snowkey.viday.presentation.signUpScreen.components.EmailInputField
import com.snowkey.viday.presentation.signUpScreen.components.PasswordInputField
import com.snowkey.viday.presentation.signUpScreen.components.PasswordRequirementsDialog
import com.snowkey.viday.presentation.signUpScreen.components.UsernameInputField
import com.snowkey.viday.ui.theme.VidayTheme
import org.koin.androidx.compose.koinViewModel

@Composable
fun SignUpScreen(
    vm: SignUpViewModel = koinViewModel(),
    navController: NavController
) {
    val state by vm.uiState.collectAsState()
    val username by vm.usernameField.collectAsStateWithLifecycle()
    val email by vm.emailField.collectAsStateWithLifecycle()
    val password by vm.passwordField.collectAsStateWithLifecycle()
    val twoFactorCode by vm.twoFactorCodeField.collectAsStateWithLifecycle()
    val showPasswordDialog by vm.showPasswordDialog.collectAsStateWithLifecycle()
    val resendSeconds by vm.resendSeconds.collectAsStateWithLifecycle()
    val snackbarMessage by vm.snackbarMessage.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val actionLabelText = stringResource(R.string.repeat)

    val errorState = state as? SignUpUiState.Error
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
            SignUpScreenContent(
                state = state,
                username = username,
                email = email,
                password = password,
                twoFactorCode = twoFactorCode,
                resendSeconds = resendSeconds,
                showPasswordDialog = showPasswordDialog,
                onUsernameChange = vm::updateUsername,
                onEmailChange = vm::updateEmail,
                onPasswordChange = vm::updatePassword,
                onTwoFactorCodeChange = vm::updateTwoFactorCode,
                onSignUpClick = vm::signUp,
                onVerifyTwoFactorClick = vm::verifyTwoFactor,
                onResendTwoFactorClick = vm::resendTwoFactor,
                onTogglePasswordDialog = vm::togglePasswordDialog,
                toLogin = { navController.navigate(Navigation.LOGIN.route) },
                onDone = { userId ->
                    navController.navigate(
                        Navigation.createVideosRoute(userId = userId, playlistId = null)
                    ) {
                        popUpTo(Navigation.SIGNUP.route) { inclusive = true }
                    }
                }
            )
        }
    }
}

@Composable
fun SignUpScreenContent(
    state: SignUpUiState,
    username: String,
    email: String,
    password: String,
    twoFactorCode: String,
    resendSeconds: Int,
    showPasswordDialog: Boolean,
    onUsernameChange: (String) -> Unit,
    onEmailChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onTwoFactorCodeChange: (String) -> Unit,
    onSignUpClick: () -> Unit,
    onVerifyTwoFactorClick: (String) -> Unit,
    onResendTwoFactorClick: (String) -> Unit,
    onTogglePasswordDialog: () -> Unit,
    toLogin: () -> Unit,
    onDone: (Long?) -> Unit
) {
    when (state) {
        is SignUpUiState.Loading -> SignUpLoading()

        is SignUpUiState.Success -> {
            LaunchedEffect(Unit) {
                onDone(state.userId)
            }
        }

        is SignUpUiState.TwoFactorRequired -> {
            TwoFactorForm(
                emailMasked = state.emailMasked,
                code = twoFactorCode,
                captchaRequired = false,
                captchaImageBase64 = null,
                captchaAnswer = "",
                attemptsRemaining = 5,
                resendSeconds = resendSeconds,
                onCodeChange = onTwoFactorCodeChange,
                onCaptchaAnswerChange = {},
                onRefreshCaptchaClick = {},
                onVerifyClick = { onVerifyTwoFactorClick(state.challengeId) },
                onResendClick = { onResendTwoFactorClick(state.challengeId) },
                onBackClick = toLogin,
                isLoading = false
            )
        }

        else -> {
            SignUpForm(
                username = username,
                email = email,
                password = password,
                showPasswordDialog = showPasswordDialog,
                isLoading = state is SignUpUiState.Loading,
                onUsernameChange = onUsernameChange,
                onEmailChange = onEmailChange,
                onPasswordChange = onPasswordChange,
                onSignUpClick = onSignUpClick,
                toLogin = toLogin,
                onTogglePasswordDialog = onTogglePasswordDialog
            )
        }
    }
}

@Composable
fun SignUpLoading() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator()
    }
}

@Composable
fun SignUpForm(
    username: String,
    email: String,
    password: String,
    showPasswordDialog: Boolean = false,
    isLoading: Boolean = false,
    onUsernameChange: (String) -> Unit = {},
    onEmailChange: (String) -> Unit = {},
    onPasswordChange: (String) -> Unit = {},
    onSignUpClick: () -> Unit = {},
    toLogin: () -> Unit = {},
    onTogglePasswordDialog: () -> Unit = {}
) {
    val isEmailValid = Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches()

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

                EmailInputField(
                    email = email,
                    onEmailChange = onEmailChange,
                    isLoading = isLoading
                )

                Text(
                    text = stringResource(R.string.email_2fa_hint),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, bottom = 6.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                    textAlign = TextAlign.Center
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
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = stringResource(R.string.password_requirements_info),
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.password_requirements),
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.labelMedium,
                            textAlign = TextAlign.Left,
                        )
                    }
                }

                Button(
                    onClick = onSignUpClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    enabled = username.isNotBlank() &&
                        isEmailValid &&
                        password.length >= 8 &&
                        !isLoading,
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
                            text = stringResource(R.string.create_account),
                            style = MaterialTheme.typography.titleLarge,
                        )
                    }
                }
                TextButton(
                    onClick = { toLogin() },
                    enabled = !isLoading
                ) {
                    Text(
                        text = stringResource(R.string.login_account),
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
fun SignUpEmptyFormPreview() {
    VidayTheme(dynamicColor = false, darkTheme = false) {
        SignUpForm(username = "", email = "", password = "")
    }
}

@Preview
@Composable
fun SignUpEmptyFormPreviewDark() {
    VidayTheme(dynamicColor = false, darkTheme = true) {
        SignUpForm(username = "", email = "", password = "")
    }
}

@Preview
@Composable
fun SignUpFormPreview() {
    VidayTheme(dynamicColor = false, darkTheme = false) {
        SignUpForm(username = "ps", email = "ps@example.com", password = "12345678")
    }
}

@Preview
@Composable
fun SignUpFormPreviewDark() {
    VidayTheme(dynamicColor = false, darkTheme = true) {
        SignUpForm(username = "ps", email = "ps@example.com", password = "12345678")
    }
}
