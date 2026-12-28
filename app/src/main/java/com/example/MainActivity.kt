package com.example

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import com.example.ui.components.ErrorLog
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
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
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
        "chat", dest.chatId.take(128), dest.partnerUid.take(128),
        dest.partnerName.take(80), dest.partnerAvatar.take(500)
    ).joinToString("|") { Uri.encode(it) }
    is AppDestination.GroupChatDetail -> listOf(
        "group", dest.groupId.take(128), dest.groupName.take(80),
        dest.groupImage.take(500)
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

/** External intents (deep link / notification) expire after 10 minutes. */
private const val EXTERNAL_INTENT_TTL_MS = 10 * 60 * 1000L

private fun namedFirestore(context: Context): FirebaseFirestore =
    FirebaseFirestore.getInstance(
        context.applicationContext.getString(R.string.firestore_database_id)
    )

/**
 * True only if the profile doc really exists. Throws on error, so callers
 * can tell "no profile yet" apart from "load failed" (audit r2-1 #7:
 * UserRepository.getUserOnce returns null for both).
 */
private suspend fun profileDocExists(context: Context, uid: String): Boolean =
    namedFirestore(context).collection("users").document(uid).get().await().exists()

/**
 * An external chat/group destination is honoured only if the signed-in
 * user is actually a participant/member (audit r2-1 #74: the exported
 * activity must not trust extras from other apps).
 */
private suspend fun isExternalDestinationMember(
    context: Context,
    uid: String,
    dest: AppDestination
): Boolean = try {
    val db = namedFirestore(context)
    when (dest) {
        is AppDestination.ChatDetail -> {
            val doc = db.collection("chats").document(dest.chatId).get().await()
            doc.exists() &&
                (doc.get("participants") as? List<*>)?.contains(uid) == true &&
                (doc.get("participants") as? List<*>)?.contains(dest.partnerUid) == true
        }
        is AppDestination.GroupChatDetail -> {
            val doc = db.collection("groups").document(dest.groupId).get().await()
            doc.exists() && (doc.get("members") as? List<*>)?.contains(uid) == true
        }
        else -> true
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    false
}

class MainActivity : androidx.fragment.app.FragmentActivity() {

    private lateinit var userRepository: UserRepository
    private var externalDestination by mutableStateOf<AppDestination?>(null)
    private var externalHomeTab by mutableStateOf<String?>(null)
    private var externalSearchHandle by mutableStateOf<String?>(null)
    private var externalGroupCode by mutableStateOf<String?>(null)
    // When the external intent arrived (elapsedRealtime) and which account
    // was signed in then: stale / other-account intents are discarded.
    private var externalReceivedAtElapsed by mutableLongStateOf(0L)
    private var externalBoundUid by mutableStateOf<String?>(null)
    private var pendingShare by mutableStateOf<
        com.example.ui.components.PendingShare?>(null)

    companion object {
        // Coil loader is process-wide; rebuilding it per onCreate drops the
        // memory cache and leaks OkHttpClients (audit r2-1 #85).
        private var coilLoaderInstalled = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Crash/error log first, so failures below are captured too.
        // Guarded: a broken logger must never block app start.
        runCatching { ErrorLog.install(applicationContext) }
        enableEdgeToEdge()
        // Animated GIF support for Coil (Batch B GIF messages/status).
        // Storage Worker media needs the Firebase ID token header; the vault
        // key/address never reaches the app. applicationContext: the global
        // Coil loader must not leak this Activity across rotations.
        if (!coilLoaderInstalled) {
            coilLoaderInstalled = true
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
        }
        userRepository = UserRepository(this)
        com.example.call.CallManager.init(this)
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
                            externalReceivedAtElapsed = externalReceivedAtElapsed,
                            externalBoundUid = externalBoundUid,
                            onConsumedExternalDestination = {
                                externalDestination = null
                                externalHomeTab = null
                                externalSearchHandle = null
                                externalGroupCode = null
                                externalReceivedAtElapsed = 0L
                                externalBoundUid = null
                            },
                            onThemeModeChanged = { newMode ->
                                themeMode = newMode
                                sharedPreferences.edit()
                                    .putString("theme_mode", newMode.name).apply()
                            },
                            onAppearanceChanged = { appearanceTick++ },
                            pendingShare = pendingShare,
                            onConsumedShare = { pendingShare = null }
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
        try {
            parseExternalIntentInternal(intent)
        } catch (e: Exception) {
        } finally {
            // Consume-and-clear: the same intent must never replay after
            // process death / Activity recreate (audit r2-1 #4, #5).
            intent.data = null
            intent.replaceExtras(android.os.Bundle())
            setIntent(android.content.Intent())
        }
    }

    private fun parseExternalIntentInternal(intent: android.content.Intent) {
        // v1.7 share target (Instagram/other apps' share sheet).
        if (intent.action == android.content.Intent.ACTION_SEND ||
            intent.action == android.content.Intent.ACTION_SEND_MULTIPLE
        ) {
            val text = intent.getStringExtra(
                android.content.Intent.EXTRA_TEXT
            )?.take(4000).orEmpty()
            val uris = mutableListOf<android.net.Uri>()
            if (intent.action == android.content.Intent.ACTION_SEND_MULTIPLE) {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra<android.net.Uri>(
                    android.content.Intent.EXTRA_STREAM
                )?.let { uris.addAll(it.take(10)) }
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<android.net.Uri>(
                    android.content.Intent.EXTRA_STREAM
                )?.let { uris.add(it) }
            }
            if (text.isNotBlank() || uris.isNotEmpty()) {
                pendingShare = com.example.ui.components.PendingShare(
                    text = text,
                    uris = uris,
                    mimeType = intent.type.orEmpty()
                )
            }
            return
        }
        // Every intent starts from a clean slate: fields from a previous
        // intent must never survive into this one (a group link after a
        // user link used to fire BOTH actions), and an invalid link must
        // not refresh the previous intent's TTL.
        externalDestination = null
        externalHomeTab = null
        externalSearchHandle = null
        externalGroupCode = null
        externalReceivedAtElapsed = 0L
        externalBoundUid = null
        fun markReceived() {
            externalReceivedAtElapsed = SystemClock.elapsedRealtime()
            externalBoundUid = Firebase.auth.currentUser?.uid
        }
        // chatme://user/<handle> and chatme://group/<code> deep links.
        // Scheme/host are case-insensitive; only the first path segment is
        // the handle/code (trailing path/query is ignored, audit #22).
        val data = intent.data
        if (data != null && data.scheme?.lowercase() == "chatme") {
            when (data.host?.lowercase()) {
                "user" -> {
                    val handle = data.pathSegments.firstOrNull()
                        ?.trim()?.removePrefix("@")?.lowercase().orEmpty()
                    if (handle.matches(Regex("^[a-z0-9_]{3,30}$"))) {
                        externalSearchHandle = handle
                        externalHomeTab = "SEARCH"
                        externalDestination = AppDestination.Home
                        markReceived()
                    }
                    return
                }
                "group" -> {
                    val code = data.pathSegments.firstOrNull()?.trim().orEmpty()
                    if (code.matches(Regex("^[A-Za-z0-9_-]{1,64}$"))) {
                        externalGroupCode = code
                        externalDestination = AppDestination.Home
                        markReceived()
                    }
                    return
                }
                // Unknown chatme:// host: invalid link, nothing queued.
                else -> return
            }
        }
        // Exported activity: any app can send these extras. Ids must look
        // like Firestore ids (membership is re-checked before opening),
        // names are capped and avatar URLs must be https (audit #74, #81).
        val idPattern = Regex("^[A-Za-z0-9_-]{1,128}$")
        val type = intent.getStringExtra("type")
        if (type == "missed_call" &&
            intent.getStringExtra("callAction") == "callback"
        ) {
            com.example.call.IncomingCallService.pendingCallback = arrayOf(
                intent.getStringExtra("chatId") ?: "",
                intent.getStringExtra("groupId") ?: "",
                intent.getStringExtra("senderId") ?: "",
                intent.getStringExtra("senderName") ?: "Friend",
                intent.getStringExtra("isVideo") ?: "false"
            )
        }
        if (type == "call" && intent.getStringExtra("callAction") == "answer") {
            com.example.call.IncomingCallService.pendingAnswerCallId =
                intent.getStringExtra("callId")
            com.example.call.IncomingCallService.stop(
                this, com.example.call.IncomingCallService.ACTION_ANSWERED
            )
        }
        val chatId = intent.getStringExtra("chatId")?.takeIf { idPattern.matches(it) }
        val groupId = intent.getStringExtra("groupId")?.takeIf { idPattern.matches(it) }
        val senderId = intent.getStringExtra("senderId")?.takeIf { idPattern.matches(it) }
        val senderName = (intent.getStringExtra("senderName") ?: "Friend").take(80)
        val senderImage = intent.getStringExtra("senderImage")
            ?.takeIf { it.startsWith("https://") }?.take(500) ?: ""
        val groupName = (intent.getStringExtra("groupName") ?: "Group").take(80)
        val groupImage = intent.getStringExtra("groupImage")
            ?.takeIf { it.startsWith("https://") }?.take(500) ?: ""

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
        if (externalDestination != null) markReceived()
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
    externalReceivedAtElapsed: Long = 0L,
    externalBoundUid: String? = null,
    onConsumedExternalDestination: () -> Unit,
    onThemeModeChanged: (AppThemeMode) -> Unit,
    onAppearanceChanged: () -> Unit = {},
    pendingShare: com.example.ui.components.PendingShare? = null,
    onConsumedShare: () -> Unit = {}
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
    // Which account the restored destination belongs to: a destination
    // saved by account A must never reopen for account B.
    var destinationOwnerUid by rememberSaveable { mutableStateOf("") }

    var homeTabRequest by remember { mutableStateOf<String?>(null) }
    var homeTabTick by rememberSaveable { mutableIntStateOf(0) }
    var searchHandleRequest by remember { mutableStateOf<String?>(null) }
    var searchHandleTick by rememberSaveable { mutableIntStateOf(0) }

    // External destinations are queued until splash + auth + profile have
    // resolved, so a notification tap is never overwritten or lost.
    // Deep links NEVER auto-act: group join / friend search need an
    // explicit confirmation, bound to the account that was signed in when
    // the link arrived and expiring after 10 minutes (audit r2-1 #4-#6).
    var pendingExternal by remember { mutableStateOf<AppDestination?>(null) }
    var pendingExternalTab by remember { mutableStateOf<String?>(null) }
    var pendingSearchHandle by remember { mutableStateOf<String?>(null) }
    var pendingGroupCode by remember { mutableStateOf<String?>(null) }
    var pendingReceivedAtElapsed by remember { mutableLongStateOf(0L) }
    var pendingBoundUid by remember { mutableStateOf<String?>(null) }
    var confirmGroupCode by remember { mutableStateOf<String?>(null) }
    var confirmSearchHandle by remember { mutableStateOf<String?>(null) }
    var confirmBoundUid by remember { mutableStateOf<String?>(null) }
    var confirmReceivedAtElapsed by remember { mutableLongStateOf(0L) }
    var joinInFlight by remember { mutableStateOf(false) }
    // Generation + job for the async external-membership check: a newer
    // intent (or account switch) invalidates any older in-flight check,
    // so it can never hijack navigation after the fact.
    var externalNavGeneration by remember { mutableIntStateOf(0) }
    var externalCheckJob by remember { mutableStateOf<Job?>(null) }

    fun clearPendingExternal() {
        pendingExternal = null
        pendingExternalTab = null
        pendingSearchHandle = null
        pendingGroupCode = null
        pendingReceivedAtElapsed = 0L
        pendingBoundUid = null
        confirmGroupCode = null
        confirmSearchHandle = null
        confirmBoundUid = null
        confirmReceivedAtElapsed = 0L
    }

    fun clearSessionState() {
        userProfile = null
        profileError = null
        externalNavGeneration++
        externalCheckJob?.cancel()
        externalCheckJob = null
        joinInFlight = false
        clearPendingExternal()
        homeTabRequest = null
        searchHandleRequest = null
        lastGroupChatEncoded = ""
        destinationOwnerUid = ""
    }

    fun externalStillValid(boundUid: String?, receivedAtElapsed: Long): Boolean {
        val uid = currentAuthUser?.uid ?: return false
        if (boundUid != null && boundUid != uid) return false
        if (receivedAtElapsed > 0L &&
            SystemClock.elapsedRealtime() - receivedAtElapsed > EXTERNAL_INTENT_TTL_MS
        ) return false
        return true
    }

    // A confirm dialog bound to another account (switch mid-join /
    // mid-confirm) is dropped immediately, never shown to the new
    // account, and join state never stays stuck disabled.
    LaunchedEffect(currentAuthUser?.uid, confirmBoundUid) {
        val bound = confirmBoundUid
        if (bound != null && bound != currentAuthUser?.uid) {
            joinInFlight = false
            clearPendingExternal()
        }
    }

    // Account switch / sign-out: nothing from the previous account may
    // flash for the next one (audit r2-1 #75, top-20 #12).
    var lastSeenUid by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(currentAuthUser?.uid) {
        val uid = currentAuthUser?.uid
        val prev = lastSeenUid
        when {
            prev != null && prev != uid -> {
                clearSessionState()
                destinationOwnerUid = uid.orEmpty()
                destination = if (uid == null) AppDestination.Auth
                    else AppDestination.Splash
            }
            uid != null && destinationOwnerUid.isNotEmpty() &&
                destinationOwnerUid != uid -> {
                // Restored destination belongs to another account.
                clearSessionState()
                destinationOwnerUid = uid
                destination = AppDestination.Splash
            }
            uid != null && destinationOwnerUid.isEmpty() ->
                destinationOwnerUid = uid
        }
        lastSeenUid = uid
    }

    LaunchedEffect(externalDestination, externalHomeTab, externalSearchHandle, externalGroupCode) {
        if (externalDestination != null || externalSearchHandle != null ||
            externalGroupCode != null
        ) {
            pendingExternal = externalDestination ?: AppDestination.Home
            pendingExternalTab = externalHomeTab
            pendingSearchHandle = externalSearchHandle
            pendingGroupCode = externalGroupCode
            pendingReceivedAtElapsed = externalReceivedAtElapsed
            pendingBoundUid = externalBoundUid
            onConsumedExternalDestination()
        }
    }
    LaunchedEffect(
        pendingExternal, pendingBoundUid, userProfile, destination, currentAuthUser
    ) {
        val target = pendingExternal ?: return@LaunchedEffect
        val profile = userProfile
        val ready = currentAuthUser != null && profile != null &&
            profile.userId.isNotBlank() && destination != AppDestination.Splash &&
            destination != AppDestination.Auth &&
            destination != AppDestination.ProfileSetup &&
            destination != AppDestination.ProfileLoadError
        if (!ready) return@LaunchedEffect
        val uid = currentAuthUser?.uid ?: return@LaunchedEffect
        if (!externalStillValid(pendingBoundUid, pendingReceivedAtElapsed)) {
            // Stale link, or tapped under a different account: discard.
            clearPendingExternal()
            return@LaunchedEffect
        }
        if (pendingBoundUid == null) {
            // Tapped while signed out: bind to the first account that
            // resolves; switching accounts before confirming discards it.
            pendingBoundUid = uid
            return@LaunchedEffect
        }
        val tab = pendingExternalTab
        val handle = pendingSearchHandle
        val code = pendingGroupCode
        val receivedAt = pendingReceivedAtElapsed
        clearPendingExternal()
        // Any newer external action invalidates an older membership check.
        externalNavGeneration++
        externalCheckJob?.cancel()
        externalCheckJob = null
        when {
            code != null -> {
                // Confirm over the current screen (inside the lock gate);
                // do not yank the user to Home before they decide.
                confirmGroupCode = code
                confirmBoundUid = uid
                confirmReceivedAtElapsed = receivedAt
            }
            handle != null -> {
                confirmSearchHandle = handle
                confirmBoundUid = uid
                confirmReceivedAtElapsed = receivedAt
            }
            target is AppDestination.ChatDetail ||
                target is AppDestination.GroupChatDetail -> {
                // Stay where the user is until membership is proven: a
                // non-member intent from any app must not kick them out
                // of an open chat/form to Home.
                val generation = ++externalNavGeneration
                val destinationAtStart = destination
                externalCheckJob?.cancel()
                externalCheckJob = scope.launch {
                    val member = isExternalDestinationMember(context, uid, target)
                    // Drop stale results: newer intent, account switch,
                    // TTL expiry, or the user navigated elsewhere while
                    // the check ran.
                    if (generation != externalNavGeneration) return@launch
                    if (currentAuthUser?.uid != uid) return@launch
                    if (!externalStillValid(uid, receivedAt)) return@launch
                    if (destination != destinationAtStart) return@launch
                    if (member) {
                        destination = target
                    } else {
                        android.widget.Toast.makeText(
                            context,
                            "Ye chat is account ke liye nahi hai",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            else -> {
                if (tab != null) {
                    homeTabRequest = tab
                    homeTabTick++
                }
                destination = target
            }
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
        clearSessionState()
        destination = AppDestination.Auth
        performSignOut(
            context = context,
            credentialManager = CredentialManager.create(context),
            scope = scope,
            onSignedOut = { destination = AppDestination.Auth }
        )
    }

    // Distinguish loading / confirmed-missing / error. Only a confirmed
    // missing profile (online, doc really absent) routes to ProfileSetup;
    // a load error goes to a retry screen, never onboarding, so an
    // existing profile can never be overwritten (audit r2-1 #7).
    var resolvingUid by remember { mutableStateOf<String?>(null) }
    var resolveJob by remember { mutableStateOf<Job?>(null) }
    fun resolveProfile(uid: String) {
        if (uid.isBlank()) return
        if (resolvingProfile && resolvingUid == uid) return
        // Account switched mid-resolve: cancel the old account's job so
        // its result can never route the new account (audit r2-1 #8).
        resolveJob?.cancel()
        resolvingProfile = true
        resolvingUid = uid
        isCheckingProfile = true
        resolveJob = scope.launch {
            try {
                val lookup = withTimeoutOrNull(12_000) {
                    runCatching { userRepository.getUserOnce(uid) }
                }
                // Discard if the account changed while we were loading.
                if (currentAuthUser?.uid != uid) return@launch
                val dest = destination
                val inChat = dest is AppDestination.ChatDetail ||
                    dest is AppDestination.GroupChatDetail
                fun showLoadError(message: String) {
                    profileError = message
                    // In-chat/Home keep their destination, but those
                    // screens render profileError with retry/back (see
                    // ProfileLoadingBox / Home timeout) instead of an
                    // endless spinner.
                    if (!inChat && dest != AppDestination.Home) {
                        destination = AppDestination.ProfileLoadError
                    }
                }
                when {
                    lookup == null || lookup.isFailure -> showLoadError(
                        "Profile load nahi hua. Net check karke dobara try karo."
                    )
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
                                // Doc exists but no handle yet: setup,
                                // even over a restored chat (otherwise it
                                // spins forever with no way forward).
                                userProfile = profile
                                destination = AppDestination.ProfileSetup
                            }
                            !isOnlineNow(context) -> showLoadError(
                                "Net nahi hai. Connection check karke dobara try karo."
                            )
                            else -> {
                                // getUserOnce returns null on error too:
                                // confirm the doc is really absent before
                                // onboarding. Exists-but-unreadable or a
                                // failed check is a load error, not setup.
                                val exists = withTimeoutOrNull(12_000) {
                                    runCatching { profileDocExists(context, uid) }
                                }
                                if (currentAuthUser?.uid != uid) return@launch
                                when {
                                    exists == null || exists.isFailure ->
                                        showLoadError(
                                            "Profile load nahi hua. Net check karke dobara try karo."
                                        )
                                    exists.getOrNull() == true -> showLoadError(
                                        "Profile load nahi hua. Tumhara profile safe hai, dobara try karo."
                                    )
                                    else -> {
                                        // Confirmed: signed in, online, no
                                        // profile doc. Setup even over a
                                        // restored chat, never a dead spinner.
                                        destination = AppDestination.ProfileSetup
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (currentAuthUser?.uid == uid) {
                    profileError = "Profile load nahi hua. Dobara try karo."
                    val dest = destination
                    if (dest == AppDestination.Splash || dest == AppDestination.Auth) {
                        destination = AppDestination.ProfileLoadError
                    }
                }
            } finally {
                if (resolvingUid == uid) {
                    resolvingProfile = false
                    resolvingUid = null
                    isCheckingProfile = false
                }
            }
        }
    }

    fun retryProfileLoad() {
        val uid = currentAuthUser?.uid ?: return
        profileError = null
        resolveProfile(uid)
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

    var resumeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(currentAuthUser?.uid, resumeTick) {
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
        val presenceUid = currentAuthUser?.uid
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    resumeTick++
                    presenceJob?.cancel()
                    if (presenceUid != null && currentAuthUser?.uid == presenceUid) {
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
                    if (presenceUid != null && currentAuthUser?.uid == presenceUid) {
                        presenceJob?.cancel()
                        presenceJob = scope.launch {
                            delay(4_000)
                            // Never write presence for a switched account.
                            if (currentAuthUser?.uid != presenceUid) return@launch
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
            // A delayed offline write must not land after sign-out/dispose.
            presenceJob?.cancel()
            presenceJob = null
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
                if (currentAuthUser?.uid != uid) return@collectLatest
                if (profile != null && profile.uid.isNotBlank() &&
                    profile.uid != uid
                ) return@collectLatest
                isCheckingProfile = false
                when {
                    profile != null && profile.userId.isNotBlank() -> {
                        userProfile = profile
                        profileError = null
                        // Sync server privacy flags into local prefs so
                        // enforcement matches on a fresh/reinstalled device.
                        // Write only on change (audit r2-1 #87).
                        if (com.example.data.util.BatchCPrefs.hideSeen(context) !=
                            profile.hideSeen
                        ) {
                            com.example.data.util.BatchCPrefs
                                .setHideSeen(context, profile.hideSeen)
                        }
                        if (com.example.data.util.BatchCPrefs.hideLastSeen(context) !=
                            profile.hideLastSeen
                        ) {
                            com.example.data.util.BatchCPrefs
                                .setHideLastSeen(context, profile.hideLastSeen)
                        }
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
            dest is AppDestination.GroupChatDetail ||
            dest is AppDestination.ChatDetail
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
    LaunchedEffect(destination, userProfile, profileError) {
        if (destination == AppDestination.Home &&
            (userProfile == null || userProfile?.userId.isNullOrBlank())
        ) {
            // A known load error shows retry/logout at once, not after
            // 10s of spinner.
            if (profileError != null) {
                homeLoadTimedOut = true
            } else {
                delay(10_000)
                homeLoadTimedOut = true
            }
        } else {
            homeLoadTimedOut = false
        }
    }

    // App lock gate: signed-in only, never over Splash/Auth/ProfileSetup
    // (a new account must not be locked out by a previous user's PIN).
    val appLockActive = remember(
        currentAuthUser?.uid, destination, resumeTick, lockEpoch
    ) {
        currentAuthUser != null &&
            destination != AppDestination.Splash &&
            destination != AppDestination.Auth &&
            destination != AppDestination.ProfileSetup &&
            destination != AppDestination.ProfileLoadError &&
            com.example.data.util.BatchCPrefs.appLockEnabled(context) &&
            com.example.data.util.BatchCPrefs.hasPin(context)
    }
    val activity = context as? Activity
    val lockedChatShowing = remember(destination, resumeTick) {
        val id = when (val dest = destination) {
            is AppDestination.ChatDetail -> dest.chatId
            is AppDestination.GroupChatDetail -> dest.groupId
            else -> null
        }
        id != null &&
            com.example.data.util.BatchCPrefs.chatLocked(context, id) &&
            com.example.data.util.BatchCPrefs.hasPin(context)
    }
    LaunchedEffect(appLockActive, lockedChatShowing, lockEpoch, resumeTick, destination) {
        if (appLockActive || lockedChatShowing) {
            // Cover the disposal race: content under the gate disposing
            // must not clear FLAG_SECURE while the gate/locked chat shows.
            repeat(10) {
                activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                delay(300)
            }
        }
    }
    DisposableEffect(lockedChatShowing, destination) {
        if (lockedChatShowing) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose {
            // Restore on leaving a locked chat, unless the app-lock gate
            // or that chat's own screenshot block still needs the flag.
            val dest = destination
            val chatId = (dest as? AppDestination.ChatDetail)?.chatId
            val screenshotBlockOn = chatId != null && context
                .getSharedPreferences("chatme_chat_prefs", Context.MODE_PRIVATE)
                .getBoolean("screenshot_block_$chatId", false)
            if (lockedChatShowing && !appLockActive && !screenshotBlockOn) {
                activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    val saveableHolder = rememberSaveableStateHolder()
    // Root keyed by account: every remember/rememberSaveable below resets
    // on account switch, so the previous account's tab/chat/search state
    // can never show for the new account.
    key(currentAuthUser?.uid ?: "signed-out") {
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
                saveableHolder.SaveableStateProvider(
                    destinationKey(dest) + "_" + (currentAuthUser?.uid ?: "signed-out")
                ) {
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
                                Button(
                                    enabled = !isCheckingProfile,
                                    onClick = {
                                        val uid = Firebase.auth.currentUser?.uid
                                        if (uid != null) resolveProfile(uid)
                                        else destination = AppDestination.Auth
                                    }
                                ) {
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
                                        Button(
                                            enabled = !isCheckingProfile,
                                            onClick = {
                                                homeLoadTimedOut = false
                                                val uid = Firebase.auth.currentUser?.uid
                                                if (uid != null) resolveProfile(uid)
                                            }
                                        ) { Text("Dobara try karo") }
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
                            if (dest.partnerUid.isBlank() || dest.chatId.isBlank() ||
                                currentAuthUser == null || userProfile == null
                            ) {
                                ProfileLoadingBox(
                                    error = profileError,
                                    onRetry = { retryProfileLoad() },
                                    onBack = { destination = AppDestination.Home }
                                )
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
                                ProfileLoadingBox(
                                    error = profileError,
                                    onRetry = { retryProfileLoad() },
                                    onBack = { destination = AppDestination.Home }
                                )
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
                                ProfileLoadingBox(
                                    error = profileError,
                                    onRetry = { retryProfileLoad() },
                                    onBack = { destination = AppDestination.Home }
                                )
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
                                ProfileLoadingBox(
                                    error = profileError,
                                    onRetry = { retryProfileLoad() },
                                    onBack = { destination = AppDestination.Home }
                                )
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
                                ProfileLoadingBox(
                                    error = profileError,
                                    onRetry = { retryProfileLoad() },
                                    onBack = { destination = AppDestination.Home }
                                )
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
                                        clearSessionState()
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
                                ProfileLoadingBox(
                                    error = profileError,
                                    onRetry = { retryProfileLoad() },
                                    onBack = { destination = AppDestination.Home }
                                )
                            }
                        }
                    }
                }
            }
            // Deep-link confirmation INSIDE the lock gate: while the app
            // is PIN-locked these dialogs are not composed at all, so a
            // link tapped while locked can neither show nor execute
            // Join/Search before unlock. Nothing joins/searches until
            // the user taps confirm, for the same account, in-window.
            confirmGroupCode?.let { code ->
                AlertDialog(
                    onDismissRequest = { if (!joinInFlight) clearPendingExternal() },
                    title = { Text("Group join karna hai?") },
                    text = {
                        Text(
                            "Ek invite link se group join hoga. " +
                                "Sirf tab confirm karo jab tumne khud ye link khola ho."
                        )
                    },
                    confirmButton = {
                        TextButton(
                            enabled = !joinInFlight,
                            onClick = {
                                if (!externalStillValid(
                                        confirmBoundUid, confirmReceivedAtElapsed
                                    )
                                ) {
                                    clearPendingExternal()
                                    android.widget.Toast.makeText(
                                        context,
                                        "Link purana ho gaya ya account badal gaya, dobara kholo",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                    return@TextButton
                                }
                                val uid = currentAuthUser?.uid
                                joinInFlight = true
                                scope.launch {
                                    try {
                                        val res = try {
                                            groupRepository.joinGroupByInvite(code)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            Result.failure(e)
                                        }
                                        if (currentAuthUser?.uid == uid) {
                                            clearPendingExternal()
                                            android.widget.Toast.makeText(
                                                context,
                                                if (res.isSuccess) {
                                                    if (res.getOrNull() == "pending")
                                                        "Join request bhej di, admin approve karega"
                                                    else "Group join ho gaya ✅"
                                                } else {
                                                    "Group join nahi hua. Code check karke dobara try karo."
                                                },
                                                android.widget.Toast.LENGTH_LONG
                                            ).show()
                                        } else if (confirmBoundUid == uid) {
                                            // Account switched mid-join: the
                                            // dialog must not stay up for
                                            // the new account.
                                            clearPendingExternal()
                                        }
                                    } finally {
                                        // Always reset, cancellation included,
                                        // or the dialog stays disabled forever.
                                        // Only for this account's join, so a
                                        // stale completion cannot re-enable a
                                        // newer account's in-flight join.
                                        if (currentAuthUser?.uid == uid ||
                                            confirmBoundUid == uid
                                        ) {
                                            joinInFlight = false
                                        }
                                    }
                                }
                            }
                        ) { Text(if (joinInFlight) "Join ho raha hai…" else "Join karo") }
                    },
                    dismissButton = {
                        TextButton(
                            enabled = !joinInFlight,
                            onClick = { clearPendingExternal() }
                        ) { Text("Cancel") }
                    }
                )
            }
            confirmSearchHandle?.let { handle ->
                AlertDialog(
                    onDismissRequest = { clearPendingExternal() },
                    title = { Text("Friend add karna hai?") },
                    text = {
                        Text(
                            "@$handle ko search karke friend request bhej sakte ho. " +
                                "Request tumhare tap karne par hi jayegi."
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            if (!externalStillValid(
                                    confirmBoundUid, confirmReceivedAtElapsed
                                )
                            ) {
                                clearPendingExternal()
                                android.widget.Toast.makeText(
                                    context,
                                    "Link purana ho gaya ya account badal gaya, dobara kholo",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                                return@TextButton
                            }
                            clearPendingExternal()
                            homeTabRequest = "SEARCH"
                            homeTabTick++
                            searchHandleRequest = handle
                            searchHandleTick++
                            destination = AppDestination.Home
                        }) { Text("Search karo") }
                    },
                    dismissButton = {
                        TextButton(onClick = { clearPendingExternal() }) {
                            Text("Cancel")
                        }
                    }
                )
            }
        }
    }
    }

    // v1.7 Batch D calls: incoming observer + full-screen call UI +
    // call-log message (caller posts, so no duplicates).
    val callState by com.example.call.CallManager.state
        .collectAsState()
    val myUidForCalls = currentAuthUser?.uid
    val myProfileForCalls = userProfile
    LaunchedEffect(myUidForCalls) {
        if (!myUidForCalls.isNullOrBlank()) {
            com.example.call.CallManager
                .observeIncomingCalls(myUidForCalls)
                .collect { /* state drives the UI */ }
        }
    }
    // Answer tapped on the ringing notification: accept as soon as
    // the incoming call state arrives (permission dialog path stays
    // manual via the call screen if mic/camera are not granted).
    LaunchedEffect(callState.incoming?.callId, myUidForCalls) {
        val incoming = callState.incoming ?: return@LaunchedEffect
        val uid = myUidForCalls ?: return@LaunchedEffect
        if (com.example.call.IncomingCallService.pendingAnswerCallId !=
            incoming.callId
        ) return@LaunchedEffect
        val needed = mutableListOf(android.Manifest.permission.RECORD_AUDIO)
        if (incoming.isVideo) needed.add(android.Manifest.permission.CAMERA)
        val granted = needed.all {
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, it
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (granted) {
            com.example.call.IncomingCallService.pendingAnswerCallId = null
            com.example.call.CallManager.acceptCall(
                context = context.applicationContext,
                incoming = incoming, myUid = uid,
                myName = myProfileForCalls?.fullName ?: "ChatMe user",
                myImage = myProfileForCalls?.profileImage ?: ""
            )
        }
    }
    LaunchedEffect(myUidForCalls, myProfileForCalls?.uid) {
        val cb = com.example.call.IncomingCallService.pendingCallback
            ?: return@LaunchedEffect
        val uid = myUidForCalls ?: return@LaunchedEffect
        val me = myProfileForCalls ?: return@LaunchedEffect
        com.example.call.IncomingCallService.pendingCallback = null
        if (cb[2].isNotBlank()) {
            com.example.call.CallManager.startCall(
                context = context.applicationContext,
                chatId = cb[0], groupId = cb[1],
                calleeIds = listOf(cb[2]), calleeNames = listOf(cb[3]),
                isVideo = cb[4] == "true", myUid = uid,
                myName = me.fullName, myImage = me.profileImage
            )
        }
    }
    LaunchedEffect(myUidForCalls) {
        if (myUidForCalls.isNullOrBlank()) return@LaunchedEffect
        com.example.call.CallManager.callLogEvents.collect { event ->
            if (!event.wasCaller) return@collect
            val mins = event.durationSec / 60
            val secs = event.durationSec % 60
            val durationText = if (event.durationSec > 0) {
                " • ${mins}:${secs.toString().padStart(2, '0')}"
            } else ""
            val label = when (event.outcome) {
                com.example.call.CallOutcome.COMPLETED ->
                    if (event.isVideo) "📞 Video call$durationText"
                    else "📞 Voice call$durationText"
                com.example.call.CallOutcome.MISSED -> "📞 Missed call"
                com.example.call.CallOutcome.DECLINED -> "📞 Call declined"
                com.example.call.CallOutcome.CANCELLED -> "📞 Call cancelled"
                com.example.call.CallOutcome.FAILED -> "📞 Call failed"
            }
            val me = myProfileForCalls
            if (event.groupId.isNotBlank() && me != null) {
                runCatching {
                    groupRepository.sendGroupMessage(me, event.groupId, label)
                }
            } else if (event.chatId.isNotBlank()) {
                runCatching {
                    chatRepository.sendMessage(event.chatId, label)
                }
            }
        }
    }
    if (callState.phase != com.example.call.CallPhase.IDLE &&
        myUidForCalls != null
    ) {
        var callPermissionTick by remember { mutableIntStateOf(0) }
        val callPermissionLauncher = rememberLauncherForActivityResult(
            contract = androidx.activity.result.contract
                .ActivityResultContracts.RequestMultiplePermissions()
        ) {
            callPermissionTick++
            // v1.8: granting permission used to dead-end here — the user
            // had tapped Accept, so accept now if the call is still
            // ringing and every needed permission is granted. Read the
            // live CallManager state, not the composition snapshot.
            val current = com.example.call.CallManager.state.value
            val incoming = current.incoming
            val uid = myUidForCalls
            if (current.phase ==
                com.example.call.CallPhase.INCOMING_RINGING &&
                incoming != null && uid != null
            ) {
                val needed = mutableListOf(
                    android.Manifest.permission.RECORD_AUDIO
                )
                if (incoming.isVideo) {
                    needed.add(android.Manifest.permission.CAMERA)
                }
                val allGranted = needed.all {
                    androidx.core.content.ContextCompat
                        .checkSelfPermission(context, it) ==
                        android.content.pm.PackageManager
                            .PERMISSION_GRANTED
                }
                if (allGranted) {
                    scope.launch {
                        com.example.call.CallManager.acceptCall(
                            context = context.applicationContext,
                            incoming = incoming,
                            myUid = uid,
                            myName = myProfileForCalls?.fullName
                                ?: "ChatMe user",
                            myImage = myProfileForCalls?.profileImage
                                ?: ""
                        )
                    }
                }
            }
        }
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { },
            properties = androidx.compose.ui.window.DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnBackPress = false,
                dismissOnClickOutside = false
            )
        ) {
            com.example.call.CallScreen(
                state = callState,
                onToggleMute = { com.example.call.CallManager.toggleMute() },
                onToggleCamera = {
                    com.example.call.CallManager.toggleCamera()
                },
                onFlipCamera = { com.example.call.CallManager.flipCamera() },
                onToggleSpeaker = {
                    com.example.call.CallManager.toggleSpeaker()
                },
                onEnd = { com.example.call.CallManager.endCall() },
                onAccept = {
                    val incoming = callState.incoming
                    val needed = mutableListOf(
                        android.Manifest.permission.RECORD_AUDIO
                    )
                    if (incoming?.isVideo == true) {
                        needed.add(android.Manifest.permission.CAMERA)
                    }
                    val missing = needed.filter {
                        androidx.core.content.ContextCompat
                            .checkSelfPermission(context, it) !=
                            android.content.pm.PackageManager
                                .PERMISSION_GRANTED
                    }
                    if (missing.isNotEmpty()) {
                        callPermissionLauncher.launch(
                            missing.toTypedArray()
                        )
                    } else if (incoming != null) {
                        scope.launch {
                            com.example.call.CallManager.acceptCall(
                                context = context.applicationContext,
                                incoming = incoming,
                                myUid = myUidForCalls,
                                myName = myProfileForCalls?.fullName
                                    ?: "ChatMe user",
                                myImage = myProfileForCalls?.profileImage
                                    ?: ""
                            )
                        }
                    }
                },
                onDecline = {
                    callState.incoming?.let {
                        com.example.call.CallManager
                            .declineCall(it.callId, myUidForCalls)
                    }
                }
            )
        }
    }

    // v1.7 share-target picker: shown once signed in with a profile.
    val share = pendingShare
    val me = userProfile
    if (share != null && me != null && currentAuthUser != null) {
        var shareTargets by remember(me.uid) {
            mutableStateOf<List<com.example.ui.components.ShareTarget>>(emptyList())
        }
        var shareSending by remember { mutableStateOf(false) }
        LaunchedEffect(me.uid) {
            launch {
                friendRepository.observeFriends(me.uid).collectLatest { friends ->
                    val friendTargets = friends.map {
                        com.example.ui.components.ShareTarget(
                            id = it.friendUid, name = it.friendName,
                            avatar = it.friendProfileImage, isGroup = false
                        )
                    }
                    shareTargets = friendTargets + shareTargets.filter { it.isGroup }
                }
            }
            launch {
                groupRepository.observeUserGroups(me.uid).collectLatest { groups ->
                    val groupTargets = groups.map {
                        com.example.ui.components.ShareTarget(
                            id = it.groupId.ifBlank { it.id },
                            name = it.groupName, avatar = it.groupImage,
                            isGroup = true
                        )
                    }
                    shareTargets = shareTargets.filter { !it.isGroup } + groupTargets
                }
            }
        }
        com.example.ui.components.SharePickerDialog(
            share = share,
            targets = shareTargets,
            sending = shareSending,
            onPick = { target ->
                if (!shareSending) {
                    shareSending = true
                    scope.launch {
                        var ok = true
                        try {
                            if (target.isGroup) {
                                if (share.text.isNotBlank() && share.uris.isEmpty()) {
                                    ok = groupRepository.sendGroupMessage(
                                        me, target.id, share.text
                                    ).isSuccess
                                }
                                for ((index, uri) in share.uris.withIndex()) {
                                    val up = com.example.data.util
                                        .AttachmentUploadManager.uploadFile(
                                            context.applicationContext, uri
                                        )
                                    val fr = up.getOrNull()
                                    if (fr == null) { ok = false; break }
                                    val caption =
                                        if (index == 0) share.text else ""
                                    val res = groupRepository
                                        .sendGroupMediaMessage(
                                            sender = me, groupId = target.id,
                                            fileResult = com.example.data.util
                                                .ChatMeFileResult(
                                                    fileId = fr.fileId,
                                                    fileName = fr.fileName,
                                                    mimeType = fr.mimeType,
                                                    fileSize = fr.fileSize,
                                                    duration = fr.duration,
                                                    fileUrl = fr.fileUrl,
                                                    streamUrl = fr.streamUrl,
                                                    downloadUrl = fr.downloadUrl,
                                                    thumbnailUrl = fr.thumbnailUrl
                                                ),
                                            caption = caption
                                        )
                                    if (res.isFailure) { ok = false; break }
                                }
                            } else {
                                val partner = com.example.data.model.User(
                                    uid = target.id, fullName = target.name,
                                    profileImage = target.avatar
                                )
                                val chatId = chatRepository
                                    .getOrCreateChat(me, partner).getOrNull()
                                if (chatId.isNullOrBlank()) {
                                    ok = false
                                } else {
                                    if (share.text.isNotBlank() &&
                                        share.uris.isEmpty()
                                    ) {
                                        ok = chatRepository.sendMessage(
                                            chatId, share.text
                                        ).isSuccess
                                    }
                                    for ((index, uri) in share.uris.withIndex()) {
                                        val up = com.example.data.util
                                            .AttachmentUploadManager.uploadFile(
                                                context.applicationContext, uri
                                            )
                                        val fr = up.getOrNull()
                                        if (fr == null) { ok = false; break }
                                        val caption =
                                            if (index == 0) share.text else ""
                                        val res = chatRepository
                                            .sendMediaMessage(
                                                chatId = chatId,
                                                fileResult = com.example.data.util
                                                    .ChatMeFileResult(
                                                        fileId = fr.fileId,
                                                        fileName = fr.fileName,
                                                        mimeType = fr.mimeType,
                                                        fileSize = fr.fileSize,
                                                        duration = fr.duration,
                                                        fileUrl = fr.fileUrl,
                                                        streamUrl = fr.streamUrl,
                                                        downloadUrl = fr.downloadUrl,
                                                        thumbnailUrl = fr.thumbnailUrl
                                                    ),
                                                caption = caption
                                            )
                                        if (res.isFailure) { ok = false; break }
                                    }
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            ok = false
                        }
                        shareSending = false
                        android.widget.Toast.makeText(
                            context,
                            if (ok) "Bhej diya ✅" else "Share send nahi hua",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                        if (ok) onConsumedShare()
                    }
                }
            },
            onDismiss = { if (!shareSending) onConsumedShare() }
        )
    }
}

/**
 * Profile still loading, or load failed: a failure shows the error with
 * retry/back instead of an infinite spinner with no way out.
 */
@Composable
private fun ProfileLoadingBox(
    error: String? = null,
    onRetry: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null
) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (error == null) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        } else {
            Column(
                modifier = Modifier.padding(32.dp),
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
                    error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(20.dp))
                if (onRetry != null) {
                    Button(onClick = onRetry) { Text("Dobara try karo") }
                    Spacer(Modifier.height(8.dp))
                }
                if (onBack != null) {
                    TextButton(onClick = onBack) { Text("Wapas jao") }
                }
            }
        }
    }
}
