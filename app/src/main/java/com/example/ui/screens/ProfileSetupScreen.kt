package com.example.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.repository.UserRepository
import com.example.ui.components.AvatarSelector
import com.example.ui.components.PRESET_AVATARS
import com.example.ui.components.UserAvatar
import com.example.ui.theme.OnlineGreen
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun ProfileSetupScreen(
    userRepository: UserRepository,
    onProfileSetupComplete: () -> Unit,
    onLogout: () -> Unit = {}
) {
    val context = LocalContext.current
    val currentUser = Firebase.auth.currentUser
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val keyboardController = LocalSoftwareKeyboardController.current

    // Saveable + keyed by account: process death keeps the form, an
    // account switch never shows the previous account's entries (#36).
    var fullName by rememberSaveable(currentUser?.uid) {
        mutableStateOf((currentUser?.displayName ?: "").take(50))
    }
    var rawUserId by rememberSaveable(currentUser?.uid) { mutableStateOf("") }
    var bio by rememberSaveable(currentUser?.uid) { mutableStateOf("") }
    var selectedAvatar by rememberSaveable(currentUser?.uid) {
        mutableStateOf(currentUser?.photoUrl?.toString()?.ifBlank { null } ?: PRESET_AVATARS.first())
    }

    var isCheckingAvailability by remember { mutableStateOf(false) }
    var isHandleAvailable by remember { mutableStateOf<Boolean?>(null) }
    var handleValidationError by remember { mutableStateOf<String?>(null) }
    // Check failed (offline/timeout) is NOT "already taken".
    var handleCheckFailed by remember { mutableStateOf(false) }
    var checkRetryTick by remember { mutableStateOf(0) }
    var isSaving by remember { mutableStateOf(false) }

    // Debounced availability check. Every branch resets the spinner, stale
    // results are cleared on text change, and a failed/offline check is
    // reported as a check failure (with retry), never as "taken".
    LaunchedEffect(rawUserId, checkRetryTick) {
        val cleanHandle = rawUserId.trim().removePrefix("@").lowercase()
        isHandleAvailable = null
        handleCheckFailed = false
        if (cleanHandle.isEmpty()) {
            isCheckingAvailability = false
            handleValidationError = null
            return@LaunchedEffect
        }
        if (cleanHandle.length < 3) {
            isCheckingAvailability = false
            isHandleAvailable = false
            handleValidationError = "Must be at least 3 characters"
            return@LaunchedEffect
        }
        if (!cleanHandle.matches(Regex("^[a-z0-9_]{3,30}$"))) {
            isCheckingAvailability = false
            isHandleAvailable = false
            handleValidationError = "Letters, numbers, and underscores only (max 30)"
            return@LaunchedEffect
        }
        if (!isOnlineNow(context)) {
            isCheckingAvailability = false
            handleCheckFailed = true
            handleValidationError = "Net nahi hai, @user_id check nahi ho paya"
            return@LaunchedEffect
        }

        handleValidationError = null
        isCheckingAvailability = true
        delay(400) // debounce
        val available = withTimeoutOrNull(10_000) {
            checkHandleAvailability(context, cleanHandle, currentUser?.uid)
        }
        isCheckingAvailability = false
        when (available) {
            null -> {
                handleCheckFailed = true
                handleValidationError = "Check nahi ho paya, net check karke dobara try karo"
            }
            true -> isHandleAvailable = true
            false -> {
                isHandleAvailable = false
                handleValidationError = "@$cleanHandle is already taken"
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("profile_setup_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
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
                onValueChange = { fullName = it.take(50) },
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
                onValueChange = { rawUserId = it.removePrefix("@").take(31) },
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
                    val validationError = handleValidationError
                    if (validationError != null) {
                        Text(
                            text = validationError,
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
                onValueChange = { bio = it.take(150) },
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

            if (handleCheckFailed) {
                TextButton(onClick = { checkRetryTick++ }) {
                    Text("User ID dobara check karo")
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            val canSubmit = fullName.isNotBlank() &&
                    isHandleAvailable == true &&
                    !isCheckingAvailability &&
                    !isSaving

            Button(
                onClick = {
                    isSaving = true
                    keyboardController?.hide()
                    scope.launch {
                        // Offline Firestore writes wait for server ack forever;
                        // time out the UI wait (write still syncs later).
                        val result = try {
                            withTimeoutOrNull(15_000) {
                                userRepository.saveProfile(
                                    fullName = fullName.trim(),
                                    userId = rawUserId,
                                    bio = bio,
                                    profileImage = selectedAvatar
                                )
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure(e)
                        }
                        isSaving = false
                        when {
                            result == null -> snackbarHostState.showSnackbar(
                                "Net slow hai. Save queue me hai, net aate hi ho jayega. Dobara try karo."
                            )
                            result.isSuccess -> onProfileSetupComplete()
                            else -> {
                                snackbarHostState.showSnackbar(
                                    "Profile save nahi hua. Net check karke dobara try karo."
                                )
                            }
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
                    .heightIn(min = 52.dp)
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

            Spacer(modifier = Modifier.height(14.dp))

            // Escape hatch: wrong Google account / stuck setup must not trap.
            TextButton(onClick = onLogout, enabled = !isSaving) {
                Text("Doosra account use karo (Logout)")
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}

/**
 * Tri-state handle check: true = available, false = taken by someone else,
 * null = check failed (network/permission). UserRepository.isHandleAvailable
 * returns false on error too, which wrongly showed "already taken"
 * (audit r2-1 #33), so the usernames doc is read directly here.
 */
internal suspend fun checkHandleAvailability(
    context: android.content.Context,
    cleanHandle: String,
    currentUid: String?
): Boolean? = try {
    val db = com.google.firebase.firestore.FirebaseFirestore.getInstance(
        context.applicationContext.getString(R.string.firestore_database_id)
    )
    val doc = db.collection("usernames").document(cleanHandle).get().await()
    if (!doc.exists()) true else doc.getString("uid") == currentUid
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}
