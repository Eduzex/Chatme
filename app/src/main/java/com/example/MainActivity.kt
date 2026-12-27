package com.example

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.model.User
import com.example.data.repository.ChatRepository
import com.example.data.repository.FriendRepository
import com.example.data.repository.GroupRepository
import com.example.data.repository.UserRepository
import com.example.data.util.ChatNotificationManager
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
import com.example.ui.theme.AppThemeMode
import com.example.ui.components.GlassBackground
import com.example.ui.theme.LinkUpMessengerTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

sealed class AppDestination {
    object Splash : AppDestination()
    object Auth : AppDestination()
    object ProfileSetup : AppDestination()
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

class MainActivity : androidx.fragment.app.FragmentActivity() {

    private lateinit var userRepository: UserRepository
    private var externalDestination by mutableStateOf<AppDestination?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Animated GIF support for Coil (Batch B GIF messages/status).
        // Storage Worker media needs the Firebase ID token header; the vault
        // key/address never reaches the app.
        coil.Coil.setImageLoader(
            coil.ImageLoader.Builder(this)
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
        com.example.data.util.ChatNotificationManager.init(this)

        checkAndRequestNotificationPermission()

        externalDestination = getDestinationFromIntent(intent)

        setContent {
            val sharedPreferences = remember {
                getSharedPreferences("linkup_prefs", Context.MODE_PRIVATE)
            }
            var themeMode by remember {
                val saved = sharedPreferences.getString("theme_mode", AppThemeMode.SYSTEM.name)
                mutableStateOf(AppThemeMode.valueOf(saved ?: AppThemeMode.SYSTEM.name))
            }

            var appearanceTick by remember { mutableIntStateOf(0) }
            val wallpaper = remember(appearanceTick) {
                com.example.data.util.BatchCPrefs.wallpaper(this@MainActivity)
            }
            val fontScale = remember(appearanceTick) {
                com.example.data.util.BatchCPrefs.fontScale(this@MainActivity)
            }
            LinkUpMessengerTheme(themeMode = themeMode) {
              androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides
                    androidx.compose.ui.unit.Density(
                        density = androidx.compose.ui.platform.LocalDensity.current.density,
                        fontScale = fontScale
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
                        onConsumedExternalDestination = { externalDestination = null },
                        onThemeModeChanged = { newMode ->
                            themeMode = newMode
                            sharedPreferences.edit().putString("theme_mode", newMode.name).apply()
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
        externalDestination = getDestinationFromIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        checkAndRequestNotificationPermission()
        if (Firebase.auth.currentUser != null) {
            lifecycleScope.launch {
                userRepository.updatePresence(true)
            }
        }
    }

    private fun checkAndRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (Firebase.auth.currentUser != null) {
            lifecycleScope.launch {
                userRepository.updatePresence(false)
            }
        }
    }

    private fun getDestinationFromIntent(intent: android.content.Intent?): AppDestination? {
        if (intent == null) return null
        
        val type = intent.getStringExtra("type")
        val chatId = intent.getStringExtra("chatId")
        val groupId = intent.getStringExtra("groupId")
        val senderId = intent.getStringExtra("senderId")
        val senderName = intent.getStringExtra("senderName") ?: "Friend"
        val senderImage = intent.getStringExtra("senderImage") ?: ""
        val groupName = intent.getStringExtra("groupName") ?: "Group"
        val groupImage = intent.getStringExtra("groupImage") ?: ""

        return when {
            chatId != null -> AppDestination.ChatDetail(chatId, senderId ?: "", senderName, senderImage)
            groupId != null -> AppDestination.GroupChatDetail(groupId, groupName, groupImage)
            type == "friend_request" -> AppDestination.Home
            else -> null
        }
    }
}

@Composable
fun LinkUpMessengerApp(
    userRepository: UserRepository,
    currentThemeMode: AppThemeMode,
    externalDestination: AppDestination? = null,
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

    var destination by remember { mutableStateOf<AppDestination>(AppDestination.Splash) }

    LaunchedEffect(externalDestination) {
        if (externalDestination != null) {
            destination = externalDestination
            onConsumedExternalDestination()
        }
    }

    // Request runtime notification permission on Android 13+ (API 33+)
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        android.util.Log.d("MainActivity", "POST_NOTIFICATIONS granted: $isGranted")
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val permissionCheck = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            )
            if (permissionCheck != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    // Keep ChatNotificationManager informed of which conversation is currently active to prevent self-notification
    LaunchedEffect(destination) {
        when (val currentDest = destination) {
            is AppDestination.ChatDetail -> {
                ChatNotificationManager.setActiveConversation(
                    chatId = currentDest.chatId,
                    groupId = null,
                    context = context
                )
            }
            is AppDestination.GroupChatDetail -> {
                ChatNotificationManager.setActiveConversation(
                    chatId = null,
                    groupId = currentDest.groupId,
                    context = context
                )
            }
            else -> {
                ChatNotificationManager.setActiveConversation(
                    chatId = null,
                    groupId = null,
                    context = context
                )
            }
        }
    }

    // Start/stop real-time ChatNotificationManager based on authenticated user
    DisposableEffect(currentAuthUser?.uid) {
        val uid = currentAuthUser?.uid
        if (uid != null) {
            ChatNotificationManager.startListening(context, uid)
        }
        onDispose {
            ChatNotificationManager.stopListening()
        }
    }

    // Listen to Firebase Auth state & sync with FCM token
    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            val user = auth.currentUser
            currentAuthUser = user
            if (user != null) {
                scope.launch { userRepository.publishPublicKey() }
                com.google.firebase.messaging.FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                    if (task.isSuccessful) {
                        val token = task.result
                        scope.launch {
                            userRepository.updateFcmToken(token)
                        }
                    }
                }
            }
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose {
            Firebase.auth.removeAuthStateListener(listener)
        }
    }

    // Lifecycle observer for online presence
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, currentAuthUser) {
        val observer = LifecycleEventObserver { _, event ->
            if (currentAuthUser != null) {
                when (event) {
                    Lifecycle.Event.ON_RESUME -> {
                        scope.launch { userRepository.updatePresence(true) }
                    }
                    Lifecycle.Event.ON_PAUSE -> {
                        scope.launch { userRepository.updatePresence(false) }
                    }
                    else -> {}
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Observe current user profile in real-time once signed in
    LaunchedEffect(currentAuthUser?.uid) {
        val uid = currentAuthUser?.uid
        if (uid != null) {
            isCheckingProfile = true
            userRepository.observeUser(uid).collectLatest { profile ->
                userProfile = profile
                isCheckingProfile = false

                if (destination != AppDestination.Splash) {
                    if (profile == null || profile.userId.isBlank()) {
                        destination = AppDestination.ProfileSetup
                    } else if (destination == AppDestination.Auth || destination == AppDestination.ProfileSetup) {
                        destination = AppDestination.Home
                    }
                }
            }
        } else {
            userProfile = null
            if (destination != AppDestination.Splash) {
                destination = AppDestination.Auth
            }
        }
    }

    // Batch C app lock gate (only once signed in and past splash/auth).
    val appLockActive = currentAuthUser != null &&
        destination != AppDestination.Splash &&
        destination != AppDestination.Auth &&
        com.example.data.util.BatchCPrefs.appLockEnabled(context) &&
        com.example.data.util.BatchCPrefs.hasPin(context)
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
        when (dest) {
            is AppDestination.Splash -> {
                SplashScreen(
                    onSplashFinished = {
                        val authUser = Firebase.auth.currentUser
                        if (authUser == null) {
                            destination = AppDestination.Auth
                        } else {
                            scope.launch {
                                val profile = userRepository.getUserOnce(authUser.uid)
                                userProfile = profile
                                destination = if (profile == null || profile.userId.isBlank()) {
                                    AppDestination.ProfileSetup
                                } else {
                                    AppDestination.Home
                                }
                            }
                        }
                    }
                )
            }

            is AppDestination.Auth -> {
                AuthScreen(
                    onAuthSuccess = {
                        val authUser = Firebase.auth.currentUser
                        if (authUser != null) {
                            scope.launch {
                                val profile = userRepository.getUserOnce(authUser.uid)
                                userProfile = profile
                                destination = if (profile == null || profile.userId.isBlank()) {
                                    AppDestination.ProfileSetup
                                } else {
                                    AppDestination.Home
                                }
                            }
                        }
                    }
                )
            }

            is AppDestination.ProfileSetup -> {
                ProfileSetupScreen(
                    userRepository = userRepository,
                    onProfileSetupComplete = {
                        destination = AppDestination.Home
                    }
                )
            }

            is AppDestination.Home -> {
                if (userProfile == null || isCheckingProfile) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                } else {
                    HomeScreen(
                        currentUser = userProfile!!,
                        userRepository = userRepository,
                        friendRepository = friendRepository,
                        chatRepository = chatRepository,
                        groupRepository = groupRepository,
                        onOpenChat = { chatId, partnerUid, partnerName, partnerAvatar ->
                            destination = AppDestination.ChatDetail(chatId, partnerUid, partnerName, partnerAvatar)
                        },
                        onOpenGroupChat = { groupId, groupName, groupImage ->
                            destination = AppDestination.GroupChatDetail(groupId, groupName, groupImage)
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
                        onAppearanceChanged = onAppearanceChanged
                    )
                }
            }

            is AppDestination.ChatDetail -> {
                val currentUid = currentAuthUser?.uid.orEmpty()
                ChatConversationScreen(
                    chatId = dest.chatId,
                    partnerUid = dest.partnerUid,
                    initialPartnerName = dest.partnerName,
                    initialPartnerAvatar = dest.partnerAvatar,
                    currentUserId = currentUid,
                    chatRepository = chatRepository,
                    userRepository = userRepository,
                    onBack = { destination = AppDestination.Home }
                )
            }

            is AppDestination.CreateGroup -> {
                if (userProfile != null) {
                    CreateGroupScreen(
                        currentUser = userProfile!!,
                        friendRepository = friendRepository,
                        groupRepository = groupRepository,
                        userRepository = userRepository,
                        onGroupCreated = { newGroupId, name, img ->
                            destination = AppDestination.GroupChatDetail(newGroupId, name, img)
                        },
                        onBack = { destination = AppDestination.Home }
                    )
                } else {
                    destination = AppDestination.Home
                }
            }

            is AppDestination.GroupChatDetail -> {
                if (userProfile != null) {
                    GroupChatScreen(
                        groupId = dest.groupId,
                        initialGroupName = dest.groupName,
                        initialGroupImage = dest.groupImage,
                        currentUser = userProfile!!,
                        groupRepository = groupRepository,
                        onOpenGroupInfo = { gid ->
                            destination = AppDestination.GroupInfoDetail(gid)
                        },
                        onBack = { destination = AppDestination.Home }
                    )
                } else {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            is AppDestination.GroupInfoDetail -> {
                if (userProfile != null) {
                    GroupInfoScreen(
                        groupId = dest.groupId,
                        currentUser = userProfile!!,
                        groupRepository = groupRepository,
                        friendRepository = friendRepository,
                        userRepository = userRepository,
                        onLeaveOrDeleted = { destination = AppDestination.Home },
                        onBack = { destination = AppDestination.Home }
                    )
                } else {
                    destination = AppDestination.Home
                }
            }

            is AppDestination.EditProfile -> {
                if (userProfile != null) {
                    EditProfileScreen(
                        currentUser = userProfile!!,
                        userRepository = userRepository,
                        onBack = { destination = AppDestination.Home }
                    )
                } else {
                    destination = AppDestination.Home
                }
            }

            is AppDestination.Settings -> {
                if (userProfile != null) {
                    SettingsScreen(
                        currentUser = userProfile!!,
                        currentThemeMode = currentThemeMode,
                        onThemeModeChanged = onThemeModeChanged,
                        userRepository = userRepository,
                        onLogout = {
                            destination = AppDestination.Auth
                        },
                        onBack = { destination = AppDestination.Home },
                        onAppearanceChanged = onAppearanceChanged
                    )
                } else {
                    destination = AppDestination.Home
                }
            }
        }
    }
    }
}
