package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.User
import com.example.data.repository.UserRepository
import com.example.ui.components.AvatarSelector
import com.example.ui.components.PRESET_AVATARS
import com.example.ui.components.UserAvatar
import com.example.ui.theme.OnlineGreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditProfileScreen(
    currentUser: User,
    userRepository: UserRepository,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var fullName by remember { mutableStateOf(currentUser.fullName) }
    var rawUserId by remember { mutableStateOf(currentUser.userId) }
    var bio by remember { mutableStateOf(currentUser.bio) }
    var selectedAvatar by remember { mutableStateOf(currentUser.profileImage.ifBlank { PRESET_AVATARS.first() }) }

    var isCheckingAvailability by remember { mutableStateOf(false) }
    var isHandleAvailable by remember { mutableStateOf<Boolean?>(true) }
    var handleValidationError by remember { mutableStateOf<String?>(null) }
    var handleCheckFailed by remember { mutableStateOf(false) }
    var checkRetryTick by remember { mutableStateOf(0) }
    var isSaving by remember { mutableStateOf(false) }

    // Check availability only if handle changed. Stale "available" is
    // cleared on every text change and the spinner always resets; a failed
    // check is not reported as "taken".
    LaunchedEffect(rawUserId, checkRetryTick) {
        val cleanHandle = rawUserId.trim().removePrefix("@").lowercase()
        handleCheckFailed = false
        if (cleanHandle == currentUser.userId.lowercase()) {
            isCheckingAvailability = false
            isHandleAvailable = true
            handleValidationError = null
            return@LaunchedEffect
        }
        isHandleAvailable = null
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
        delay(400)
        val available = withTimeoutOrNull(10_000) {
            runCatching { userRepository.isHandleAvailable(cleanHandle) }.getOrNull()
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

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text("Edit Profile", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                )
            )
        },
        modifier = Modifier.testTag("edit_profile_screen")
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                UserAvatar(
                    imageUrl = selectedAvatar,
                    name = fullName.ifBlank { "User" },
                    size = 90.dp
                )

                Spacer(modifier = Modifier.height(20.dp))

                AvatarSelector(
                    selectedAvatar = selectedAvatar,
                    onAvatarSelected = { selectedAvatar = it }
                )

                Spacer(modifier = Modifier.height(24.dp))

                OutlinedTextField(
                    value = fullName,
                    onValueChange = { if (it.length <= 50) fullName = it },
                    label = { Text("Full Name") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("edit_name_input")
                )

                Spacer(modifier = Modifier.height(16.dp))

                OutlinedTextField(
                    value = rawUserId,
                    onValueChange = { rawUserId = it.trim().removePrefix("@").lowercase() },
                    label = { Text("Unique User ID") },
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
                            Text(validationError, color = MaterialTheme.colorScheme.error)
                        }
                    },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().testTag("edit_userid_input")
                )

                Spacer(modifier = Modifier.height(14.dp))

                OutlinedTextField(
                    value = bio,
                    onValueChange = { if (it.length <= 150) bio = it },
                    label = { Text("Bio") },
                    maxLines = 3,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().testTag("edit_bio_input")
                )

                Spacer(modifier = Modifier.height(32.dp))

                if (handleCheckFailed) {
                    TextButton(onClick = { checkRetryTick++ }) {
                        Text("User ID dobara check karo")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                val canSave = fullName.isNotBlank() &&
                    isHandleAvailable == true &&
                    !isCheckingAvailability &&
                    !isSaving

                Button(
                    onClick = {
                        isSaving = true
                        scope.launch {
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
                                    "Net slow hai. Save queue me hai, net aate hi ho jayega."
                                )
                                result.isSuccess -> onBack()
                                else -> snackbarHostState.showSnackbar(
                                    result.exceptionOrNull()?.localizedMessage
                                        ?: "Failed to update profile"
                                )
                            }
                        }
                    },
                    enabled = canSave,
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("save_profile_button")
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.5.dp
                        )
                    } else {
                        Text("Save Changes", style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp))
                    }
                }
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }
}
