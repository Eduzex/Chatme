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
import com.example.data.model.Group
import com.example.data.model.GroupMessage
import com.example.data.model.User
import com.example.data.repository.GroupRepository
import com.example.data.util.ImgBbUploader
import com.example.ui.components.EditMessageDialog
import com.example.ui.components.ForwardPickerDialog
import com.example.ui.components.FullScreenImageViewer
import com.example.ui.components.MessageActionsDialog
import com.example.ui.components.ReactionsRow
import com.example.ui.components.downloadMediaToPhone
import com.example.ui.components.UserAvatar
import com.example.ui.theme.ReceiverBubbleLight
import com.example.ui.theme.SeenCyan
import com.example.ui.theme.SenderBubbleLight
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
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
    var forwardChats by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    val chatRepository = remember { com.example.data.repository.ChatRepository(context) }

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

    // Observe group details in real time
    LaunchedEffect(groupId) {
        if (groupId.isNotEmpty()) {
            groupRepository.observeGroup(groupId).collectLatest { updatedGroup ->
                groupDetails = updatedGroup
            }
        }
    }

    // Clear group unread count for current user upon opening
    LaunchedEffect(groupId) {
        if (groupId.isNotEmpty()) {
            groupRepository.clearGroupUnreadCount(groupId, currentUser.uid)
            groupRepository.cleanupExpiredGroupMessages(groupId)
        }
    }

    LaunchedEffect(currentUser.uid) {
        chatRepository.observeUserChats(currentUser.uid).collectLatest { chats ->
            forwardChats = chats.map { chat ->
                val otherUid = chat.participants.firstOrNull { it != currentUser.uid } ?: ""
                val name = chat.participantDetails[otherUid]?.get("name") ?: "Chat"
                chat.chatId to name
            }
        }
    }

    // Observe group messages with pagination limit
    LaunchedEffect(groupId, messageLimit) {
        if (groupId.isNotEmpty()) {
            groupRepository.observeGroupMessages(groupId, limit = messageLimit).collectLatest { fetchedMessages ->
                val prevSize = messages.size
                val newSize = fetchedMessages.size

                if (initialUnreadSeparatedMessageId == null) {
                    val firstUnread = fetchedMessages.firstOrNull { it.senderId != currentUser.uid && !it.seen }
                    if (firstUnread != null) {
                        initialUnreadSeparatedMessageId = firstUnread.messageId
                    }
                }

                messages = fetchedMessages
                isLoadingOlder = false
                hasMoreOlder = fetchedMessages.size >= messageLimit

                // Initial open: instantly open at latest message
                if (!hasInitializedScroll && fetchedMessages.isNotEmpty()) {
                    hasInitializedScroll = true
                    listState.scrollToItem(fetchedMessages.size - 1)
                } else if (newSize > prevSize && prevSize > 0) {
                    val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                    val isNearBottom = lastVisible >= prevSize - 2

                    if (isNearBottom) {
                        listState.animateScrollToItem(fetchedMessages.size - 1)
                        unreadNewMessagesCount = 0
                    } else {
                        unreadNewMessagesCount += (newSize - prevSize)
                    }
                }
            }
        }
    }

    // Infinite scroll up to paginate older group messages
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .collect { firstIndex ->
                if (firstIndex == 0 && hasMoreOlder && !isLoadingOlder && messages.size >= messageLimit) {
                    isLoadingOlder = true
                    messageLimit += 40
                }
            }
    }

    val activeName = groupDetails?.groupName?.ifBlank { initialGroupName } ?: initialGroupName
    val activeImage = groupDetails?.groupImage?.ifBlank { initialGroupImage } ?: initialGroupImage
    val memberCount = groupDetails?.memberCount ?: 0L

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
                                text = "$memberCount members",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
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
                                    showPollDialog = true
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
                                            scope.launch {
                                                groupRepository.setGroupDisappearing(groupId, seconds)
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
                                        text = "Will upload to ImgBB and send to group",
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

                // Input bar with photo button
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                            )
                        },
                        enabled = !isSending,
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
                        enabled = !isSending,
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
                        onValueChange = { inputText = it },
                        placeholder = {
                            Text(
                                when {
                                    groupDetails?.onlyAdminsMessage == true &&
                                        !(groupDetails?.adminIds?.contains(currentUser.uid) == true ||
                                            groupDetails?.createdBy == currentUser.uid) ->
                                        "Sirf admins message bhej sakte hain"
                                    selectedImageUri != null -> "Add a caption..."
                                    else -> "Message group..."
                                }
                            )
                        },
                        enabled = !(groupDetails?.onlyAdminsMessage == true &&
                            !(groupDetails?.adminIds?.contains(currentUser.uid) == true ||
                                groupDetails?.createdBy == currentUser.uid)),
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
                                performSendGroupMessage(
                                    inputText = inputText,
                                    selectedImageUri = selectedImageUri,
                                    replyingToMessage = replyingToMessage,
                                    groupId = groupId,
                                    currentUser = currentUser,
                                    context = context,
                                    groupRepository = groupRepository,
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
                            .testTag("group_message_input")
                    )

                    Spacer(modifier = Modifier.width(8.dp))

                    val isGroupAdmin = groupDetails?.adminIds?.contains(currentUser.uid) == true ||
                        groupDetails?.createdBy == currentUser.uid
                    val messagingBlocked = groupDetails?.onlyAdminsMessage == true && !isGroupAdmin
                    val canSend = (inputText.isNotBlank() || selectedImageUri != null) &&
                        !isSending && !messagingBlocked

                    FloatingActionButton(
                        onClick = {
                            if (canSend) {
                                performSendGroupMessage(
                                    inputText = inputText,
                                    selectedImageUri = selectedImageUri,
                                    replyingToMessage = replyingToMessage,
                                    groupId = groupId,
                                    currentUser = currentUser,
                                    context = context,
                                    groupRepository = groupRepository,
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

                    items(messages, key = { it.messageId }) { message ->
                        if (message.messageId == initialUnreadSeparatedMessageId) {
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
                                            onVote = { index ->
                                                scope.launch {
                                                    groupRepository.votePoll(groupId, message, index)
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                        } else GroupMessageBubble(
                            message = message,
                            isMine = isMine,
                            currentUserId = currentUser.uid,
                            onReplyClick = { replyingToMessage = message },
                            onLongPress = { actionMessage = message },
                            onViewOnceOpen = {
                                scope.launch {
                                    groupRepository.markGroupViewOnceOpened(groupId, message)
                                }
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

            if (showPollDialog) {
                com.example.ui.components.CreatePollDialog(
                    onDismiss = { showPollDialog = false },
                    onCreate = { question, options ->
                        showPollDialog = false
                        scope.launch {
                            val res = groupRepository.createPoll(groupId, question, options)
                            if (res.isFailure) {
                                Toast.makeText(
                                    context,
                                    res.exceptionOrNull()?.message ?: "Poll nahi bana",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                )
            }

            actionMessage?.let { msg ->
                MessageActionsDialog(
                    isMine = msg.senderId == currentUser.uid,
                    isMedia = msg.messageType != "text" && !msg.deleted,
                    canEdit = msg.senderId == currentUser.uid && msg.messageType == "text" && !msg.deleted,
                    onReact = { emoji ->
                        scope.launch { groupRepository.toggleGroupReaction(groupId, msg, emoji) }
                    },
                    onReply = { replyingToMessage = msg },
                    onEdit = { editTarget = msg },
                    onDelete = {
                        scope.launch {
                            groupRepository.deleteGroupMessageForEveryone(groupId, msg)
                        }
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
                        scope.launch { groupRepository.editGroupMessage(groupId, msg, newText) }
                    },
                    onDismiss = { editTarget = null }
                )
            }

            forwardTarget?.let { msg ->
                ForwardPickerDialog(
                    targets = forwardChats,
                    onPick = { targetChatId ->
                        scope.launch {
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
                            val res = chatRepository.forwardMessage(targetChatId, asDirect)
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

private fun performSendGroupMessage(
    inputText: String,
    selectedImageUri: Uri?,
    replyingToMessage: GroupMessage?,
    groupId: String,
    currentUser: User,
    context: android.content.Context,
    groupRepository: GroupRepository,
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
                       
    val replySender = replyingToMessage?.senderName.orEmpty()
    val textToSend = inputText.trim()
    val imageUriToSend = selectedImageUri

    onClearState()
    onSendingStateChange(true)
    
    scope.launch {
        if (imageUriToSend != null) {
            val uploadRes = com.example.data.util.AttachmentUploadManager.uploadFile(context, imageUriToSend)
            uploadRes.fold(
                onSuccess = { fileResult ->
                    val sendRes = groupRepository.sendGroupMediaMessage(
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
                        viewOnce = viewOnce
                    )
                    onSendingStateChange(false)
                    if (!sendRes.isSuccess) {
                        Toast.makeText(context, "Failed to send to group", Toast.LENGTH_SHORT).show()
                    }
                },
                onFailure = { error ->
                    onSendingStateChange(false)
                    Toast.makeText(context, "Cloud upload failed: ${error.message}", Toast.LENGTH_LONG).show()
                }
            )
        } else if (textToSend.isNotBlank()) {
            val sendRes = groupRepository.sendGroupMessage(
                sender = currentUser,
                groupId = groupId,
                text = textToSend,
                replyToMessageId = replyId,
                replyToText = replySnippet,
                replyToSenderName = replySender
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
fun GroupMessageBubble(
    message: GroupMessage,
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

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { onReplyClick() },
                onLongClick = { onLongPress() }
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

                // Reply preview if this was in response to another message
                if (message.replyToText.isNotEmpty()) {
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
                        com.example.ui.components.VoiceNoteBubble(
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
                    "image" -> {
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

                // Message text
                if (!message.deleted && message.text.isNotBlank()) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = textColor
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
                ReactionsRow(message.reactions)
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
