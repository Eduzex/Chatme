package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.PeopleOutline
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.Group
import com.example.data.model.Status
import com.example.data.model.User
import com.example.data.repository.ChatRepository
import com.example.data.repository.FriendRepository
import com.example.data.repository.GroupRepository
import com.example.data.repository.UserRepository
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.example.ui.components.EmptyDetailPane
import com.example.ui.components.GlassWhite
import com.example.ui.components.StatusComposerDialog
import com.example.ui.components.StatusRingRow
import com.example.ui.components.StatusViewerDialog
import com.example.ui.components.UserAvatar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

enum class HomeTab(
    val title: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    CHATS("Chats", Icons.Filled.ChatBubble, Icons.Outlined.ChatBubbleOutline),
    FRIENDS("Friends", Icons.Filled.People, Icons.Outlined.PeopleOutline),
    SEARCH("Search", Icons.Filled.Search, Icons.Outlined.Search),
    PROFILE("Profile", Icons.Filled.Person, Icons.Outlined.PersonOutline)
}

/** Tablet/TV rail tabs (WhatsApp-tablet style layout, Cream Honey colours). */
enum class RailTab(
    val title: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    CHATS("Chats", Icons.Filled.ChatBubble, Icons.Outlined.ChatBubbleOutline),
    UPDATES("Updates", Icons.Filled.PhotoLibrary, Icons.Outlined.PhotoLibrary),
    COMMUNITIES("Communities", Icons.Filled.Groups, Icons.Outlined.Groups),
    CALLS("Calls", Icons.Filled.Call, Icons.Outlined.Call),
    FRIENDS("Friends", Icons.Filled.People, Icons.Outlined.PeopleOutline),
    SEARCH("Search", Icons.Filled.Search, Icons.Outlined.Search),
    PROFILE("Profile", Icons.Filled.Person, Icons.Outlined.PersonOutline)
}

@Composable
fun HomeScreen(
    currentUser: User,
    userRepository: UserRepository,
    friendRepository: FriendRepository,
    chatRepository: ChatRepository,
    groupRepository: GroupRepository,
    onOpenChat: (chatId: String, partnerUid: String, partnerName: String, partnerAvatar: String) -> Unit,
    onOpenGroupChat: (groupId: String, groupName: String, groupImage: String) -> Unit,
    onCreateGroup: () -> Unit,
    onNavigateToEditProfile: () -> Unit,
    onNavigateToSettings: () -> Unit,
    currentThemeMode: com.example.ui.theme.AppThemeMode =
        com.example.ui.theme.AppThemeMode.LIGHT,
    onThemeModeChanged: (com.example.ui.theme.AppThemeMode) -> Unit = {},
    onAppearanceChanged: () -> Unit = {},
    requestedTab: String? = null,
    requestedTabTick: Int = 0,
    searchHandleRequest: String? = null,
    searchHandleTick: Int = 0
) {
    // QR-scan / deep-link search prefill, shared by both layouts.
    // Keyed by account so a previous account's handle never prefills.
    var pendingSearchHandle by rememberSaveable(currentUser.uid) {
        mutableStateOf<String?>(null)
    }
    var pendingSearchTick by rememberSaveable(currentUser.uid) { mutableIntStateOf(0) }
    var handledSearchTick by rememberSaveable(currentUser.uid) { mutableIntStateOf(0) }
    // QR group code waits for explicit confirmation (never auto-join).
    var pendingJoinCode by remember(currentUser.uid) { mutableStateOf<String?>(null) }
    var pendingJoinUid by remember(currentUser.uid) { mutableStateOf<String?>(null) }
    var joinInFlight by remember(currentUser.uid) { mutableStateOf(false) }
    val homeContext = LocalContext.current
    val homeScope = rememberCoroutineScope()
    LaunchedEffect(searchHandleTick) {
        if (searchHandleTick > 0 && searchHandleTick != handledSearchTick &&
            !searchHandleRequest.isNullOrBlank()
        ) {
            handledSearchTick = searchHandleTick
            pendingSearchHandle = searchHandleRequest
            pendingSearchTick++
        }
    }
    val onSearchHandle: (String) -> Unit = { handle ->
        pendingSearchHandle = handle
        pendingSearchTick++
    }
    val onScanResult: (String, () -> Unit) -> Unit = { scanned, goSearch ->
        handleScan(
            homeContext, scanned,
            onGroupCode = { code ->
                pendingJoinCode = code
                pendingJoinUid = currentUser.uid
            },
            onSearch = { handle ->
                onSearchHandle(handle)
                goSearch()
            }
        )
    }

    pendingJoinCode?.let { code ->
        AlertDialog(
            onDismissRequest = {
                if (!joinInFlight) {
                    pendingJoinCode = null
                    pendingJoinUid = null
                }
            },
            title = { Text("Group join karna hai?") },
            text = {
                Text(
                    "QR code se group join hoga. " +
                        "Sirf tab confirm karo jab tumne khud ye QR scan kiya ho."
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !joinInFlight,
                    onClick = {
                        // Account switched before confirming: discard.
                        if (pendingJoinUid != currentUser.uid) {
                            pendingJoinCode = null
                            pendingJoinUid = null
                            return@TextButton
                        }
                        val uid = currentUser.uid
                        joinInFlight = true
                        homeScope.launch {
                            val joinRes = try {
                                groupRepository.joinGroupByInvite(code)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Result.failure(e)
                            }
                            joinInFlight = false
                            if (Firebase.auth.currentUser?.uid == uid) {
                                pendingJoinCode = null
                                pendingJoinUid = null
                                if (joinRes.isFailure) {
                                }
                                android.widget.Toast.makeText(
                                    homeContext,
                                    if (joinRes.isSuccess) {
                                        if (joinRes.getOrNull() == "pending")
                                            "Join request bhej di, admin approve karega"
                                        else "Group join ho gaya ✅"
                                    } else {
                                        // Removed members get the real reason, not a code error.
                                        joinRes.exceptionOrNull()?.message
                                            ?.takeIf { "remove kiya gaya" in it }
                                            ?: "Group join nahi hua. Code check karke dobara try karo."
                                    },
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                ) { Text(if (joinInFlight) "Join ho raha hai…" else "Join karo") }
            },
            dismissButton = {
                TextButton(
                    enabled = !joinInFlight,
                    onClick = {
                        pendingJoinCode = null
                        pendingJoinUid = null
                    }
                ) { Text("Cancel") }
            }
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // Phone: single pane. Tablet/TV: rail + two panes. A landscape
        // phone (>=600dp wide but short) stays single-pane.
        val expanded = maxWidth >= 840.dp ||
            (maxWidth >= 600.dp && maxHeight >= 480.dp)
        if (!expanded) {
            PhoneHome(
                currentUser, userRepository, friendRepository, chatRepository,
                groupRepository, onOpenChat, onOpenGroupChat, onCreateGroup,
                onNavigateToEditProfile, onNavigateToSettings,
                requestedTab, requestedTabTick,
                pendingSearchHandle, pendingSearchTick, onScanResult
            )
        } else {
            ExpandedHome(
                currentUser, userRepository, friendRepository, chatRepository,
                groupRepository, currentThemeMode, onThemeModeChanged,
                onAppearanceChanged,
                requestedTab, requestedTabTick,
                pendingSearchHandle, pendingSearchTick, onScanResult
            )
        }
    }
}

@Composable
private fun PhoneHome(
    currentUser: User,
    userRepository: UserRepository,
    friendRepository: FriendRepository,
    chatRepository: ChatRepository,
    groupRepository: GroupRepository,
    onOpenChat: (String, String, String, String) -> Unit,
    onOpenGroupChat: (String, String, String) -> Unit,
    onCreateGroup: () -> Unit,
    onNavigateToEditProfile: () -> Unit,
    onNavigateToSettings: () -> Unit,
    requestedTab: String? = null,
    requestedTabTick: Int = 0,
    pendingSearchHandle: String? = null,
    pendingSearchTick: Int = 0,
    onScanResult: (String, () -> Unit) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Save the tab NAME (distinct key): a restored index from the tablet
    // layout / an older build can never crash or blank this screen.
    var selectedTabName by rememberSaveable("phoneTab", currentUser.uid) {
        mutableStateOf(HomeTab.CHATS.name)
    }
    val selectedTab = runCatching { HomeTab.valueOf(selectedTabName) }
        .getOrDefault(HomeTab.CHATS)
    fun selectTab(tab: HomeTab) { selectedTabName = tab.name }
    var handledTabTick by rememberSaveable(currentUser.uid) { mutableIntStateOf(0) }
    LaunchedEffect(requestedTabTick) {
        if (requestedTabTick > 0 && requestedTabTick != handledTabTick) {
            handledTabTick = requestedTabTick
            runCatching { HomeTab.valueOf(requestedTab ?: "") }
                .getOrNull()?.let { selectTab(it) }
        }
    }
    // Back on a non-Chats tab returns to Chats instead of exiting.
    BackHandler(enabled = selectedTab != HomeTab.CHATS) { selectTab(HomeTab.CHATS) }
    val tabStateHolder = rememberSaveableStateHolder()
    var pendingIncomingRequestsCount by remember(currentUser.uid) { mutableIntStateOf(0) }

    LaunchedEffect(currentUser.uid) {
        if (currentUser.uid.isNotBlank()) {
            try {
                friendRepository.observeIncomingRequests(currentUser.uid)
                    .collectLatest { requests ->
                        pendingIncomingRequestsCount =
                            requests.count { it.status == "pending" }
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pendingIncomingRequestsCount = 0
            }
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                tonalElevation = 6.dp,
                modifier = Modifier.testTag("home_bottom_navigation")
            ) {
                HomeTab.entries.forEach { tab ->
                    val isSelected = selectedTab == tab
                    NavigationBarItem(
                        selected = isSelected,
                        onClick = { selectTab(tab) },
                        icon = {
                            if (tab == HomeTab.FRIENDS && pendingIncomingRequestsCount > 0) {
                                BadgedBox(
                                    badge = {
                                        Badge {
                                            Text(
                                                if (pendingIncomingRequestsCount > 99) "99+"
                                                else "$pendingIncomingRequestsCount"
                                            )
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = if (isSelected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.title,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            } else {
                                Icon(
                                    imageVector = if (isSelected) tab.selectedIcon else tab.unselectedIcon,
                                    contentDescription = tab.title,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        },
                        label = {
                            Text(
                                text = tab.title,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        modifier = Modifier.testTag("nav_tab_${tab.title.lowercase()}")
                    )
                }
            }
        },
        modifier = Modifier.fillMaxSize()
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "HomeTabContent"
            ) { targetTab ->
              tabStateHolder.SaveableStateProvider(targetTab.name + "_" + currentUser.uid) {
                when (targetTab) {
                    HomeTab.CHATS -> ChatsScreen(
                        currentUser = currentUser,
                        chatRepository = chatRepository,
                        groupRepository = groupRepository,
                        userRepository = userRepository,
                        onOpenChat = onOpenChat,
                        onOpenGroupChat = onOpenGroupChat,
                        onCreateGroup = onCreateGroup,
                        onNavigateToSearch = { selectTab(HomeTab.SEARCH) }
                    )
                    HomeTab.FRIENDS -> FriendsScreen(
                        currentUser = currentUser,
                        friendRepository = friendRepository,
                        userRepository = userRepository,
                        chatRepository = chatRepository,
                        onOpenChat = onOpenChat,
                        onNavigateToSearch = { selectTab(HomeTab.SEARCH) },
                        openRequestsTick =
                            if (requestedTab == HomeTab.FRIENDS.name) requestedTabTick else 0
                    )
                    HomeTab.SEARCH -> SearchUsersScreen(
                        currentUser = currentUser,
                        userRepository = userRepository,
                        friendRepository = friendRepository,
                        chatRepository = chatRepository,
                        onOpenChat = onOpenChat,
                        initialQuery = pendingSearchHandle,
                        initialQueryTick = pendingSearchTick
                    )
                    HomeTab.PROFILE -> ProfileScreen(
                        currentUser = currentUser,
                        onNavigateToEditProfile = onNavigateToEditProfile,
                        onNavigateToSettings = onNavigateToSettings,
                        onScanResult = { scanned ->
                            onScanResult(scanned) { selectTab(HomeTab.SEARCH) }
                        }
                    )
                }
              }
            }
        }
    }
}

@Composable
private fun ExpandedHome(
    currentUser: User,
    userRepository: UserRepository,
    friendRepository: FriendRepository,
    chatRepository: ChatRepository,
    groupRepository: GroupRepository,
    currentThemeMode: com.example.ui.theme.AppThemeMode,
    onThemeModeChanged: (com.example.ui.theme.AppThemeMode) -> Unit,
    onAppearanceChanged: () -> Unit,
    requestedTab: String? = null,
    requestedTabTick: Int = 0,
    pendingSearchHandle: String? = null,
    pendingSearchTick: Int = 0,
    onScanResult: (String, () -> Unit) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Tab NAME with its own key: restored values can never index-crash.
    var selectedTabName by rememberSaveable("railTab", currentUser.uid) {
        mutableStateOf(RailTab.CHATS.name)
    }
    val selectedTab = runCatching { RailTab.valueOf(selectedTabName) }
        .getOrDefault(RailTab.CHATS)
    // Selected chat survives rotation/resize via saveable fields.
    // Detail state keyed by account + capped: the previous account's
    // open chat must never restore for the next account, and a huge
    // name/avatar URL must not blow saveable state (audit #3, #75).
    var detailKind by rememberSaveable(currentUser.uid) { mutableStateOf("none") }
    var detailId by rememberSaveable(currentUser.uid) { mutableStateOf("") }
    var detailPartnerUid by rememberSaveable(currentUser.uid) { mutableStateOf("") }
    var detailName by rememberSaveable(currentUser.uid) { mutableStateOf("") }
    var detailAvatar by rememberSaveable(currentUser.uid) { mutableStateOf("") }
    // Remember the group chat under GroupInfo so Back returns to it.
    var prevGroupName by rememberSaveable(currentUser.uid) { mutableStateOf("") }
    var prevGroupAvatar by rememberSaveable(currentUser.uid) { mutableStateOf("") }
    var pendingRequests by remember(currentUser.uid) { mutableIntStateOf(0) }
    val listStateHolder = rememberSaveableStateHolder()
    val railFocusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        // D-pad/TV: give the rail initial focus.
        runCatching { railFocusRequester.requestFocus() }
    }

    fun selectRailTab(tab: RailTab) {
        selectedTabName = tab.name
        // Detail pane is tied to the tab: Settings/EditProfile/CreateGroup
        // must not linger next to another tab's list. Chat/group stay.
        if (detailKind == "settings" || detailKind == "editProfile" ||
            detailKind == "createGroup"
        ) {
            detailKind = "none"
        }
    }
    var handledTabTick by rememberSaveable(currentUser.uid) { mutableIntStateOf(0) }
    LaunchedEffect(requestedTabTick) {
        if (requestedTabTick > 0 && requestedTabTick != handledTabTick) {
            handledTabTick = requestedTabTick
            // Phone tab names map onto rail tabs with the same name.
            runCatching { RailTab.valueOf(requestedTab ?: "") }
                .getOrNull()?.let { selectRailTab(it) }
        }
    }
    // Back: close detail first, then return to Chats tab.
    BackHandler(
        enabled = detailKind != "none" || selectedTab != RailTab.CHATS
    ) {
        when {
            detailKind == "groupInfo" -> {
                detailKind = "group"
                detailName = prevGroupName
                detailAvatar = prevGroupAvatar
            }
            detailKind != "none" -> detailKind = "none"
            else -> selectRailTab(RailTab.CHATS)
        }
    }

    LaunchedEffect(currentUser.uid) {
        if (currentUser.uid.isNotBlank()) {
            try {
                friendRepository.observeIncomingRequests(currentUser.uid)
                    .collectLatest {
                        pendingRequests = it.count { r -> r.status == "pending" }
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pendingRequests = 0
            }
        }
    }

    fun openChat(chatId: String, partnerUid: String, name: String, avatar: String) {
        if (chatId.isBlank() || partnerUid.isBlank()) return
        detailKind = "chat"; detailId = chatId.take(128)
        detailPartnerUid = partnerUid.take(128)
        detailName = name.take(80); detailAvatar = avatar.take(500)
    }
    fun openGroup(groupId: String, name: String, image: String) {
        if (groupId.isBlank()) return
        detailKind = "group"; detailId = groupId.take(128)
        detailName = name.take(80); detailAvatar = image.take(500)
        prevGroupName = detailName; prevGroupAvatar = detailAvatar
    }

    Row(modifier = Modifier.fillMaxSize()) {
        // Slim navigation rail (TV D-pad focusable, visible focus ring).
        Column(
            modifier = Modifier
                .width(84.dp)
                .fillMaxHeight()
                .background(GlassWhite)
                .verticalScroll(rememberScrollState())
                .padding(vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            RailTab.entries.dropLast(1).forEach { tab ->
                RailItem(
                    tab = tab,
                    selected = selectedTab == tab,
                    badge = if (tab == RailTab.FRIENDS) pendingRequests else 0,
                    onClick = { selectRailTab(tab) },
                    modifier = if (tab == RailTab.CHATS)
                        Modifier.focusRequester(railFocusRequester) else Modifier
                )
                Spacer(Modifier.height(6.dp))
            }
            Spacer(Modifier.height(12.dp))
            // Profile avatar at the bottom, like the tablet screenshot.
            var avatarFocused by remember { mutableStateOf(false) }
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .then(
                        if (avatarFocused || selectedTab == RailTab.PROFILE)
                            Modifier.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape)
                        else Modifier
                    )
                    .onFocusChanged { avatarFocused = it.isFocused }
                    .semantics {
                        role = Role.Button
                        contentDescription = "Profile"
                    }
                    .clickable { selectRailTab(RailTab.PROFILE) },
                contentAlignment = Alignment.Center
            ) {
                UserAvatar(
                    imageUrl = currentUser.profileImage,
                    name = currentUser.fullName,
                    size = 50.dp,
                    isOnline = currentUser.isOnline && !currentUser.hideLastSeen
                )
            }
        }

        // List pane (~40%).
        Box(
            modifier = Modifier
                .weight(0.42f)
                .fillMaxHeight()
        ) {
          listStateHolder.SaveableStateProvider(selectedTab.name + "_" + currentUser.uid) {
            when (selectedTab) {
                RailTab.CHATS -> ChatsScreen(
                    currentUser = currentUser,
                    chatRepository = chatRepository,
                    groupRepository = groupRepository,
                    userRepository = userRepository,
                    onOpenChat = ::openChat,
                    onOpenGroupChat = ::openGroup,
                    onCreateGroup = { detailKind = "createGroup" },
                    onNavigateToSearch = { selectRailTab(RailTab.SEARCH) }
                )
                RailTab.UPDATES -> UpdatesPane(currentUser, chatRepository)
                RailTab.COMMUNITIES -> CommunitiesPane(
                    currentUser = currentUser,
                    groupRepository = groupRepository,
                    onOpenGroup = ::openGroup,
                    onCreateGroup = { detailKind = "createGroup" }
                )
                RailTab.CALLS -> CallsPane()
                RailTab.FRIENDS -> FriendsScreen(
                    currentUser = currentUser,
                    friendRepository = friendRepository,
                    userRepository = userRepository,
                    chatRepository = chatRepository,
                    onOpenChat = ::openChat,
                    onNavigateToSearch = { selectRailTab(RailTab.SEARCH) },
                    openRequestsTick =
                        if (requestedTab == RailTab.FRIENDS.name) requestedTabTick else 0
                )
                RailTab.SEARCH -> SearchUsersScreen(
                    currentUser = currentUser,
                    userRepository = userRepository,
                    friendRepository = friendRepository,
                    chatRepository = chatRepository,
                    onOpenChat = ::openChat,
                    initialQuery = pendingSearchHandle,
                    initialQueryTick = pendingSearchTick
                )
                RailTab.PROFILE -> ProfileScreen(
                    currentUser = currentUser,
                    onNavigateToEditProfile = { detailKind = "editProfile" },
                    onNavigateToSettings = { detailKind = "settings" },
                    onScanResult = { scanned ->
                        onScanResult(scanned) { selectRailTab(RailTab.SEARCH) }
                    }
                )
            }
          }
        }

        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.outlineVariant)
        )

        // Keep notification suppression in sync with the detail pane.
        LaunchedEffect(detailKind, detailId) {
            com.example.data.util.ChatNotificationManager.setActiveConversation(
                chatId = if (detailKind == "chat") detailId else null,
                groupId = if (detailKind == "group" || detailKind == "groupInfo")
                    detailId else null,
                context = context
            )
        }

        // Detail pane (~58%).
        Box(modifier = Modifier.weight(0.58f).fillMaxHeight()) {
            when (detailKind) {
                "chat" -> if (detailId.isBlank() || detailPartnerUid.isBlank()) {
                    EmptyDetailPane()
                } else ChatConversationScreen(
                    chatId = detailId,
                    partnerUid = detailPartnerUid,
                    initialPartnerName = detailName,
                    initialPartnerAvatar = detailAvatar,
                    currentUserId = currentUser.uid,
                    chatRepository = chatRepository,
                    userRepository = userRepository,
                    onBack = { detailKind = "none" }
                )
                "group" -> if (detailId.isBlank()) {
                    EmptyDetailPane()
                } else GroupChatScreen(
                    groupId = detailId,
                    initialGroupName = detailName,
                    initialGroupImage = detailAvatar,
                    currentUser = currentUser,
                    groupRepository = groupRepository,
                    onOpenGroupInfo = { gid ->
                        prevGroupName = detailName
                        prevGroupAvatar = detailAvatar
                        detailKind = "groupInfo"; detailId = gid
                    },
                    onBack = { detailKind = "none" }
                )
                "groupInfo" -> if (detailId.isBlank()) {
                    EmptyDetailPane()
                } else GroupInfoScreen(
                    groupId = detailId,
                    currentUser = currentUser,
                    groupRepository = groupRepository,
                    friendRepository = friendRepository,
                    userRepository = userRepository,
                    onLeaveOrDeleted = { detailKind = "none" },
                    onBack = {
                        detailKind = "group"
                        detailName = prevGroupName
                        detailAvatar = prevGroupAvatar
                    }
                )
                "createGroup" -> CreateGroupScreen(
                    currentUser = currentUser,
                    friendRepository = friendRepository,
                    groupRepository = groupRepository,
                    userRepository = userRepository,
                    onGroupCreated = { gid, name, img -> openGroup(gid, name, img) },
                    onBack = { detailKind = "none" }
                )
                "editProfile" -> EditProfileScreen(
                    currentUser = currentUser,
                    userRepository = userRepository,
                    onBack = { detailKind = "none" }
                )
                "settings" -> SettingsScreen(
                    currentUser = currentUser,
                    currentThemeMode = currentThemeMode,
                    onThemeModeChanged = onThemeModeChanged,
                    onAppearanceChanged = onAppearanceChanged,
                    userRepository = userRepository,
                    onLogout = { detailKind = "none" },
                    onBack = { detailKind = "none" }
                )
                else -> when (selectedTab) {
                    RailTab.CALLS -> EmptyDetailPane(
                        "No call selected", "Calls Batch D me aayengi"
                    )
                    RailTab.UPDATES -> EmptyDetailPane(
                        "No status selected", "Left side se status chuno"
                    )
                    RailTab.COMMUNITIES -> EmptyDetailPane(
                        "No community selected", "Left side se group chuno"
                    )
                    else -> EmptyDetailPane()
                }
            }
        }
    }
}

@Composable
private fun RailItem(
    tab: RailTab,
    selected: Boolean,
    badge: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var focused by remember { mutableStateOf(false) }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .size(68.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(
                when {
                    selected -> MaterialTheme.colorScheme.primaryContainer
                    focused -> MaterialTheme.colorScheme.surfaceVariant
                    else -> Color.Transparent
                }
            )
            .then(
                if (focused) Modifier.border(
                    2.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(18.dp)
                ) else Modifier
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(vertical = 8.dp)
            .testTag("rail_tab_${tab.title.lowercase()}")
    ) {
        BadgedBox(
            badge = {
                if (badge > 0) Badge { Text(if (badge > 99) "99+" else "$badge") }
            }
        ) {
            Icon(
                imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                contentDescription = tab.title,
                modifier = Modifier.size(27.dp),
                tint = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            tab.title,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun UpdatesPane(currentUser: User, chatRepository: ChatRepository) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var statuses by remember(currentUser.uid) { mutableStateOf<List<Status>>(emptyList()) }
    var showComposer by remember(currentUser.uid) { mutableStateOf(false) }
    var viewing by remember(currentUser.uid) { mutableStateOf<Status?>(null) }
    var posting by remember(currentUser.uid) { mutableStateOf(false) }
    LaunchedEffect(currentUser.uid) {
        statuses = emptyList()
        try {
            chatRepository.observeStatuses().collectLatest { statuses = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            statuses = emptyList()
        }
    }
    // Photo status: pick -> upload to vault -> post (was a dead button).
    val statusPhotoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null && !posting) {
            posting = true
            scope.launch {
              try {
                val up = com.example.data.util.AttachmentUploadManager
                    .uploadFile(context, uri)
                val posted = up.fold(
                    onSuccess = { fr ->
                        try {
                            chatRepository.postStatus(
                                currentUser, "", 0xFFFFE9A8L, fr.fileUrl
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure(e)
                        }
                    },
                    onFailure = { Result.failure(it) }
                )
                android.widget.Toast.makeText(
                    context,
                    if (posted.isSuccess) "Status lag gaya ✅"
                    else "Photo status nahi laga, net check karo",
                    android.widget.Toast.LENGTH_LONG
                ).show()
              } finally {
                posting = false
              }
            }
        }
    }
    Column(modifier = Modifier.fillMaxSize().padding(18.dp)) {
        Text("Updates", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(14.dp))
        Text("Status", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        StatusRingRow(
            statuses = statuses,
            currentUser = currentUser,
            onAddStatus = { showComposer = true },
            onOpenStatus = { status ->
                viewing = status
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
        Spacer(Modifier.height(20.dp))
        Text("Channels", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = GlassWhite),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("📣 Channels jald aa rahe hain", fontWeight = FontWeight.SemiBold)
                Text(
                    "Abhi status yahi se lagao aur dekho. Channel wala hissa agle batch me.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
    if (showComposer) {
        StatusComposerDialog(
            onPostText = { text, bg ->
                if (!posting) {
                    posting = true
                    showComposer = false
                    scope.launch {
                      try {
                        val posted = try {
                            chatRepository.postStatus(currentUser, text, bg)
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
                      } finally {
                        posting = false
                      }
                    }
                }
            },
            onPickPhoto = {
                showComposer = false
                statusPhotoLauncher.launch(
                    PickVisualMediaRequest(
                        ActivityResultContracts.PickVisualMedia.ImageOnly
                    )
                )
            },
            onDismiss = { showComposer = false }
        )
    }
    viewing?.let { status ->
        StatusViewerDialog(status = status, onDismiss = { viewing = null })
    }
}

@Composable
private fun CommunitiesPane(
    currentUser: User,
    groupRepository: GroupRepository,
    onOpenGroup: (String, String, String) -> Unit,
    onCreateGroup: () -> Unit
) {
    var groups by remember(currentUser.uid) { mutableStateOf<List<Group>>(emptyList()) }
    LaunchedEffect(currentUser.uid) {
        groups = emptyList()
        try {
            groupRepository.observeUserGroups(currentUser.uid).collectLatest {
                groups = it.filter { g -> g.groupId.ifBlank { g.id }.isNotBlank() }
                    .distinctBy { g -> g.groupId.ifBlank { g.id } }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            groups = emptyList()
        }
    }
    Column(modifier = Modifier.fillMaxSize().padding(18.dp)) {
        Text("Communities", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "Tumhare saare groups ek jagah",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(14.dp))
        Button(onClick = onCreateGroup, modifier = Modifier.fillMaxWidth()) {
            Text("Naya group / community banao")
        }
        Spacer(Modifier.height(12.dp))
        val joinContext = LocalContext.current
        val joinScope = rememberCoroutineScope()
        var joinCode by remember(currentUser.uid) { mutableStateOf("") }
        var joining by remember(currentUser.uid) { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.OutlinedTextField(
                value = joinCode,
                onValueChange = { joinCode = it.take(64) },
                label = { Text("Invite code daalo") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(10.dp))
            Button(
                enabled = !joining && joinCode.isNotBlank(),
                onClick = {
                    if (joinCode.isNotBlank() && !joining) {
                        joining = true
                        joinScope.launch {
                          try {
                            val joinRes = try {
                                groupRepository.joinGroupByInvite(joinCode.trim())
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Result.failure(e)
                            }
                            joinRes.fold(
                                onSuccess = { result ->
                                    android.widget.Toast.makeText(
                                        joinContext,
                                        if (result == "pending")
                                            "Join request bhej di, admin approve karega"
                                        else "Group join ho gaya ✅",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                    joinCode = ""
                                },
                                onFailure = { err ->
                                    android.widget.Toast.makeText(
                                        joinContext,
                                        // Removed members get the real reason, not a code error.
                                        err.message
                                            ?.takeIf { "remove kiya gaya" in it }
                                            ?: "Join nahi hua. Code check karke dobara try karo.",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                }
                            )
                          } finally {
                            joining = false
                          }
                        }
                    }
                }
            ) { Text(if (joining) "Join ho raha hai…" else "Join") }
        }
        Spacer(Modifier.height(14.dp))
        if (groups.isEmpty()) {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = GlassWhite),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("👥", style = MaterialTheme.typography.displaySmall)
                    Spacer(Modifier.height(8.dp))
                    Text("Stay connected with a community", fontWeight = FontWeight.Bold)
                    Text(
                        "Group banao ya invite code se join karo — yaha dikhega.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(groups, key = { it.groupId.ifBlank { it.id } }) { group ->
                    var focused by remember { mutableStateOf(false) }
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = GlassWhite),
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (focused) Modifier.border(
                                    2.5.dp, MaterialTheme.colorScheme.primary,
                                    RoundedCornerShape(18.dp)
                                ) else Modifier
                            )
                            .onFocusChanged { focused = it.isFocused }
                            .clickable {
                                onOpenGroup(group.groupId.ifBlank { group.id }, group.groupName, group.groupImage)
                            }
                    ) {
                        val isLockedGroup = com.example.data.util.BatchCPrefs
                            .chatLocked(joinContext, group.groupId.ifBlank { group.id })
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            UserAvatar(
                                imageUrl = if (isLockedGroup) "" else group.groupImage,
                                name = if (isLockedGroup) "🔒 Locked" else group.groupName,
                                size = 52.dp
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    if (isLockedGroup) "🔒 Locked" else group.groupName,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    if (isLockedGroup) "🔒 Locked"
                                    else "${group.memberCount} members" +
                                        if (group.lastMessage.isNotBlank()) " • ${group.lastMessage}" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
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
private fun CallsPane() {
    Column(modifier = Modifier.fillMaxSize().padding(18.dp)) {
        Text("Calls", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(14.dp))
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = GlassWhite),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("📞", style = MaterialTheme.typography.displaySmall)
                Spacer(Modifier.height(8.dp))
                Text("Voice/video calls Batch D me aayengi", fontWeight = FontWeight.Bold)
                Text(
                    "Call history yaha dikhegi. Abhi chat aur voice note use karo.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}


/**
 * QR scan result: chatme://group/CODE asks for confirmation first
 * (never auto-joins), chatme://user/handle prefills Search.
 * Parsed with Uri: scheme/host case-insensitive, only the first path
 * segment counts, trailing path/query ignored (audit r2-1 #6, #22).
 */
private fun handleScan(
    context: android.content.Context,
    scanned: String,
    onGroupCode: (String) -> Unit,
    onSearch: (String) -> Unit
) {
    val uri = runCatching { android.net.Uri.parse(scanned.trim()) }.getOrNull()
    val scheme = uri?.scheme?.lowercase()
    val host = uri?.host?.lowercase()
    val firstSegment = uri?.pathSegments?.firstOrNull()?.trim().orEmpty()
    when {
        scheme == "chatme" && host == "group" -> {
            if (!firstSegment.matches(Regex("^[A-Za-z0-9_-]{1,64}$"))) {
                android.widget.Toast.makeText(
                    context, "Group code sahi nahi hai", android.widget.Toast.LENGTH_SHORT
                ).show()
            } else {
                onGroupCode(firstSegment)
            }
        }
        scheme == "chatme" && host == "user" -> {
            val handle = firstSegment.removePrefix("@").lowercase()
            if (!handle.matches(Regex("^[a-z0-9_]{3,30}$"))) {
                android.widget.Toast.makeText(
                    context, "QR me sahi @user_id nahi hai",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            } else {
                // Prefill Search with the handle; user taps Add Friend there.
                onSearch(handle)
            }
        }
        else -> android.widget.Toast.makeText(
            context, "Ye ChatMe QR nahi hai", android.widget.Toast.LENGTH_SHORT
        ).show()
    }
}
