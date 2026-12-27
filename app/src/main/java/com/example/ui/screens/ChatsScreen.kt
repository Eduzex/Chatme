package com.example.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.Chat
import com.example.data.model.Status
import com.example.data.model.Group
import com.example.data.model.User
import com.example.data.repository.ChatRepository
import com.example.data.repository.GroupRepository
import com.example.data.repository.UserRepository
import com.example.ui.components.UserAvatar
import com.example.ui.components.StatusComposerDialog
import com.example.ui.components.StatusRingRow
import com.example.ui.components.StatusViewerDialog
import com.google.firebase.Timestamp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatsScreen(
    currentUser: User,
    chatRepository: ChatRepository,
    groupRepository: GroupRepository,
    userRepository: UserRepository,
    onOpenChat: (chatId: String, partnerUid: String, partnerName: String, partnerAvatar: String) -> Unit,
    onOpenGroupChat: (groupId: String, groupName: String, groupImage: String) -> Unit,
    onCreateGroup: () -> Unit,
    onNavigateToSearch: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var searchQuery by remember { mutableStateOf("") }
    var chats by remember { mutableStateOf<List<Chat>>(emptyList()) }
    var groups by remember { mutableStateOf<List<Group>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var selectedFilterIndex by remember { mutableIntStateOf(0) } // 0: All, 1: Direct, 2: Groups
    var selectedChatForPin by remember { mutableStateOf<Chat?>(null) }
    // Batch B status
    val context = LocalContext.current
    var statuses by remember { mutableStateOf<List<Status>>(emptyList()) }
    var showStatusComposer by remember { mutableStateOf(false) }
    var viewingStatus by remember { mutableStateOf<Status?>(null) }
    val statusPhotoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val up = com.example.data.util.AttachmentUploadManager
                    .uploadFile(context, uri)
                up.fold(
                    onSuccess = { fr ->
                        chatRepository.postStatus(
                            currentUser, "", 0xFFFFE9A8L, fr.fileUrl
                        )
                    },
                    onFailure = {}
                )
            }
        }
    }

    LaunchedEffect(currentUser.uid) {
        if (currentUser.uid.isNotEmpty()) {
            launch {
                chatRepository.observeUserChats(currentUser.uid).collectLatest { fetchedChats ->
                    chats = fetchedChats
                    isLoading = false
                }
            }
            launch {
                groupRepository.observeUserGroups(currentUser.uid).collectLatest { fetchedGroups ->
                    groups = fetchedGroups
                }
            }
            launch {
                chatRepository.observeStatuses().collectLatest { fetched ->
                    statuses = fetched
                }
            }
        }
    }

    val pinnedChatIds = currentUser.pinnedChatIds
    val filteredChats = chats.filter { chat ->
        if (searchQuery.isBlank()) true
        else {
            val partnerDetails = chat.participantDetails.entries
                .firstOrNull { it.key != currentUser.uid }?.value
            val partnerName = partnerDetails?.get("name").orEmpty()
            val partnerHandle = partnerDetails?.get("userId").orEmpty()
            val lastMsg = chat.lastMessage
            partnerName.contains(searchQuery, ignoreCase = true) ||
                    partnerHandle.contains(searchQuery, ignoreCase = true) ||
                    lastMsg.contains(searchQuery, ignoreCase = true)
        }
    }

    val filteredGroups = groups.filter { group ->
        if (searchQuery.isBlank()) true
        else {
            group.groupName.contains(searchQuery, ignoreCase = true) ||
                    group.description.contains(searchQuery, ignoreCase = true) ||
                    group.lastMessage.contains(searchQuery, ignoreCase = true)
        }
    }

    val pinnedList = filteredChats.filter { pinnedChatIds.contains(it.chatId) }
    val regularDirectList = when (selectedFilterIndex) {
        3 -> filteredChats.filter { (it.unreadCount[currentUser.uid] ?: 0L) > 0L }
        4 -> pinnedList
        else -> filteredChats.filter { !pinnedChatIds.contains(it.chatId) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("chats_screen")
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Chats",
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onBackground
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onCreateGroup,
                        modifier = Modifier.testTag("create_group_header_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.GroupAdd,
                            contentDescription = "Create Group",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "${chats.size + groups.size}",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }
            }

            // Search bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search conversations...") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Search",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(imageVector = Icons.Default.Clear, contentDescription = "Clear")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    unfocusedBorderColor = Color.Transparent,
                    focusedBorderColor = MaterialTheme.colorScheme.primary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp)
                    .testTag("chats_search_input")
            )

            // Filter Chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedFilterIndex == 0,
                    onClick = { selectedFilterIndex = 0 },
                    label = { Text("All (${chats.size + groups.size})") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    shape = RoundedCornerShape(14.dp)
                )
                FilterChip(
                    selected = selectedFilterIndex == 3,
                    onClick = { selectedFilterIndex = 3 },
                    label = { Text("Unread") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    shape = RoundedCornerShape(14.dp)
                )
                FilterChip(
                    selected = selectedFilterIndex == 4,
                    onClick = { selectedFilterIndex = 4 },
                    label = { Text("Favourites") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    shape = RoundedCornerShape(14.dp)
                )
                FilterChip(
                    selected = selectedFilterIndex == 1,
                    onClick = { selectedFilterIndex = 1 },
                    label = { Text("Direct (${chats.size})") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    shape = RoundedCornerShape(14.dp)
                )
                FilterChip(
                    selected = selectedFilterIndex == 2,
                    onClick = { selectedFilterIndex = 2 },
                    label = { Text("Groups (${groups.size})") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    shape = RoundedCornerShape(14.dp)
                )
            }

            StatusRingRow(
                statuses = statuses,
                currentUser = currentUser,
                onAddStatus = { showStatusComposer = true },
                onOpenStatus = { status ->
                    viewingStatus = status
                    scope.launch { chatRepository.markStatusSeen(status.statusId) }
                }
            )

            Spacer(modifier = Modifier.height(4.dp))

            if (isLoading) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            } else if (chats.isEmpty() && groups.isEmpty()) {
                // Empty state
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                        modifier = Modifier.size(80.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.ChatBubbleOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(40.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(20.dp))
                    Text(
                        text = "No conversations yet",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Connect with friends or create a group to start messaging.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(20.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextButton(onClick = onNavigateToSearch) {
                            Text("Find Friends", fontWeight = FontWeight.SemiBold)
                        }
                        TextButton(onClick = onCreateGroup) {
                            Text("Create Group", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("🗄️", modifier = Modifier.padding(end = 14.dp))
                            Text(
                                "Archived",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.SemiBold
                                )
                            )
                        }
                    }
                    // Pinned Direct Chats
                    if (selectedFilterIndex != 2 && selectedFilterIndex != 3 && selectedFilterIndex != 4 && pinnedList.isNotEmpty()) {
                        item {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PushPin,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "PINNED CHATS (${pinnedList.size}/3)",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.sp
                                    ),
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }

                        items(pinnedList, key = { "pinned_${it.chatId}" }) { chat ->
                            ChatCard(
                                chat = chat,
                                currentUserId = currentUser.uid,
                                isPinned = true,
                                onChatClick = { partnerUid, name, avatar ->
                                    onOpenChat(chat.chatId, partnerUid, name, avatar)
                                },
                                onLongClick = { selectedChatForPin = chat }
                            )
                        }

                        item {
                            Spacer(modifier = Modifier.height(8.dp))
                        }
                    }

                    // Group Chats Section
                    if (selectedFilterIndex != 1 && selectedFilterIndex != 3 && selectedFilterIndex != 4 && filteredGroups.isNotEmpty()) {
                        if (selectedFilterIndex == 0) {
                            item {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "GROUPS (${filteredGroups.size})",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 1.sp
                                        ),
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "+ New Group",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.clickable { onCreateGroup() }
                                    )
                                }
                            }
                        }

                        items(filteredGroups, key = { "group_${it.groupId}" }) { group ->
                            GroupCard(
                                group = group,
                                currentUserId = currentUser.uid,
                                onClick = {
                                    onOpenGroupChat(group.groupId, group.groupName, group.groupImage)
                                }
                            )
                        }

                        if (selectedFilterIndex == 0 && regularDirectList.isNotEmpty()) {
                            item {
                                Spacer(modifier = Modifier.height(10.dp))
                            }
                        }
                    }

                    // Regular Direct Chats
                    if (selectedFilterIndex != 2 && regularDirectList.isNotEmpty()) {
                        if (selectedFilterIndex == 0 && (pinnedList.isNotEmpty() || filteredGroups.isNotEmpty())) {
                            item {
                                Text(
                                    text = "DIRECT MESSAGES (${regularDirectList.size})",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.sp
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                                )
                            }
                        }

                        items(regularDirectList, key = { "chat_${it.chatId}" }) { chat ->
                            ChatCard(
                                chat = chat,
                                currentUserId = currentUser.uid,
                                isPinned = false,
                                onChatClick = { partnerUid, name, avatar ->
                                    onOpenChat(chat.chatId, partnerUid, name, avatar)
                                },
                                onLongClick = { selectedChatForPin = chat }
                            )
                        }
                    }
                }
            }
        }

        // Long press dialog to pin / unpin chat
        selectedChatForPin?.let { chat ->
            val isCurrentlyPinned = pinnedChatIds.contains(chat.chatId)
            AlertDialog(
                onDismissRequest = { selectedChatForPin = null },
                title = { Text(if (isCurrentlyPinned) "Unpin Chat" else "Pin Chat") },
                text = {
                    Text(
                        if (isCurrentlyPinned) "Remove this chat from pinned section?"
                        else "Pin this conversation to top? (Maximum 3 pinned chats)"
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        val toPin = chat.chatId
                        selectedChatForPin = null
                        scope.launch {
                            val res = userRepository.togglePinChat(toPin)
                            if (res.isFailure) {
                                snackbarHostState.showSnackbar(
                                    res.exceptionOrNull()?.localizedMessage ?: "Failed to update pinned chats"
                                )
                            }
                        }
                    }) {
                        Text(if (isCurrentlyPinned) "Unpin" else "Pin")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { selectedChatForPin = null }) {
                        Text("Cancel")
                    }
                }
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter)
        )

        if (showStatusComposer) {
            StatusComposerDialog(
                onPostText = { text, bg ->
                    scope.launch {
                        chatRepository.postStatus(currentUser, text, bg)
                    }
                },
                onPickPhoto = {
                    statusPhotoLauncher.launch(
                        PickVisualMediaRequest(
                            ActivityResultContracts.PickVisualMedia.ImageOnly
                        )
                    )
                },
                onDismiss = { showStatusComposer = false }
            )
        }

        viewingStatus?.let { status ->
            StatusViewerDialog(
                status = status,
                onDismiss = { viewingStatus = null }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatCard(
    chat: Chat,
    currentUserId: String,
    isPinned: Boolean,
    onChatClick: (partnerUid: String, partnerName: String, partnerAvatar: String) -> Unit,
    onLongClick: () -> Unit
) {
    val partnerUid = chat.participants.firstOrNull { it != currentUserId }.orEmpty()
    val partnerDetails = chat.participantDetails[partnerUid]
    val partnerName = partnerDetails?.get("name").orEmpty().ifBlank { "User" }
    val partnerHandle = partnerDetails?.get("userId").orEmpty()
    val partnerAvatar = partnerDetails?.get("profileImage").orEmpty()

    val lastMsgText = chat.lastMessage.ifBlank { "Started a conversation" }
    val formattedTime = formatTimestamp(chat.lastMessageTime)
    val unread = (chat.unreadCount[currentUserId] ?: 0L)

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isPinned)
                MaterialTheme.colorScheme.surfaceVariant
            else
                MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp)
            .combinedClickable(
                onClick = { onChatClick(partnerUid, partnerName, partnerAvatar) },
                onLongClick = onLongClick
            )
            .testTag("chat_card_${chat.chatId}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            UserAvatar(
                imageUrl = partnerAvatar,
                name = partnerName,
                size = 52.dp
            )

            Spacer(modifier = Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = partnerName +
                            if (chat.streakCount > 0) "  🔥${chat.streakCount}" else "",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    if (formattedTime.isNotEmpty()) {
                        Text(
                            text = formattedTime,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = lastMsgText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (unread > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (unread > 0) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    if (isPinned) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Outlined.PushPin,
                            contentDescription = "Pinned",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    if (unread > 0) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (unread > 99) "99+" else "$unread",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun GroupCard(
    group: Group,
    currentUserId: String,
    onClick: () -> Unit
) {
    val unread = group.unreadCount[currentUserId] ?: 0L
    val lastMsgText = if (group.lastMessageSenderName.isNotEmpty() && group.lastMessage.isNotEmpty()) {
        "${group.lastMessageSenderName}: ${group.lastMessage}"
    } else group.lastMessage.ifBlank { "Group created" }

    val formattedTime = formatTimestamp(group.lastMessageTime)

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp)
            .clickable { onClick() }
            .testTag("group_card_${group.groupId}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            UserAvatar(
                imageUrl = group.groupImage,
                name = group.groupName,
                size = 52.dp
            )

            Spacer(modifier = Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = group.groupName,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                            modifier = Modifier.padding(horizontal = 2.dp)
                        ) {
                            Text(
                                text = "${group.memberCount}",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    if (formattedTime.isNotEmpty()) {
                        Text(
                            text = formattedTime,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (unread > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = lastMsgText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (unread > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (unread > 0) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    if (unread > 0) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (unread > 99) "99+" else "$unread",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

fun formatTimestamp(timestamp: Timestamp?): String {
    if (timestamp == null) return ""
    val date = timestamp.toDate()
    val now = Date()
    val diff = now.time - date.time

    return when {
        diff < 60 * 1000 -> "Just now"
        diff < 24 * 60 * 60 * 1000 -> SimpleDateFormat("h:mm a", Locale.getDefault()).format(date)
        diff < 48 * 60 * 60 * 1000 -> "Yesterday"
        else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(date)
    }
}
