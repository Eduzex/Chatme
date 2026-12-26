package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.PeopleOutline
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.User
import com.example.data.repository.ChatRepository
import com.example.data.repository.FriendRepository
import com.example.data.repository.GroupRepository
import com.example.data.repository.UserRepository
import kotlinx.coroutines.flow.collectLatest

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
    onNavigateToSettings: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var pendingIncomingRequestsCount by remember { mutableIntStateOf(0) }

    LaunchedEffect(currentUser.uid) {
        if (currentUser.uid.isNotEmpty()) {
            friendRepository.observeIncomingRequests(currentUser.uid).collectLatest { requests ->
                pendingIncomingRequestsCount = requests.size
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
                HomeTab.entries.forEachIndexed { index, tab ->
                    val isSelected = selectedTab == index
                    NavigationBarItem(
                        selected = isSelected,
                        onClick = { selectedTab = index },
                        icon = {
                            if (tab == HomeTab.FRIENDS && pendingIncomingRequestsCount > 0) {
                                BadgedBox(
                                    badge = {
                                        Badge { Text("$pendingIncomingRequestsCount") }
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
                .background(MaterialTheme.colorScheme.background)
        ) {
            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "HomeTabContent"
            ) { targetIndex ->
                when (targetIndex) {
                    0 -> ChatsScreen(
                        currentUser = currentUser,
                        chatRepository = chatRepository,
                        groupRepository = groupRepository,
                        userRepository = userRepository,
                        onOpenChat = onOpenChat,
                        onOpenGroupChat = onOpenGroupChat,
                        onCreateGroup = onCreateGroup,
                        onNavigateToSearch = { selectedTab = 2 }
                    )
                    1 -> FriendsScreen(
                        currentUser = currentUser,
                        friendRepository = friendRepository,
                        userRepository = userRepository,
                        chatRepository = chatRepository,
                        onOpenChat = onOpenChat,
                        onNavigateToSearch = { selectedTab = 2 }
                    )
                    2 -> SearchUsersScreen(
                        currentUser = currentUser,
                        userRepository = userRepository,
                        friendRepository = friendRepository,
                        chatRepository = chatRepository,
                        onOpenChat = onOpenChat
                    )
                    3 -> ProfileScreen(
                        currentUser = currentUser,
                        onNavigateToEditProfile = onNavigateToEditProfile,
                        onNavigateToSettings = onNavigateToSettings
                    )
                }
            }
        }
    }
}
