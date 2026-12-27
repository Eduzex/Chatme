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
import com.example.data.util.ImgBbUploader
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
import com.example.ui.theme.OnlineGreen
import com.example.ui.theme.ReceiverBubbleLight
import com.example.ui.theme.SenderBubbleLight
import com.example.ui.theme.SeenCyan
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import java.text.SimpleDateFormat
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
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
    var vanishMode by remember { mutableStateOf(false) }
    var streakCount by remember { mutableLongStateOf(0L) }
    var isRecording by remember { mutableStateOf(false) }
    var recordSeconds by remember { mutableIntStateOf(0) }
    val voiceRecorder = remember { com.example.data.util.VoiceRecorder() }
    val prefs = remember {
        context.getSharedPreferences("chatme_chat_prefs", android.content.Context.MODE_PRIVATE)
    }
    var chatUnlocked by remember(chatId) { mutableStateOf(false) }
    var screenshotBlock by remember {
        mutableStateOf(prefs.getBoolean("screenshot_block_$chatId", false))
    }

    var messageLimit by remember { mutableStateOf(40L) }
    var isLoadingOlder by remember { mutableStateOf(false) }
    var hasMoreOlder by remember { mutableStateOf(true) }
    var initialUnreadSeparatedMessageId by remember { mutableStateOf<String?>(null) }
    var hasInitializedScroll by remember { mutableStateOf(false) }
    var unreadNewMessagesCount by remember { mutableStateOf(0) }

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
        if (uri != null) {
            isSending = true
            scope.launch {
                val up = com.example.data.util.AttachmentUploadManager.uploadFile(context, uri)
                up.fold(
                    onSuccess = { fr ->
                        chatRepository.sendMediaMessage(
                            chatId = chatId,
                            fileResult = com.example.data.util.ChatMeFileResult(
                                fileId = fr.fileId, fileName = fr.fileName,
                                mimeType = fr.mimeType, fileSize = fr.fileSize,
                                duration = fr.duration, fileUrl = fr.fileUrl,
                                streamUrl = fr.streamUrl, downloadUrl = fr.downloadUrl,
                                thumbnailUrl = fr.thumbnailUrl
                            ),
                            forceMessageType = "gif"
                        )
                    },
                    onFailure = {
                        Toast.makeText(context, "GIF upload failed", Toast.LENGTH_SHORT).show()
                    }
                )
                isSending = false
            }
        }
    }

    fun startRecording() {
        try {
            voiceRecorder.start(context)
            recordSeconds = 0
            isRecording = true
        } catch (e: Exception) {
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

    LaunchedEffect(isRecording) {
        while (isRecording) {
            delay(1000)
            recordSeconds += 1
            if (recordSeconds >= 300) break
        }
    }

    fun stopAndSendVoice() {
        val result = voiceRecorder.stop()
        isRecording = false
        if (result == null) {
            Toast.makeText(context, "Voice note bahut chhota tha", Toast.LENGTH_SHORT).show()
            return
        }
        val (voiceFile, seconds) = result
        isSending = true
        scope.launch {
            val up = com.example.data.util.AttachmentUploadManager.uploadFile(
                context, Uri.fromFile(voiceFile)
            )
            up.fold(
                onSuccess = { fr ->
                    chatRepository.sendMediaMessage(
                        chatId = chatId,
                        fileResult = com.example.data.util.ChatMeFileResult(
                            fileId = fr.fileId, fileName = fr.fileName,
                            mimeType = "audio/mp4", fileSize = fr.fileSize,
                            duration = seconds, fileUrl = fr.fileUrl,
                            streamUrl = fr.streamUrl, downloadUrl = fr.downloadUrl,
                            thumbnailUrl = fr.thumbnailUrl
                        ),
                        durationOverride = seconds,
                        forceMessageType = "audio"
                    )
                },
                onFailure = {
                    Toast.makeText(context, "Voice note upload failed", Toast.LENGTH_SHORT).show()
                }
            )
            voiceFile.delete()
            isSending = false
        }
    }

    // Observe partner user presence in real time
    LaunchedEffect(partnerUid) {
        if (partnerUid.isNotEmpty()) {
            userRepository.observeUser(partnerUid).collectLatest { updatedUser ->
                partnerUser = updatedUser
            }
        }
    }

    // Clear unread count on entering conversation and mark incoming messages seen
    LaunchedEffect(chatId) {
        if (chatId.isNotEmpty()) {
            chatRepository.clearUnreadCount(chatId, currentUserId)
            chatRepository.markAllIncomingSeen(chatId, currentUserId)
            chatRepository.cleanupExpiredMessages(chatId)
        }
    }

    LaunchedEffect(chatId) {
        if (chatId.isNotEmpty()) {
            chatRepository.observeChat(chatId).collectLatest { chat ->
                disappearingSeconds = chat?.disappearingSeconds ?: 0L
                vanishMode = chat?.vanishMode ?: false
                streakCount = chat?.streakCount ?: 0L
            }
        }
    }

    LaunchedEffect(currentUserId) {
        chatRepository.observeUserChats(currentUserId).collectLatest { chats ->
            forwardChats = chats.map { chat ->
                val otherUid = chat.participants.firstOrNull { it != currentUserId } ?: ""
                val name = chat.participantDetails[otherUid]?.get("name") ?: "Chat"
                chat.chatId to name
            }
        }
    }

    // Observe messages stream with pagination limit
    LaunchedEffect(chatId, messageLimit) {
        if (chatId.isNotEmpty()) {
            chatRepository.observeMessages(chatId, limit = messageLimit).collectLatest { fetchedMessages ->
                val prevSize = messages.size
                val newSize = fetchedMessages.size

                // Identify first unread incoming message on initial load for the WhatsApp unread separator
                if (initialUnreadSeparatedMessageId == null) {
                    val firstUnread = fetchedMessages.firstOrNull { it.senderId != currentUserId && !it.seen }
                    if (firstUnread != null) {
                        initialUnreadSeparatedMessageId = firstUnread.messageId
                    }
                }

                messages = fetchedMessages
                isLoadingOlder = false
                hasMoreOlder = fetchedMessages.size >= messageLimit

                // Mark received messages as seen
                fetchedMessages.filter { it.senderId != currentUserId && !it.seen }.forEach { unreadMsg ->
                    chatRepository.markMessageSeen(chatId, unreadMsg.messageId)
                }

                // Initial open: instantly open at the latest message
                if (!hasInitializedScroll && fetchedMessages.isNotEmpty()) {
                    hasInitializedScroll = true
                    listState.scrollToItem(fetchedMessages.size - 1)
                } else if (newSize > prevSize && prevSize > 0) {
                    // Check if user is scrolled near bottom
                    val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                    val isNearBottom = lastVisible >= prevSize - 2

                    if (isNearBottom) {
                        listState.animateScrollToItem(fetchedMessages.size - 1)
                        unreadNewMessagesCount = 0
                    } else {
                        // User is reading history: do NOT jump down, show floating "New Messages" badge
                        unreadNewMessagesCount += (newSize - prevSize)
                    }
                }
            }
        }
    }

    // Infinite scroll up to paginate older messages
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .collect { firstIndex ->
                if (firstIndex == 0 && hasMoreOlder && !isLoadingOlder && messages.size >= messageLimit) {
                    isLoadingOlder = true
                    messageLimit += 40
                }
            }
    }

    // Screenshot alert (Android 14+ ScreenCaptureCallback) + optional block.
    DisposableEffect(chatId, screenshotBlock) {
        val activity = context as? android.app.Activity
        if (screenshotBlock) {
            activity?.window?.addFlags(
                android.view.WindowManager.LayoutParams.FLAG_SECURE
            )
        } else {
            activity?.window?.clearFlags(
                android.view.WindowManager.LayoutParams.FLAG_SECURE
            )
        }
        // Holder so register/unregister use a non-null local val (a mutated
        // var captured by closures cannot be smart-cast).
        val callbackHolder =
            arrayOfNulls<android.app.Activity.ScreenCaptureCallback>(1)
        if (activity != null &&
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        ) {
            val captureCallback = android.app.Activity.ScreenCaptureCallback {
                scope.launch {
                    chatRepository.sendSystemMessage(
                        chatId, "📸 Screenshot liya gaya"
                    )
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
            activity?.window?.clearFlags(
                android.view.WindowManager.LayoutParams.FLAG_SECURE
            )
            // Vanish: seen vanish messages delete on leaving the chat.
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                chatRepository.cleanupVanishSeen(chatId)
            }
        }
    }

    val partnerName = partnerUser?.fullName?.ifBlank { initialPartnerName } ?: initialPartnerName
    val partnerAvatar = partnerUser?.profileImage?.ifBlank { initialPartnerAvatar } ?: initialPartnerAvatar
    val isPartnerOnline = partnerUser?.isOnline == true
    val partnerStatusText = when {
        isPartnerOnline -> "Online"
        partnerUser?.lastSeen != null -> "Last seen ${formatTimestamp(partnerUser?.lastSeen)}"
        else -> "Offline"
    }

    // Batch C chat lock: PIN/biometric gate before showing the chat.
    if (!chatUnlocked &&
        com.example.data.util.BatchCPrefs.chatLocked(context, chatId) &&
        com.example.data.util.BatchCPrefs.hasPin(context)
    ) {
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
                                    if (streakCount > 0) "  •  🔥 $streakCount" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isPartnerOnline) OnlineGreen else MaterialTheme.colorScheme.onSurfaceVariant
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
                                                chatRepository.setDisappearing(chatId, seconds)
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
                                        chatRepository.setVanishMode(chatId, !vanishMode)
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
                                        text = if (replyTarget.messageType == "image") "📷 Photo" else replyTarget.text,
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
                                AsyncImage(
                                    model = imageUri,
                                    contentDescription = "Selected image preview",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(52.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Photo Attachment Ready",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                    Text(
                                        text = "Will upload to ImgBB and send as message",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                    )
                                }
                                IconButton(
                                    onClick = { selectedImageUri = null },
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

                AnimatedVisibility(visible = selectedImageUri != null) {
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
                        enabled = !isSending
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
                        enabled = !isSending,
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
                        enabled = !isSending,
                        modifier = Modifier.testTag("attach_file_button")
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
                        onValueChange = { inputText = it },
                        placeholder = {
                            Text(if (selectedImageUri != null) "Add a caption..." else "Type a message...")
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
                            onSend = {
                                performSendMessage(
                                    inputText = inputText,
                                    selectedImageUri = selectedImageUri,
                                    replyingToMessage = replyingToMessage,
                                    chatId = chatId,
                                    context = context,
                                    chatRepository = chatRepository,
                                    scope = scope,
                                    onSendingStateChange = { isSending = it },
                                    viewOnce = viewOnceToggle,
                                    onClearState = {
                                        inputText = ""
                                        selectedImageUri = null
                                        replyingToMessage = null
                                        viewOnceToggle = false
                                    }
                                )
                            }
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("chat_message_input")
                    )

                    Spacer(modifier = Modifier.width(8.dp))

                    val canSend = (inputText.isNotBlank() || selectedImageUri != null) && !isSending

                    FloatingActionButton(
                        onClick = {
                            if (!canSend && !isSending) {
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
                                performSendMessage(
                                    inputText = inputText,
                                    selectedImageUri = selectedImageUri,
                                    replyingToMessage = replyingToMessage,
                                    chatId = chatId,
                                    context = context,
                                    chatRepository = chatRepository,
                                    scope = scope,
                                    onSendingStateChange = { isSending = it },
                                    viewOnce = viewOnceToggle,
                                    onClearState = {
                                        inputText = ""
                                        selectedImageUri = null
                                        replyingToMessage = null
                                        viewOnceToggle = false
                                    }
                                )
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
                .background(MaterialTheme.colorScheme.background)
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

                    items(messages, key = { it.messageId }) { message ->
                        if (message.messageId == initialUnreadSeparatedMessageId) {
                            UnreadMessagesDivider()
                        }
                        val isMine = message.senderId == currentUserId
                        MessageBubble(
                            message = message,
                            isMine = isMine,
                            currentUserId = currentUserId,
                            onReplyClick = { replyingToMessage = message },
                            onLongPress = { actionMessage = message },
                            onViewOnceOpen = {
                                scope.launch { chatRepository.markViewOnceOpened(chatId, message) }
                            },
                            onImageClick = { url -> viewingImageUrl = url }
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
                            if (messages.isNotEmpty()) {
                                listState.animateScrollToItem(messages.size - 1)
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
                        scope.launch {
                            chatRepository.sendStickerMessage(chatId, sticker, animated)
                        }
                    },
                    onPickGifFile = { gifPickerLauncher.launch("image/gif") },
                    onDismiss = { showStickerPicker = false }
                )
            }

            actionMessage?.let { msg ->
                MessageActionsDialog(
                    isMine = msg.senderId == currentUserId,
                    isMedia = msg.messageType != "text" && !msg.deleted,
                    canEdit = msg.senderId == currentUserId && msg.messageType == "text" && !msg.deleted,
                    onReact = { emoji ->
                        scope.launch { chatRepository.toggleReaction(chatId, msg, emoji) }
                    },
                    onReply = { replyingToMessage = msg },
                    onEdit = { editTarget = msg },
                    onDelete = {
                        scope.launch { chatRepository.deleteMessageForEveryone(chatId, msg) }
                    },
                    onForward = { forwardTarget = msg },
                    onDownload = {
                        downloadMediaToPhone(
                            context,
                            msg.downloadUrl.ifBlank { msg.fileUrl.ifBlank { msg.imageUrl } },
                            msg.fileName
                        )
                    },
                    onDismiss = { actionMessage = null }
                )
            }

            editTarget?.let { msg ->
                EditMessageDialog(
                    initialText = msg.text,
                    onSave = { newText ->
                        scope.launch { chatRepository.editMessage(chatId, msg, newText) }
                    },
                    onDismiss = { editTarget = null }
                )
            }

            forwardTarget?.let { msg ->
                ForwardPickerDialog(
                    targets = forwardChats,
                    onPick = { targetChatId ->
                        scope.launch {
                            val res = chatRepository.forwardMessage(targetChatId, msg)
                            Toast.makeText(
                                context,
                                if (res.isSuccess) "Forwarded" else "Forward failed",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    onDismiss = { forwardTarget = null }
                )
            }

            // Full Screen Image Modal
            viewingImageUrl?.let { imageUrl ->
                FullScreenImageViewer(
                    imageUrl = imageUrl,
                    onDismiss = { viewingImageUrl = null }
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
    onSendingStateChange: (Boolean) -> Unit,
    viewOnce: Boolean = false,
    onClearState: () -> Unit
) {
    val replyId = replyingToMessage?.messageId.orEmpty()
    val replySnippet = if (replyingToMessage?.messageType == "image") "📷 Photo" 
                       else if (replyingToMessage?.messageType == "video") "🎥 Video"
                       else if (replyingToMessage?.messageType == "audio") "🎵 Voice"
                       else replyingToMessage?.text?.take(50).orEmpty()
    
    val textToSend = inputText.trim()
    val imageUriToSend = selectedImageUri

    onClearState()
    onSendingStateChange(true)
    
    scope.launch {
        if (imageUriToSend != null) {
            val uploadRes = com.example.data.util.AttachmentUploadManager.uploadFile(context, imageUriToSend)
            uploadRes.fold(
                onSuccess = { fileResult ->
                    val sendRes = chatRepository.sendMediaMessage(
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
                        viewOnce = viewOnce
                    )
                    onSendingStateChange(false)
                    if (!sendRes.isSuccess) {
                        Toast.makeText(context, "Failed to send to chat", Toast.LENGTH_SHORT).show()
                    }
                },
                onFailure = { error ->
                    onSendingStateChange(false)
                    Toast.makeText(context, "Cloud upload failed: ${error.message}", Toast.LENGTH_LONG).show()
                }
            )
        } else if (textToSend.isNotBlank()) {
            val sendRes = chatRepository.sendMessage(
                chatId = chatId,
                text = textToSend,
                replyToMessageId = replyId,
                replyToText = replySnippet
            )
            onSendingStateChange(false)
            if (!sendRes.isSuccess) {
                Toast.makeText(context, "Failed to send message", Toast.LENGTH_SHORT).show()
            }
        } else {
            onSendingStateChange(false)
        }
    }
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
    onImageClick: (String) -> Unit
) {
    var viewOnceRevealed by remember(message.messageId) { mutableStateOf(false) }
    val viewOnceHidden = message.viewOnce && !isMine && message.messageType != "text" &&
        (currentUserId in message.viewedBy || !viewOnceRevealed)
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
                onLongClick = { onLongPress() }
            ),
        horizontalAlignment = if (isMine) Alignment.End else Alignment.Start
    ) {
        if ((message.messageType == "sticker" ||
                message.messageType == "animated_sticker") && !message.deleted
        ) {
            if (message.messageType == "animated_sticker") {
                AnimatedStickerText(message.text, 76.sp)
            } else {
                Text(message.text, fontSize = 76.sp)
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
                // Reply quote if message replied to someone
                if (message.replyToText.isNotEmpty()) {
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
                            .clickable(enabled = !alreadyViewed) {
                                viewOnceRevealed = true
                                onViewOnceOpen()
                            }
                    ) {
                        Text(
                            text = if (alreadyViewed) "👁 Viewed" else "👁 Tap to view once",
                            style = MaterialTheme.typography.bodyMedium,
                            color = textColor,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 18.dp)
                        )
                    }
                    if (message.text.isNotBlank()) Spacer(modifier = Modifier.height(6.dp))
                } else {
                // Render Media Attachment
                when (message.messageType) {
                    "video" -> {
                        com.example.ui.components.VideoBubbleContent(
                            videoUrl = message.fileUrl.ifBlank { message.streamUrl.ifBlank { message.imageUrl } },
                            thumbnailUrl = message.thumbnailUrl,
                            fileName = message.fileName,
                            fileSize = message.fileSize,
                            duration = message.duration,
                            isMine = isMine
                        )
                        if (message.text.isNotBlank()) Spacer(modifier = Modifier.height(6.dp))
                    }
                    "audio" -> {
                        VoiceNoteBubble(
                            audioUrl = message.fileUrl.ifBlank { message.streamUrl },
                            durationSec = message.duration,
                            isMine = isMine
                        )
                        if (message.text.isNotBlank()) Spacer(modifier = Modifier.height(6.dp))
                    }
                    "document", "file" -> {
                        com.example.ui.components.DocumentBubbleContent(
                            downloadUrl = message.downloadUrl.ifBlank { message.fileUrl },
                            fileName = message.fileName,
                            fileSize = message.fileSize,
                            mimeType = message.mimeType,
                            isMine = isMine
                        )
                        if (message.text.isNotBlank()) Spacer(modifier = Modifier.height(6.dp))
                    }
                    "image", "gif" -> {
                        val displayUrl = message.fileUrl.ifBlank { message.imageUrl.ifBlank { message.thumbnailUrl } }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(200.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.Black.copy(alpha = 0.2f))
                                .clickable { onImageClick(displayUrl) }
                        ) {
                            AsyncImage(
                                model = displayUrl,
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
                            val displayUrl = message.imageUrl.ifBlank { message.thumbnailUrl }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(200.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.Black.copy(alpha = 0.2f))
                                    .clickable { onImageClick(displayUrl) }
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

                // Message text
                if (!message.deleted && message.text.isNotBlank()) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = textColor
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
        ReactionsRow(message.reactions)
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
