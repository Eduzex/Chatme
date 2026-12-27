package com.example

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.model.User
import com.example.data.repository.ChatRepository
import com.example.data.repository.FriendRepository
import com.example.data.repository.GroupRepository
import com.example.data.repository.UserRepository
import com.example.data.util.ChatNotificationManager
import com.example.ui.components.GlassBackground
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.ChatConversationScreen
import com.example.ui.screens.CreateGroupScreen
import com.example.ui.screens.EditProfileScreen
import com.example.ui.screens.GroupChatScreen
import com.example.ui.screens.GroupInfoScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.ProfileSetupScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SplashScreen
import com.example.ui.screens.isOnlineNow
import com.example.ui.screens.performSignOut
import com.example.ui.theme.AppThemeMode
import com.example.ui.theme.LinkUpMessengerTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

sealed class AppDestination {
    object Splash : AppDestination()
    object Auth : AppDestination()
    object ProfileSetup : AppDestination()
    object ProfileLoadError : AppDestination()
    object Home : AppDestination()
    data class ChatDetail(
        val chatId: String,
        val partnerUid: String,
        val partnerName: String,
        val partnerAvatar: String
    ) : AppDestination()
    object CreateGroup : AppDestination()
    data class GroupChatDetail(
        val groupId: String,
        val groupName: String,
        val groupImage: String
    ) : AppDestination()
    data class GroupInfoDetail(
        val groupId: String
    ) : AppDestination()
    object EditProfile : AppDestination()
    object Settings : AppDestination()
}

/** Saveable encoding so rotation/process-death keeps the open chat. */
private fun encodeDestination(dest: AppDestination): String = when (dest) {
    is AppDestination.Splash -> "splash"
    is AppDestination.Auth -> "auth"
    is AppDestination.ProfileSetup -> "setup"
    is AppDestination.ProfileLoadError -> "profileError"
    is AppDestination.Home -> "home"
    is AppDestination.CreateGroup -> "createGroup"
    is AppDestination.EditProfile -> "editProfile"
    is AppDestination.Settings -> "settings"
    is AppDestination.ChatDetail -> listOf(
        "chat", dest.chatId, dest.partnerUid, dest.partnerName, dest.partnerAvatar
    ).joinToString("|") { Uri.encode(it) }
    is AppDestination.GroupChatDetail -> listOf(
        "group", dest.groupId, dest.groupName, dest.groupImage
    ).joinToString("|") { Uri.encode(it) }
    is AppDestination.GroupInfoDetail -> listOf(
        "groupInfo", dest.groupId
    ).joinToString("|") { Uri.encode(it) }
}

private fun decodeDestination(encoded: String): AppDestination = try {
    val parts = encoded.split("|").map { Uri.decode(it) }
    when (parts.firstOrNull()) {
        "auth" -> AppDestination.Auth
        "setup" -> AppDestination.ProfileSetup
        "profileError" -> AppDestination.ProfileLoadError
        "home" -> AppDestination.Home
        "createGroup" -> AppDestination.CreateGroup
        "editProfile" -> AppDestination.EditProfile
        "settings" -> AppDestination.Settings
        "chat" -> if (parts.size >= 3 && parts[1].isNotBlank() && parts[2].isNotBlank()) {
            AppDestination.ChatDetail(
                parts[1], parts[2],
                parts.getOrElse(3) { "Friend" }, parts.getOrElse(4) { "" }
            )
        } else AppDestination.Home
        "group" -> if (parts.size >= 2 && parts[1].isNotBlank()) {
            AppDestination.GroupChatDetail(
                parts[1], parts.getOrElse(2) { "Group" }, parts.getOrElse(3) { "" }
            )
        } else AppDestination.Home
        "groupInfo" -> if (parts.size >= 2 && parts[1].isNotBlank()) {
            AppDestination.GroupInfoDetail(parts[1])
        } else AppDestination.Home
        else -> AppDestination.Splash
    }
} catch (e: Exception) {
    AppDestination.Splash
}

private fun destinationKey(dest: AppDestination): String = when (dest) {
    is AppDestination.ChatDetail -> "chat_${dest.chatId}"
    is AppDestination.GroupChatDetail -> "group_${dest.groupId}"
    is AppDestination.GroupInfoDetail -> "groupInfo_${dest.groupId}"
    else -> dest::class.simpleName ?: "dest"
}

class MainActivity : androidx.fragment.app.FragmentActivity() {

    private lateinit var userRepository: UserRepository
    private var externalDestination by mutableStateOf<AppDestination?>(null)
    private var externalHomeTab by mutableStateOf<String?>(null)
    private var externalSearchHandle by mutableStateOf<String?>(null)
    private var externalGroupCode by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Animated GIF support for Coil (Batch B GIF messages/status).
        // Storage Worker media needs the Firebase ID token header; the vault
        // key/address never reaches the app. applicationContext: the global
        // Coil loader must not leak this Activity across rotations.
        coil.Coil.setImageLoader(
            coil.ImageLoader.Builder(applicationContext)
                .components { add(coil.decode.GifDecoder.Factory()) }
                .okHttpClient {
                    okhttp3.OkHttpClient.Builder()
                        .addInterceptor { chain ->
                            val req = chain.request()
                            if (com.example.data.util.ChatMeCloudClient.isStorageUrl(req.url.toString())) {
                                val token = com.example.data.util.ChatMeCloudClient.getFirebaseTokenBlocking()
                                if (token != null) {
                                    return@addInterceptor chain.proceed(
                                        req.newBuilder()
                                            .header("Authorization", "Bearer $token")
                                            .build()
                                    )
                                }
                            }
                            chain.proceed(req)
                        }
                        .build()
                }
                .build()
        )
        userRepository = UserRepository(this)
        ChatNotificationManager.init(this)

        // Notification permission is asked once, after login, from Compose.
        parseExternalIntent(intent)

        setContent {
            val sharedPreferences = remember {
                getSharedPreferences("linkup_prefs", Context.MODE_PRIVATE)
            }
            var themeMode by remember {
                val saved = sharedPreferences.getString("theme_mode", AppThemeMode.SYSTEM.name)
                // A stale/corrupt pref must never crash every launch.
                mutableStateOf(
                    runCatching { AppThemeMode.valueOf(saved ?: "") }
                        .getOrDefault(AppThemeMode.SYSTEM)
                )
            }

            var appearanceTick by remember { mutableIntStateOf(0) }
            val wallpaper = remember(appearanceTick) {
                com.example.data.util.BatchCPrefs.wallpaper(this@MainActivity)
            }
            val appFontScale = remember(appearanceTick) {
                com.example.data.util.BatchCPrefs.fontScale(this@MainActivity)
                    .takeIf { it.isFinite() }?.coerceIn(0.8f, 1.5f) ?: 1.0f
            }
            LinkUpMessengerTheme(themeMode = themeMode) {
                val systemDensity = androidx.compose.ui.platform.LocalDensity.current
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalDensity provides
                        androidx.compose.ui.unit.Density(
                            density = systemDensity.density,
                            // Respect the system accessibility font size:
                            // app scale multiplies it instead of replacing it.
                            fontScale = systemDensity.fontScale * appFontScale
                        )
                ) {
                    GlassBackground(
                        modifier = Modifier.safeDrawingPadding(),
                        wallpaper = wallpaper
                    ) {
                        LinkUpMessengerApp(
                            userRepository = userRepository,
                            currentThemeMode = themeMode,
                            externalDestination = externalDestination,
                            externalHomeTab = externalHomeTab,
                            externalSearchHandle = externalSearchHandle,
                            externalGroupCode = externalGroupCode,
                            onConsumedExternalDestination = {
                                externalDestination = null
                                externalHomeTab = null
                                externalSearchHandle = null
                                externalGroupCode = null
                            },
                            onThemeModeChanged = { newMode ->
                                themeMode = newMode
                                sharedPreferences.edit()
                                    .putString("theme_mode", newMode.name).apply()
                            },
                            onAppearanceChanged = { appearanceTick++ }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        parseExternalIntent(intent)
    }

    private fun parseExternalIntent(intent: android.content.Intent?) {
        if (intent == null) return
        // chatme://user/<handle> and chatme://group/<code> deep links.
        val data = intent.data
        if (data != null && data.scheme == "chatme") {
            when (data.host) {
                "user" -> {
                    val handle = data.pathSegments.firstOrNull()
                        ?.trim()?.removePrefix("@")?.lowercase().orEmpty()
                    if (handle.matches(Regex("^[a-z0-9_]{3,30}$"))) {
                        externalSearchHandle = handle
                        externalHomeTab = "SEARCH"
                        externalDestination = AppDestination.Home
                    }
                    return
                }
                "group" -> {
                    val code = data.pathSegments.firstOrNull()?.trim().orEmpty()
                    if (code.isNotBlank()) {
                        externalGroupCode = code
                        externalDestination = AppDestination.Home
                    }
                    return
                }
            }
        }
        val type = intent.getStringExtra("type")
        val chatId = intent.getStringExtra("chatId")
        val groupId = intent.getStringExtra("groupId")
        val senderId = intent.getStringExtra("senderId")
        val senderName = intent.getStringExtra("senderName") ?: "Friend"
        val senderImage = intent.getStringExtra("senderImage") ?: ""
        val groupName = intent.getStringExtra("groupName") ?: "Group"
        val groupImage = intent.getStringExtra("groupImage") ?: ""

        externalDestination = when {
            // Never open a chat with a blank partner/chat id.
            !chatId.isNullOrBlank() && !senderId.isNullOrBlank() ->
                AppDestination.ChatDetail(chatId, senderId, senderName, senderImage)
            !groupId.isNullOrBlank() ->
                AppDestination.GroupChatDetail(groupId, groupName, groupImage)
            type == "friend_request" -> {
                externalHomeTab = "FRIENDS"
                AppDestination.Home
            }
            else -> null
        }
    }
}

@Composable
fun LinkUpMessengerApp(
    userRepository: UserRepository,
    currentThemeMode: AppThemeMode,
    externalDestination: AppDestination? = null,
    externalHomeTab: String? = null,
    externalSearchHandle: String? = null,
    externalGroupCode: String? = null,
    onConsumedExternalDestination: () -> Unit,
    onThemeModeChanged: (AppThemeMode) -> Unit,
    onAppearanceChanged: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val friendRepository = remember { FriendRepository(context) }
    val chatRepository = remember { ChatRepository(context) }
    val groupRepository = remember { GroupRepository(context) }

    var currentAuthUser by remember { mutableStateOf(Firebase.auth.currentUser) }
    var userProfile by remember { mutableStateOf<User?>(null) }
    var isCheckingProfile by remember { mutableStateOf(false) }
    var profileError by remember { mutableStateOf<String?>(null) }
    var resolvingProfile by remember { mutableStateOf(false) }

    // Destination survives rotation/process-death (open chat stays open).
    var destinationEncoded by rememberSaveable { mutableStateOf("splash") }
    var destination by remember { mutableStateOf(decodeDestination(destinationEncoded)) }
    LaunchedEffect(destination) {
        destinationEncoded = encodeDestination(destination)
    }
    // Group chat under GroupInfo, so Back returns to the group.
    var lastGroupChatEncoded by rememberSaveable { mutableStateOf("") }

    var homeTabRequest by remember { mutableStateOf<String?>(null) }
    var homeTabTick by rememberSaveable { mutableIntStateOf(0) }
    var searchHandleRequest by remember { mutableStateOf<String?>(null) }
    var searchHandleTick by rememberSaveable { mutableIntStateOf(0) }

    // External destinations are queued until splash + auth + profile have
    // resolved, so a notification tap is never overwritten or lost.
    var pendingExternal by remember { mutableStateOf<AppDestination?>(null) }
    var pendingExternalTab by remember { mutableStateOf<String?>(null) }
    var pendingSearchHandle by remember { mutableStateOf<String?>(null) }
    var pendingGroupCode by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(externalDestination, externalHomeTab, externalSearchHandle, externalGroupCode) {
        if (externalDestination != null || externalSearchHandle != null ||
            externalGroupCode != null
        ) {
            pendingExternal = externalDestination ?: AppDestination.Home
            pendingExternalTab = externalHomeTab
            pendingSearchHandle = externalSearchHandle
            pendingGroupCode = externalGroupCode
            onConsumedExternalDestination()
        }
    }
    LaunchedEffect(pendingExternal, userProfile, destination, currentAuthUser) {
        val target = pendingExternal ?: return@LaunchedEffect
        val profile = userProfile
        val ready = currentAuthUser != null && profile != null &&
            profile.userId.isNotBlank() && destination != AppDestination.Splash &&
            destination != AppDestination.Auth &&
            destination != AppDestination.ProfileSetup &&
            destination != AppDestination.ProfileLoadError
        if (ready) {
            val tab = pendingExternalTab
            val handle = pendingSearchHandle
            val code = pendingGroupCode
            pendingExternal = null
            pendingExternalTab = null
            pendingSearchHandle = null
            pendingGroupCode = null
            if (tab != null) {
                homeTabRequest = tab
                homeTabTick++
            }
            if (handle != null) {
                searchHandleRequest = handle
                searchHandleTick++
            }
            if (code != null) {
                scope.launch {
                    val res = try {
                        groupRepository.joinGroupByInvite(code)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                    android.widget.Toast.makeText(
                        context,
                        if (res.isSuccess) {
                            if (res.getOrNull() == "pending")
                                "Join request bhej di, admin approve karega"
                            else "Group join ho gaya ✅"
                        } else {
                            res.exceptionOrNull()?.message ?: "Group join nahi hua"
                        },
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
            destination = target
        }
    }

    fun publishSessionArtifacts() {
        scope.launch {
            try {
                userRepository.publishPublicKey()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Best-effort; profile creation re-publishes.
            }
        }
        com.google.firebase.messaging.FirebaseMessaging.getInstance().token
            .addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    scope.launch {
                        try {
                            userRepository.updateFcmToken(task.result)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Re-published after profile creation / next login.
                        }
                    }
                }
            }
    }

    fun signOutToAuth() {
        userProfile = null
        profileError = null
        performSignOut(
            context = context,
            credentialManager = CredentialManager.create(context),
            scope = scope,
            onSignedOut = { destination = AppDestination.Auth }
        )
    }

    // Distinguish loading / confirmed-missing / error. Only a confirmed
    // missing profile (online, lookup completed) routes to ProfileSetup;
    // offline/timeout goes to a retry screen, never onboarding.
    fun resolveProfile(uid: String) {
        if (resolvingProfile) return
        resolvingProfile = true
        isCheckingProfile = true
        scope.launch {
            try {
                val lookup = withTimeoutOrNull(12_000) {
                    runCatching { userRepository.getUserOnce(uid) }
                }
                val dest = destination
                val inChat = dest is AppDestination.ChatDetail ||
                    dest is AppDestination.GroupChatDetail
                when {
                    lookup == null || lookup.isFailure -> {
                        profileError =
                            "Profile load nahi hua. Net check karke dobara try karo."
                        if (!inChat && dest != AppDestination.Home) {
                            destination = AppDestination.ProfileLoadError
                        }
                    }
                    else -> {
                        val profile = lookup.getOrNull()
                        when {
                            profile != null && profile.userId.isNotBlank() -> {
                                userProfile = profile
                                profileError = null
                                if (dest == AppDestination.Splash ||
                                    dest == AppDestination.Auth ||
                                    dest == AppDestination.ProfileSetup ||
                                    dest == AppDestination.ProfileLoadError
                                ) {
                                    destination = AppDestination.Home
                                }
                            }
                            profile != null -> {
                                userProfile = profile
                                if (!inChat) destination = AppDestination.ProfileSetup
                            }
                            !isOnlineNow(context) -> {
                                profileError =
                                    "Net nahi hai. Connection check karke dobara try karo."
                                if (!inChat && dest != AppDestination.Home) {
                                    destination = AppDestination.ProfileLoadError
                                }
                            }
                            else -> {
                                // Confirmed: signed in, online, no profile doc.
                                if (!inChat) destination = AppDestination.ProfileSetup
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                profileError = "Profile load nahi hua. Dobara try karo."
                val dest = destination
                if (dest == AppDestination.Splash || dest == AppDestination.Auth) {
                    destination = AppDestination.ProfileLoadError
                }
            } finally {
                resolvingProfile = false
                isCheckingProfile = false
            }
        }
    }

    // Notification permission: once, after login, denial remembered.
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* result reflected in Settings; never re-ask automatically */ }
    LaunchedEffect(currentAuthUser?.uid) {
        val uid = currentAuthUser?.uid ?: return@LaunchedEffect
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val prefs = context.getSharedPreferences("linkup_prefs", Context.MODE_PRIVATE)
            val granted = ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted && !prefs.getBoolean("notif_perm_asked", false)) {
                prefs.edit().putBoolean("notif_perm_asked", true).apply()
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    // Active conversation for notification suppression (phone destinations;
    // ExpandedHome reports its detail pane itself).
    LaunchedEffect(destination) {
        when (val dest = destination) {
            is AppDestination.ChatDetail -> ChatNotificationManager
                .setActiveConversation(dest.chatId, null, context)
            is AppDestination.GroupChatDetail -> ChatNotificationManager
                .setActiveConversation(null, dest.groupId, context)
            is AppDestination.GroupInfoDetail -> ChatNotificationManager
                .setActiveConversation(null, dest.groupId, context)
            is AppDestination.Home -> {
                // ExpandedHome owns the detail pane; don't clear it here.
            }
            else -> ChatNotificationManager
                .setActiveConversation(null, null, context)
        }
    }

    DisposableEffect(currentAuthUser?.uid) {
        val uid = currentAuthUser?.uid
        val notifEnabled = context
            .getSharedPreferences("chatme_batchc_prefs", Context.MODE_PRIVATE)
            .getBoolean("notifications_enabled", true)
        if (uid != null && notifEnabled) {
            ChatNotificationManager.startListening(context, uid)
        }
        onDispose {
            ChatNotificationManager.stopListening()
        }
    }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            val user = auth.currentUser
            currentAuthUser = user
            if (user != null) publishSessionArtifacts()
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose {
            Firebase.auth.removeAuthStateListener(listener)
        }
    }

    // Presence: single writer, offline debounced so pickers/sheets that
    // briefly pause the Activity don't flap online/offline.
    val lifecycleOwner = LocalLifecycleOwner.current
    var presenceJob by remember { mutableStateOf<Job?>(null) }
    var lockEpoch by remember { mutableIntStateOf(0) }
    var backgroundedAt by remember { mutableLongStateOf(0L) }
    DisposableEffect(lifecycleOwner, currentAuthUser?.uid) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    presenceJob?.cancel()
                    if (currentAuthUser != null) {
                        presenceJob = scope.launch {
                            try {
                                userRepository.updatePresence(true)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                // Presence is best-effort.
                            }
                        }
                    }
                }
                Lifecycle.Event.ON_PAUSE -> {
                    if (currentAuthUser != null) {
                        presenceJob?.cancel()
                        presenceJob = scope.launch {
                            delay(4_000)
                            try {
                                userRepository.updatePresence(false)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                // Presence is best-effort.
                            }
                        }
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    backgroundedAt = System.currentTimeMillis()
                }
                Lifecycle.Event.ON_START -> {
                    // Re-lock after a minute in the background: recreating
                    // the gate resets its unlocked state.
                    if (backgroundedAt > 0 &&
                        System.currentTimeMillis() - backgroundedAt > 60_000
                    ) {
                        lockEpoch++
                    }
                    backgroundedAt = 0L
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Observe profile. A null/error emission NEVER kicks the user out of
    // Home/Chat/etc. into onboarding; the last known profile is kept.
    LaunchedEffect(currentAuthUser?.uid) {
        val uid = currentAuthUser?.uid
        if (uid == null) {
            userProfile = null
            profileError = null
            if (destination != AppDestination.Splash) {
                destination = AppDestination.Auth
            }
            return@LaunchedEffect
        }
        isCheckingProfile = true
        try {
            userRepository.observeUser(uid).collectLatest { profile ->
                isCheckingProfile = false
                when {
                    profile != null && profile.userId.isNotBlank() -> {
                        userProfile = profile
                        profileError = null
                        // Sync server privacy flags into local prefs so
                        // enforcement matches on a fresh/reinstalled device.
                        com.example.data.util.BatchCPrefs
                            .setHideSeen(context, profile.hideSeen)
                        com.example.data.util.BatchCPrefs
                            .setHideLastSeen(context, profile.hideLastSeen)
                        if (destination == AppDestination.Auth ||
                            destination == AppDestination.ProfileSetup ||
                            destination == AppDestination.ProfileLoadError
                        ) {
                            destination = AppDestination.Home
                        }
                    }
                    profile != null -> {
                        // Incomplete profile (no handle yet).
                        userProfile = profile
                        if (destination == AppDestination.Auth ||
                            destination == AppDestination.ProfileLoadError
                        ) {
                            destination = AppDestination.ProfileSetup
                        }
                    }
                    else -> {
                        // Missing doc OR parse/error: only resolve from
                        // Auth; Splash/Home/chat handle it themselves and
                        // a known profile is never discarded.
                        if (userProfile == null &&
                            destination == AppDestination.Auth
                        ) {
                            resolveProfile(uid)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            isCheckingProfile = false
            profileError = "Profile load nahi hua. Net check karke dobara try karo."
            if (destination == AppDestination.Splash ||
                destination == AppDestination.Auth
            ) {
                destination = AppDestination.ProfileLoadError
            }
        }
    }

    // Restored detail screens with no profile yet: resolve instead of
    // spinning forever or writing navigation state during composition.
    LaunchedEffect(destination, userProfile, currentAuthUser?.uid) {
        val dest = destination
        val needsProfile = dest == AppDestination.CreateGroup ||
            dest == AppDestination.EditProfile ||
            dest == AppDestination.Settings ||
            dest is AppDestination.GroupInfoDetail ||
            dest is AppDestination.GroupChatDetail
        val uid = currentAuthUser?.uid
        if (needsProfile && userProfile == null && uid != null) {
            delay(2_500)
            if (userProfile == null) resolveProfile(uid)
        }
        if (dest is AppDestination.ChatDetail && dest.partnerUid.isBlank()) {
            destination = AppDestination.Home
        }
    }

    // Home loading timeout -> retry/logout instead of an endless spinner.
    var homeLoadTimedOut by remember { mutableStateOf(false) }
    LaunchedEffect(destination, userProfile) {
        if (destination == AppDestination.Home &&
            (userProfile == null || userProfile?.userId.isNullOrBlank())
        ) {
            delay(10_000)
            homeLoadTimedOut = true
        } else {
            homeLoadTimedOut = false
        }
    }

    // App lock gate: signed-in only, never over Splash/Auth/ProfileSetup
    // (a new account must not be locked out by a previous user's PIN).
    val appLockActive = currentAuthUser != null &&
        destination != AppDestination.Splash &&
        destination != AppDestination.Auth &&
        destination != AppDestination.ProfileSetup &&
        destination != AppDestination.ProfileLoadError &&
        com.example.data.util.BatchCPrefs.appLockEnabled(context) &&
        com.example.data.util.BatchCPrefs.hasPin(context)
    val activity = context as? Activity
    DisposableEffect(appLockActive) {
        if (appLockActive) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose {
            if (appLockActive) {
                activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    val saveableHolder = rememberSaveableStateHolder()
    key(lockEpoch) {
        com.example.ui.components.LockGate(
            locked = appLockActive,
            title = "ChatMe locked hai",
            onBack = { }
        ) {
            AnimatedContent(
                targetState = destination,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "AppNavigation"
            ) { dest ->
                saveableHolder.SaveableStateProvider(destinationKey(dest)) {
                    when (dest) {
                        is AppDestination.Splash -> {
                            SplashScreen(
                                onSplashFinished = {
                                    if (destination == AppDestination.Splash) {
                                        val authUser = Firebase.auth.currentUser
                                        if (authUser == null) {
                                            destination = AppDestination.Auth
                                        } else {
                                            resolveProfile(authUser.uid)
                                        }
                                    }
                                }
                            )
                        }

                        is AppDestination.Auth -> {
                            AuthScreen(
                                onAuthSuccess = {
                                    val authUser = Firebase.auth.currentUser
                                    if (authUser != null) resolveProfile(authUser.uid)
                                }
                            )
                        }

                        is AppDestination.ProfileSetup -> {
                            ProfileSetupScreen(
                                userRepository = userRepository,
                                onProfileSetupComplete = {
                                    // Brand-new user: FCM/presence/key were
                                    // published before the doc existed.
                                    scope.launch {
                                        try {
                                            userRepository.republishAfterProfileCreation()
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            // Collector + next login re-publish.
                                        }
                                    }
                                    publishSessionArtifacts()
                                    destination = AppDestination.Home
                                },
                                onLogout = { signOutToAuth() }
                            )
                        }

                        is AppDestination.ProfileLoadError -> {
                            Column(
                                modifier = Modifier.fillMaxSize().padding(32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    "Profile load nahi hua",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    profileError
                                        ?: "Net check karke dobara try karo. Tumhara profile safe hai.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(20.dp))
                                Button(onClick = {
                                    val uid = Firebase.auth.currentUser?.uid
                                    if (uid != null) resolveProfile(uid)
                                    else destination = AppDestination.Auth
                                }) {
                                    Text(if (isCheckingProfile) "Try kar rahe hain…" else "Dobara try karo")
                                }
                                Spacer(Modifier.height(8.dp))
                                TextButton(onClick = { signOutToAuth() }) {
                                    Text("Doosra account use karo (Logout)")
                                }
                            }
                        }

                        is AppDestination.Home -> {
                            val profile = userProfile
                            if (profile == null || profile.userId.isBlank()) {
                                Column(
                                    modifier = Modifier.fillMaxSize().padding(32.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    CircularProgressIndicator(
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    if (homeLoadTimedOut) {
                                        Spacer(Modifier.height(16.dp))
                                        Text(
                                            profileError
                                                ?: "Profile load hone me time lag raha hai.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(Modifier.height(12.dp))
                                        Button(onClick = {
                                            homeLoadTimedOut = false
                                            val uid = Firebase.auth.currentUser?.uid
                                            if (uid != null) resolveProfile(uid)
                                        }) { Text("Dobara try karo") }
                                        TextButton(onClick = { signOutToAuth() }) {
                                            Text("Logout")
                                        }
                                    }
                                }
                            } else {
                                HomeScreen(
                                    currentUser = profile,
                                    userRepository = userRepository,
                                    friendRepository = friendRepository,
                                    chatRepository = chatRepository,
                                    groupRepository = groupRepository,
                                    onOpenChat = { chatId, partnerUid, partnerName, partnerAvatar ->
                                        destination = AppDestination.ChatDetail(
                                            chatId, partnerUid, partnerName, partnerAvatar
                                        )
                                    },
                                    onOpenGroupChat = { groupId, groupName, groupImage ->
                                        destination = AppDestination.GroupChatDetail(
                                            groupId, groupName, groupImage
                                        )
                                    },
                                    onCreateGroup = {
                                        destination = AppDestination.CreateGroup
                                    },
                                    onNavigateToEditProfile = {
                                        destination = AppDestination.EditProfile
                                    },
                                    onNavigateToSettings = {
                                        destination = AppDestination.Settings
                                    },
                                    currentThemeMode = currentThemeMode,
                                    onThemeModeChanged = onThemeModeChanged,
                                    onAppearanceChanged = onAppearanceChanged,
                                    requestedTab = homeTabRequest,
                                    requestedTabTick = homeTabTick,
                                    searchHandleRequest = searchHandleRequest,
                                    searchHandleTick = searchHandleTick
                                )
                            }
                        }

                        is AppDestination.ChatDetail -> {
                            if (dest.partnerUid.isBlank() || dest.chatId.isBlank()) {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            } else {
                                ChatConversationScreen(
                                    chatId = dest.chatId,
                                    partnerUid = dest.partnerUid,
                                    initialPartnerName = dest.partnerName,
                                    initialPartnerAvatar = dest.partnerAvatar,
                                    currentUserId = currentAuthUser?.uid.orEmpty(),
                                    chatRepository = chatRepository,
                                    userRepository = userRepository,
                                    onBack = { destination = AppDestination.Home }
                                )
                            }
                        }

                        is AppDestination.CreateGroup -> {
                            val profile = userProfile
                            if (profile != null) {
                                CreateGroupScreen(
                                    currentUser = profile,
                                    friendRepository = friendRepository,
                                    groupRepository = groupRepository,
                                    userRepository = userRepository,
                                    onGroupCreated = { newGroupId, name, img ->
                                        destination = AppDestination.GroupChatDetail(
                                            newGroupId, name, img
                                        )
                                    },
                                    onBack = {
                                        homeTabRequest = "CHATS"
                                        homeTabTick++
                                        destination = AppDestination.Home
                                    }
                                )
                            } else {
                                ProfileLoadingBox()
                            }
                        }

                        is AppDestination.GroupChatDetail -> {
                            val profile = userProfile
                            if (profile != null) {
                                GroupChatScreen(
                                    groupId = dest.groupId,
                                    initialGroupName = dest.groupName,
                                    initialGroupImage = dest.groupImage,
                                    currentUser = profile,
                                    groupRepository = groupRepository,
                                    onOpenGroupInfo = { gid ->
                                        lastGroupChatEncoded = encodeDestination(dest)
                                        destination = AppDestination.GroupInfoDetail(gid)
                                    },
                                    onBack = { destination = AppDestination.Home }
                                )
                            } else {
                                ProfileLoadingBox()
                            }
                        }

                        is AppDestination.GroupInfoDetail -> {
                            val profile = userProfile
                            if (profile != null) {
                                GroupInfoScreen(
                                    groupId = dest.groupId,
                                    currentUser = profile,
                                    groupRepository = groupRepository,
                                    friendRepository = friendRepository,
                                    userRepository = userRepository,
                                    onLeaveOrDeleted = {
                                        destination = AppDestination.Home
                                    },
                                    onBack = {
                                        val prev = decodeDestination(lastGroupChatEncoded)
                                        destination =
                                            if (prev is AppDestination.GroupChatDetail &&
                                                prev.groupId == dest.groupId
                                            ) prev else AppDestination.Home
                                    }
                                )
                            } else {
                                ProfileLoadingBox()
                            }
                        }

                        is AppDestination.EditProfile -> {
                            val profile = userProfile
                            if (profile != null) {
                                EditProfileScreen(
                                    currentUser = profile,
                                    userRepository = userRepository,
                                    onBack = {
                                        homeTabRequest = "PROFILE"
                                        homeTabTick++
                                        destination = AppDestination.Home
                                    }
                                )
                            } else {
                                ProfileLoadingBox()
                            }
                        }

                        is AppDestination.Settings -> {
                            val profile = userProfile
                            if (profile != null) {
                                SettingsScreen(
                                    currentUser = profile,
                                    currentThemeMode = currentThemeMode,
                                    onThemeModeChanged = onThemeModeChanged,
                                    userRepository = userRepository,
                                    onLogout = {
                                        userProfile = null
                                        destination = AppDestination.Auth
                                    },
                                    onBack = {
                                        homeTabRequest = "PROFILE"
                                        homeTabTick++
                                        destination = AppDestination.Home
                                    },
                                    onAppearanceChanged = onAppearanceChanged
                                )
                            } else {
                                ProfileLoadingBox()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileLoadingBox() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
    }
}
