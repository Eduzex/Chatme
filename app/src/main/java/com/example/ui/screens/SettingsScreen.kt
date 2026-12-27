package com.example.ui.screens

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.credentials.CredentialManager
import com.example.data.model.User
import com.example.data.repository.UserRepository
import com.example.ui.theme.AppThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    currentUser: User,
    currentThemeMode: AppThemeMode,
    onThemeModeChanged: (AppThemeMode) -> Unit,
    userRepository: UserRepository,
    onLogout: () -> Unit,
    onBack: () -> Unit,
    onAppearanceChanged: () -> Unit = {}
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember { CredentialManager.create(context) }

    var showLogoutDialog by remember { mutableStateOf(false) }
    // Bumped when the privacy toggles below change so the Batch C section
    // (which shows the same hide-seen/hide-last-seen prefs) re-reads them
    // instead of showing a stale duplicate value.
    var privacyTick by remember { mutableIntStateOf(0) }

    // Real Batch C prefs, not dead local state:
    //  Share Online Presence  = !hideLastSeen
    //  Read Receipts          = !hideSeen
    var isOnlineStatusVisible by remember {
        mutableStateOf(
            !(currentUser.hideLastSeen ||
                com.example.data.util.BatchCPrefs.hideLastSeen(context))
        )
    }
    var isReadReceiptsEnabled by remember {
        mutableStateOf(
            !(currentUser.hideSeen ||
                com.example.data.util.BatchCPrefs.hideSeen(context))
        )
    }
    // Notifications pref: chatme_batchc_prefs / "notifications_enabled".
    // ChatNotificationManager + FCM service must check this key before
    // posting; here we also stop/start the listener immediately.
    val notifPrefs = remember {
        context.getSharedPreferences("chatme_batchc_prefs", Context.MODE_PRIVATE)
    }
    var isNotificationsEnabled by remember {
        val hasPermission = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        mutableStateOf(hasPermission && notifPrefs.getBoolean("notifications_enabled", true))
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        isNotificationsEnabled = enabled
        notifPrefs.edit().putBoolean("notifications_enabled", enabled).apply()
        if (enabled) {
            if (currentUser.uid.isNotBlank()) {
                com.example.data.util.ChatNotificationManager
                    .startListening(context, currentUser.uid)
            }
        } else {
            com.example.data.util.ChatNotificationManager.stopListening()
        }
    }

    val notificationLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        setNotificationsEnabled(granted)
        if (!granted) {
            android.widget.Toast.makeText(
                context,
                "Notification permission nahi mili, phone settings se on karo",
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }

    // Sequence guard: only the latest privacy change may apply its
    // result/revert, so a slow failure cannot undo a newer toggle.
    var privacySeq by remember { mutableIntStateOf(0) }
    var privacySaving by remember { mutableStateOf(false) }

    fun applyPrivacy(hideLastSeen: Boolean, hideSeen: Boolean) {
        // Previous values, for reverting toggles + local prefs when
        // the server write fails (previously the toggle stayed
        // flipped until the profile collector silently flipped it).
        // Toggle states are the pre-change truth here: callers pass
        // desired values and this function flips the toggles itself.
        val prevHideLastSeen = !isOnlineStatusVisible
        val prevHideSeen = !isReadReceiptsEnabled
        val seq = ++privacySeq
        privacySaving = true
        isOnlineStatusVisible = !hideLastSeen
        isReadReceiptsEnabled = !hideSeen
        com.example.data.util.BatchCPrefs.setHideLastSeen(context, hideLastSeen)
        com.example.data.util.BatchCPrefs.setHideSeen(context, hideSeen)
        privacyTick++
        scope.launch {
            val res = try {
                userRepository.updatePrivacy(hideLastSeen, hideSeen)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            if (seq != privacySeq) return@launch
            privacySaving = false
            if (res.isFailure) {
                // Revert everything to the pre-toggle state.
                com.example.data.util.BatchCPrefs
                    .setHideLastSeen(context, prevHideLastSeen)
                com.example.data.util.BatchCPrefs
                    .setHideSeen(context, prevHideSeen)
                isOnlineStatusVisible = !prevHideLastSeen
                isReadReceiptsEnabled = !prevHideSeen
                privacyTick++
                android.widget.Toast.makeText(
                    context,
                    "Privacy save nahi hua, net check karo",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            } else {
                // Presence follows only a SAVED setting (previously it
                // ran even when the save failed). MainActivity
                // re-publishing on resume respects hideLastSeen too.
                userRepository.updatePresence(!hideLastSeen)
            }
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text("Settings", fontWeight = FontWeight.Bold) },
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
        modifier = Modifier.testTag("settings_screen")
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
        ) {
            // No theme picker: ChatMe is Cream Honey light only, so a
            // System/Light/Dark choice that changes nothing would lie.

            // Error / crash log (share/copy/clear)
            Text(
                text = "DIAGNOSTICS",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                ),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            com.example.ui.components.ErrorLogSection()

            Spacer(modifier = Modifier.height(24.dp))


            // Privacy Section
            Text(
                text = "PRIVACY & VISIBILITY",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                ),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(bottom = 8.dp)
            )

            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Visibility,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Column {
                                Text(
                                    text = "Share Online Presence",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                                )
                                Text(
                                    text = "Let friends see when you're active",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = isOnlineStatusVisible,
                            enabled = !privacySaving,
                            onCheckedChange = {
                                applyPrivacy(
                                    hideLastSeen = !it,
                                    hideSeen = !isReadReceiptsEnabled
                                )
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                checkedTrackColor = MaterialTheme.colorScheme.primary
                            )
                        )
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Column {
                                Text(
                                    text = "Read Receipts",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                                )
                                Text(
                                    text = "Display seen status ticks on messages",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = isReadReceiptsEnabled,
                            enabled = !privacySaving,
                            onCheckedChange = {
                                applyPrivacy(
                                    hideLastSeen = !isOnlineStatusVisible,
                                    hideSeen = !it
                                )
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                checkedTrackColor = MaterialTheme.colorScheme.primary
                            )
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            // Notifications Section
            Text(
                text = "NOTIFICATIONS",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                ),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(bottom = 8.dp)
            )

            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Notifications,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column {
                            Text(
                                text = "Push Notifications",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Text(
                                text = "Firebase push alerts for messages & requests",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Switch(
                        checked = isNotificationsEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled) {
                                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                                    val hasPermission = androidx.core.content.ContextCompat.checkSelfPermission(
                                        context,
                                        android.Manifest.permission.POST_NOTIFICATIONS
                                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                                    if (!hasPermission) {
                                        notificationLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        setNotificationsEnabled(true)
                                    }
                                } else {
                                    setNotificationsEnabled(true)
                                }
                            } else {
                                setNotificationsEnabled(false)
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                            checkedTrackColor = MaterialTheme.colorScheme.primary
                        )
                    )
                }
            }

            key(privacyTick) {
                com.example.ui.components.BatchCSettingsSection(
                    currentUser = currentUser,
                    userRepository = userRepository,
                    onAppearanceChanged = onAppearanceChanged
                )
            }

            Spacer(modifier = Modifier.height(24.dp))

            // Account & Logout
            Text(
                text = "ACCOUNT",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                ),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(bottom = 8.dp)
            )

            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Text(
                        text = "Signed in as",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = currentUser.email.ifBlank { "@${currentUser.userId}" },
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Spacer(modifier = Modifier.height(18.dp))

                    Button(
                        onClick = { showLogoutDialog = true },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("logout_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Logout,
                            contentDescription = "Logout",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Log Out of ChatMe Pro")
                    }
                }
            }

            Spacer(modifier = Modifier.height(28.dp))

            // App Version Info
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "ChatMe Pro v" + com.example.BuildConfig.VERSION_NAME,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Real-time communication powered by Firebase",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                )
            }
        }

        // Logout Confirmation Dialog
        if (showLogoutDialog) {
            AlertDialog(
                onDismissRequest = { showLogoutDialog = false },
                title = { Text("Log Out") },
                text = { Text("Are you sure you want to log out of ChatMe Pro?") },
                confirmButton = {
                    Button(
                        onClick = {
                            showLogoutDialog = false
                            scope.launch {
                                try {
                                    userRepository.updatePresence(false)
                                    userRepository.clearFcmToken()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    // Logout must proceed even if cleanup fails.
                                }
                                com.example.data.util.ChatNotificationManager.stopListening()
                                // Next account must not inherit PIN/locks/privacy.
                                com.example.data.util.BatchCPrefs.clearOnLogout(context)
                                performSignOut(
                                    context = context,
                                    credentialManager = credentialManager,
                                    scope = scope,
                                    onSignedOut = onLogout
                                )
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error
                        )
                    ) {
                        Text("Log Out")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showLogoutDialog = false }) {
                        Text("Cancel")
                    }
                }
            )
        }
    }
}
