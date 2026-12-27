package com.example.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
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
import kotlinx.coroutines.CancellationException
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
    var searchQuery by rememberSaveable(currentUser.uid) { mutableStateOf("") }
    var chats by remember(currentUser.uid) { mutableStateOf<List<Chat>>(emptyList()) }
    var groups by remember(currentUser.uid) { mutableStateOf<List<Group>>(emptyList()) }
    var isLoading by remember(currentUser.uid) { mutableStateOf(true) }
    // Per-source errors: a chats success must not clear a groups error (#24).
    var chatsError by remember(currentUser.uid) { mutableStateOf<String?>(null) }
    var groupsError by remember(currentUser.uid) { mutableStateOf<String?>(null) }
    val loadError = chatsError ?: groupsError
    var retryTick by remember { mutableIntStateOf(0) }
    // 0: All, 1: Direct, 2: Groups, 3: Unread, 4: Favourites
    var selectedFilterIndexRaw by rememberSaveable(currentUser.uid) { mutableIntStateOf(0) }
    val selectedFilterIndex = selectedFilterIndexRaw.coerceIn(0, 4)
    var selectedChatForPin by remember(currentUser.uid) { mutableStateOf<Chat?>(null) }
    var selectedGroupForArchive by remember(currentUser.uid) { mutableStateOf<Group?>(null) }
    var showArchived by rememberSaveable(currentUser.uid) { mutableStateOf(false) }

    BackHandler(enabled = showArchived) { showArchived = false }
    // Batch B status
    val context = LocalContext.current
    var statuses by remember(currentUser.uid) { mutableStateOf<List<Status>>(emptyList()) }
    var showStatusComposer by remember(currentUser.uid) { mutableStateOf(false) }
    var viewingStatus by remember(currentUser.uid) { mutableStateOf<Status?>(null) }
    var postingStatus by remember(currentUser.uid) { mutableStateOf(false) }
    val statusPhotoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null && !postingStatus) {
            postingStatus = true
            scope.launch {
              try {
                val up = com.example.data.util.AttachmentUploadManager
                    .uploadFile(context, uri)
                up.fold(
                    onSuccess = { fr ->
                        val posted = try {
                            chatRepository.postStatus(
                                currentUser, "", 0xFFFFE9A8L, fr.fileUrl
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure(e)
                        }
                        android.widget.Toast.makeText(
                            context,
                            if (posted.isSuccess) "Status lag gaya ✅"
                            else "Status nahi laga, dobara try karo",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    },
                    onFailure = {
                        android.widget.Toast.makeText(
                            context,
                            "Photo status upload nahi hua, net check karo",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                )
              } finally {
                postingStatus = false
              }
            }
        }
    }

    LaunchedEffect(currentUser.uid, retryTick) {
        if (currentUser.uid.isBlank()) {
            isLoading = false
            return@LaunchedEffect
        }
        // Retry keeps the visible list instead of blanking it (#24).
        if (chats.isEmpty() && groups.isEmpty()) isLoading = true
        launch {
            try {
                chatRepository.observeUserChats(currentUser.uid).collectLatest { fetchedChats ->
                    chats = fetchedChats.filter { it.chatId.isNotBlank() }
                        .distinctBy { it.chatId }
                    isLoading = false
                    chatsError = null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                isLoading = false
                chatsError = "Chats load nahi hue. Net check karke dobara try karo."
            }
        }
        launch {
            try {
                groupRepository.observeUserGroups(currentUser.uid).collectLatest { fetchedGroups ->
                    groups = fetchedGroups
                        .filter { it.groupId.ifBlank { it.id }.isNotBlank() }
                        .distinctBy { it.groupId.ifBlank { it.id } }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                groupsError = "Groups load nahi hue. Net check karke dobara try karo."
            }
        }
        launch {
            try {
                chatRepository.observeStatuses().collectLatest { fetched ->
                    statuses = fetched
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Status row is optional; chats still work.
            }
        }
    }

    val pinnedChatIds = currentUser.pinnedChatIds
    val archivedIds = currentUser.archivedChatIds.toSet()
    val filteredChats = chats.filter { chat ->
        if (searchQuery.isBlank()) true
        else if (com.example.data.util.BatchCPrefs.chatLocked(context, chat.chatId)) {
            // Locked chats are excluded from search matching entirely:
            // name/handle/message must not act as a content oracle (#76).
            false
        } else {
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
        else if (com.example.data.util.BatchCPrefs.chatLocked(
                context, group.groupId.ifBlank { group.id }
            )
        ) {
            false
        } else {
            group.groupName.contains(searchQuery, ignoreCase = true) ||
                    group.description.contains(searchQuery, ignoreCase = true) ||
                    group.lastMessage.contains(searchQuery, ignoreCase = true)
        }
    }

    // Archived chats/groups are excluded from every main list + unread
    // badge; search still finds them (tagged "Archived").
    val archivedChats = filteredChats.filter { it.chatId in archivedIds }
    val archivedGroups = filteredGroups.filter {
        it.groupId.ifBlank { it.id } in archivedIds
    }
    val archivedCount = archivedChats.size + archivedGroups.size
    val searching = searchQuery.isNotBlank()
    val visibleChats = if (searching) filteredChats
        else filteredChats.filter { it.chatId !in archivedIds }
    val visibleGroups = if (searching) filteredGroups
        else filteredGroups.filter { it.groupId.ifBlank { it.id } !in archivedIds }
    val pinnedList = visibleChats.filter { pinnedChatIds.contains(it.chatId) }
    val regularDirectList = when (selectedFilterIndex) {
        3 -> visibleChats.filter { (it.unreadCount[currentUser.uid] ?: 0L) > 0L }
        4 -> pinnedList
        else -> visibleChats.filter { !pinnedChatIds.contains(it.chatId) }
    }
    // Unread filter includes groups too.
    val displayGroups = when (selectedFilterIndex) {
        3 -> visibleGroups.filter { (it.unreadCount[currentUser.uid] ?: 0L) > 0L }
        else -> visibleGroups
    }
    val totalUnread = chats.filter { it.chatId !in archivedIds }
        .sumOf { (it.unreadCount[currentUser.uid] ?: 0L).coerceAtLeast(0L) } +
        groups.filter { it.groupId.ifBlank { it.id } !in archivedIds }
            .sumOf { (it.unreadCount[currentUser.uid] ?: 0L).coerceAtLeast(0L) }
    // Archived view stays open at 0 (empty text shows); it must not kick
    // the user out while searching/unarchiving the last chat (#25).

    Box(
        modifier = Modifier
            .fillMaxSize()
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

                    if (totalUnread > 0) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (totalUnread > 99) "99+" else "$totalUnread",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                }
            }

            // Search bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it.take(100) },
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
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedFilterIndex == 0,
                    onClick = { selectedFilterIndexRaw = 0 },
                    label = { Text("All (${visibleChats.size + visibleGroups.size})") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    shape = RoundedCornerShape(14.dp)
                )
                FilterChip(
                    selected = selectedFilterIndex == 3,
                    onClick = { selectedFilterIndexRaw = 3 },
                    label = { Text("Unread ($totalUnread)") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    shape = RoundedCornerShape(14.dp)
                )
                FilterChip(
                    selected = selectedFilterIndex == 4,
                    onClick = { selectedFilterIndexRaw = 4 },
                    label = { Text("Favourites") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    shape = RoundedCornerShape(14.dp)
                )
                FilterChip(
                    selected = selectedFilterIndex == 1,
                    onClick = { selectedFilterIndexRaw = 1 },
                    label = { Text("Direct (${visibleChats.size})") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    shape = RoundedCornerShape(14.dp)
                )
                FilterChip(
                    selected = selectedFilterIndex == 2,
                    onClick = { selectedFilterIndexRaw = 2 },
                    label = { Text("Groups (${visibleGroups.size})") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    shape = RoundedCornerShape(14.dp)
                )
            }

            if (loadError != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = loadError ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { retryTick++ }) { Text("Retry") }
                }
            }

            StatusRingRow(
                statuses = statuses,
                currentUser = currentUser,
                onAddStatus = { showStatusComposer = true },
                onOpenStatus = { status ->
                    viewingStatus = status
                    scope.launch {
                        try {
                            chatRepository.markStatusSeen(status.statusId)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Seen marking is best-effort.
                        }
                    }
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
                    if (showArchived) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .clickable { showArchived = false }
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("←", modifier = Modifier.padding(end = 14.dp))
                                Text(
                                    "Archived ($archivedCount)",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = FontWeight.Bold
                                    )
                                )
                            }
                        }
                        items(archivedChats, key = { "archived_${it.chatId}" }) { chat ->
                            ChatCard(
                                chat = chat,
                                currentUserId = currentUser.uid,
                                isPinned = pinnedChatIds.contains(chat.chatId),
                                isArchived = true,
                                onChatClick = { partnerUid, name, avatar ->
                                    onOpenChat(chat.chatId, partnerUid, name, avatar)
                                },
                                onLongClick = { selectedChatForPin = chat }
                            )
                        }
                        items(
                            archivedGroups,
                            key = { "archived_group_${it.groupId.ifBlank { it.id }}" }
                        ) { group ->
                            GroupCard(
                                group = group,
                                currentUserId = currentUser.uid,
                                isArchived = true,
                                onClick = {
                                    onOpenGroupChat(
                                        group.groupId.ifBlank { group.id },
                                        group.groupName, group.groupImage
                                    )
                                },
                                onLongClick = { selectedGroupForArchive = group }
                            )
                        }
                        if (archivedCount == 0) {
                            item {
                                Text(
                                    "Koi archived chat nahi hai",
                                    modifier = Modifier.padding(20.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                    if (archivedCount > 0 && !searching) {
                        item {
                            val archivedUnread = archivedChats.sumOf {
                                (it.unreadCount[currentUser.uid] ?: 0L).coerceAtLeast(0L)
                            } + archivedGroups.sumOf {
                                (it.unreadCount[currentUser.uid] ?: 0L).coerceAtLeast(0L)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .clickable { showArchived = true }
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("🗄️", modifier = Modifier.padding(end = 14.dp))
                                Text(
                                    "Archived",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    "$archivedCount",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (archivedUnread > 0) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                text = if (archivedUnread > 99) "99+"
                                                    else "$archivedUnread",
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
                                    text = "PINNED CHATS (${pinnedList.size.coerceAtMost(3)}/3)",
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
                                isArchived = chat.chatId in archivedIds,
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
                    if (selectedFilterIndex != 1 && selectedFilterIndex != 4 && displayGroups.isNotEmpty()) {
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
                                        text = "GROUPS (${displayGroups.size})",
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

                        items(
                            displayGroups,
                            key = { "group_${it.groupId.ifBlank { it.id }}" }
                        ) { group ->
                            GroupCard(
                                group = group,
                                currentUserId = currentUser.uid,
                                isArchived = group.groupId.ifBlank { group.id } in archivedIds,
                                onClick = {
                                    onOpenGroupChat(
                                        group.groupId.ifBlank { group.id },
                                        group.groupName, group.groupImage
                                    )
                                },
                                onLongClick = { selectedGroupForArchive = group }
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
                        if (selectedFilterIndex == 0 && (pinnedList.isNotEmpty() || displayGroups.isNotEmpty())) {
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
                                isPinned = pinnedChatIds.contains(chat.chatId),
                                isArchived = chat.chatId in archivedIds,
                                onChatClick = { partnerUid, name, avatar ->
                                    onOpenChat(chat.chatId, partnerUid, name, avatar)
                                },
                                onLongClick = { selectedChatForPin = chat }
                            )
                        }
                    }

                    val nothingToShow = when (selectedFilterIndex) {
                        1 -> regularDirectList.isEmpty() && pinnedList.isEmpty()
                        2 -> displayGroups.isEmpty()
                        3 -> regularDirectList.isEmpty() && displayGroups.isEmpty()
                        4 -> pinnedList.isEmpty()
                        else -> visibleChats.isEmpty() && visibleGroups.isEmpty()
                    }
                    if (nothingToShow) {
                        item {
                            Text(
                                text = when {
                                    searching -> "No results for \"$searchQuery\""
                                    selectedFilterIndex == 3 -> "Koi unread chat nahi hai 🎉"
                                    selectedFilterIndex == 4 ->
                                        "Koi favourite (pinned) chat nahi hai. Chat ko long-press karke pin karo."
                                    archivedCount > 0 ->
                                        "Saari chats archived hain. Upar Archived me dekho."
                                    else -> "Yaha kuch nahi hai"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(24.dp)
                            )
                        }
                    }
                    }
                }
            }
        }

        // Long press dialog: pin/unpin + archive/unarchive
        selectedChatForPin?.let { chat ->
            val isCurrentlyPinned = pinnedChatIds.contains(chat.chatId)
            val isCurrentlyArchived = archivedIds.contains(chat.chatId)
            AlertDialog(
                onDismissRequest = { selectedChatForPin = null },
                title = { Text("Chat options") },
                text = {
                    Column {
                        TextButton(onClick = {
                            val toPin = chat.chatId
                            selectedChatForPin = null
                            scope.launch {
                                val res = try {
                                    userRepository.togglePinChat(toPin)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Result.failure(e)
                                }
                                if (res.isFailure) {
                                    snackbarHostState.showSnackbar(
                                        "Pin update nahi hua, dobara try karo"
                                    )
                                }
                            }
                        }) {
                            Text(
                                if (isCurrentlyPinned) "📌 Unpin karo"
                                else "📌 Pin karo (max 3)"
                            )
                        }
                        Text(
                            if (isCurrentlyArchived)
                                "Ye chat archived hai. Unarchive karne se main list me wapas aayegi."
                            else "Archive karne se chat main list se hat jayegi, delete nahi hogi.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val chatId = chat.chatId
                        val target = !isCurrentlyArchived
                        selectedChatForPin = null
                        scope.launch {
                            val res = try {
                                userRepository.setChatArchived(chatId, target)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Result.failure(e)
                            }
                            snackbarHostState.showSnackbar(
                                if (res.isSuccess) {
                                    if (target) "Chat archived 🗄️" else "Chat unarchived ✅"
                                } else {
                                    "Archive nahi hua, dobara try karo"
                                }
                            )
                        }
                    }) {
                        Text(if (isCurrentlyArchived) "Unarchive" else "Archive")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { selectedChatForPin = null }) {
                        Text("Cancel")
                    }
                }
            )
        }

        // Long press dialog: archive/unarchive group
        selectedGroupForArchive?.let { group ->
            val groupId = group.groupId.ifBlank { group.id }
            val isCurrentlyArchived = archivedIds.contains(groupId)
            AlertDialog(
                onDismissRequest = { selectedGroupForArchive = null },
                title = {
                    Text(
                        if (com.example.data.util.BatchCPrefs.chatLocked(
                                context, groupId
                            )
                        ) "🔒 Locked" else group.groupName.ifBlank { "Group" }
                    )
                },
                text = {
                    Text(
                        if (isCurrentlyArchived)
                            "Ye group archived hai. Unarchive karne se main list me wapas aayega."
                        else "Archive karne se group main list se hat jayega, delete nahi hoga."
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        val target = !isCurrentlyArchived
                        selectedGroupForArchive = null
                        scope.launch {
                            val res = try {
                                userRepository.setChatArchived(groupId, target)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Result.failure(e)
                            }
                            snackbarHostState.showSnackbar(
                                if (res.isSuccess) {
                                    if (target) "Group archived 🗄️" else "Group unarchived ✅"
                                } else {
                                    "Archive nahi hua, dobara try karo"
                                }
                            )
                        }
                    }) {
                        Text(if (isCurrentlyArchived) "Unarchive" else "Archive")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { selectedGroupForArchive = null }) {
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
                    if (postingStatus) return@StatusComposerDialog
                    postingStatus = true
                    showStatusComposer = false
                    scope.launch {
                        val posted = try {
                            chatRepository.postStatus(currentUser, text, bg)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure(e)
                        }
                        postingStatus = false
                        android.widget.Toast.makeText(
                            context,
                            if (posted.isSuccess) "Status lag gaya ✅"
                            else "Status nahi laga, dobara try karo",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                },
                onPickPhoto = {
                    showStatusComposer = false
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
            // v1.7: all of that user's live statuses in sequence,
            // not only the newest one.
            val userStatuses = statuses.filter { it.uid == status.uid }
                .sortedBy { it.createdAt?.toDate()?.time ?: Long.MAX_VALUE }
            StatusViewerDialog(
                statuses = userStatuses.ifEmpty { listOf(status) },
                startIndex = 0,
                onDismiss = { viewingStatus = null },
                currentUserId = currentUser.uid,
                onStatusSeen = { seen ->
                    scope.launch {
                        try {
                            chatRepository.markStatusSeen(seen.statusId)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Seen marking is best-effort.
                        }
                    }
                }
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
    isArchived: Boolean = false,
    onChatClick: (partnerUid: String, partnerName: String, partnerAvatar: String) -> Unit,
    onLongClick: () -> Unit
) {
    val cardContext = LocalContext.current
    var cardFocused by remember { mutableStateOf(false) }
    val partnerUid = chat.participants.firstOrNull { it != currentUserId }.orEmpty()
    val partnerDetails = chat.participantDetails[partnerUid]
    val partnerName = partnerDetails?.get("name").orEmpty().ifBlank { "User" }
    val partnerHandle = partnerDetails?.get("userId").orEmpty()
    val partnerAvatar = partnerDetails?.get("profileImage").orEmpty()

    // Locked chats must not leak preview or identity in the list (#76):
    // name, avatar, time, unread and streak are all masked.
    val isLockedChat = com.example.data.util.BatchCPrefs
        .chatLocked(cardContext, chat.chatId)
    val displayName = if (isLockedChat) "🔒 Locked" else partnerName
    val displayAvatar = if (isLockedChat) "" else partnerAvatar
    var typingNow by remember(chat.chatId) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(chat.chatId) { while (true) { typingNow = System.currentTimeMillis(); kotlinx.coroutines.delay(1_000) } }
    val partnerTyping = !isLockedChat && com.example.ui.components.isTypingFresh(chat.typing[partnerUid] ?: 0L, typingNow)
    val lastMsgText = if (isLockedChat) "🔒 Locked"
        else if (partnerTyping) "typing…"
        else chat.lastMessage.ifBlank { "Started a conversation" }
    // Streak flame only while the streak is alive (today/yesterday).
    // Calendar instead of java.time: minSdk 24 has no java.time without
    // desugaring (audit top-20 #15).
    val streakAlive = !isLockedChat && chat.streakCount > 0 && run {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val cal = java.util.Calendar.getInstance()
        val today = fmt.format(cal.time)
        cal.add(java.util.Calendar.DAY_OF_YEAR, -1)
        val yesterday = fmt.format(cal.time)
        chat.streakLastDate == today || chat.streakLastDate == yesterday
    }
    val formattedTime = if (isLockedChat) "" else formatTimestamp(chat.lastMessageTime)
    val unread = if (isLockedChat) 0L
        else (chat.unreadCount[currentUserId] ?: 0L).coerceAtLeast(0L)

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
            .then(
                if (cardFocused) Modifier.border(
                    2.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(18.dp)
                ) else Modifier
            )
            .onFocusChanged { cardFocused = it.isFocused }
            .combinedClickable(
                // Blank/self-only participants: row is inert (#27).
                onClick = {
                    if (partnerUid.isNotBlank()) {
                        onChatClick(partnerUid, partnerName, partnerAvatar)
                    }
                },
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
                imageUrl = displayAvatar,
                name = displayName,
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
                        text = displayName +
                            (if (streakAlive) "  🔥${chat.streakCount}" else "") +
                            (if (isArchived) "  🗄️ Archived" else ""),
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

                    if (isPinned && !isLockedChat) {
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GroupCard(
    group: Group,
    currentUserId: String,
    isArchived: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {}
) {
    var cardFocused by remember { mutableStateOf(false) }
    val cardContext = LocalContext.current
    val isLockedGroup = com.example.data.util.BatchCPrefs
        .chatLocked(cardContext, group.groupId.ifBlank { group.id })
    val unread = if (isLockedGroup) 0L
        else (group.unreadCount[currentUserId] ?: 0L).coerceAtLeast(0L)
    val displayName = if (isLockedGroup) "🔒 Locked" else group.groupName
    var typingNow by remember(group.groupId) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(group.groupId) { while (true) { typingNow = System.currentTimeMillis(); kotlinx.coroutines.delay(1_000) } }
    val groupTyping = !isLockedGroup && group.typing.any { (u, at) -> u != currentUserId && com.example.ui.components.isTypingFresh(at, typingNow) }
    val lastMsgText = if (isLockedGroup) "🔒 Locked"
        else if (groupTyping) "typing…"
        else if (group.lastMessageSenderName.isNotEmpty() && group.lastMessage.isNotEmpty()) {
            "${group.lastMessageSenderName}: ${group.lastMessage}"
        } else group.lastMessage.ifBlank { "Group created" }

    val formattedTime = if (isLockedGroup) "" else formatTimestamp(group.lastMessageTime)

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp)
            .then(
                if (cardFocused) Modifier.border(
                    2.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(18.dp)
                ) else Modifier
            )
            .onFocusChanged { cardFocused = it.isFocused }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .testTag("group_card_${group.groupId.ifBlank { group.id }}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            UserAvatar(
                imageUrl = if (isLockedGroup) "" else group.groupImage,
                name = displayName,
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
                            text = displayName +
                                if (isArchived && !isLockedGroup) "  🗄️ Archived" else "",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!isLockedGroup) {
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
    // Future timestamps (clock skew) render as "Just now", never a
    // future time-of-day. Calendar only: java.time needs API 26/desugar.
    val diff = (now.time - date.time).coerceAtLeast(0L)
    fun startOfDay(timeMs: Long): Long {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = timeMs
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }
    val msgDayStart = startOfDay(date.time)
    val todayStart = startOfDay(now.time)
    val dayDiff = (todayStart - msgDayStart) / (24L * 60 * 60 * 1000)
    val msgYear = java.util.Calendar.getInstance().apply { time = date }
        .get(java.util.Calendar.YEAR)
    val thisYear = java.util.Calendar.getInstance()
        .get(java.util.Calendar.YEAR)

    return when {
        diff < 60 * 1000 -> "Just now"
        dayDiff == 0L ->
            SimpleDateFormat("h:mm a", Locale.getDefault()).format(date)
        dayDiff == 1L -> "Yesterday"
        msgYear == thisYear ->
            SimpleDateFormat("MMM d", Locale.getDefault()).format(date)
        else -> SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(date)
    }
}
