package com.example.ui.screens

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.model.Message
import com.example.data.model.User
import com.example.data.repository.ChatRepository
import com.example.data.repository.UserRepository
import com.example.ui.components.EditMessageDialog
import com.example.ui.components.ForwardPickerDialog
import com.example.ui.components.FullScreenImageViewer
import com.example.ui.components.MessageActionsDialog
import com.example.ui.components.ReactionsRow
import com.example.ui.components.downloadMediaToPhone
import com.example.ui.components.AnimatedStickerText
import com.example.ui.components.StickerGifPicker
import com.example.ui.components.VoiceNoteBubble
import com.example.ui.components.UserAvatar
import com.example.ui.components.attemptClientMessageId
import com.example.ui.components.isTypingFresh
import com.example.ui.components.streakAliveUtc
import com.example.ui.theme.OnlineGreen
import com.example.ui.theme.ReceiverBubbleLight
import com.example.ui.theme.SenderBubbleLight
import com.example.ui.theme.SeenCyan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID

@Composable
fun ChatConversationScreen(
    chatId: String,
    partnerUid: String,
    initialPartnerName: String,
    initialPartnerAvatar: String,
    currentUserId: String,
    chatRepository: ChatRepository,
    userRepository: UserRepository,
    onBack: () -> Unit
) {
    // Keyed by chatId: in tablet/TV two-pane the same call site is reused
    // when switching chats, so draft/reply/messages/recorder must reset.
    key(chatId) {
        ChatConversationContent(
            chatId, partnerUid, initialPartnerName, initialPartnerAvatar,
            currentUserId, chatRepository, userRepository, onBack
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatConversationContent(
    chatId: String,
    partnerUid: String,
    initialPartnerName: String,
    initialPartnerAvatar: String,
    currentUserId: String,
    chatRepository: ChatRepository,
    userRepository: UserRepository,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var messages by remember { mutableStateOf<List<Message>>(emptyList()) }
    var inputText by remember { mutableStateOf("") }
    var partnerUser by remember { mutableStateOf<User?>(null) }
    var replyingToMessage by remember { mutableStateOf<Message?>(null) }
    var selectedImageUri by remember { mutableStateOf<Uri?>(null) }
    var isSending by remember { mutableStateOf(false) }
    var viewingImageUrl by remember { mutableStateOf<String?>(null) }
    var actionMessage by remember { mutableStateOf<Message?>(null) }
    var editTarget by remember { mutableStateOf<Message?>(null) }
    var forwardTarget by remember { mutableStateOf<Message?>(null) }
    var viewOnceToggle by remember { mutableStateOf(false) }
    var showChatMenu by remember { mutableStateOf(false) }
    var disappearingSeconds by remember { mutableStateOf(0L) }
    var forwardChats by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    // Batch B state
    var showStickerPicker by remember { mutableStateOf(false) }
    // v1.7 state
    var showLocationDialog by remember { mutableStateOf(false) }
    var pendingLiveMinutes by remember { mutableStateOf<Long?>(null) }
    var liveLocationMessageId by remember { mutableStateOf<String?>(null) }
    var liveLocationUntilMs by remember { mutableLongStateOf(0L) }
    var infoMessage by remember { mutableStateOf<Message?>(null) }
    var chatMuted by remember(chatId) {
        mutableStateOf(com.example.data.util.V17Prefs.isMuted(context, chatId))
    }
    var clearedBeforeMs by remember(chatId) {
        mutableLongStateOf(com.example.data.util.V17Prefs.clearedBeforeMs(context, chatId))
    }
    var pinnedMessageId by remember(chatId) {
        mutableStateOf(com.example.data.util.V17Prefs.pinnedMessageId(context, chatId))
    }
    var vanishMode by remember { mutableStateOf(false) }
    var streakCount by remember { mutableLongStateOf(0L) }
    var isRecording by remember { mutableStateOf(false) }
    var recordSeconds by remember { mutableIntStateOf(0) }
    val voiceRecorder = remember { com.example.data.util.VoiceRecorder() }
    val prefs = remember {
        context.getSharedPreferences("chatme_chat_prefs", android.content.Context.MODE_PRIVATE)
    }
    // Lock is decided once per chat entry: enabling it from the menu must
    // not gate the already-open chat, and while gated the effects below
    // stay off (no seen ticks / unread clear / screenshot alert pre-PIN).
    val lockRequiredAtEntry = remember(chatId) {
        com.example.data.util.BatchCPrefs.chatLocked(context, chatId) &&
            com.example.data.util.BatchCPrefs.hasPin(context)
    }
    var chatUnlocked by remember(chatId) { mutableStateOf(!lockRequiredAtEntry) }
    val gated = !chatUnlocked
    var screenshotBlock by remember(chatId) {
        mutableStateOf(prefs.getBoolean("screenshot_block_$chatId", false))
    }
    var streakLastDate by remember(chatId) { mutableStateOf("") }
    var partnerTypingAt by remember(chatId) { mutableLongStateOf(0L) }
    var partnerKeyChanged by remember(chatId) { mutableStateOf(false) }
    var keyFingerprint by remember(chatId) { mutableStateOf("") }
    var typingTick by remember(chatId) {
        mutableLongStateOf(System.currentTimeMillis())
    }
    var forwardAttemptKey by remember(chatId) {
        mutableStateOf<String?>(null)
    }
    var forwardClientMessageId by remember(chatId) {
        mutableStateOf(UUID.randomUUID().toString())
    }
    var forwardInFlight by remember(chatId) { mutableStateOf(false) }
    var deleteTarget by remember(chatId) { mutableStateOf<Message?>(null) }
    // Voice note whose upload failed: kept so the user can retry.
    var pendingVoice by remember(chatId) {
        mutableStateOf<Pair<java.io.File, Long>?>(null)
    }
    // Application-scoped send scope: leaving the chat must not cancel an
    // in-flight upload/send (rememberCoroutineScope dies with the screen).
    // Keyed by account: on account switch the old scope is cancelled so
    // no send can execute under the NEW auth uid into the old chat.
    // Leaving the chat on the same account keeps it alive (upload
    // finishes); performSendMessage additionally re-checks the uid
    // before every repo call for switches that happen off-screen.
    val appScope = remember(currentUserId) {
        kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + Dispatchers.Main.immediate
        )
    }
    DisposableEffect(currentUserId, appScope) {
        onDispose {
            val authUid = com.google.firebase.auth.FirebaseAuth
                .getInstance().currentUser?.uid
            if (authUid != currentUserId) {
                appScope.coroutineContext[
                    kotlinx.coroutines.Job
                ]?.cancel()
            }
        }
    }
    fun stillSameAccount(): Boolean =
        com.google.firebase.auth.FirebaseAuth.getInstance()
            .currentUser?.uid == currentUserId
    var uploadProgress by remember(chatId) { mutableStateOf<Float?>(null) }
    var sendFailed by remember(chatId) { mutableStateOf(false) }
    var sendJob by remember(chatId) {
        mutableStateOf<kotlinx.coroutines.Job?>(null)
    }
    // Stable client message id for one send attempt: reused on retry of
    // the same composer content (repo dedupes on it), reset after success
    // or when the composer content changes.
    var clientMessageId by remember(chatId) {
        mutableStateOf(UUID.randomUUID().toString())
    }
    var lastAttemptFingerprint by remember(chatId) {
        mutableStateOf<String?>(null)
    }
    // Uploaded file kept across a failed/timed-out send so retry does
    // not re-upload (and orphan) the same attachment.
    var cachedUpload by remember(chatId) {
        mutableStateOf<Pair<String,
            com.example.data.util.AttachmentUploadResult>?>(null)
    }
    var viewingImageViewOnce by remember(chatId) { mutableStateOf(false) }
    var myUser by remember { mutableStateOf<User?>(null) }
    val iBlockedPartner = partnerUid.isNotEmpty() &&
        (myUser?.blockedUserIds?.contains(partnerUid) == true)
    val partnerBlockedMe = currentUserId.isNotEmpty() &&
        (partnerUser?.blockedUserIds?.contains(currentUserId) == true)
    val chatBlocked = iBlockedPartner || partnerBlockedMe
    // Voice: single finalize entry point (manual stop OR recorder
    // auto-stop at 5 min), guarded so double-stop cannot discard it.
    var voiceFinalized by remember(chatId) { mutableStateOf(true) }
    var voiceClientMessageId by remember(chatId) {
        mutableStateOf(UUID.randomUUID().toString())
    }
    var gifClientMessageId by remember(chatId) {
        mutableStateOf(UUID.randomUUID().toString())
    }
    var gifAttemptUri by remember(chatId) { mutableStateOf<String?>(null) }
    var stickerClientMessageId by remember(chatId) {
        mutableStateOf(UUID.randomUUID().toString())
    }
    var stickerAttemptKey by remember(chatId) { mutableStateOf<String?>(null) }

    var messageLimit by remember { mutableStateOf(40L) }
    var isLoadingOlder by remember { mutableStateOf(false) }
    var hasMoreOlder by remember { mutableStateOf(true) }
    var initialUnreadSeparatedMessageId by remember { mutableStateOf<String?>(null) }
    var hasInitializedScroll by remember { mutableStateOf(false) }
    var unreadNewMessagesCount by remember { mutableStateOf(0) }
    var separatorResolved by remember { mutableStateOf(false) }
    // Pagination only after the user has scrolled away from the top once;
    // stops prepend -> still-at-index-0 -> load-again runaway.
    var paginationArmed by remember { mutableStateOf(false) }
    var expiryTick by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val listState = rememberLazyListState()

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            selectedImageUri = uri
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            selectedImageUri = uri
        }
    }

    val gifPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null && !isSending && !chatBlocked) {
            // Verify it really is a GIF (some providers return other
            // types) and cap size before uploading.
            val gifMime = context.contentResolver.getType(uri)
                ?.lowercase(Locale.US)
            if (gifMime != "image/gif") {
                Toast.makeText(
                    context, "Ye file GIF nahi hai", Toast.LENGTH_SHORT
                ).show()
                return@rememberLauncherForActivityResult
            }
            val gifSize = try {
                context.contentResolver.query(
                    uri,
                    arrayOf(android.provider.OpenableColumns.SIZE),
                    null, null, null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(
                            android.provider.OpenableColumns.SIZE
                        )
                        if (idx >= 0 && !cursor.isNull(idx)) {
                            cursor.getLong(idx)
                        } else -1L
                    } else -1L
                } ?: -1L
            } catch (_: Exception) {
                -1L
            }
            if (gifSize > 25L * 1024L * 1024L) {
                Toast.makeText(
                    context, "GIF bahut bada hai (25MB se zyada)",
                    Toast.LENGTH_LONG
                ).show()
                return@rememberLauncherForActivityResult
            }
            if (gifAttemptUri != uri.toString()) {
                gifAttemptUri = uri.toString()
                gifClientMessageId = UUID.randomUUID().toString()
            }
            val sentGifClientId = gifClientMessageId
            isSending = true
            appScope.launch {
              try {
                val up = com.example.data.util.AttachmentUploadManager.uploadFile(
                    context.applicationContext, uri,
                    onProgress = { uploadProgress = it.coerceIn(0f, 1f) }
                )
                up.fold(
                    onSuccess = { fr ->
                        if (!stillSameAccount()) return@fold
                        val sendRes = chatRepository.sendMediaMessage(
                            chatId = chatId,
                            fileResult = com.example.data.util.ChatMeFileResult(
                                fileId = fr.fileId, fileName = fr.fileName,
                                mimeType = fr.mimeType, fileSize = fr.fileSize,
                                duration = fr.duration, fileUrl = fr.fileUrl,
                                streamUrl = fr.streamUrl, downloadUrl = fr.downloadUrl,
                                thumbnailUrl = fr.thumbnailUrl
                            ),
                            forceMessageType = "gif",
                            clientMessageId = sentGifClientId
                        )
                        if (sendRes.isSuccess) {
                            gifClientMessageId = UUID.randomUUID().toString()
                            gifAttemptUri = null
                        }
                        if (sendRes.isFailure) {
                            Toast.makeText(context, "GIF send nahi hua", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onFailure = {
                        Toast.makeText(context, "GIF upload failed", Toast.LENGTH_SHORT).show()
                    }
                )
              } catch (e: CancellationException) {
                throw e
              } catch (e: Exception) {
                Toast.makeText(context, "GIF send nahi hua", Toast.LENGTH_SHORT).show()
              } finally {
                isSending = false
                uploadProgress = null
              }
            }
        }
    }

    // v1.7 Batch D: start voice/video call (permission first).
    var pendingCallVideo by remember { mutableStateOf<Boolean?>(null) }
    fun launchCall(isVideo: Boolean) {
        val authUser = com.google.firebase.auth.FirebaseAuth
            .getInstance().currentUser
        scope.launch {
            val me = runCatching {
                userRepository.getUserOnce(currentUserId)
            }.getOrNull()
            com.example.call.CallManager.startCall(
                context = context.applicationContext,
                chatId = chatId,
                groupId = "",
                calleeIds = listOf(partnerUid),
                calleeNames = listOf(partnerUser?.fullName ?: initialPartnerName),
                isVideo = isVideo,
                myUid = currentUserId,
                myName = me?.fullName?.ifBlank { null }
                    ?: authUser?.displayName ?: "ChatMe user",
                myImage = me?.profileImage?.ifBlank { null }
                    ?: authUser?.photoUrl?.toString() ?: ""
            )
        }
    }
    val callPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val isVideo = pendingCallVideo
        pendingCallVideo = null
        if (isVideo != null &&
            grants[android.Manifest.permission.RECORD_AUDIO] == true
        ) {
            launchCall(isVideo)
        } else if (isVideo != null) {
            Toast.makeText(
                context, "Call ke liye mic permission chahiye",
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    fun startCallFromChat(isVideo: Boolean) {
        if (chatBlocked) {
            Toast.makeText(
                context, "Block hai — call nahi kar sakte", Toast.LENGTH_SHORT
            ).show()
            return
        }
        val needed = mutableListOf(android.Manifest.permission.RECORD_AUDIO)
        if (isVideo) needed.add(android.Manifest.permission.CAMERA)
        val missing = needed.filter {
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, it
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            launchCall(isVideo)
        } else {
            pendingCallVideo = isVideo
            callPermissionLauncher.launch(missing.toTypedArray())
        }
    }

    // v1.7: send current/live location as an encoded text message
    // (rules-compatible; old versions show a Maps link).
    fun sendLocationNow(liveMinutes: Long?) {
        if (isSending || chatBlocked) return
        isSending = true
        appScope.launch {
            try {
                val loc = com.example.data.util.V17Clients
                    .getCurrentLocation(context.applicationContext)
                if (loc == null) {
                    Toast.makeText(
                        context,
                        "Location nahi mili — GPS/permission check karo",
                        Toast.LENGTH_LONG
                    ).show()
                    return@launch
                }
                val until = liveMinutes?.let {
                    System.currentTimeMillis() + it * 60_000L
                }
                val text = com.example.data.util.V17Clients
                    .encodeLocationMessage(loc.first, loc.second, until)
                val clientId = UUID.randomUUID().toString()
                val res = chatRepository.sendMessage(
                    chatId, text, clientMessageId = clientId
                )
                if (res.isSuccess && until != null) {
                    liveLocationMessageId = clientId
                    liveLocationUntilMs = until
                }
                if (res.isFailure && stillSameAccount()) {
                    Toast.makeText(
                        context, "Location send nahi hui", Toast.LENGTH_SHORT
                    ).show()
                }
            } finally {
                isSending = false
            }
        }
    }
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.any { it }) {
            sendLocationNow(pendingLiveMinutes)
        } else {
            Toast.makeText(
                context, "Location permission chahiye", Toast.LENGTH_SHORT
            ).show()
        }
        pendingLiveMinutes = null
    }
    fun requestLocation(liveMinutes: Long?) {
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.ACCESS_COARSE_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) {
            sendLocationNow(liveMinutes)
        } else {
            pendingLiveMinutes = liveMinutes
            locationPermissionLauncher.launch(
                arrayOf(
                    android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }
    // Live location updater: edits own message every 30s while chat open.
    LaunchedEffect(liveLocationMessageId, liveLocationUntilMs) {
        val msgId = liveLocationMessageId ?: return@LaunchedEffect
        while (System.currentTimeMillis() < liveLocationUntilMs) {
            delay(30_000L)
            if (!stillSameAccount()) break
            val loc = com.example.data.util.V17Clients
                .getCurrentLocation(context.applicationContext) ?: continue
            val target = messages.firstOrNull { it.stableId() == msgId }
                ?: continue
            val text = com.example.data.util.V17Clients.encodeLocationMessage(
                loc.first, loc.second, liveLocationUntilMs
            )
            runCatching {
                chatRepository.editMessage(
                    chatId, target, text, liveLocationUpdate = true
                )
            }
        }
        if (liveLocationMessageId == msgId) {
            liveLocationMessageId = null
            liveLocationUntilMs = 0L
        }
    }
    // v1.7: GIPHY pick -> download -> vault upload -> gif message.
    fun sendGiphy(item: com.example.data.util.GiphyItem, stickers: Boolean) {
        if (isSending || chatBlocked) return
        isSending = true
        appScope.launch {
            try {
                val uri = com.example.ui.components.downloadGiphyToCache(
                    context.applicationContext, item
                )
                if (uri == null) {
                    Toast.makeText(
                        context, "GIF download nahi hua", Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }
                val up = com.example.data.util.AttachmentUploadManager
                    .uploadFile(context.applicationContext, uri)
                up.fold(
                    onSuccess = { fr ->
                        if (!stillSameAccount()) return@fold
                        val res = chatRepository.sendMediaMessage(
                            chatId = chatId,
                            fileResult = com.example.data.util.ChatMeFileResult(
                                fileId = fr.fileId, fileName = fr.fileName,
                                mimeType = "image/gif", fileSize = fr.fileSize,
                                duration = fr.duration, fileUrl = fr.fileUrl,
                                streamUrl = fr.streamUrl,
                                downloadUrl = fr.downloadUrl,
                                thumbnailUrl = fr.thumbnailUrl
                            ),
                            forceMessageType = "gif",
                            clientMessageId = UUID.randomUUID().toString()
                        )
                        if (res.isFailure && stillSameAccount()) {
                            Toast.makeText(
                                context, "GIF send nahi hua", Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    onFailure = {
                        Toast.makeText(
                            context, "GIF upload failed", Toast.LENGTH_SHORT
                        ).show()
                    }
                )
            } finally {
                isSending = false
            }
        }
    }

    // Leaving the chat (or switching chat in two-pane) cancels recording;
    // the mic must not stay hot behind other screens.
    DisposableEffect(chatId) {
        onDispose {
            voiceRecorder.onAutoStop = null
            voiceRecorder.cancel()
        }
    }

    fun uploadVoice(voiceFile: java.io.File, seconds: Long) {
        if (isSending) {
            // Never lose the recording just because another send is busy.
            pendingVoice = voiceFile to seconds
            Toast.makeText(
                context, "Voice note rakha hai — Retry dabao",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val sentVoiceClientId = voiceClientMessageId
        isSending = true
        // appScope: leaving the chat does not cancel the voice upload.
        appScope.launch {
            try {
                val up = com.example.data.util.AttachmentUploadManager.uploadFile(
                    context.applicationContext, Uri.fromFile(voiceFile),
                    onProgress = { uploadProgress = it.coerceIn(0f, 1f) }
                )
                var sent = false
                up.fold(
                    onSuccess = { fr ->
                        if (!stillSameAccount()) return@fold
                        val sendRes = chatRepository.sendMediaMessage(
                            chatId = chatId,
                            fileResult = com.example.data.util.ChatMeFileResult(
                                fileId = fr.fileId, fileName = fr.fileName,
                                mimeType = "audio/mp4", fileSize = fr.fileSize,
                                duration = seconds, fileUrl = fr.fileUrl,
                                streamUrl = fr.streamUrl, downloadUrl = fr.downloadUrl,
                                thumbnailUrl = fr.thumbnailUrl
                            ),
                            durationOverride = seconds,
                            forceMessageType = "audio",
                            clientMessageId = sentVoiceClientId
                        )
                        sent = sendRes.isSuccess
                        if (!sent) {
                            Toast.makeText(
                                context, "Voice note send nahi hua, retry karo",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    onFailure = {
                        Toast.makeText(
                            context, "Voice note upload failed, retry karo",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                )
                if (sent) {
                    voiceFile.delete()
                    pendingVoice = null
                    voiceClientMessageId = UUID.randomUUID().toString()
                } else {
                    // Keep the recording so it can be retried, not lost.
                    pendingVoice = voiceFile to seconds
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pendingVoice = voiceFile to seconds
                Toast.makeText(
                    context, "Voice note send nahi hua, retry karo", Toast.LENGTH_SHORT
                ).show()
            } finally {
                isSending = false
                uploadProgress = null
            }
        }
    }

    // Single finalize path for manual stop and recorder auto-stop.
    // The guard makes double-stop/dispose harmless: whichever fires
    // first sends (or keeps) the recording, the other is a no-op.
    fun finalizeVoice(result: Pair<java.io.File, Long>?) {
        if (voiceFinalized) return
        voiceFinalized = true
        isRecording = false
        if (result == null) {
            Toast.makeText(context, "Voice note bahut chhota tha", Toast.LENGTH_SHORT).show()
            return
        }
        uploadVoice(result.first, result.second)
    }

    fun stopAndSendVoice() {
        if (!isRecording || voiceFinalized) return
        finalizeVoice(voiceRecorder.stop())
    }

    fun startRecording() {
        if (isRecording || isSending || chatBlocked) return
        try {
            voiceRecorder.cancel() // clear any leaked previous recorder
            voiceFinalized = false
            // Recorder owns the 5-min cap: its auto-stop hands the
            // finished file here to send, instead of the UI timer racing
            // it and discarding a 5-minute recording.
            voiceRecorder.onAutoStop = { result -> finalizeVoice(result) }
            voiceRecorder.start(context)
            recordSeconds = 0
            isRecording = true
        } catch (e: Exception) {
            voiceFinalized = true
            voiceRecorder.onAutoStop = null
            Toast.makeText(context, "Recording start nahi hui", Toast.LENGTH_SHORT).show()
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startRecording()
        else Toast.makeText(
            context, "Voice note ke liye mic permission chahiye", Toast.LENGTH_LONG
        ).show()
    }

    // Display timer only. The recorder's own 5-min auto-stop (wired in
    // startRecording) finalizes and sends; this timer must not race it.
    LaunchedEffect(isRecording) {
        while (isRecording) {
            delay(1000)
            if (recordSeconds < 300) recordSeconds += 1
        }
    }

    // Observe partner user presence in real time (off while lock-gated).
    LaunchedEffect(partnerUid, gated) {
        if (!gated && partnerUid.isNotEmpty()) {
            userRepository.observeUser(partnerUid)
                .catch { /* listener error must not crash the chat */ }
                .collectLatest { updatedUser ->
                    partnerUser = updatedUser
                }
        }
    }

    // My own user doc (blocked list) for the blocked-composer state.
    LaunchedEffect(currentUserId, gated) {
        if (!gated && currentUserId.isNotEmpty()) {
            userRepository.observeUser(currentUserId)
                .catch { }
                .collectLatest { me -> myUser = me }
        }
    }

    // Chat re-lock: LockGate leaves composition once unlocked, so this
    // screen owns background re-lock. After >30s in background the chat
    // gates again (content not composed, preview not shown) until PIN.
    // Leaving the chat entirely also re-locks: re-entry recomputes
    // lockRequiredAtEntry and starts gated.
    var backgroundedAtMs by remember(chatId) { mutableLongStateOf(0L) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, chatId, lockRequiredAtEntry) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    backgroundedAtMs = android.os.SystemClock.elapsedRealtime()
                }
                androidx.lifecycle.Lifecycle.Event.ON_START -> {
                    if (lockRequiredAtEntry && chatUnlocked &&
                        backgroundedAtMs > 0L &&
                        android.os.SystemClock.elapsedRealtime() -
                            backgroundedAtMs > 30_000L
                    ) {
                        chatUnlocked = false
                        viewingImageUrl = null
                        actionMessage = null
                    }
                    backgroundedAtMs = 0L
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Clear unread + mark seen on entering, only after lock unlock.
    LaunchedEffect(chatId, gated) {
        if (!gated && chatId.isNotEmpty()) {
            withTimeoutOrNull(10_000) {
                chatRepository.clearUnreadCount(chatId, currentUserId)
                chatRepository.markAllIncomingSeen(chatId, currentUserId)
                chatRepository.cleanupExpiredMessages(chatId)
            }
        }
    }

    LaunchedEffect(chatId, gated) {
        if (!gated && chatId.isNotEmpty()) {
            chatRepository.observeChat(chatId)
                .catch { }
                .collectLatest { chat ->
                    disappearingSeconds = chat?.disappearingSeconds ?: 0L
                    vanishMode = chat?.vanishMode ?: false
                    streakCount = chat?.streakCount ?: 0L
                    streakLastDate = chat?.streakLastDate ?: ""
                    partnerTypingAt = chat?.typing?.get(partnerUid) ?: 0L
                    partnerKeyChanged = chat?.partnerKeyChanged == true
                }
        }
    }

    // Typing display expiry tick (heartbeat is 3s, stale after 6s).
    LaunchedEffect(chatId, gated) {
        while (!gated) {
            typingTick = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val partnerTyping = !gated &&
        isTypingFresh(partnerTypingAt, typingTick)

    // Typing heartbeat send: debounced, repeats while text stays,
    // cleared when the composer empties / blocks / gates.
    LaunchedEffect(inputText.isNotBlank(), gated, chatBlocked) {
        if (gated || chatBlocked || inputText.isBlank()) {
            if (!gated && stillSameAccount()) {
                runCatching { chatRepository.setTyping(chatId, false) }
            }
            return@LaunchedEffect
        }
        delay(300)
        while (stillSameAccount()) {
            runCatching { chatRepository.setTyping(chatId, true) }
            delay(3_000)
        }
    }
    DisposableEffect(chatId) {
        onDispose {
            // Best-effort clear; never under a different account.
            if (stillSameAccount()) {
                appScope.launch {
                    runCatching { chatRepository.setTyping(chatId, false) }
                }
            }
        }
    }

    // Safety number for the key-change banner.
    LaunchedEffect(chatId, partnerKeyChanged, gated) {
        if (!gated && partnerKeyChanged) {
            keyFingerprint = runCatching {
                chatRepository.partnerKeyFingerprint(chatId)
            }.getOrDefault("")
        }
    }

    LaunchedEffect(currentUserId, gated) {
        if (!gated) {
            chatRepository.observeUserChats(currentUserId)
                .catch { }
                .collectLatest { chats ->
                    forwardChats = chats
                        .filter { it.chatId.isNotBlank() && it.chatId != chatId }
                        .distinctBy { it.chatId }
                        .map { chat ->
                            val otherUid = chat.participants.firstOrNull { it != currentUserId } ?: ""
                            val name = chat.participantDetails[otherUid]?.get("name")
                                ?.ifBlank { null } ?: "Chat"
                            chat.chatId to name
                        }
                }
        }
    }

    // Observe messages stream with pagination limit (off while gated, so
    // locked content is neither composed nor marked seen before unlock).
    LaunchedEffect(chatId, messageLimit, gated) {
        if (!gated && chatId.isNotEmpty()) {
            chatRepository.observeMessages(chatId, limit = messageLimit)
                .catch { }
                .collectLatest { fetchedMessages ->
                    val prevMessages = messages
                    val prevSize = prevMessages.size
                    val newSize = fetchedMessages.size
                    val firstVisibleBefore = listState.firstVisibleItemIndex
                    val firstOffsetBefore = listState.firstVisibleItemScrollOffset
                    val spinnerWasShown = isLoadingOlder

                    // First unread incoming on initial load = separator.
                    if (!separatorResolved) {
                        separatorResolved = true
                        val firstUnread = fetchedMessages.firstOrNull {
                            it.senderId != currentUserId && !it.seen
                        }
                        if (firstUnread != null) {
                            initialUnreadSeparatedMessageId = firstUnread.stableId()
                        }
                    }

                    // Older page prepended? Anchor scroll so the viewport
                    // stays on the same message instead of jumping to top.
                    val prevFirstIndex = if (prevMessages.isEmpty()) -1 else
                        fetchedMessages.indexOfFirst {
                            it.stableId() == prevMessages.first().stableId()
                        }
                    val prepended = prevFirstIndex > 0 && newSize > prevSize
                    // Genuinely new = appended after the previous last
                    // message; older pages and own sends are not "new".
                    val prevLastIndex = if (prevMessages.isEmpty()) -1 else
                        fetchedMessages.indexOfFirst {
                            it.stableId() == prevMessages.last().stableId()
                        }
                    val appended = when {
                        prevMessages.isEmpty() -> emptyList()
                        prevLastIndex >= 0 -> fetchedMessages.drop(prevLastIndex + 1)
                        else -> fetchedMessages.filter {
                            it.stableId() !in prevMessages.map { m -> m.stableId() }.toSet()
                        }
                    }
                    val newIncoming = appended.count { it.senderId != currentUserId }

                    messages = fetchedMessages
                    // A page that added nothing means history is exhausted.
                    hasMoreOlder = fetchedMessages.size >= messageLimit &&
                        !(spinnerWasShown && newSize <= prevSize)
                    isLoadingOlder = false

                    if (!hasInitializedScroll && fetchedMessages.isNotEmpty()) {
                        hasInitializedScroll = true
                        listState.scrollToItem(fetchedMessages.size - 1)
                    } else if (prepended) {
                        val anchor = (firstVisibleBefore -
                            (if (spinnerWasShown) 1 else 0) + prevFirstIndex)
                            .coerceIn(0, fetchedMessages.size - 1)
                        listState.scrollToItem(anchor, firstOffsetBefore)
                    } else if (appended.isNotEmpty() && prevSize > 0) {
                        val lastVisible = listState.layoutInfo.visibleItemsInfo
                            .lastOrNull()?.index ?: 0
                        val isNearBottom = lastVisible >= prevSize - 2
                        if (isNearBottom) {
                            listState.animateScrollToItem(fetchedMessages.size - 1)
                            unreadNewMessagesCount = 0
                        } else if (newIncoming > 0) {
                            unreadNewMessagesCount += newIncoming
                        }
                    }

                    // Seen + unread cleared while reading, not just on
                    // entry. After scroll logic: the seen write emits a
                    // new snapshot that cancels this collectLatest block.
                    val hasUnseenIncoming = fetchedMessages.any {
                        it.senderId != currentUserId && !it.seen
                    }
                    if (hasUnseenIncoming) {
                        withTimeoutOrNull(10_000) {
                            chatRepository.markAllIncomingSeen(chatId, currentUserId)
                            chatRepository.clearUnreadCount(chatId, currentUserId)
                        }
                    }
                }
        }
    }

    // Vanish/disappearing expiry enforced while the chat stays open.
    LaunchedEffect(messages, gated) {
        if (gated) return@LaunchedEffect
        while (true) {
            val now = System.currentTimeMillis()
            expiryTick = now
            val next = messages.mapNotNull { it.expiresAt?.toDate()?.time }
                .filter { it > now }.minOrNull() ?: break
            delay((next - now).coerceIn(1L, 30_000L))
        }
    }

    // Paginate older only after scrolling away from the top and back.
    LaunchedEffect(listState, gated) {
        if (gated) return@LaunchedEffect
        snapshotFlow { listState.firstVisibleItemIndex }
            .collect { firstIndex ->
                if (firstIndex > 2) paginationArmed = true
                if (firstIndex == 0 && paginationArmed && hasMoreOlder &&
                    !isLoadingOlder && messages.size >= messageLimit
                ) {
                    paginationArmed = false
                    isLoadingOlder = true
                    messageLimit += 40
                }
            }
    }

    // Screenshot block (FLAG_SECURE) only. Toggling it must NOT dispose
    // the vanish cleanup below and delete messages mid-chat.
    DisposableEffect(screenshotBlock) {
        val activity = context as? android.app.Activity
        if (screenshotBlock) {
            activity?.window?.addFlags(
                android.view.WindowManager.LayoutParams.FLAG_SECURE
            )
        }
        // When off, do NOT clear: the lock gate / view-once viewer may
        // own FLAG_SECURE right now.
        onDispose {
            if (screenshotBlock) {
                activity?.window?.clearFlags(
                    android.view.WindowManager.LayoutParams.FLAG_SECURE
                )
            }
        }
    }

    // Screenshot alert (Android 14+). Keyed on chatId/gated: no alert
    // while lock-gated. Vanish cleanup is a SEPARATE effect below:
    // sharing this effect meant gated flipping true (background
    // re-lock) disposed it and deleted seen vanish messages while the
    // user was still in the chat behind the PIN gate.
    DisposableEffect(chatId, gated) {
        val activity = context as? android.app.Activity
        val callbackHolder =
            arrayOfNulls<android.app.Activity.ScreenCaptureCallback>(1)
        if (!gated && activity != null &&
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        ) {
            val captureCallback = android.app.Activity.ScreenCaptureCallback {
                scope.launch {
                    if (stillSameAccount()) {
                        runCatching {
                            chatRepository.sendSystemMessage(
                                chatId, "📸 Screenshot liya gaya"
                            )
                        }
                    }
                }
            }
            // Guarded: missing DETECT_SCREEN_CAPTURE used to crash chat open.
            val registered = runCatching {
                activity.registerScreenCaptureCallback(
                    context.mainExecutor, captureCallback
                )
            }.isSuccess
            if (registered) callbackHolder[0] = captureCallback
        }
        onDispose {
            val activitySnapshot = activity
            val callbackSnapshot = callbackHolder[0]
            if (activitySnapshot != null && callbackSnapshot != null &&
                android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            ) {
                runCatching {
                    activitySnapshot.unregisterScreenCaptureCallback(callbackSnapshot)
                }
            }
        }
    }

    // Vanish cleanup ONLY on truly leaving the chat (chatId change /
    // dispose), never on re-lock, and never under a different account
    // after a switch.
    DisposableEffect(chatId) {
        val ownerUid = currentUserId
        onDispose {
            val authUid = com.google.firebase.auth.FirebaseAuth
                .getInstance().currentUser?.uid
            if (authUid == ownerUid) {
                kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                    runCatching { chatRepository.cleanupVanishSeen(chatId) }
                }
            }
        }
    }

    val partnerName = partnerUser?.fullName?.ifBlank { initialPartnerName } ?: initialPartnerName
    val partnerAvatar = partnerUser?.profileImage?.ifBlank { initialPartnerAvatar } ?: initialPartnerAvatar
    // Partner's hide-last-seen hides online + last-seen in the header.
    val partnerHidesPresence = partnerUser?.hideLastSeen == true
    val isPartnerOnline = partnerUser?.isOnline == true && !partnerHidesPresence
    val partnerStatusText = when {
        partnerTyping -> "typing…"
        partnerHidesPresence -> ""
        isPartnerOnline -> "Online"
        partnerUser?.lastSeen != null -> "Last seen ${formatTimestamp(partnerUser?.lastSeen)}"
        else -> "Offline"
    }
    // Streak flame only while alive. Repo stores UTC dates, so compare
    // in UTC (device-local hid/showed it wrongly near midnight IST).
    val streakAlive = remember(streakLastDate, typingTick) {
        streakAliveUtc(streakLastDate, System.currentTimeMillis())
    }
    val showStreak = streakCount > 0 && streakAlive
    // Expired (vanish/disappearing) messages hidden even between snapshots.
    val visibleMessages = remember(messages, expiryTick, clearedBeforeMs) {
        messages.filter {
            (it.expiresAt?.toDate()?.time ?: Long.MAX_VALUE) > expiryTick &&
                (it.timestamp?.toDate()?.time ?: Long.MAX_VALUE) > clearedBeforeMs
        }
    }
    // Unique LazyColumn keys even for blank/duplicate legacy messageIds.
    val messageKeys = remember(visibleMessages) {
        val seenCounts = mutableMapOf<String, Int>()
        visibleMessages.mapIndexed { index, msg ->
            val base = msg.stableId().ifBlank { "blank_$index" }
            val count = seenCounts.getOrDefault(base, 0)
            seenCounts[base] = count + 1
            if (count == 0) base else "$base#$count"
        }
    }

    fun sendCurrentMessage() {
        if (isSending || chatBlocked) return
        val sentText = inputText
        val sentUri = selectedImageUri
        val sentReply = replyingToMessage
        // View-once only makes sense for photo/video attachments (or a
        // plain text message); never for documents/audio files.
        val sentMime = sentUri?.let {
            context.contentResolver.getType(it)?.lowercase(Locale.US)
        }.orEmpty()
        val sentViewOnce = viewOnceToggle &&
            (sentUri == null || sentMime.startsWith("image/") ||
                sentMime.startsWith("video/"))
        if (sentText.isBlank() && sentUri == null) return
        // Same composer content = same attempt = same clientMessageId,
        // so a retry after timeout/failure cannot duplicate the message.
        // Edited content is a new attempt with a fresh id.
        val fingerprint = listOf(
            sentText, sentUri?.toString().orEmpty(),
            sentReply?.messageId.orEmpty(), sentViewOnce.toString()
        ).joinToString("|")
        if (fingerprint != lastAttemptFingerprint) {
            lastAttemptFingerprint = fingerprint
            clientMessageId = UUID.randomUUID().toString()
            cachedUpload = null
        }
        sendFailed = false
        sendJob = performSendMessage(
            inputText = sentText,
            selectedImageUri = sentUri,
            replyingToMessage = sentReply,
            chatId = chatId,
            context = context,
            chatRepository = chatRepository,
            scope = appScope,
            isSending = isSending,
            onSendingStateChange = { isSending = it },
            viewOnce = sentViewOnce,
            clientMessageId = clientMessageId,
            cachedUpload = cachedUpload
                ?.takeIf { it.first == fingerprint }?.second,
            onUploaded = { cachedUpload = fingerprint to it },
            onProgress = { uploadProgress = it },
            expectedUid = currentUserId,
            onResult = { success ->
                if (success) {
                    // Clear only what was sent; anything typed/picked
                    // during the upload stays in the composer.
                    if (inputText == sentText) inputText = ""
                    if (selectedImageUri == sentUri) selectedImageUri = null
                    if (replyingToMessage == sentReply) replyingToMessage = null
                    if (viewOnceToggle) viewOnceToggle = false
                    clientMessageId = UUID.randomUUID().toString()
                    lastAttemptFingerprint = null
                    cachedUpload = null
                    sendFailed = false
                } else {
                    // Text + attachment stay exactly as they are, with
                    // an honest failed state and a Retry button.
                    sendFailed = true
                }
            }
        )
    }

    // Batch C chat lock: PIN/biometric gate before showing the chat.
    if (gated) {
        com.example.ui.components.LockGate(
            locked = true,
            title = "Ye chat locked hai",
            onBack = onBack
        ) {
            androidx.compose.runtime.SideEffect { chatUnlocked = true }
        }
        return
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        UserAvatar(
                            imageUrl = partnerAvatar,
                            name = partnerName,
                            size = 40.dp,
                            isOnline = isPartnerOnline
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = partnerName,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = partnerStatusText +
                                    if (showStreak) "  •  🔥 $streakCount" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isPartnerOnline || partnerTyping) OnlineGreen else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { startCallFromChat(false) }) {
                        Icon(
                            Icons.Default.Call,
                            contentDescription = "Voice call",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(onClick = { startCallFromChat(true) }) {
                        Icon(
                            Icons.Default.Videocam,
                            contentDescription = "Video call",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    Box {
                        IconButton(onClick = { showChatMenu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Chat options")
                        }
                        DropdownMenu(
                            expanded = showChatMenu,
                            onDismissRequest = { showChatMenu = false }
                        ) {
                            Text(
                                "Disappearing messages",
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                            listOf(0L to "Off", 86400L to "24 hours", 604800L to "7 days")
                                .forEach { (seconds, label) ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(if (disappearingSeconds == seconds) "✓ $label" else label)
                                        },
                                        onClick = {
                                            showChatMenu = false
                                            scope.launch {
                                                val res = chatRepository
                                                    .setDisappearing(chatId, seconds)
                                                if (res.isFailure) {
                                                    Toast.makeText(
                                                        context,
                                                        "Disappearing setting nahi badli",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                            }
                                        }
                                    )
                                }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (vanishMode) "✓ Vanish mode ON"
                                        else "Vanish mode"
                                    )
                                },
                                onClick = {
                                    showChatMenu = false
                                    scope.launch {
                                        val res = chatRepository
                                            .setVanishMode(chatId, !vanishMode)
                                        if (res.isFailure) {
                                            Toast.makeText(
                                                context, "Vanish mode nahi badla",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (screenshotBlock) "✓ Screenshot block ON"
                                        else "Screenshot block"
                                    )
                                },
                                onClick = {
                                    showChatMenu = false
                                    screenshotBlock = !screenshotBlock
                                    prefs.edit()
                                        .putBoolean(
                                            "screenshot_block_$chatId", screenshotBlock
                                        ).apply()
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (chatMuted) "🔔 Unmute notifications"
                                        else "🔕 Mute notifications"
                                    )
                                },
                                onClick = {
                                    showChatMenu = false
                                    chatMuted = !chatMuted
                                    com.example.data.util.V17Prefs.setMuted(
                                        context, chatId, chatMuted
                                    )
                                    Toast.makeText(
                                        context,
                                        if (chatMuted) "🔕 Muted" else "🔔 Unmuted",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("🧹 Clear chat (is phone par)") },
                                onClick = {
                                    showChatMenu = false
                                    com.example.data.util.V17Prefs
                                        .clearChat(context, chatId)
                                    clearedBeforeMs = System.currentTimeMillis()
                                    Toast.makeText(
                                        context, "Chat clear ho gaya",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (com.example.data.util.BatchCPrefs
                                                .chatLocked(context, chatId)
                                        ) "✓ Chat lock ON" else "Chat lock"
                                    )
                                },
                                onClick = {
                                    showChatMenu = false
                                    if (!com.example.data.util.BatchCPrefs.hasPin(context)) {
                                        Toast.makeText(
                                            context,
                                            "Pehle Settings me PIN set karo",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    } else {
                                        val nowLocked = !com.example.data.util.BatchCPrefs
                                            .chatLocked(context, chatId)
                                        com.example.data.util.BatchCPrefs
                                            .setChatLocked(context, chatId, nowLocked)
                                        Toast.makeText(
                                            context,
                                            if (nowLocked) "Chat lock ON 🔒" else "Chat lock OFF",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .imePadding()
                    .navigationBarsPadding()
            ) {
                // v1.7 pinned message banner
                val pinnedMsg = messages.firstOrNull {
                    it.stableId() == pinnedMessageId && !it.deleted
                }
                if (pinnedMsg != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "📌 " + replySnippetFor(pinnedMsg),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(
                                horizontal = 16.dp, vertical = 6.dp
                            )
                        )
                    }
                }
                if (liveLocationMessageId != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(
                                horizontal = 16.dp, vertical = 6.dp
                            )
                        ) {
                            Text(
                                "🔴 Live location share ho rahi hai",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "Stop",
                                style = MaterialTheme.typography.labelLarge
                                    .copy(fontWeight = FontWeight.Bold),
                                modifier = Modifier
                                    .clickable {
                                        val msgId = liveLocationMessageId
                                        liveLocationMessageId = null
                                        liveLocationUntilMs = 0L
                                        scope.launch {
                                            val target = messages.firstOrNull {
                                                it.stableId() == msgId
                                            }
                                            if (target != null) {
                                                val loc = com.example.data.util
                                                    .V17Clients
                                                    .parseLocationMessage(target.text)
                                                if (loc != null) {
                                                    runCatching {
                                                        chatRepository.editMessage(
                                                            chatId, target,
                                                            com.example.data.util
                                                                .V17Clients
                                                                .encodeLocationMessage(
                                                                    loc.lat, loc.lng,
                                                                    System.currentTimeMillis()
                                                                ),
                                                            liveLocationUpdate = true
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    .padding(6.dp)
                            )
                        }
                    }
                }
                if (partnerKeyChanged) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(
                                horizontal = 16.dp, vertical = 10.dp
                            )
                        ) {
                            Text(
                                "⚠️ $partnerName ki security key badal gayi hai " +
                                    "(naya phone/reinstall ho sakta hai). " +
                                    "Purane messages decrypt nahi honge.",
                                style = MaterialTheme.typography.bodyMedium
                                    .copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme
                                    .onErrorContainer
                            )
                            if (keyFingerprint.isNotBlank()) {
                                Text(
                                    "Safety number: $keyFingerprint",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onErrorContainer
                                )
                            }
                            Text(
                                "Samajh gaya",
                                style = MaterialTheme.typography.labelLarge
                                    .copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme
                                    .onErrorContainer,
                                modifier = Modifier
                                    .clickable {
                                        chatRepository
                                            .acknowledgePartnerKeyChange(chatId)
                                        partnerKeyChanged = false
                                    }
                                    .padding(vertical = 6.dp)
                            )
                        }
                    }
                }
                if (chatBlocked) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (iBlockedPartner) {
                                "🚫 Tumne is user ko block kiya hai — message nahi bhej sakte"
                            } else {
                                "🚫 Is user ne tumhe block kiya hai — message nahi bhej sakte"
                            },
                            style = MaterialTheme.typography.bodyMedium
                                .copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(
                                horizontal = 16.dp, vertical = 10.dp
                            )
                        )
                    }
                }
                if (sendFailed && !isSending && !chatBlocked) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(
                                horizontal = 16.dp, vertical = 8.dp
                            )
                        ) {
                            Text(
                                "⚠️ Message send nahi hua",
                                style = MaterialTheme.typography.bodyMedium
                                    .copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "Retry",
                                style = MaterialTheme.typography.labelLarge
                                    .copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier
                                    .clickable { sendCurrentMessage() }
                                    .padding(8.dp)
                            )
                        }
                    }
                }
                if (isSending) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(
                                horizontal = 16.dp, vertical = 8.dp
                            )
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    uploadProgress?.let {
                                        "Bhej raha hai… ${(it * 100).toInt()}%"
                                    } ?: "Bhej raha hai…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme
                                        .onPrimaryContainer
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                val progress = uploadProgress
                                if (progress != null) {
                                    LinearProgressIndicator(
                                        progress = { progress },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                "Cancel",
                                style = MaterialTheme.typography.labelLarge
                                    .copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme
                                    .onPrimaryContainer,
                                modifier = Modifier
                                    .clickable {
                                        sendJob?.cancel()
                                        sendFailed = true
                                        Toast.makeText(
                                            context,
                                            "Send cancel kiya — message yahi rakha hai",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                    .padding(8.dp)
                            )
                        }
                    }
                }
                // Reply preview banner
                AnimatedVisibility(
                    visible = replyingToMessage != null,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    replyingToMessage?.let { replyTarget ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Reply,
                                    contentDescription = "Replying",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (replyTarget.senderId == currentUserId) "Replying to yourself" else "Replying to $partnerName",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = replySnippetFor(replyTarget),
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    onClick = { replyingToMessage = null },
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Cancel reply",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                // Image Attachment Preview Banner
                AnimatedVisibility(
                    visible = selectedImageUri != null,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    selectedImageUri?.let { imageUri ->
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val previewMime = remember(imageUri) {
                                    context.contentResolver.getType(imageUri) ?: ""
                                }
                                if (previewMime.startsWith("image")) {
                                    AsyncImage(
                                        model = imageUri,
                                        contentDescription = "Selected image preview",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(52.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                    )
                                } else {
                                    // Video/PDF/doc: icon, not a blank image box.
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(52.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(
                                                MaterialTheme.colorScheme.surface
                                            )
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.AttachFile,
                                            contentDescription = "Selected file",
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    val mime = remember(imageUri) {
                                        context.contentResolver.getType(imageUri) ?: ""
                                    }
                                    Text(
                                        text = when {
                                            mime.startsWith("image") -> "Photo Attachment Ready"
                                            mime.startsWith("video") -> "Video Attachment Ready"
                                            mime.startsWith("audio") -> "Audio Attachment Ready"
                                            else -> "File Attachment Ready"
                                        },
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                    Text(
                                        text = if (isSending) {
                                            uploadProgress?.let {
                                                "Upload ho raha hai… ${(it * 100).toInt()}%"
                                            } ?: "Upload ho raha hai…"
                                        } else "Send karne par upload hoga",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                    )
                                    if (isSending) {
                                        Spacer(modifier = Modifier.height(6.dp))
                                        val progress = uploadProgress
                                        if (progress != null) {
                                            LinearProgressIndicator(
                                                progress = { progress },
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        } else {
                                            LinearProgressIndicator(
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                    }
                                }
                                IconButton(
                                    // Disabled while sending: removing the
                                    // preview must not pretend to cancel
                                    // an upload that still sends. Use the
                                    // Cancel button in the sending banner.
                                    onClick = { selectedImageUri = null },
                                    enabled = !isSending,
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Remove photo",
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(
                    visible = selectedImageUri != null &&
                        (context.contentResolver.getType(
                            selectedImageUri ?: Uri.EMPTY
                        )?.let {
                            it.startsWith("image/") || it.startsWith("video/")
                        } == true)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "👁 View once",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(checked = viewOnceToggle, onCheckedChange = { viewOnceToggle = it })
                    }
                }

                if (vanishMode) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "👻 Vanish mode ON — seen messages gayab ho jayenge",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp)
                        )
                    }
                }

                pendingVoice?.let { (voiceFile, voiceSeconds) ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Text(
                                "🎤 Voice note send nahi hua",
                                style = MaterialTheme.typography.bodyMedium
                                    .copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "Retry",
                                style = MaterialTheme.typography.labelLarge
                                    .copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier
                                    .clickable(enabled = !isSending) {
                                        uploadVoice(voiceFile, voiceSeconds)
                                    }
                                    .padding(8.dp)
                            )
                            Text(
                                "Delete",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier
                                    .clickable {
                                        voiceFile.delete()
                                        pendingVoice = null
                                    }
                                    .padding(8.dp)
                            )
                        }
                    }
                }

                if (isRecording) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Text(
                                "🔴 Recording " +
                                    String.format("%d:%02d", recordSeconds / 60, recordSeconds % 60),
                                style = MaterialTheme.typography.bodyMedium
                                    .copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "Cancel",
                                style = MaterialTheme.typography.labelLarge
                                    .copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier
                                    .clickable {
                                        voiceFinalized = true
                                        voiceRecorder.onAutoStop = null
                                        voiceRecorder.cancel()
                                        isRecording = false
                                    }
                                    .padding(8.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .size(42.dp)
                                    .clickable { stopAndSendVoice() }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.Send,
                                        contentDescription = "Send voice note",
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Input row with attachment button
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { showStickerPicker = true },
                        enabled = !isSending && !chatBlocked
                    ) {
                        Icon(
                            imageVector = Icons.Default.EmojiEmotions,
                            contentDescription = "Stickers and GIF",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }

                    IconButton(
                        onClick = {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                            )
                        },
                        enabled = !isSending && !chatBlocked,
                        modifier = Modifier.testTag("attach_photo_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.AddPhotoAlternate,
                            contentDescription = "Attach Media",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }

                    IconButton(
                        onClick = {
                            filePickerLauncher.launch("*/*")
                        },
                        enabled = !isSending && !chatBlocked,
                        modifier = Modifier.testTag("attach_file_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.AttachFile,
                            contentDescription = "Attach File",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }

                    IconButton(
                        onClick = { showLocationDialog = true },
                        enabled = !isSending && !chatBlocked
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocationOn,
                            contentDescription = "Share location",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it.take(4000) },
                        enabled = !chatBlocked,
                        placeholder = {
                            Text(
                                when {
                                    chatBlocked -> "Block hai — message nahi bhej sakte"
                                    selectedImageUri != null -> "Add a caption..."
                                    else -> "Type a message..."
                                }
                            )
                        },
                        shape = RoundedCornerShape(24.dp),
                        maxLines = 4,
                        colors = OutlinedTextFieldDefaults.colors(
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                            unfocusedBorderColor = Color.Transparent,
                            focusedBorderColor = MaterialTheme.colorScheme.primary
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            // Same isSending/blank guard as the FAB.
                            onSend = { sendCurrentMessage() }
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("chat_message_input")
                    )

                    Spacer(modifier = Modifier.width(8.dp))

                    val canSend = (inputText.isNotBlank() || selectedImageUri != null) &&
                        !isSending && !chatBlocked

                    FloatingActionButton(
                        onClick = {
                            if (chatBlocked) {
                                Toast.makeText(
                                    context,
                                    "Block hai — message nahi bhej sakte",
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else if (!canSend && !isSending) {
                                // Mic: tap to record, tap again (or send
                                // button in banner) to send.
                                if (isRecording) {
                                    stopAndSendVoice()
                                } else if (
                                    androidx.core.content.ContextCompat
                                        .checkSelfPermission(
                                            context,
                                            android.Manifest.permission.RECORD_AUDIO
                                        ) == android.content.pm.PackageManager
                                        .PERMISSION_GRANTED
                                ) {
                                    startRecording()
                                } else {
                                    micPermissionLauncher.launch(
                                        android.Manifest.permission.RECORD_AUDIO
                                    )
                                }
                            } else if (canSend) {
                                sendCurrentMessage()
                            }
                        },
                        shape = CircleShape,
                        containerColor = if (canSend || isRecording) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = if (canSend || isRecording) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("send_message_button")
                    ) {
                        if (isSending) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = if (canSend) {
                                    Icons.AutoMirrored.Filled.Send
                                } else if (isRecording) {
                                    Icons.Default.Stop
                                } else {
                                    Icons.Default.Mic
                                },
                                contentDescription = if (canSend) "Send" else "Voice note",
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        },
        modifier = Modifier.testTag("chat_conversation_screen")
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                
        ) {
            if (messages.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    UserAvatar(
                        imageUrl = partnerAvatar,
                        name = partnerName,
                        size = 72.dp
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "Say hello to $partnerName!",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Messages and photos are synchronized in real-time.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (isLoadingOlder) {
                        item(key = "loading_older_spinner") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(22.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    items(visibleMessages.size, key = { messageKeys[it] }) { index ->
                        val message = visibleMessages[index]
                        if (message.stableId() == initialUnreadSeparatedMessageId) {
                            UnreadMessagesDivider()
                        }
                        val isMine = message.senderId == currentUserId
                        MessageBubble(
                            message = message,
                            isMine = isMine,
                            currentUserId = currentUserId,
                            onReplyClick = {
                                if (!message.deleted) replyingToMessage = message
                            },
                            onLongPress = { actionMessage = message },
                            onViewOnceOpen = {
                                scope.launch {
                                    runCatching {
                                        chatRepository.markViewOnceOpened(chatId, message)
                                    }
                                }
                            },
                            onImageClick = { url, viewOnce ->
                                viewingImageUrl = url
                                viewingImageViewOnce = viewOnce
                            }
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                }
            }

            // Floating "New Messages ↓" Pill Button
            AnimatedVisibility(
                visible = unreadNewMessagesCount > 0,
                enter = fadeIn() + slideInVertically { it },
                exit = fadeOut() + slideOutVertically { it },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 16.dp)
            ) {
                FloatingActionButton(
                    onClick = {
                        scope.launch {
                            if (visibleMessages.isNotEmpty()) {
                                listState.animateScrollToItem(visibleMessages.size - 1)
                                unreadNewMessagesCount = 0
                            }
                        }
                    },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = RoundedCornerShape(20.dp),
                    elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 6.dp),
                    modifier = Modifier.height(40.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ArrowDownward,
                            contentDescription = "Scroll to bottom",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (unreadNewMessagesCount > 1) "$unreadNewMessagesCount New Messages" else "New Message",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }

            if (showStickerPicker) {
                StickerGifPicker(
                    onPickSticker = { sticker, animated ->
                        // isSending set BEFORE launch: rapid taps cannot
                        // run concurrent sends, and a same-sticker
                        // double-tap no longer reuses the client id
                        // into a false "send nahi hua" toast.
                        if (!isSending && !chatBlocked) {
                            val attempt = attemptClientMessageId(
                                stickerAttemptKey, stickerClientMessageId,
                                sticker + "|" + animated
                            ) { UUID.randomUUID().toString() }
                            stickerAttemptKey = attempt.first
                            stickerClientMessageId = attempt.second
                            val sentStickerClientId = stickerClientMessageId
                            isSending = true
                            appScope.launch {
                                try {
                                    if (!stillSameAccount()) return@launch
                                    val res = runCatching {
                                        chatRepository.sendStickerMessage(
                                            chatId, sticker, animated,
                                            clientMessageId = sentStickerClientId
                                        )
                                    }.getOrNull()
                                    if (res?.isSuccess == true) {
                                        stickerClientMessageId =
                                            UUID.randomUUID().toString()
                                        stickerAttemptKey = null
                                    } else if (stillSameAccount()) {
                                        Toast.makeText(
                                            context, "Sticker send nahi hua", Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                } finally {
                                    isSending = false
                                }
                            }
                        }
                    },
                    onPickGifFile = { gifPickerLauncher.launch("image/gif") },
                    onDismiss = { showStickerPicker = false },
                    onPickGiphy = { item, stickers -> sendGiphy(item, stickers) }
                )
            }

            if (showLocationDialog) {
                com.example.ui.components.LocationShareDialog(
                    onPick = { liveMinutes ->
                        showLocationDialog = false
                        requestLocation(liveMinutes)
                    },
                    onDismiss = { showLocationDialog = false }
                )
            }
            infoMessage?.let { msg ->
                com.example.ui.components.MessageInfoDialog(
                    sentAtMs = msg.timestamp?.toDate()?.time,
                    delivered = msg.delivered,
                    seen = msg.seen,
                    onDismiss = { infoMessage = null }
                )
            }

            actionMessage?.let { msg ->
                val decryptPlaceholder = msg.encrypted &&
                    msg.text == "🔒 Encrypted message"
                MessageActionsDialog(
                    isMine = msg.senderId == currentUserId,
                    // No download of someone else's view-once media, ever.
                    isMedia = msg.messageType != "text" && !msg.deleted &&
                        !msg.viewOnce,
                    viewOnce = msg.viewOnce,
                    messageText = if (msg.viewOnce) "" else msg.text,
                    deleted = msg.deleted,
                    isSystem = msg.messageType == "system",
                    canEdit = msg.senderId == currentUserId &&
                        msg.messageType == "text" && !msg.deleted &&
                        !decryptPlaceholder,
                    onReact = { emoji ->
                        if (msg.deleted) {
                            Toast.makeText(
                                context, "Deleted message par reaction nahi",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            scope.launch {
                                // toggleReaction returns Result: a
                                // Result.failure is not runCatching
                                // success — check the inner Result.
                                val res = runCatching {
                                    chatRepository.toggleReaction(chatId, msg, emoji)
                                }.getOrElse { Result.failure(it) }
                                if (res.isFailure) {
                                    Toast.makeText(
                                        context, "Reaction nahi laga",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    },
                    onReply = {
                        if (msg.deleted) {
                            Toast.makeText(
                                context, "Deleted message ko reply nahi kar sakte",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            replyingToMessage = msg
                        }
                    },
                    onEdit = { editTarget = msg },
                    onDelete = { deleteTarget = msg },
                    onForward = {
                        when {
                            msg.deleted -> Toast.makeText(
                                context, "Deleted message forward nahi hota",
                                Toast.LENGTH_SHORT
                            ).show()
                            msg.viewOnce -> Toast.makeText(
                                context, "View-once message forward nahi hota",
                                Toast.LENGTH_SHORT
                            ).show()
                            decryptPlaceholder -> Toast.makeText(
                                context, "Ye message decrypt nahi hua, forward nahi hoga",
                                Toast.LENGTH_SHORT
                            ).show()
                            else -> forwardTarget = msg
                        }
                    },
                    onDownload = {
                        if (msg.viewOnce) {
                            Toast.makeText(
                                context,
                                "👁 View-once download nahi hota",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            downloadMediaToPhone(
                                context,
                                msg.downloadUrl.ifBlank { msg.fileUrl.ifBlank { msg.imageUrl } },
                                msg.fileName,
                                msg.mimeType
                            )
                        }
                    },
                    onDismiss = { actionMessage = null },
                    starLabel = if (com.example.data.util.V17Prefs
                            .isStarred(context, msg.stableId())
                    ) "⭐  Unstar" else "⭐  Star",
                    onStar = {
                        val starred = com.example.data.util.V17Prefs
                            .toggleStarred(context, msg.stableId())
                        Toast.makeText(
                            context,
                            if (starred) "⭐ Starred" else "Star hataya",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    pinLabel = if (pinnedMessageId == msg.stableId())
                        "📌  Unpin" else "📌  Pin",
                    onPin = {
                        pinnedMessageId =
                            if (pinnedMessageId == msg.stableId()) "" else msg.stableId()
                        com.example.data.util.V17Prefs.setPinned(
                            context, chatId, pinnedMessageId
                        )
                    },
                    onInfo = { infoMessage = msg }
                )
            }

            // Delete-for-everyone confirmation (one mis-tap must not delete).
            deleteTarget?.let { msg ->
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { deleteTarget = null },
                    title = { Text("Message delete karein?") },
                    text = { Text("Ye message sabke liye delete ho jayega.") },
                    confirmButton = {
                        androidx.compose.material3.TextButton(
                            onClick = {
                                deleteTarget = null
                                scope.launch {
                                    val res = runCatching {
                                        chatRepository
                                            .deleteMessageForEveryone(chatId, msg)
                                    }.getOrNull()
                                    if (res == null || res.isFailure) {
                                        Toast.makeText(
                                            context, "Delete nahi hua",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            }
                        ) { Text("Delete") }
                    },
                    dismissButton = {
                        androidx.compose.material3.TextButton(
                            onClick = { deleteTarget = null }
                        ) { Text("Cancel") }
                    }
                )
            }

            editTarget?.let { msg ->
                EditMessageDialog(
                    initialText = msg.text,
                    onSave = { newText ->
                        scope.launch {
                            val res = runCatching {
                                chatRepository.editMessage(chatId, msg, newText)
                            }.getOrNull()
                            if (res == null || res.isFailure) {
                                Toast.makeText(
                                    context, "Edit nahi hua", Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    },
                    onDismiss = { editTarget = null }
                )
            }

            forwardTarget?.let { msg ->
                ForwardPickerDialog(
                    targets = forwardChats,
                    onPick = { targetChatId ->
                        if (forwardInFlight) return@ForwardPickerDialog
                        // Stable id per (message, target): double-tap /
                        // retry after timeout dedupes in the repo
                        // instead of forwarding twice.
                        val attempt = attemptClientMessageId(
                            forwardAttemptKey, forwardClientMessageId,
                            msg.stableId() + "|" + targetChatId
                        ) { UUID.randomUUID().toString() }
                        forwardAttemptKey = attempt.first
                        forwardClientMessageId = attempt.second
                        val sentForwardId = forwardClientMessageId
                        forwardInFlight = true
                        scope.launch {
                            try {
                                val res = runCatching {
                                    chatRepository.forwardMessage(
                                        targetChatId, msg,
                                        clientMessageId = sentForwardId
                                    )
                                }.getOrElse { Result.failure(it) }
                                if (res.isSuccess) {
                                    forwardAttemptKey = null
                                    forwardClientMessageId =
                                        UUID.randomUUID().toString()
                                }
                                Toast.makeText(
                                    context,
                                    if (res.isSuccess) "Forwarded" else "Forward failed",
                                    Toast.LENGTH_SHORT
                                ).show()
                            } finally {
                                forwardInFlight = false
                            }
                        }
                    },
                    onDismiss = { forwardTarget = null }
                )
            }

            // Full Screen Image Modal
            viewingImageUrl?.let { imageUrl ->
                FullScreenImageViewer(
                    imageUrl = imageUrl,
                    onDismiss = { viewingImageUrl = null },
                    viewOnce = viewingImageViewOnce
                )
            }
        }
    }
}

private fun performSendMessage(
    inputText: String,
    selectedImageUri: Uri?,
    replyingToMessage: Message?,
    chatId: String,
    context: android.content.Context,
    chatRepository: ChatRepository,
    scope: kotlinx.coroutines.CoroutineScope,
    isSending: Boolean = false,
    onSendingStateChange: (Boolean) -> Unit,
    viewOnce: Boolean = false,
    clientMessageId: String,
    cachedUpload: com.example.data.util.AttachmentUploadResult? = null,
    onUploaded: (com.example.data.util.AttachmentUploadResult) -> Unit = {},
    onProgress: (Float?) -> Unit = {},
    // Account that started this send. If the auth uid changed while an
    // upload was in flight (account switch), abort before the repo
    // call instead of sending into the old chat as the new account.
    expectedUid: String = "",
    onResult: (Boolean) -> Unit
): kotlinx.coroutines.Job? {
    val textToSend = inputText.trim()
    val imageUriToSend = selectedImageUri
    // Guard shared by FAB and keyboard Send: no concurrent/empty sends.
    // The composer is cleared by the caller ONLY on confirmed success;
    // failure/timeout/offline keeps text + attachment for retry with
    // the same clientMessageId.
    if (isSending || (textToSend.isBlank() && imageUriToSend == null)) {
        return null
    }

    val replyId = replyingToMessage?.messageId.orEmpty()
    val replySnippet = replyingToMessage?.let { replySnippetFor(it) }.orEmpty()
    val appContext = context.applicationContext

    fun accountUnchanged(): Boolean = expectedUid.isBlank() ||
        com.google.firebase.auth.FirebaseAuth.getInstance()
            .currentUser?.uid == expectedUid

    onSendingStateChange(true)
    return scope.launch {
        try {
            if (!accountUnchanged()) return@launch
            val sendRes: Result<Unit>? = if (imageUriToSend != null) {
                val fileResult = cachedUpload ?: run {
                    // Photos: strip EXIF/GPS first. If preparation
                    // fails we abort — the original (with location)
                    // is never uploaded as a fallback.
                    val mime = appContext.contentResolver
                        .getType(imageUriToSend)
                        ?.lowercase(Locale.US).orEmpty()
                    val uploadUri: Uri = if (
                        mime.startsWith("image/") && mime != "image/gif"
                    ) {
                        val prepared = runCatching {
                            com.example.data.util.ImageUtils
                                .preparePhotoForSend(appContext, imageUriToSend)
                        }.getOrNull()
                        if (prepared == null) {
                            Toast.makeText(
                                appContext,
                                "Photo taiyaar nahi hui — message yahi rakha hai, dobara try karo",
                                Toast.LENGTH_LONG
                            ).show()
                            onResult(false)
                            return@launch
                        }
                        prepared
                    } else {
                        imageUriToSend
                    }
                    val uploadRes = com.example.data.util.AttachmentUploadManager
                        .uploadFile(
                            appContext, uploadUri,
                            onProgress = { onProgress(it.coerceIn(0f, 1f)) }
                        )
                    val uploaded = uploadRes.getOrNull()
                    if (uploaded == null) {
                        Toast.makeText(
                            appContext,
                            "Upload failed: " +
                                (uploadRes.exceptionOrNull()?.message ?: "") +
                                " — caption/attachment rakha hai, dobara try karo",
                            Toast.LENGTH_LONG
                        ).show()
                        onResult(false)
                        return@launch
                    }
                    onUploaded(uploaded)
                    uploaded
                }
                if (!accountUnchanged()) return@launch
                withTimeoutOrNull(20_000) {
                    chatRepository.sendMediaMessage(
                        chatId = chatId,
                        fileResult = com.example.data.util.ChatMeFileResult(
                            fileId = fileResult.fileId,
                            fileName = fileResult.fileName,
                            mimeType = fileResult.mimeType,
                            fileSize = fileResult.fileSize,
                            duration = fileResult.duration,
                            fileUrl = fileResult.fileUrl,
                            streamUrl = fileResult.streamUrl,
                            downloadUrl = fileResult.downloadUrl,
                            thumbnailUrl = fileResult.thumbnailUrl
                        ),
                        caption = textToSend,
                        replyToMessageId = replyId,
                        replyToText = replySnippet,
                        viewOnce = viewOnce,
                        clientMessageId = clientMessageId
                    )
                }
            } else {
                if (!accountUnchanged()) return@launch
                withTimeoutOrNull(20_000) {
                    chatRepository.sendMessage(
                        chatId = chatId,
                        text = textToSend,
                        replyToMessageId = replyId,
                        replyToText = replySnippet,
                        viewOnce = viewOnce,
                        clientMessageId = clientMessageId
                    )
                }
            }
            if (!accountUnchanged()) return@launch
            when {
                sendRes == null -> {
                    // Timeout/offline: NOT confirmed, NOT claimed as
                    // queued. Composer stays; retry reuses the same
                    // clientMessageId so it cannot duplicate.
                    Toast.makeText(
                        appContext,
                        "Network slow/offline hai — message confirm nahi hua, yahi rakha hai. Retry dabao",
                        Toast.LENGTH_LONG
                    ).show()
                    onResult(false)
                }
                sendRes.isSuccess -> onResult(true)
                else -> {
                    Toast.makeText(
                        appContext,
                        "Message send nahi hua — text/attachment rakha hai, dobara try karo",
                        Toast.LENGTH_LONG
                    ).show()
                    onResult(false)
                }
            }
        } catch (e: CancellationException) {
            onResult(false)
            throw e
        } catch (e: Exception) {
            Toast.makeText(
                appContext,
                "Message send nahi hua — dobara try karo", Toast.LENGTH_LONG
            ).show()
            onResult(false)
        } finally {
            onProgress(null)
            onSendingStateChange(false)
        }
    }
}

/** Stable identity for keys/separators: document id wins over the field. */
private fun Message.stableId(): String = id.ifBlank { messageId }

/** Reply-quote snippet that never leaks view-once/deleted content. */
private fun replySnippetFor(message: Message): String = when {
    message.deleted -> "🚫 Deleted message"
    message.viewOnce -> "👁 View once"
    message.messageType == "image" -> "📷 Photo"
    message.messageType == "video" -> "🎥 Video"
    message.messageType == "audio" -> "🎵 Voice"
    message.messageType == "gif" -> "🎞 GIF"
    message.messageType == "document" || message.messageType == "file" -> "📄 File"
    message.messageType == "sticker" ||
        message.messageType == "animated_sticker" -> "😀 Sticker"
    else -> message.text.take(50)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageBubble(
    message: Message,
    isMine: Boolean,
    currentUserId: String = "",
    onReplyClick: () -> Unit,
    onLongPress: () -> Unit = {},
    onViewOnceOpen: () -> Unit = {},
    onImageClick: (String, Boolean) -> Unit
) {
    val bubbleContext = LocalContext.current
    var viewOnceRevealed by remember(message.stableId()) { mutableStateOf(false) }
    var viewOnceLoadFailed by remember(message.stableId()) { mutableStateOf(false) }
    // Re-hide when the bubble leaves composition (scroll away / leave
    // chat): revealed view-once must not stay revealed all session.
    DisposableEffect(message.stableId()) {
        onDispose { viewOnceRevealed = false }
    }
    // FLAG_SECURE while revealed view-once media is on screen.
    DisposableEffect(viewOnceRevealed, message.viewOnce) {
        val window = (bubbleContext as? android.app.Activity)?.window
        val alreadySecure = window != null &&
            (window.attributes.flags and
                android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (message.viewOnce && viewOnceRevealed) {
            window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose {
            if (message.viewOnce && viewOnceRevealed && !alreadySecure) {
                window?.clearFlags(
                    android.view.WindowManager.LayoutParams.FLAG_SECURE
                )
            }
        }
    }
    // v1.7: view-once photo/video never shows directly, sender side
    // bhi nahi — sirf placeholder (opened / not opened).
    val viewOnceHidden = message.viewOnce &&
        message.messageType != "text" && !viewOnceRevealed
    val bubbleShape = if (isMine) {
        RoundedCornerShape(
            topStart = 18.dp,
            topEnd = 18.dp,
            bottomStart = 18.dp,
            bottomEnd = 4.dp
        )
    } else {
        RoundedCornerShape(
            topStart = 18.dp,
            topEnd = 18.dp,
            bottomStart = 4.dp,
            bottomEnd = 18.dp
        )
    }

    val bubbleBg = if (isMine) SenderBubbleLight else ReceiverBubbleLight

    val textColor = MaterialTheme.colorScheme.onSurface

    val timeFormatted = message.timestamp?.toDate()?.let {
        SimpleDateFormat("h:mm a", Locale.getDefault()).format(it)
    } ?: "sending..."

    if (message.messageType == "system" || message.system) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                )
            }
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { onReplyClick() },
                onLongClick = {
                    // View-once media: no long-press menu (no forward/
                    // download/share/save), sender and receiver alike.
                    if (!(message.viewOnce &&
                            message.messageType != "text")
                    ) {
                        onLongPress()
                    }
                }
            ),
        horizontalAlignment = if (isMine) Alignment.End else Alignment.Start
    ) {
        if ((message.messageType == "sticker" ||
                message.messageType == "animated_sticker") && !message.deleted
        ) {
            if (message.messageType == "animated_sticker") {
                AnimatedStickerText(message.text.take(16), 76.sp)
            } else {
                Text(message.text.take(16), fontSize = 76.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (message.encrypted) {
                    Text("🔒 ", fontSize = 10.sp)
                }
                Text(
                    text = timeFormatted,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = textColor.copy(alpha = 0.7f)
                )
                if (isMine && message.seen) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Default.DoneAll,
                        contentDescription = "Seen",
                        tint = SeenCyan,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
            ReactionsRow(message.reactions)
            return@Column
        }
        Surface(
            shape = bubbleShape,
            color = bubbleBg,
            modifier = Modifier
                .widthIn(min = 64.dp, max = 290.dp)
                .clip(bubbleShape)
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                // Reply quote (never while view-once media is hidden)
                if (message.replyToText.isNotEmpty() && !viewOnceHidden) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (isMine) Color.White.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp)
                    ) {
                        Text(
                            text = message.replyToText,
                            style = MaterialTheme.typography.bodySmall,
                            color = textColor.copy(alpha = 0.85f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                if (message.deleted) {
                    Text(
                        text = "🚫 This message was deleted",
                        style = MaterialTheme.typography.bodyMedium,
                        color = textColor.copy(alpha = 0.6f)
                    )
                } else if (viewOnceHidden) {
                    val alreadyViewed = currentUserId in message.viewedBy
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !isMine && !alreadyViewed) {
                                viewOnceLoadFailed = false
                                viewOnceRevealed = true
                            }
                    ) {
                        Text(
                            text = when {
                                isMine && message.viewedBy.isNotEmpty() ->
                                    "👁 View once • Opened"
                                isMine -> "👁 View once • Not opened yet"
                                alreadyViewed -> "👁 Viewed"
                                viewOnceLoadFailed -> "👁 Photo load nahi hui — dobara tap karo"
                                else -> "👁 1 baar dekho — tap karo"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = textColor,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 18.dp)
                        )
                    }
                } else {
                // Render Media Attachment
                when (message.messageType) {
                    "video" -> {
                        com.example.ui.components.InlineVideoPlayer(
                            videoUrl = message.fileUrl.ifBlank { message.streamUrl.ifBlank { message.imageUrl } },
                            thumbnailUrl = message.thumbnailUrl,
                            modifier = Modifier.fillMaxWidth().height(200.dp)
                        )
                        if (message.text.isNotBlank()) Spacer(modifier = Modifier.height(6.dp))
                    }
                    "audio" -> {
                        VoiceNoteBubble(
                            audioUrl = message.fileUrl.ifBlank { message.streamUrl },
                            durationSec = message.duration,
                            isMine = isMine,
                            viewOnce = message.viewOnce
                        )
                        if (message.text.isNotBlank()) Spacer(modifier = Modifier.height(6.dp))
                    }
                    "document", "file" -> {
                        if (message.mimeType.startsWith("audio/")) {
                            com.example.ui.components.AudioFilePlayer(
                                audioUrl = message.fileUrl.ifBlank { message.streamUrl },
                                fileName = message.fileName
                            )
                        } else {
                        com.example.ui.components.DocumentBubbleContent(
                            downloadUrl = message.downloadUrl.ifBlank { message.fileUrl },
                            fileName = message.fileName,
                            fileSize = message.fileSize,
                            mimeType = message.mimeType,
                            isMine = isMine,
                            viewOnce = message.viewOnce
                        )
                        }
                        if (message.text.isNotBlank()) Spacer(modifier = Modifier.height(6.dp))
                    }
                    "image", "gif" -> {
                        val fullUrl = message.fileUrl.ifBlank { message.imageUrl.ifBlank { message.thumbnailUrl } }
                        // Thumbnail in the bubble (GIF keeps full file so
                        // it animates); full image only in the viewer.
                        val displayUrl = if (message.messageType == "gif") {
                            fullUrl
                        } else {
                            message.thumbnailUrl.ifBlank { fullUrl }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(200.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.Black.copy(alpha = 0.2f))
                                .clickable(enabled = fullUrl.isNotBlank()) {
                                    onImageClick(fullUrl, message.viewOnce)
                                }
                        ) {
                            AsyncImage(
                                model = displayUrl,
                                onSuccess = {
                                    if (message.viewOnce && viewOnceRevealed) {
                                        onViewOnceOpen()
                                    }
                                },
                                onError = {
                                    if (message.viewOnce && viewOnceRevealed) {
                                        viewOnceLoadFailed = true
                                        viewOnceRevealed = false
                                    }
                                },
                                contentDescription = "Shared photo",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                            Surface(
                                shape = CircleShape,
                                color = Color.Black.copy(alpha = 0.5f),
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Image,
                                    contentDescription = "Tap to expand",
                                    tint = Color.White,
                                    modifier = Modifier
                                        .padding(6.dp)
                                        .size(16.dp)
                                )
                            }
                        }
                        if (message.text.isNotBlank()) Spacer(modifier = Modifier.height(6.dp))
                    }
                    else -> {
                        if (message.imageUrl.isNotBlank()) {
                            val fullUrl = message.imageUrl.ifBlank { message.thumbnailUrl }
                            val displayUrl = message.thumbnailUrl.ifBlank { fullUrl }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(200.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.Black.copy(alpha = 0.2f))
                                    .clickable(enabled = fullUrl.isNotBlank()) {
                                    onImageClick(fullUrl, message.viewOnce)
                                }
                            ) {
                                AsyncImage(
                                    model = displayUrl,
                                    contentDescription = "Shared photo",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            if (message.text.isNotBlank()) Spacer(modifier = Modifier.height(6.dp))
                        }
                    }
                }

                }

                // Message text / caption (hidden with view-once media)
                if (!message.deleted && !viewOnceHidden && message.text.isNotBlank()) {
                    com.example.ui.components.MessageTextWithPreview(
                        text = message.text,
                        textColor = textColor
                    )
                }

                Spacer(modifier = Modifier.height(3.dp))

                // Time and status ticks
                Row(
                    modifier = Modifier.align(Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (message.edited && !message.deleted) {
                        Text(
                            text = "edited  ",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = textColor.copy(alpha = 0.7f)
                        )
                    }
                    if (message.vanish) {
                        Text(
                            text = "👻 ",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = textColor.copy(alpha = 0.7f)
                        )
                    }
                    if (message.encrypted) {
                        Text(
                            text = "🔒 ",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = textColor.copy(alpha = 0.7f)
                        )
                    }
                    Text(
                        text = timeFormatted,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = textColor.copy(alpha = 0.7f)
                    )

                    if (isMine) {
                        Spacer(modifier = Modifier.width(4.dp))
                        when {
                            message.seen -> {
                                Icon(
                                    imageVector = Icons.Default.DoneAll,
                                    contentDescription = "Seen",
                                    tint = SeenCyan,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                            message.delivered -> {
                                Icon(
                                    imageVector = Icons.Default.DoneAll,
                                    contentDescription = "Delivered",
                                    tint = textColor.copy(alpha = 0.7f),
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                            else -> {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Sent",
                                    tint = textColor.copy(alpha = 0.7f),
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
        if (!message.deleted) ReactionsRow(message.reactions)
    }
}

@Composable
fun UnreadMessagesDivider() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
        )
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.padding(horizontal = 12.dp)
        ) {
            Text(
                text = "Unread Messages",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                ),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
        )
    }
}
