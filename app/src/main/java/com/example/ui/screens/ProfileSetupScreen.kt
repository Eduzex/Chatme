package com.example.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.repository.UserRepository
import com.example.ui.components.AvatarSelector
import com.example.ui.components.PRESET_AVATARS
import com.example.ui.components.UserAvatar
import com.example.ui.theme.OnlineGreen
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun ProfileSetupScreen(
    userRepository: UserRepository,
    onProfileSetupComplete: () -> Unit
) {
    val currentUser = Firebase.auth.currentUser
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val keyboardController = LocalSoftwareKeyboardController.current

    var fullName by remember { mutableStateOf(currentUser?.displayName ?: "") }
    var rawUserId by remember { mutableStateOf("") }
    var bio by remember { mutableStateOf("") }
    var selectedAvatar by remember { mutableStateOf(PRESET_AVATARS.first()) }

    var isCheckingAvailability by remember { mutableStateOf(false) }
    var isHandleAvailable by remember { mutableStateOf<Boolean?>(null) }
    var handleValidationError by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    // Debounced availability check
    LaunchedEffect(rawUserId) {
        val cleanHandle = rawUserId.trim().removePrefix("@").lowercase()
        if (cleanHandle.isEmpty()) {
            isHandleAvailable = null
            handleValidationError = null
            return@LaunchedEffect
        }
        if (cleanHandle.length < 3) {
            isHandleAvailable = false
            handleValidationError = "Must be at least 3 characters"
            return@LaunchedEffect
        }
        if (!cleanHandle.matches(Regex("^[a-z0-9_]+$"))) {
            isHandleAvailable = false
            handleValidationError = "Letters, numbers, and underscores only"
            return@LaunchedEffect
        }

        handleValidationError = null
        isCheckingAvailability = true
        delay(400) // debounce
        val available = userRepository.isHandleAvailable(cleanHandle)
        isCheckingAvailability = false
        isHandleAvailable = available
        if (!available) {
            handleValidationError = "@$cleanHandle is already taken"
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("profile_setup_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Set Up Your Profile",
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onBackground
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Personalize how friends find and recognize you on chatMe.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(28.dp))

            // Profile preview
            UserAvatar(
                imageUrl = selectedAvatar,
                name = fullName.ifBlank { "User" },
                size = 96.dp
            )

            Spacer(modifier = Modifier.height(20.dp))

            // Avatar picker
            AvatarSelector(
                selectedAvatar = selectedAvatar,
                onAvatarSelected = { selectedAvatar = it }
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Full Name input
            OutlinedTextField(
                value = fullName,
                onValueChange = { fullName = it },
                label = { Text("Full Name") },
                placeholder = { Text("e.g. Dhiraj Kumar") },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("full_name_input")
            )

            Spacer(modifier = Modifier.height(18.dp))

            // Unique User ID input
            OutlinedTextField(
                value = rawUserId,
                onValueChange = { rawUserId = it.trim().removePrefix("@") },
                label = { Text("Unique User ID") },
                placeholder = { Text("e.g. dhiraj247") },
                prefix = { Text("@", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold) },
                singleLine = true,
                isError = handleValidationError != null,
                trailingIcon = {
                    when {
                        isCheckingAvailability -> CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        isHandleAvailable == true -> Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "Available",
                            tint = OnlineGreen
                        )
                        handleValidationError != null -> Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Error",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                },
                supportingText = {
                    if (handleValidationError != null) {
                        Text(
                            text = handleValidationError!!,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else if (isHandleAvailable == true) {
                        Text(
                            text = "User ID is available!",
                            color = OnlineGreen
                        )
                    } else {
                        Text(
                            text = "This unique ID is what friends use to find you.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("user_id_input")
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Short Bio
            OutlinedTextField(
                value = bio,
                onValueChange = { if (it.length <= 150) bio = it },
                label = { Text("Bio (Optional)") },
                placeholder = { Text("Hey there! I am using ChatMe Pro.") },
                maxLines = 3,
                supportingText = {
                    Text(
                        text = "${bio.length}/150",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { keyboardController?.hide() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bio_input")
            )

            Spacer(modifier = Modifier.height(32.dp))

            val canSubmit = fullName.isNotBlank() &&
                    isHandleAvailable == true &&
                    !isCheckingAvailability &&
                    !isSaving

            Button(
                onClick = {
                    isSaving = true
                    keyboardController?.hide()
                    scope.launch {
                        val result = userRepository.saveProfile(
                            fullName = fullName,
                            userId = rawUserId,
                            bio = bio,
                            profileImage = selectedAvatar
                        )
                        isSaving = false
                        if (result.isSuccess) {
                            onProfileSetupComplete()
                        } else {
                            snackbarHostState.showSnackbar(
                                result.exceptionOrNull()?.localizedMessage ?: "Failed to save profile"
                            )
                        }
                    }
                },
                enabled = canSubmit,
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("continue_profile_button")
            ) {
                if (isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.5.dp
                    )
                } else {
                    Text(
                        text = "Continue to ChatMe Pro",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp)
                    )
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}
