package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.Friend
import com.example.data.model.FriendRequest
import com.example.data.model.User
import com.example.data.repository.ChatRepository
import com.example.data.repository.FriendRepository
import com.example.data.repository.UserRepository
import com.example.ui.components.UserAvatar
import com.example.ui.theme.OnlineGreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@Composable
fun FriendsScreen(
    currentUser: User,
    friendRepository: FriendRepository,
    userRepository: UserRepository,
    chatRepository: ChatRepository,
    onOpenChat: (chatId: String, partnerUid: String, partnerName: String, partnerAvatar: String) -> Unit,
    onNavigateToSearch: () -> Unit,
    openRequestsTick: Int = 0
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    // Tab/state keyed by account: previous account's tab/requests must
    // never show for the next account. Coerced at read (audit #105).
    var selectedTabRaw by rememberSaveable(currentUser.uid) { mutableIntStateOf(0) }
    val selectedTab = selectedTabRaw.coerceIn(0, 1)
    var handledRequestsTick by rememberSaveable(currentUser.uid) { mutableIntStateOf(0) }

    // Friend-request notification lands on Requests, not Chats/Friends.
    LaunchedEffect(openRequestsTick) {
        if (openRequestsTick > 0 && openRequestsTick != handledRequestsTick) {
            handledRequestsTick = openRequestsTick
            selectedTabRaw = 1
        }
    }

    var friends by remember(currentUser.uid) { mutableStateOf<List<Friend>>(emptyList()) }
    var userChats by remember(currentUser.uid) {
        mutableStateOf<List<com.example.data.model.Chat>>(emptyList())
    }
    var incomingRequests by remember(currentUser.uid) {
        mutableStateOf<List<FriendRequest>>(emptyList())
    }
    var outgoingRequests by remember(currentUser.uid) {
        mutableStateOf<List<FriendRequest>>(emptyList())
    }
    var isLoading by remember(currentUser.uid) { mutableStateOf(true) }
    var processingRequestIds by remember(currentUser.uid) {
        mutableStateOf<Set<String>>(emptySet())
    }
    // In-flight guards: open-chat / remove / block (audit #28, #29).
    var openingFriendUids by remember(currentUser.uid) {
        mutableStateOf<Set<String>>(emptySet())
    }
    var processingFriendUids by remember(currentUser.uid) {
        mutableStateOf<Set<String>>(emptySet())
    }
    var confirmAction by remember(currentUser.uid) {
        mutableStateOf<Pair<Friend, String>?>(null)
    }

    LaunchedEffect(currentUser.uid) {
        if (currentUser.uid.isBlank()) {
            isLoading = false
            return@LaunchedEffect
        }
        // Each collector is guarded: one listener error must not crash the
        // app or cancel its sibling collectors.
        launch {
            try {
                friendRepository.observeFriends(currentUser.uid).collectLatest {
                    friends = it.filter { f -> f.friendUid.isNotBlank() }
                        .distinctBy { f -> f.friendUid }
                    isLoading = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                isLoading = false
            }
        }
        launch {
            try {
                chatRepository.observeUserChats(currentUser.uid).collectLatest {
                    userChats = it
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Chat previews are optional here.
            }
        }
        launch {
            try {
                friendRepository.observeIncomingRequests(currentUser.uid).collectLatest {
                    incomingRequests = it
                        .filter { r -> r.requestId.isNotBlank() && r.status == "pending" }
                        .distinctBy { r -> r.requestId }
                        .sortedByDescending { r -> r.createdAt?.seconds ?: 0L }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                incomingRequests = emptyList()
            }
        }
        launch {
            try {
                friendRepository.observeOutgoingRequests(currentUser.uid).collectLatest {
                    // Only pending sent requests: accepted/rejected must not
                    // linger forever in the Sent list.
                    outgoingRequests = it
                        .filter { r -> r.requestId.isNotBlank() && r.status == "pending" }
                        .distinctBy { r -> r.requestId }
                        .sortedByDescending { r -> r.createdAt?.seconds ?: 0L }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                outgoingRequests = emptyList()
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("friends_screen")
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
                    text = "Friends",
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onBackground
                )

                IconButton(
                    onClick = onNavigateToSearch,
                    modifier = Modifier.testTag("add_friend_icon_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.PersonAdd,
                        contentDescription = "Find Friends",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // Tab row
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.primary
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTabRaw = 0 },
                    text = {
                        Text(
                            text = "Friends (${friends.size})",
                            fontWeight = if (selectedTab == 0) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTabRaw = 1 },
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Requests",
                                fontWeight = if (selectedTab == 1) FontWeight.Bold else FontWeight.Normal
                            )
                            if (incomingRequests.isNotEmpty()) {
                                Spacer(modifier = Modifier.width(6.dp))
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = if (incomingRequests.size > 99) "99+"
                                                else "${incomingRequests.size}",
                                            color = Color.White,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                )
            }

            if (isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            } else if (selectedTab == 0) {
                // Friends Tab
                if (friends.isEmpty()) {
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
                                    imageVector = Icons.Default.PersonAdd,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(40.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(18.dp))
                        Text(
                            text = "No friends added yet",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Search people using their @User ID to connect.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        TextButton(onClick = onNavigateToSearch) {
                            Text("Find Friends Now", fontWeight = FontWeight.SemiBold)
                        }
                    }
                } else {
                    val sortedFriends = remember(currentUser.uid, friends, userChats) {
                        val chatTimeById = userChats.associate {
                            it.chatId to (it.lastMessageTime?.seconds ?: 0L)
                        }
                        friends.sortedWith(
                            compareByDescending<Friend> { friend ->
                                val directChatId = listOf(currentUser.uid, friend.friendUid).sorted().let { "${it[0]}_${it[1]}" }
                                chatTimeById[directChatId] ?: 0L
                            }.thenBy { it.friendName.lowercase() }
                        )
                    }

                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 12.dp)
                    ) {
                        items(sortedFriends, key = { it.friendUid }) { friend ->
                            val directChatId = listOf(currentUser.uid, friend.friendUid).sorted().let { "${it[0]}_${it[1]}" }
                            val associatedChat = userChats.firstOrNull { it.chatId == directChatId }

                            FriendItemCard(
                                friend = friend,
                                chat = associatedChat,
                                currentUserId = currentUser.uid,
                                userRepository = userRepository,
                                onOpenChat = {
                                    if (friend.friendUid in openingFriendUids) {
                                        return@FriendItemCard
                                    }
                                    openingFriendUids =
                                        openingFriendUids + friend.friendUid
                                    scope.launch {
                                      try {
                                        val partnerUser = userRepository.getUserOnce(friend.friendUid) ?: User(
                                            uid = friend.friendUid,
                                            fullName = friend.friendName,
                                            userId = friend.friendUserId,
                                            profileImage = friend.friendProfileImage
                                        )
                                        val chatRes = try {
                                            chatRepository.getOrCreateChat(currentUser, partnerUser)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            Result.failure(e)
                                        }
                                        if (chatRes.isSuccess) {
                                            // Fresh profile fields, not the
                                            // stale friend-doc copy (#28).
                                            onOpenChat(
                                                chatRes.getOrThrow(),
                                                friend.friendUid,
                                                partnerUser.fullName.ifBlank { friend.friendName },
                                                partnerUser.profileImage.ifBlank { friend.friendProfileImage }
                                            )
                                        } else {
                                            snackbarHostState.showSnackbar(
                                                "Chat khul nahi payi, dobara try karo"
                                            )
                                        }
                                      } finally {
                                        openingFriendUids =
                                            openingFriendUids - friend.friendUid
                                      }
                                    }
                                },
                                onRemoveFriend = {
                                    confirmAction = friend to "remove"
                                },
                                onBlockFriend = {
                                    confirmAction = friend to "block"
                                }
                            )
                        }
                    }
                }
            } else {
                // Friend Requests Tab
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 16.dp, horizontal = 16.dp)
                ) {
                    if (incomingRequests.isEmpty() && outgoingRequests.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 48.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "No pending friend requests",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (incomingRequests.isNotEmpty()) {
                        item {
                            Text(
                                text = "INCOMING REQUESTS",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                ),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(bottom = 8.dp)
                            )
                        }

                        items(incomingRequests, key = { it.requestId }) { req ->
                            Card(
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 10.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    UserAvatar(
                                        imageUrl = req.senderProfileImage,
                                        name = req.senderName,
                                        size = 46.dp
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = req.senderName,
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "@${req.senderUserId}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    // Accept & Reject with loading indicator and disabling
                                    val isProcessing = processingRequestIds.contains(req.requestId)
                                    IconButton(
                                        onClick = {
                                            if (!isProcessing) {
                                                processingRequestIds = processingRequestIds + req.requestId
                                                scope.launch {
                                                  try {
                                                    val res = try {
                                                        friendRepository.acceptFriendRequest(req, currentUser)
                                                    } catch (e: CancellationException) {
                                                        throw e
                                                    } catch (e: Exception) {
                                                        Result.failure(e)
                                                    }
                                                    if (res.isSuccess) {
                                                        snackbarHostState.showSnackbar("You and ${req.senderName} are now friends! Chat created.")
                                                    } else {
                                                        snackbarHostState.showSnackbar(
                                                            "Request accept nahi hui, dobara try karo"
                                                        )
                                                    }
                                                  } finally {
                                                    processingRequestIds = processingRequestIds - req.requestId
                                                  }
                                                }
                                            }
                                        },
                                        enabled = !isProcessing,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .background(OnlineGreen.copy(alpha = if (isProcessing) 0.05f else 0.15f), CircleShape)
                                            .testTag("accept_friend_request_${req.requestId}")
                                    ) {
                                        if (isProcessing) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(18.dp),
                                                strokeWidth = 2.dp,
                                                color = OnlineGreen
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = "Accept",
                                                tint = OnlineGreen,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.width(8.dp))

                                    IconButton(
                                        onClick = {
                                            if (!isProcessing) {
                                                processingRequestIds = processingRequestIds + req.requestId
                                                scope.launch {
                                                  try {
                                                    val res = try {
                                                        friendRepository.rejectFriendRequest(req.requestId)
                                                    } catch (e: CancellationException) {
                                                        throw e
                                                    } catch (e: Exception) {
                                                        Result.failure(e)
                                                    }
                                                    if (res.isSuccess) {
                                                        snackbarHostState.showSnackbar("Friend request declined.")
                                                    } else {
                                                        snackbarHostState.showSnackbar(
                                                            "Request decline nahi hui, dobara try karo"
                                                        )
                                                    }
                                                  } finally {
                                                    processingRequestIds = processingRequestIds - req.requestId
                                                  }
                                                }
                                            }
                                        },
                                        enabled = !isProcessing,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .background(MaterialTheme.colorScheme.error.copy(alpha = if (isProcessing) 0.05f else 0.15f), CircleShape)
                                            .testTag("reject_friend_request_${req.requestId}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Reject",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (outgoingRequests.isNotEmpty()) {
                        item {
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "SENT REQUESTS",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 8.dp)
                            )
                        }

                        items(outgoingRequests, key = { it.requestId }) { req ->
                            Card(
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    UserAvatar(
                                        imageUrl = req.receiverProfileImage,
                                        name = req.receiverName,
                                        size = 44.dp
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = req.receiverName,
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "@${req.receiverUserId}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        modifier = Modifier.padding(horizontal = 4.dp)
                                    ) {
                                        Text(
                                            text = "Pending",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                    val isCancelling = processingRequestIds.contains(req.requestId)
                                    TextButton(
                                        onClick = {
                                            if (!isCancelling) {
                                                processingRequestIds =
                                                    processingRequestIds + req.requestId
                                                scope.launch {
                                                  try {
                                                    val res = try {
                                                        friendRepository.cancelFriendRequest(req.requestId)
                                                    } catch (e: CancellationException) {
                                                        throw e
                                                    } catch (e: Exception) {
                                                        Result.failure(e)
                                                    }
                                                    if (res.isFailure) {
                                                    }
                                                    snackbarHostState.showSnackbar(
                                                        if (res.isSuccess) "Request cancel ho gayi"
                                                        else "Cancel nahi hua, dobara try karo"
                                                    )
                                                  } finally {
                                                    processingRequestIds =
                                                        processingRequestIds - req.requestId
                                                  }
                                                }
                                            }
                                        },
                                        enabled = !isCancelling
                                    ) {
                                        Text(if (isCancelling) "…" else "Cancel")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        confirmAction?.let { (friend, action) ->
            val isBlock = action == "block"
            val processing = friend.friendUid in processingFriendUids
            AlertDialog(
                onDismissRequest = { if (!processing) confirmAction = null },
                title = {
                    Text(if (isBlock) "Block karna hai?" else "Friend remove karna hai?")
                },
                text = {
                    Text(
                        if (isBlock)
                            "${friend.friendName} block ho jayega aur tumhe message nahi kar payega."
                        else
                            "${friend.friendName} friends list se hat jayega. Chat delete nahi hogi."
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = !processing,
                        onClick = {
                            processingFriendUids =
                                processingFriendUids + friend.friendUid
                            scope.launch {
                              try {
                                val res = try {
                                    if (isBlock) {
                                        userRepository.setUserBlocked(friend.friendUid, true)
                                    } else {
                                        friendRepository.removeFriend(
                                            currentUser.uid, friend.friendUid
                                        )
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Result.failure(e)
                                }
                                confirmAction = null
                                if (res.isFailure) {
                                }
                                snackbarHostState.showSnackbar(
                                    if (res.isSuccess) {
                                        if (isBlock) "${friend.friendName} block ho gaya"
                                        else "Removed ${friend.friendName} from friends"
                                    } else {
                                        if (isBlock) "Block nahi hua, dobara try karo"
                                        else "Remove nahi hua, dobara try karo"
                                    }
                                )
                              } finally {
                                processingFriendUids =
                                    processingFriendUids - friend.friendUid
                              }
                            }
                        }
                    ) { Text(if (isBlock) "Block karo" else "Remove karo") }
                },
                dismissButton = {
                    TextButton(
                        enabled = !processing,
                        onClick = { confirmAction = null }
                    ) { Text("Cancel") }
                }
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}

@Composable
fun FriendItemCard(
    friend: Friend,
    chat: com.example.data.model.Chat?,
    currentUserId: String,
    userRepository: UserRepository,
    onOpenChat: () -> Unit,
    onRemoveFriend: () -> Unit,
    onBlockFriend: () -> Unit = {}
) {
    var friendUserData by remember(friend.friendUid, currentUserId) {
        mutableStateOf<User?>(null)
    }
    var showMenu by remember(friend.friendUid) { mutableStateOf(false) }
    val cardContext = LocalContext.current

    LaunchedEffect(friend.friendUid) {
        try {
            userRepository.observeUser(friend.friendUid).collectLatest {
                friendUserData = it
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Presence/name fall back to the friend doc values.
        }
    }

    // Locked chat: mask identity/preview here too (audit #77).
    val isLockedChat = chat != null && com.example.data.util.BatchCPrefs
        .chatLocked(cardContext, chat.chatId)
    // "Active now" only with a fresh lastSeen (audit #47): a killed
    // process leaves isOnline=true forever.
    val isOnline = !isLockedChat && friendUserData?.let { user ->
        val seenMs = user.lastSeen?.toDate()?.time ?: 0L
        user.isOnline && !user.hideLastSeen &&
            System.currentTimeMillis() - seenMs in 0..(2 * 60 * 1000L)
    } == true
    val rawName = friendUserData?.fullName?.ifBlank { friend.friendName } ?: friend.friendName
    val rawHandle = friendUserData?.userId?.ifBlank { friend.friendUserId } ?: friend.friendUserId
    val rawAvatar = friendUserData?.profileImage?.ifBlank { friend.friendProfileImage } ?: friend.friendProfileImage
    val name = if (isLockedChat) "🔒 Locked" else rawName
    val handle = if (isLockedChat) "" else rawHandle
    val avatar = if (isLockedChat) "" else rawAvatar

    val unreadCount = if (isLockedChat) 0L
        else (chat?.unreadCount?.get(currentUserId) ?: 0L).coerceAtLeast(0L)
    val lastMsg = if (isLockedChat) "🔒 Locked" else chat?.lastMessage.orEmpty()
    val timeText = if (isLockedChat) "" else formatTimestamp(chat?.lastMessageTime)

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp)
            .clickable { onOpenChat() }
            .testTag("friend_item_${friend.friendUid}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            UserAvatar(
                imageUrl = avatar,
                name = name,
                size = 52.dp,
                isOnline = isOnline
            )

            Spacer(modifier = Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (timeText.isNotEmpty()) {
                        Text(
                            text = timeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (unreadCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))

                if (!isLockedChat) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "@$handle",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = " • ",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = if (isOnline) "Active now" else "Offline",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isOnline) OnlineGreen else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                }

                Spacer(modifier = Modifier.height(3.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (lastMsg.isNotBlank()) lastMsg else "Tap to chat 👋",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontWeight = if (unreadCount > 0) FontWeight.SemiBold else FontWeight.Normal
                        ),
                        color = if (unreadCount > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    if (unreadCount > 0) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (unreadCount > 99) "99+" else unreadCount.toString(),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            // Quick Chat Button
            FilledTonalButton(
                onClick = onOpenChat,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Chat,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("Chat", style = MaterialTheme.typography.labelMedium)
            }

            // Options menu
            Box {
                IconButton(onClick = { showMenu = true }) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "More options",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Remove Friend", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.PersonRemove,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error
                            )
                        },
                        onClick = {
                            showMenu = false
                            onRemoveFriend()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Block", color = MaterialTheme.colorScheme.error) },
                        onClick = {
                            showMenu = false
                            onBlockFriend()
                        }
                    )
                }
            }
        }
    }
}
