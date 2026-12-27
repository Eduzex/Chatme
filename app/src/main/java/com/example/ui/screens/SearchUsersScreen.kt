package com.example.ui.screens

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

/** True when the device has an internet-capable network (cheap offline check). */
internal fun isOnlineNow(context: android.content.Context): Boolean = try {
    val cm = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
        as? android.net.ConnectivityManager
    val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
    caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
} catch (e: Exception) {
    true
}

@Composable
fun SearchUsersScreen(
    currentUser: User,
    userRepository: UserRepository,
    friendRepository: FriendRepository,
    chatRepository: ChatRepository,
    onOpenChat: (chatId: String, partnerUid: String, partnerName: String, partnerAvatar: String) -> Unit,
    initialQuery: String? = null,
    initialQueryTick: Int = 0
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchError by remember { mutableStateOf<String?>(null) }
    var statusLoading by remember { mutableStateOf(false) }
    var retryTick by remember { mutableStateOf(0) }
    var handledQueryTick by rememberSaveable { mutableStateOf(0) }

    // QR scan / deep link prefill: seed the query once per request tick.
    LaunchedEffect(initialQueryTick) {
        if (initialQueryTick > 0 && initialQueryTick != handledQueryTick &&
            !initialQuery.isNullOrBlank()
        ) {
            handledQueryTick = initialQueryTick
            searchQuery = "@" + initialQuery.trim().removePrefix("@").lowercase()
        }
    }
    var isSearching by remember { mutableStateOf(false) }
    var searchResultUser by remember { mutableStateOf<User?>(null) }
    var searchFinished by remember { mutableStateOf(false) }

    var isFriend by remember { mutableStateOf(false) }
    var hasSentRequest by remember { mutableStateOf(false) }
    var incomingPendingRequest by remember { mutableStateOf<FriendRequest?>(null) }
    var isActionLoading by remember { mutableStateOf(false) }

    // Real-time search debouncing. Friendship state is reset for every new
    // query/result so a previous user's Accept/Add button can never act on
    // the wrong person, and errors are shown as errors, not "not found".
    LaunchedEffect(searchQuery, retryTick) {
        val clean = searchQuery.trim().removePrefix("@").lowercase()
        isFriend = false
        hasSentRequest = false
        incomingPendingRequest = null
        statusLoading = false
        searchError = null
        if (clean.length < 3) {
            searchResultUser = null
            searchFinished = false
            isSearching = false
            return@LaunchedEffect
        }

        isSearching = true
        searchFinished = false
        delay(400) // debounce typing
        if (!isOnlineNow(context)) {
            isSearching = false
            searchResultUser = null
            searchError = "Net nahi hai. Connection check karke dobara try karo."
            return@LaunchedEffect
        }
        val lookup = withTimeoutOrNull(12_000) {
            runCatching { userRepository.searchUserByHandle(clean) }
        }
        isSearching = false
        if (lookup == null || lookup.isFailure) {
            searchResultUser = null
            searchError = "Search nahi ho paya. Net check karke dobara try karo."
            return@LaunchedEffect
        }
        val user = lookup.getOrNull()
        searchResultUser = user
        searchFinished = true

        // Check friendship status, keyed to this exact result.
        if (user != null && user.uid.isNotBlank() && user.uid != currentUser.uid) {
            statusLoading = true
            try {
                val friends = friendRepository.observeFriends(currentUser.uid).firstOrNull() ?: emptyList()
                val outgoing = friendRepository.observeOutgoingRequests(currentUser.uid).firstOrNull() ?: emptyList()
                val incoming = friendRepository.observeIncomingRequests(currentUser.uid).firstOrNull() ?: emptyList()
                if (searchResultUser?.uid == user.uid) {
                    isFriend = friends.any { it.friendUid == user.uid }
                    hasSentRequest = outgoing.any { it.receiverId == user.uid && it.status == "pending" }
                    incomingPendingRequest = incoming.firstOrNull {
                        it.senderId == user.uid && it.status == "pending"
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Status unknown: keep action disabled via statusLoading=false
                // only after clearing, and tell the user to retry.
                if (searchResultUser?.uid == user.uid) {
                    snackbarHostState.showSnackbar("Status check nahi hua, dobara search karo")
                }
            } finally {
                if (searchResultUser?.uid == user.uid) statusLoading = false
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("search_users_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp)
        ) {
            Text(
                text = "Search People",
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onBackground
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Enter an exact User ID to find friends on chatMe.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(20.dp))

            // Large search bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search by @user_id (e.g. @dhiraj247)") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Search",
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                trailingIcon = {
                    if (isSearching) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(imageVector = Icons.Default.Clear, contentDescription = "Clear")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(20.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    unfocusedBorderColor = Color.Transparent,
                    focusedBorderColor = MaterialTheme.colorScheme.primary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("search_user_input")
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Search Results
            when {
                isSearching -> {
                    Box(modifier = Modifier.fillMaxWidth().padding(top = 40.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }
                searchResultUser != null -> {
                    val targetUser = searchResultUser ?: return@Column
                    val isSelf = targetUser.uid == currentUser.uid

                    Card(
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("search_result_card")
                    ) {
                        Column(modifier = Modifier.padding(20.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                UserAvatar(
                                    imageUrl = targetUser.profileImage,
                                    name = targetUser.fullName,
                                    size = 64.dp,
                                    isOnline = targetUser.isOnline && !targetUser.hideLastSeen
                                )

                                Spacer(modifier = Modifier.width(16.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = targetUser.fullName,
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "@${targetUser.userId}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    if (targetUser.bio.isNotEmpty()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = targetUser.bio,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            // Friendship Action Button
                            if (statusLoading) {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(22.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            } else if (isSelf) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "This is your own profile",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(12.dp),
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                    )
                                }
                            } else if (isFriend) {
                                Button(
                                    onClick = {
                                        scope.launch {
                                            val chatRes = try {
                                                chatRepository.getOrCreateChat(currentUser, targetUser)
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                Result.failure(e)
                                            }
                                            if (chatRes.isFailure) {
                                                snackbarHostState.showSnackbar(
                                                    chatRes.exceptionOrNull()?.localizedMessage
                                                        ?: "Chat khul nahi payi"
                                                )
                                            }
                                            if (chatRes.isSuccess) {
                                                onOpenChat(
                                                    chatRes.getOrThrow(),
                                                    targetUser.uid,
                                                    targetUser.fullName,
                                                    targetUser.profileImage
                                                )
                                            }
                                        }
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Chat,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Friends • Open Chat")
                                }
                            } else if (incomingPendingRequest != null) {
                                val pendingReq = incomingPendingRequest
                                Button(
                                    onClick = {
                                        val req = pendingReq ?: return@Button
                                        isActionLoading = true
                                        scope.launch {
                                            val res = try {
                                                friendRepository.acceptFriendRequest(req, currentUser)
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                Result.failure(e)
                                            }
                                            isActionLoading = false
                                            if (res.isSuccess) {
                                                isFriend = true
                                                incomingPendingRequest = null
                                                snackbarHostState.showSnackbar("You and @${targetUser.userId} are now friends! Chat created.")
                                            } else {
                                                snackbarHostState.showSnackbar(
                                                    res.exceptionOrNull()?.localizedMessage ?: "Failed to accept request"
                                                )
                                            }
                                        }
                                    },
                                    enabled = !isActionLoading,
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = OnlineGreen
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("accept_friend_from_search")
                                ) {
                                    if (isActionLoading) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            color = Color.White,
                                            strokeWidth = 2.dp
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Accept Friend Request")
                                    }
                                }
                            } else if (hasSentRequest) {
                                Column {
                                    OutlinedButton(
                                        onClick = {},
                                        enabled = false,
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.HourglassTop,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Friend Request Sent")
                                    }
                                    Spacer(modifier = Modifier.height(8.dp))
                                    OutlinedButton(
                                        onClick = {
                                            isActionLoading = true
                                            scope.launch {
                                                val res = try {
                                                    friendRepository.cancelFriendRequest(
                                                        "${currentUser.uid}_${targetUser.uid}"
                                                    )
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (e: Exception) {
                                                    Result.failure(e)
                                                }
                                                isActionLoading = false
                                                if (res.isSuccess) {
                                                    hasSentRequest = false
                                                    snackbarHostState.showSnackbar("Request cancel ho gayi")
                                                } else {
                                                    snackbarHostState.showSnackbar(
                                                        res.exceptionOrNull()?.localizedMessage
                                                            ?: "Cancel nahi hua"
                                                    )
                                                }
                                            }
                                        },
                                        enabled = !isActionLoading,
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("Request cancel karo")
                                    }
                                }
                            } else {
                                Button(
                                    onClick = {
                                        if (targetUser.uid.isBlank()) return@Button
                                        isActionLoading = true
                                        scope.launch {
                                            val res = try {
                                                friendRepository.sendFriendRequest(currentUser, targetUser)
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                Result.failure(e)
                                            }
                                            isActionLoading = false
                                            if (res.isSuccess) {
                                                hasSentRequest = true
                                                snackbarHostState.showSnackbar("Friend request sent to @${targetUser.userId}!")
                                            } else {
                                                snackbarHostState.showSnackbar(
                                                    res.exceptionOrNull()?.localizedMessage ?: "Failed to send request"
                                                )
                                            }
                                        }
                                    },
                                    enabled = !isActionLoading,
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("send_friend_request_button")
                                 ) {
                                    if (isActionLoading) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            color = MaterialTheme.colorScheme.onPrimary,
                                            strokeWidth = 2.dp
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.PersonAdd,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Add Friend")
                                    }
                                }
                            }
                        }
                    }
                }
                searchError != null -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 48.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = searchError ?: "Search nahi ho paya",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(onClick = { retryTick++ }) { Text("Dobara try karo") }
                    }
                }
                searchFinished && searchResultUser == null -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 48.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.size(64.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(32.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "No user found matching \"$searchQuery\"",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Make sure the User ID is spelled accurately.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                else -> {
                    // Initial prompt
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 48.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = if (searchQuery.trim().removePrefix("@").isNotEmpty())
                                "Pura @user_id likho (kam se kam 3 letters)"
                            else "Type an @User ID above to find friends",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}
