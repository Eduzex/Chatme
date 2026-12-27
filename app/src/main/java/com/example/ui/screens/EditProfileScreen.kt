package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.runtime.saveable.rememberSaveable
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
    // Back is blocked while saving so completion cannot navigate twice (#39).
    var isSavingState by remember { mutableStateOf(false) }
    BackHandler(enabled = !isSavingState) { onBack() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    // Saveable + keyed by account: process death keeps edits, switching
    // accounts can never save the old identity onto the new one (#36, #37).
    var fullName by rememberSaveable(currentUser.uid) { mutableStateOf(currentUser.fullName) }
    var rawUserId by rememberSaveable(currentUser.uid) { mutableStateOf(currentUser.userId) }
    var bio by rememberSaveable(currentUser.uid) { mutableStateOf(currentUser.bio) }
    var selectedAvatar by rememberSaveable(currentUser.uid) {
        mutableStateOf(currentUser.profileImage.ifBlank { PRESET_AVATARS.first() })
    }
    // If the profile changes elsewhere and the user has not edited yet,
    // refresh the fields instead of silently overwriting on save (#37).
    var lastSeed by remember(currentUser.uid) {
        mutableStateOf(
            listOf(
                currentUser.fullName, currentUser.userId,
                currentUser.bio, currentUser.profileImage
            )
        )
    }
    LaunchedEffect(
        currentUser.fullName, currentUser.userId,
        currentUser.bio, currentUser.profileImage
    ) {
        val newSeed = listOf(
            currentUser.fullName, currentUser.userId,
            currentUser.bio, currentUser.profileImage
        )
        val untouched = listOf(fullName, rawUserId, bio, selectedAvatar) ==
            listOf(
                lastSeed[0], lastSeed[1], lastSeed[2],
                lastSeed[3].ifBlank { PRESET_AVATARS.first() }
            )
        if (untouched && newSeed != lastSeed) {
            fullName = currentUser.fullName
            rawUserId = currentUser.userId
            bio = currentUser.bio
            selectedAvatar = currentUser.profileImage.ifBlank { PRESET_AVATARS.first() }
        }
        lastSeed = newSeed
    }

    var isCheckingAvailability by remember { mutableStateOf(false) }
    var isHandleAvailable by remember { mutableStateOf<Boolean?>(true) }
    var handleValidationError by remember { mutableStateOf<String?>(null) }
    var handleCheckFailed by remember { mutableStateOf(false) }
    var checkRetryTick by remember { mutableStateOf(0) }
    var isSaving by remember { mutableStateOf(false) }
    LaunchedEffect(isSaving) { isSavingState = isSaving }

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
            checkHandleAvailability(context, cleanHandle, currentUser.uid)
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
                    IconButton(onClick = onBack, enabled = !isSaving) {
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
                    .imePadding()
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
                    onValueChange = { fullName = it.take(50) },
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
                    onValueChange = { rawUserId = it.removePrefix("@").take(31) },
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
                    onValueChange = { bio = it.take(150) },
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
                                else -> {
                                    // v1.8: failure must reach the
                                    // Settings error log (code only).
                                    result.exceptionOrNull()?.let { e ->
                                        com.example.data.util
                                            .handleFirestoreError(
                                                e,
                                                com.example.data.util
                                                    .OperationType.UPDATE,
                                                "users"
                                            )
                                    }
                                    snackbarHostState.showSnackbar(
                                        "Profile save nahi hua. Net check karke dobara try karo."
                                    )
                                }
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
                        .heightIn(min = 52.dp)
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
