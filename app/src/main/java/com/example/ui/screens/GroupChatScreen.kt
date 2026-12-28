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
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.Poll
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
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
import com.example.data.model.Group
import com.example.data.model.GroupMessage
import com.example.data.model.User
import com.example.data.repository.GroupRepository
import com.example.ui.components.EditMessageDialog
import com.example.ui.components.ForwardPickerDialog
import com.example.ui.components.FullScreenImageViewer
import com.example.ui.components.MessageActionsDialog
import com.example.ui.components.ReactionsRow
import com.example.ui.components.downloadMediaToPhone
import com.example.ui.components.UserAvatar
import com.example.ui.components.attemptClientMessageId
import com.example.ui.components.isTypingFresh
import com.example.ui.theme.ReceiverBubbleLight
import com.example.ui.theme.SeenCyan
import com.example.ui.theme.SenderBubbleLight
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID

@Composable
fun GroupChatScreen(
    groupId: String,
    initialGroupName: String,
    initialGroupImage: String,
    currentUser: User,
    groupRepository: GroupRepository,
    onOpenGroupInfo: (groupId: String) -> Unit,
    onBack: () -> Unit
) {
    // Keyed by groupId: two-pane switching must not leak draft/reply/
    // messages from the previous group into this one.
    key(groupId) {
        GroupChatContent(
            groupId, initialGroupName, initialGroupImage, currentUser,
            groupRepository, onOpenGroupInfo, onBack
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun GroupChatContent(
    groupId: String,
    initialGroupName: String,
    initialGroupImage: String,
    currentUser: User,
    groupRepository: GroupRepository,
    onOpenGroupInfo: (groupId: String) -> Unit,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var groupDetails by remember { mutableStateOf<Group?>(null) }
    var messages by remember { mutableStateOf<List<GroupMessage>>(emptyList()) }
    var inputText by remember { mutableStateOf("") }
    var replyingToMessage by remember { mutableStateOf<GroupMessage?>(null) }
    var selectedImageUri by remember { mutableStateOf<Uri?>(null) }
    var isSending by remember { mutableStateOf(false) }
    var viewingImageUrl by remember { mutableStateOf<String?>(null) }
    var actionMessage by remember { mutableStateOf<GroupMessage?>(null) }
    var editTarget by remember { mutableStateOf<GroupMessage?>(null) }
    var forwardTarget by remember { mutableStateOf<GroupMessage?>(null) }
    var viewOnceToggle by remember { mutableStateOf(false) }
    var showGroupMenu by remember { mutableStateOf(false) }
    var showPollDialog by remember { mutableStateOf(false) }
    // v1.7 state
    var showStickerPicker by remember { mutableStateOf(false) }
    var showLocationDialog by remember { mutableStateOf(false) }
    var pendingLiveMinutes by remember { mutableStateOf<Long?>(null) }
    var liveLocationMessageId by remember { mutableStateOf<String?>(null) }
    var liveLocationUntilMs by remember { mutableLongStateOf(0L) }
    var infoMessage by remember { mutableStateOf<GroupMessage?>(null) }
    var groupMuted by remember(groupId) {
        mutableStateOf(com.example.data.util.V17Prefs.isMuted(context, groupId))
    }
    var clearedBeforeMs by remember(groupId) {
        mutableLongStateOf(com.example.data.util.V17Prefs.clearedBeforeMs(context, groupId))
    }
    var pinnedMessageId by remember(groupId) {
        mutableStateOf(com.example.data.util.V17Prefs.pinnedMessageId(context, groupId))
    }
    var pendingVotes by remember(groupId) { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var forwardChats by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    val chatRepository = remember { com.example.data.repository.ChatRepository(context) }

    var messageLimit by remember { mutableStateOf(40L) }
    var isLoadingOlder by remember { mutableStateOf(false) }
    var hasMoreOlder by remember { mutableStateOf(true) }
    var initialUnreadSeparatedMessageId by remember { mutableStateOf<String?>(null) }
    var hasInitializedScroll by remember { mutableStateOf(false) }
    var unreadNewMessagesCount by remember { mutableStateOf(0) }
    var separatorResolved by remember { mutableStateOf(false) }
    var initialUnreadCount by remember { mutableStateOf<Long?>(null) }
    var paginationArmed by remember { mutableStateOf(false) }
    var expiryTick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var deleteTarget by remember { mutableStateOf<GroupMessage?>(null) }
    var isCreatingPoll by remember { mutableStateOf(false) }
    // Application-scoped send scope: leaving the group must not cancel
    // an in-flight upload/send. Keyed by account: on account switch
    // the old scope is cancelled so no send executes under the NEW
    // auth uid into the old group; performSendGroupMessage also
    // re-checks the uid before every repo call.
    val appScope = remember(currentUser.uid) {
        kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() +
                kotlinx.coroutines.Dispatchers.Main.immediate
        )
    }
    DisposableEffect(currentUser.uid, appScope) {
        onDispose {
            val authUid = com.google.firebase.auth.FirebaseAuth
                .getInstance().currentUser?.uid
            if (authUid != currentUser.uid) {
                appScope.coroutineContext[
                    kotlinx.coroutines.Job
                ]?.cancel()
            }
        }
    }
    fun stillSameAccount(): Boolean =
        com.google.firebase.auth.FirebaseAuth.getInstance()
            .currentUser?.uid == currentUser.uid
    var uploadProgress by remember(groupId) { mutableStateOf<Float?>(null) }
    var sendFailed by remember(groupId) { mutableStateOf(false) }
    var sendJob by remember(groupId) {
        mutableStateOf<kotlinx.coroutines.Job?>(null)
    }
    // Stable client message id per attempt (retry-safe, no duplicates).
    var clientMessageId by remember(groupId) {
        mutableStateOf(UUID.randomUUID().toString())
    }
    var lastAttemptFingerprint by remember(groupId) {
        mutableStateOf<String?>(null)
    }
    var cachedUpload by remember(groupId) {
        mutableStateOf<Pair<String,
            com.example.data.util.AttachmentUploadResult>?>(null)
    }
    var viewingImageViewOnce by remember(groupId) { mutableStateOf(false) }
    var forwardAttemptKey by remember(groupId) {
        mutableStateOf<String?>(null)
    }
    var forwardClientMessageId by remember(groupId) {
        mutableStateOf(UUID.randomUUID().toString())
    }
    var forwardInFlight by remember(groupId) { mutableStateOf(false) }
    var pollAttemptKey by remember(groupId) { mutableStateOf<String?>(null) }
    var pollClientMessageId by remember(groupId) {
        mutableStateOf(UUID.randomUUID().toString())
    }
    var typingTick by remember(groupId) {
        mutableLongStateOf(System.currentTimeMillis())
    }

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

    // Observe group details in real time
    LaunchedEffect(groupId) {
        if (groupId.isNotEmpty()) {
            groupRepository.observeGroup(groupId)
                .catch { /* listener error must not crash the chat */ }
                .collectLatest { updatedGroup ->
                    // Capture unread before the clear below lands, for the
                    // "Unread Messages" separator (group seen is never set).
                    if (initialUnreadCount == null && updatedGroup != null) {
                        initialUnreadCount =
                            updatedGroup.unreadCount[currentUser.uid] ?: 0L
                    }
                    groupDetails = updatedGroup
                }
        }
    }

    // Clear group unread + mark messages seen (seenBy) upon opening,
    // and clean expired. markGroupMessagesSeen also clears unread and
    // respects hide-seen.
    LaunchedEffect(groupId) {
        if (groupId.isNotEmpty()) {
            withTimeoutOrNull(10_000) {
                groupRepository.markGroupMessagesSeen(groupId)
                groupRepository.cleanupExpiredGroupMessages(groupId)
            }
        }
    }

    // Typing display expiry tick (3s heartbeat, stale after 6s).
    LaunchedEffect(groupId) {
        while (true) {
            typingTick = System.currentTimeMillis()
            delay(1_000)
        }
    }

    LaunchedEffect(currentUser.uid) {
        chatRepository.observeUserChats(currentUser.uid)
            .catch { }
            .collectLatest { chats ->
                forwardChats = chats
                    .filter { it.chatId.isNotBlank() }
                    .distinctBy { it.chatId }
                    .map { chat ->
                        val otherUid = chat.participants.firstOrNull { it != currentUser.uid } ?: ""
                        val name = chat.participantDetails[otherUid]?.get("name")
                            ?.ifBlank { null } ?: "Chat"
                        chat.chatId to name
                    }
            }
    }

    // Observe group messages with pagination limit
    LaunchedEffect(groupId, messageLimit) {
        if (groupId.isNotEmpty()) {
            groupRepository.observeGroupMessages(groupId, limit = messageLimit)
                .catch { }
                .collectLatest { fetchedMessages ->
                    val prevMessages = messages
                    val prevSize = prevMessages.size
                    val newSize = fetchedMessages.size
                    val firstVisibleBefore = listState.firstVisibleItemIndex
                    val firstOffsetBefore = listState.firstVisibleItemScrollOffset
                    val spinnerWasShown = isLoadingOlder

                    if (!separatorResolved && initialUnreadCount != null) {
                        separatorResolved = true
                        val unread = initialUnreadCount ?: 0L
                        if (unread > 0 && fetchedMessages.isNotEmpty()) {
                            val idx = (fetchedMessages.size - unread)
                                .toInt().coerceAtLeast(0)
                            initialUnreadSeparatedMessageId =
                                fetchedMessages[idx].stableId()
                        }
                    }

                    val prevFirstIndex = if (prevMessages.isEmpty()) -1 else
                        fetchedMessages.indexOfFirst {
                            it.stableId() == prevMessages.first().stableId()
                        }
                    val prepended = prevFirstIndex > 0 && newSize > prevSize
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
                    val newIncoming = appended.count { it.senderId != currentUser.uid }

                    messages = fetchedMessages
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
                            // Older pages / own sends never count as new.
                            unreadNewMessagesCount += newIncoming
                        }
                    }

                    // Seen + unread cleared while reading, not just on
                    // open (after scroll: the write re-emits and
                    // cancels us; the re-emit has no new incoming, so
                    // this cannot loop).
                    if (newIncoming > 0) {
                        withTimeoutOrNull(10_000) {
                            groupRepository.markGroupMessagesSeen(groupId)
                        }
                    }
                }
        }
    }

    // Disappearing-message expiry enforced while the group stays open.
    LaunchedEffect(messages) {
        while (true) {
            val now = System.currentTimeMillis()
            expiryTick = now
            val next = messages.mapNotNull { it.expiresAt?.toDate()?.time }
                .filter { it > now }.minOrNull() ?: break
            delay((next - now).coerceIn(1L, 30_000L))
        }
    }

    // Paginate older only after scrolling away from the top and back.
    LaunchedEffect(listState) {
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

    // Match repo adminsOf(): adminIds is the only truth once present;
    // creator counts only for legacy groups with no admin list. (A
    // demoted creator previously saw admin controls that always
    // failed in the repo.)
    val isGroupAdmin = groupDetails?.let { g ->
        if (g.adminIds.isNotEmpty()) currentUser.uid in g.adminIds
        else g.createdBy == currentUser.uid
    } == true
    // Typing members (fresh heartbeats, not me). Names from message
    // sender names where known; group doc has no member name map.
    val typingNames = remember(groupDetails, messages, typingTick) {
        val nameByUid = messages
            .filter { it.senderName.isNotBlank() }
            .associate { it.senderId to it.senderName }
        groupDetails?.typing.orEmpty()
            .filter { (uid, at) ->
                uid != currentUser.uid && isTypingFresh(at, typingTick)
            }
            .keys.map { nameByUid[it] ?: "Koi" }
    }
    val typingText = when {
        typingNames.isEmpty() -> ""
        typingNames.size == 1 -> "${typingNames[0]} typing…"
        typingNames.size == 2 ->
            "${typingNames[0]}, ${typingNames[1]} typing…"
        else -> "${typingNames.size} log typing…"
    }
    // onlyAdminsMessage blocks text, media, polls and disappearing changes.
    val messagingBlocked = groupDetails?.onlyAdminsMessage == true && !isGroupAdmin
    val visibleMessages = remember(messages, expiryTick, clearedBeforeMs) {
        messages.filter {
            (it.expiresAt?.toDate()?.time ?: Long.MAX_VALUE) > expiryTick &&
                (it.timestamp?.toDate()?.time ?: Long.MAX_VALUE) > clearedBeforeMs
        }
    }
    val messageKeys = remember(visibleMessages) {
        val seenCounts = mutableMapOf<String, Int>()
        visibleMessages.mapIndexed { index, msg ->
            val base = msg.stableId().ifBlank { "blank_$index" }
            val count = seenCounts.getOrDefault(base, 0)
            seenCounts[base] = count + 1
            if (count == 0) base else "$base#$count"
        }
    }

    // Typing heartbeat send: debounced, repeats while text stays,
    // cleared when composer empties or messaging is blocked.
    LaunchedEffect(inputText.isNotBlank(), messagingBlocked) {
        if (messagingBlocked || inputText.isBlank()) {
            if (stillSameAccount()) {
                runCatching { groupRepository.setGroupTyping(groupId, false) }
            }
            return@LaunchedEffect
        }
        delay(300)
        while (stillSameAccount()) {
            runCatching { groupRepository.setGroupTyping(groupId, true) }
            delay(3_000)
        }
    }
    DisposableEffect(groupId) {
        onDispose {
            if (stillSameAccount()) {
                appScope.launch {
                    runCatching {
                        groupRepository.setGroupTyping(groupId, false)
                    }
                }
            }
        }
    }

    // v1.7 Batch D: group call (mesh, max 4 total incl. caller).
    var pendingCallVideo by remember { mutableStateOf<Boolean?>(null) }
    fun launchGroupCall(isVideo: Boolean) {
        val callees = (groupDetails?.members ?: emptyList())
            .filter { it != currentUser.uid }
            .take(com.example.call.MAX_CALL_PARTICIPANTS - 1)
        if (callees.isEmpty()) {
            Toast.makeText(
                context, "Group me call karne ke liye koi nahi hai",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        if ((groupDetails?.members?.size ?: 0) >
            com.example.call.MAX_CALL_PARTICIPANTS
        ) {
            Toast.makeText(
                context,
                "Group call me abhi max 4 log (tum + 3) — pehle 3 members ko call jayegi",
                Toast.LENGTH_LONG
            ).show()
        }
        scope.launch {
            com.example.call.CallManager.startCall(
                context = context.applicationContext,
                chatId = "",
                groupId = groupId,
                calleeIds = callees,
                calleeNames = callees.map { "" },
                isVideo = isVideo,
                myUid = currentUser.uid,
                myName = currentUser.fullName,
                myImage = currentUser.profileImage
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
            launchGroupCall(isVideo)
        } else if (isVideo != null) {
            Toast.makeText(
                context, "Call ke liye mic permission chahiye",
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    fun startGroupCall(isVideo: Boolean) {
        val needed = mutableListOf(android.Manifest.permission.RECORD_AUDIO)
        if (isVideo) needed.add(android.Manifest.permission.CAMERA)
        val missing = needed.filter {
            androidx.core.content.ContextCompat.checkSelfPermission(
                context, it
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            launchGroupCall(isVideo)
        } else {
            pendingCallVideo = isVideo
            callPermissionLauncher.launch(missing.toTypedArray())
        }
    }

    // v1.7 helpers: location + GIPHY (rules-compatible encodings).
    fun sendLocationNow(liveMinutes: Long?) {
        if (isSending || messagingBlocked) return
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
                val res = groupRepository.sendGroupMessage(
                    currentUser, groupId, text, clientMessageId = clientId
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
                groupRepository.editGroupMessage(
                    groupId, target, text, liveLocationUpdate = true
                )
            }
        }
        if (liveLocationMessageId == msgId) {
            liveLocationMessageId = null
            liveLocationUntilMs = 0L
        }
    }
    fun sendGiphy(item: com.example.data.util.GiphyItem, stickers: Boolean) {
        if (isSending || messagingBlocked) return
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
                        val res = groupRepository.sendGroupMediaMessage(
                            sender = currentUser,
                            groupId = groupId,
                            fileResult = com.example.data.util.ChatMeFileResult(
                                fileId = fr.fileId, fileName = fr.fileName,
                                mimeType = "image/gif", fileSize = fr.fileSize,
                                duration = fr.duration, fileUrl = fr.fileUrl,
                                streamUrl = fr.streamUrl,
                                downloadUrl = fr.downloadUrl,
                                thumbnailUrl = fr.thumbnailUrl
                            ),
                            clientMessageId = UUID.randomUUID().toString(),
                            forceMessageType = "gif"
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

    fun sendCurrentGroupMessage() {
        if (isSending || messagingBlocked) return
        val sentText = inputText
        val sentUri = selectedImageUri
        val sentReply = replyingToMessage
        val sentMime = sentUri?.let {
            context.contentResolver.getType(it)?.lowercase(Locale.US)
        }.orEmpty()
        val sentViewOnce = viewOnceToggle &&
            (sentUri == null || sentMime.startsWith("image/") ||
                sentMime.startsWith("video/"))
        if (sentText.isBlank() && sentUri == null) return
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
        sendJob = performSendGroupMessage(
            inputText = sentText,
            selectedImageUri = sentUri,
            replyingToMessage = sentReply,
            groupId = groupId,
            currentUser = currentUser,
            context = context,
            groupRepository = groupRepository,
            scope = appScope,
            isSending = isSending,
            messagingBlocked = messagingBlocked,
            onSendingStateChange = { isSending = it },
            viewOnce = sentViewOnce,
            clientMessageId = clientMessageId,
            cachedUpload = cachedUpload
                ?.takeIf { it.first == fingerprint }?.second,
            onUploaded = { cachedUpload = fingerprint to it },
            onProgress = { uploadProgress = it },
            expectedUid = currentUser.uid,
            onResult = { success ->
                if (success) {
                    if (inputText == sentText) inputText = ""
                    if (selectedImageUri == sentUri) selectedImageUri = null
                    if (replyingToMessage == sentReply) replyingToMessage = null
                    if (viewOnceToggle) viewOnceToggle = false
                    clientMessageId = UUID.randomUUID().toString()
                    lastAttemptFingerprint = null
                    cachedUpload = null
                    sendFailed = false
                } else {
                    sendFailed = true
                }
            }
        )
    }

    val activeName = groupDetails?.groupName?.ifBlank { initialGroupName } ?: initialGroupName
    val activeImage = groupDetails?.groupImage?.ifBlank { initialGroupImage } ?: initialGroupImage
    val memberCount = groupDetails?.members?.size?.toLong()
        ?: groupDetails?.memberCount ?: 0L

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable { onOpenGroupInfo(groupId) }
                    ) {
                        UserAvatar(
                            imageUrl = activeImage,
                            name = activeName,
                            size = 40.dp
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = activeName,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = typingText.ifBlank {
                                    "$memberCount members"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (typingText.isNotBlank()) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme
                                        .onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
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
                    IconButton(onClick = { startGroupCall(false) }) {
                        Icon(
                            Icons.Default.Call,
                            contentDescription = "Group voice call",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(onClick = { startGroupCall(true) }) {
                        Icon(
                            Icons.Default.Videocam,
                            contentDescription = "Group video call",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = { onOpenGroupInfo(groupId) },
                        modifier = Modifier.testTag("group_info_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = "Group Info",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    Box {
                        IconButton(onClick = { showGroupMenu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Group options")
                        }
                        DropdownMenu(
                            expanded = showGroupMenu,
                            onDismissRequest = { showGroupMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("📊 Poll banao") },
                                onClick = {
                                    showGroupMenu = false
                                    if (messagingBlocked) {
                                        Toast.makeText(
                                            context,
                                            "Sirf admins message bhej sakte hain",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    } else {
                                        showPollDialog = true
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (groupMuted) "🔔 Unmute notifications"
                                        else "🔕 Mute notifications"
                                    )
                                },
                                onClick = {
                                    showGroupMenu = false
                                    groupMuted = !groupMuted
                                    com.example.data.util.V17Prefs.setMuted(
                                        context, groupId, groupMuted
                                    )
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("🧹 Clear chat (is phone par)") },
                                onClick = {
                                    showGroupMenu = false
                                    com.example.data.util.V17Prefs
                                        .clearChat(context, groupId)
                                    clearedBeforeMs = System.currentTimeMillis()
                                    Toast.makeText(
                                        context, "Chat clear ho gaya",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            )
                            Text(
                                "Disappearing messages",
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                            listOf(0L to "Off", 86400L to "24 hours", 604800L to "7 days")
                                .forEach { (seconds, label) ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if ((groupDetails?.disappearingSeconds ?: 0L) == seconds)
                                                    "✓ $label" else label
                                            )
                                        },
                                        onClick = {
                                            showGroupMenu = false
                                            if (messagingBlocked) {
                                                Toast.makeText(
                                                    context,
                                                    "Sirf admins ye setting badal sakte hain",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            } else {
                                                scope.launch {
                                                    val res = groupRepository
                                                        .setGroupDisappearing(groupId, seconds)
                                                    if (res.isFailure) {
                                                        Toast.makeText(
                                                            context,
                                                            "Disappearing setting nahi badli",
                                                            Toast.LENGTH_SHORT
                                                        ).show()
                                                    }
                                                }
                                            }
                                        }
                                    )
                                }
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
                if (sendFailed && !isSending && !messagingBlocked) {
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
                                    .clickable { sendCurrentGroupMessage() }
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
                // Reply banner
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
                                        text = if (replyTarget.senderId == currentUser.uid) "Replying to yourself" else "Replying to ${replyTarget.senderName}",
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

                // Image Attachment Banner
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

                // Input bar with photo button
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { showStickerPicker = true },
                        enabled = !isSending && !messagingBlocked
                    ) {
                        Icon(
                            imageVector = Icons.Default.EmojiEmotions,
                            contentDescription = "Stickers and GIF",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = {
                            if (messagingBlocked) {
                                Toast.makeText(
                                    context,
                                    "Sirf admins message bhej sakte hain",
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                showPollDialog = true
                            }
                        },
                        enabled = !isSending,
                        modifier = Modifier.testTag("attach_group_poll_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Poll,
                            contentDescription = "Create poll",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = { showLocationDialog = true },
                        enabled = !isSending && !messagingBlocked
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocationOn,
                            contentDescription = "Share location",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                            )
                        },
                        enabled = !isSending && !messagingBlocked,
                        modifier = Modifier.testTag("attach_group_media_button")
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
                        enabled = !isSending && !messagingBlocked,
                        modifier = Modifier.testTag("attach_group_file_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.AttachFile,
                            contentDescription = "Attach File",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it.take(4000) },
                        placeholder = {
                            Text(
                                when {
                                    messagingBlocked ->
                                        "Sirf admins message bhej sakte hain"
                                    selectedImageUri != null -> "Add a caption..."
                                    else -> "Message group..."
                                }
                            )
                        },
                        enabled = !messagingBlocked,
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
                            // Same guard as FAB: isSending + onlyAdminsMessage.
                            onSend = { sendCurrentGroupMessage() }
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("group_message_input")
                    )

                    Spacer(modifier = Modifier.width(8.dp))

                    val canSend = (inputText.isNotBlank() || selectedImageUri != null) &&
                        !isSending && !messagingBlocked

                    FloatingActionButton(
                        onClick = {
                            if (canSend) {
                                sendCurrentGroupMessage()
                            }
                        },
                        shape = CircleShape,
                        containerColor = if (canSend) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = if (canSend) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("send_group_message_button")
                    ) {
                        if (isSending) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Send",
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        },
        modifier = Modifier.testTag("group_chat_screen")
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
                        imageUrl = activeImage,
                        name = activeName,
                        size = 76.dp
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "Welcome to $activeName!",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Send a message or photo to kick off the group conversation.",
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
                        item(key = "group_loading_older") {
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
                            GroupUnreadMessagesDivider()
                        }
                        val isMine = message.senderId == currentUser.uid
                        if (message.messageType == "poll" && !message.deleted) {
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = if (isMine) Alignment.CenterEnd else Alignment.CenterStart
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(0.85f)
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(
                                            if (isMine) Color(0xFFFFE9A8)
                                            else MaterialTheme.colorScheme.surface
                                        )
                                        // Long-press = same actions as any
                                        // message (react/reply/delete own
                                        // poll); option taps still vote.
                                        .combinedClickable(
                                            onClick = {},
                                            onLongClick = {
                                                actionMessage = message
                                            }
                                        )
                                        .padding(12.dp)
                                ) {
                                    Column {
                                        if (!isMine && message.senderName.isNotBlank()) {
                                            Text(
                                                message.senderName,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Spacer(modifier = Modifier.height(4.dp))
                                        }
                                        com.example.ui.components.PollBubble(
                                            message = message,
                                            currentUid = currentUser.uid,
                                            pendingVote = pendingVotes[message.messageId.ifBlank { message.id }],
                                            onVote = { index ->
                                                val pollKey = message.messageId.ifBlank { message.id }
                                                if (index in message.pollOptions.indices &&
                                                    !message.deleted &&
                                                    pollKey !in pendingVotes
                                                ) {
                                                    pendingVotes = pendingVotes + (pollKey to index)
                                                    scope.launch {
                                                        // votePollResult:
                                                        // votePoll swallows
                                                        // failures, and a
                                                        // Result.failure is
                                                        // not runCatching
                                                        // success.
                                                        val res = runCatching {
                                                            groupRepository
                                                                .votePollResult(
                                                                    groupId,
                                                                    message,
                                                                    index
                                                                )
                                                        }.getOrElse {
                                                            Result.failure(it)
                                                        }
                                                        pendingVotes = pendingVotes - pollKey
                                                        if (res.isFailure) {
                                                            Toast.makeText(
                                                                context, "Vote nahi laga",
                                                                Toast.LENGTH_SHORT
                                                            ).show()
                                                        }
                                                    }
                                                }
                                            }
                                        )
                                        if (message.reactions.isNotEmpty()) {
                                            ReactionsRow(message.reactions)
                                        }
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                        } else GroupMessageBubble(
                            message = message,
                            isMine = isMine,
                            currentUserId = currentUser.uid,
                            onReplyClick = {
                                if (!message.deleted) replyingToMessage = message
                            },
                            onLongPress = { actionMessage = message },
                            onViewOnceOpen = {
                                scope.launch {
                                    runCatching {
                                        groupRepository.markGroupViewOnceOpened(
                                            groupId, message
                                        )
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
                com.example.ui.components.StickerGifPicker(
                    onPickSticker = { sticker, animated ->
                        if (!isSending && !messagingBlocked) {
                            isSending = true
                            appScope.launch {
                                try {
                                    val res = groupRepository
                                        .sendGroupStickerMessage(
                                            currentUser, groupId, sticker,
                                            animated,
                                            clientMessageId =
                                                UUID.randomUUID().toString()
                                        )
                                    if (res.isFailure && stillSameAccount()) {
                                        Toast.makeText(
                                            context, "Sticker send nahi hua",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                } finally {
                                    isSending = false
                                }
                            }
                        }
                    },
                    onPickGifFile = {
                        Toast.makeText(
                            context,
                            "Gallery GIF ke liye photo button se GIF chuno",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    onDismiss = { showStickerPicker = false },
                    onPickGiphy = { item, stickers ->
                        sendGiphy(item, stickers)
                    }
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
                    seenByCount = msg.seenBy.size,
                    onDismiss = { infoMessage = null }
                )
            }
            if (showPollDialog) {
                com.example.ui.components.CreatePollDialog(
                    onDismiss = { if (!isCreatingPoll) showPollDialog = false },
                    onCreate = { question, options, multiChoice ->
                        if (messagingBlocked) {
                            Toast.makeText(
                                context, "Sirf admins message bhej sakte hain",
                                Toast.LENGTH_SHORT
                            ).show()
                            return@CreatePollDialog
                        }
                        if (isCreatingPoll) return@CreatePollDialog
                        val cleanQuestion = question.trim().take(200)
                        val cleanOptions = options
                            .map { it.trim().take(80) }
                            .filter { it.isNotEmpty() }
                            .distinctBy { it.lowercase() }
                            .take(6)
                        if (cleanQuestion.isBlank() || cleanOptions.size < 2) {
                            Toast.makeText(
                                context,
                                "Poll me question aur kam se kam 2 alag options chahiye",
                                Toast.LENGTH_LONG
                            ).show()
                            return@CreatePollDialog
                        }
                        // Stable id per poll content: retry after a
                        // timeout dedupes in the repo instead of
                        // creating a second poll.
                        val pollAttempt = attemptClientMessageId(
                            pollAttemptKey, pollClientMessageId,
                            cleanQuestion + "|" +
                                cleanOptions.joinToString("|")
                        ) { UUID.randomUUID().toString() }
                        pollAttemptKey = pollAttempt.first
                        pollClientMessageId = pollAttempt.second
                        val sentPollId = pollClientMessageId
                        isCreatingPoll = true
                        scope.launch {
                            try {
                                val res = withTimeoutOrNull(20_000) {
                                    groupRepository.createPoll(
                                        groupId, cleanQuestion, cleanOptions,
                                        clientMessageId = sentPollId,
                                        multiChoice = multiChoice
                                    )
                                }
                                when {
                                    res == null -> {
                                        // Not confirmed: keep the dialog
                                        // (question/options intact) instead
                                        // of claiming it is queued.
                                        Toast.makeText(
                                            context,
                                            "Network slow/offline hai — poll confirm nahi hua, dobara try karo",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                    res.isSuccess -> {
                                        pollAttemptKey = null
                                        pollClientMessageId =
                                            UUID.randomUUID().toString()
                                        showPollDialog = false
                                    }
                                    else -> Toast.makeText(
                                        context,
                                        res.exceptionOrNull()?.message
                                            ?: "Poll nahi bana",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Toast.makeText(
                                    context, "Poll nahi bana", Toast.LENGTH_SHORT
                                ).show()
                            } finally {
                                isCreatingPoll = false
                            }
                        }
                    }
                )
            }

            actionMessage?.let { msg ->
                val decryptPlaceholder = msg.encrypted &&
                    msg.text == "🔒 Encrypted message"
                MessageActionsDialog(
                    isMine = msg.senderId == currentUser.uid,
                    // Polls are not downloadable media.
                    isMedia = msg.messageType != "text" &&
                        msg.messageType != "poll" && !msg.deleted &&
                        !msg.viewOnce,
                    viewOnce = msg.viewOnce,
                    messageText = when {
                        msg.viewOnce -> ""
                        msg.messageType == "poll" -> msg.pollQuestion
                        else -> msg.text
                    },
                    deleted = msg.deleted,
                    isSystem = msg.messageType == "system",
                    canEdit = msg.senderId == currentUser.uid &&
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
                                val res = runCatching {
                                    groupRepository.toggleGroupReaction(
                                        groupId, msg, emoji
                                    )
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
                            msg.messageType == "poll" -> Toast.makeText(
                                context, "Poll forward nahi hota",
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
                        com.example.data.util.V17Prefs
                            .toggleStarred(context, msg.stableId())
                    },
                    pinLabel = if (pinnedMessageId == msg.stableId())
                        "📌  Unpin" else "📌  Pin",
                    onPin = {
                        pinnedMessageId =
                            if (pinnedMessageId == msg.stableId()) ""
                            else msg.stableId()
                        com.example.data.util.V17Prefs.setPinned(
                            context, groupId, pinnedMessageId
                        )
                    },
                    onInfo = { infoMessage = msg }
                )
            }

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
                                        groupRepository
                                            .deleteGroupMessageForEveryone(groupId, msg)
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
                                groupRepository.editGroupMessage(groupId, msg, newText)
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
                            val asDirect = com.example.data.model.Message(
                                messageId = msg.messageId, senderId = msg.senderId,
                                text = msg.text, messageType = msg.messageType,
                                imageUrl = msg.imageUrl, thumbnailUrl = msg.thumbnailUrl,
                                fileId = msg.fileId, fileName = msg.fileName,
                                fileSize = msg.fileSize, mimeType = msg.mimeType,
                                duration = msg.duration, fileUrl = msg.fileUrl,
                                streamUrl = msg.streamUrl, downloadUrl = msg.downloadUrl,
                                deleted = msg.deleted
                            )
                            val res = runCatching {
                                chatRepository.forwardMessage(
                                    targetChatId, asDirect,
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

private fun performSendGroupMessage(
    inputText: String,
    selectedImageUri: Uri?,
    replyingToMessage: GroupMessage?,
    groupId: String,
    currentUser: User,
    context: android.content.Context,
    groupRepository: GroupRepository,
    scope: kotlinx.coroutines.CoroutineScope,
    isSending: Boolean = false,
    messagingBlocked: Boolean = false,
    onSendingStateChange: (Boolean) -> Unit,
    viewOnce: Boolean = false,
    clientMessageId: String,
    cachedUpload: com.example.data.util.AttachmentUploadResult? = null,
    onUploaded: (com.example.data.util.AttachmentUploadResult) -> Unit = {},
    onProgress: (Float?) -> Unit = {},
    expectedUid: String = "",
    onResult: (Boolean) -> Unit
): kotlinx.coroutines.Job? {
    val textToSend = inputText.trim()
    val imageUriToSend = selectedImageUri
    // Composer cleared by caller ONLY on confirmed success; failure/
    // timeout keeps text + attachment, retry reuses clientMessageId.
    if (isSending || messagingBlocked ||
        (textToSend.isBlank() && imageUriToSend == null)
    ) return null

    val replyId = replyingToMessage?.messageId.orEmpty()
    val replySnippet = replyingToMessage?.let { replySnippetFor(it) }.orEmpty()
    val replySender = replyingToMessage?.senderName.orEmpty()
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
                    // Photos: strip EXIF/GPS first; abort on failure,
                    // never upload the original as fallback.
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
                    groupRepository.sendGroupMediaMessage(
                        sender = currentUser,
                        groupId = groupId,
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
                        replyToSenderName = replySender,
                        viewOnce = viewOnce,
                        clientMessageId = clientMessageId
                    )
                }
            } else {
                if (!accountUnchanged()) return@launch
                withTimeoutOrNull(20_000) {
                    groupRepository.sendGroupMessage(
                        sender = currentUser,
                        groupId = groupId,
                        text = textToSend,
                        replyToMessageId = replyId,
                        replyToText = replySnippet,
                        replyToSenderName = replySender,
                        viewOnce = viewOnce,
                        clientMessageId = clientMessageId
                    )
                }
            }
            if (!accountUnchanged()) return@launch
            when {
                sendRes == null -> {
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

private fun GroupMessage.stableId(): String = id.ifBlank { messageId }

private fun replySnippetFor(message: GroupMessage): String = when {
    message.deleted -> "🚫 Deleted message"
    message.viewOnce -> "👁 View once"
    message.messageType == "image" -> "📷 Photo"
    message.messageType == "video" -> "🎥 Video"
    message.messageType == "audio" -> "🎵 Voice"
    message.messageType == "gif" -> "🎞 GIF"
    message.messageType == "document" || message.messageType == "file" -> "📄 File"
    message.messageType == "poll" -> "📊 Poll"
    else -> message.text.take(50)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GroupMessageBubble(
    message: GroupMessage,
    isMine: Boolean,
    currentUserId: String = "",
    onReplyClick: () -> Unit,
    onLongPress: () -> Unit = {},
    onViewOnceOpen: () -> Unit = {},
    onImageClick: (String, Boolean) -> Unit
) {
    val bubbleContext = LocalContext.current
    var viewOnceRevealed by remember(message.stableId()) { mutableStateOf(false) }
    DisposableEffect(message.stableId()) {
        onDispose { viewOnceRevealed = false }
    }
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

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { onReplyClick() },
                onLongClick = {
                    if (!(message.viewOnce &&
                            message.messageType != "text")
                    ) {
                        onLongPress()
                    }
                }
            ),
        horizontalArrangement = if (isMine) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom
    ) {
        if (!isMine) {
            UserAvatar(
                imageUrl = message.senderProfileImage,
                name = message.senderName,
                size = 32.dp,
                modifier = Modifier.padding(bottom = 2.dp, end = 8.dp)
            )
        }

        Surface(
            shape = bubbleShape,
            color = bubbleBg,
            modifier = Modifier
                .widthIn(min = 64.dp, max = 290.dp)
                .clip(bubbleShape)
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                // Sender name above bubble if not mine
                if (!isMine) {
                    Text(
                        text = message.senderName.ifBlank { "User" },
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 3.dp)
                    )
                }

                // Reply preview (never while view-once media is hidden)
                if (message.replyToText.isNotEmpty() && !viewOnceHidden) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (isMine) Color.White.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp)
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                            if (message.replyToSenderName.isNotEmpty()) {
                                Text(
                                    text = message.replyToSenderName,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    fontWeight = FontWeight.Bold,
                                    color = textColor.copy(alpha = 0.9f)
                                )
                            }
                            Text(
                                text = message.replyToText,
                                style = MaterialTheme.typography.bodySmall,
                                color = textColor.copy(alpha = 0.85f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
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
                                viewOnceRevealed = true
                            }
                    ) {
                        Text(
                            text = when {
                                isMine && message.viewedBy.isNotEmpty() ->
                                    "👁 View once • Opened"
                                isMine -> "👁 View once • Not opened yet"
                                alreadyViewed -> "👁 Viewed"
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
                        com.example.ui.components.VoiceNoteBubble(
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
                        val displayUrl = if (message.messageType == "gif") fullUrl
                            else message.thumbnailUrl.ifBlank { fullUrl }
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
                                        viewOnceRevealed = false
                                    }
                                },
                                contentDescription = "Group photo",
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
                                    contentDescription = "Group photo",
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
                if (!message.deleted && !viewOnceHidden && message.text.isNotBlank() &&
                    (message.messageType == "sticker" ||
                        message.messageType == "animated_sticker")
                ) {
                    Text(message.text.take(16), fontSize = 64.sp)
                } else if (!message.deleted && !viewOnceHidden && message.text.isNotBlank()) {
                    com.example.ui.components.MessageTextWithPreview(
                        text = message.text,
                        textColor = textColor
                    )
                }

                Spacer(modifier = Modifier.height(3.dp))

                // Time and delivery ticks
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
                        Icon(
                            imageVector = Icons.Default.DoneAll,
                            contentDescription = "Delivered",
                            tint = SeenCyan,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
                if (!message.deleted) ReactionsRow(message.reactions)
            }
        }
    }
}

@Composable
fun GroupUnreadMessagesDivider() {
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
