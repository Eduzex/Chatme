package com.example.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.ui.platform.LocalContext
import com.example.data.util.AttachmentUploadManager
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.Friend
import com.example.data.model.User
import com.example.data.repository.FriendRepository
import com.example.data.repository.GroupRepository
import com.example.data.repository.UserRepository
import com.example.ui.components.PRESET_AVATARS
import com.example.ui.components.UserAvatar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch

val GROUP_AVATAR_PRESETS = listOf(
    "https://images.unsplash.com/photo-1522071820081-009f0129c71c?w=150&auto=format&fit=crop&q=80",
    "https://images.unsplash.com/photo-1517245386807-bb43f82c33c4?w=150&auto=format&fit=crop&q=80",
    "https://images.unsplash.com/photo-1529156069898-49953e39b3ac?w=150&auto=format&fit=crop&q=80",
    "https://images.unsplash.com/photo-1543269865-cbf427effbad?w=150&auto=format&fit=crop&q=80",
    "https://images.unsplash.com/photo-1511632765486-a01980e01a18?w=150&auto=format&fit=crop&q=80"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateGroupScreen(
    currentUser: User,
    friendRepository: FriendRepository,
    groupRepository: GroupRepository,
    userRepository: UserRepository,
    onGroupCreated: (groupId: String, groupName: String, groupImage: String) -> Unit,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var groupName by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var selectedAvatar by remember { mutableStateOf(GROUP_AVATAR_PRESETS.first()) }
    var friends by remember { mutableStateOf<List<Friend>>(emptyList()) }
    var selectedFriends by remember { mutableStateOf<List<Friend>>(emptyList()) }
    var friendSearchQuery by remember { mutableStateOf("") }
    var isCreating by remember { mutableStateOf(false) }
    var isUploadingCustom by remember { mutableStateOf(false) }
    val context = LocalContext.current

    // Photo picker at screen level: registering it inside a LazyRow item
    // loses the result if the item leaves composition while picking.
    val groupPhotoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null && !isUploadingCustom) {
            isUploadingCustom = true
            scope.launch {
                try {
                    // Strip EXIF/GPS before upload; never fall back to
                    // the original photo if preparation fails.
                    val preparedUri = runCatching {
                        com.example.data.util.ImageUtils
                            .preparePhotoForSend(context, uri)
                    }.getOrNull()
                    if (preparedUri == null) {
                        Toast.makeText(
                            context,
                            "Photo taiyaar nahi hui, dobara try karo",
                            Toast.LENGTH_LONG
                        ).show()
                        return@launch
                    }
                    val cloudRes = AttachmentUploadManager.uploadFile(
                        context, preparedUri, "image"
                    )
                    cloudRes.fold(
                        onSuccess = { res ->
                            selectedAvatar = res.fileUrl
                            Toast.makeText(context, "Group photo uploaded!", Toast.LENGTH_SHORT).show()
                        },
                        onFailure = { err ->
                            Toast.makeText(context, "Upload failed: ${err.message}", Toast.LENGTH_LONG).show()
                        }
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Toast.makeText(context, "Upload failed", Toast.LENGTH_LONG).show()
                } finally {
                    isUploadingCustom = false
                }
            }
        }
    }

    LaunchedEffect(currentUser.uid) {
        if (currentUser.uid.isNotEmpty()) {
            friendRepository.observeFriends(currentUser.uid)
                .catch { /* listener error must not crash the screen */ }
                .collectLatest {
                    friends = it.distinctBy { friend -> friend.friendUid }
                }
        }
    }

    val filteredFriends = friends.filter {
        if (friendSearchQuery.isBlank()) true
        else it.friendName.contains(friendSearchQuery, ignoreCase = true) ||
                it.friendUserId.contains(friendSearchQuery, ignoreCase = true)
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text("Create New Group", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                )
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 8.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(modifier = Modifier.padding(16.dp)) {
                    Button(
                        onClick = {
                            if (groupName.isNotBlank() && selectedFriends.isNotEmpty() && !isCreating) {
                                isCreating = true
                                scope.launch {
                                    try {
                                        val memberUsers = selectedFriends
                                            .distinctBy { it.friendUid }
                                            .filter { it.friendUid.isNotBlank() &&
                                                it.friendUid != currentUser.uid }
                                            .map { f ->
                                                User(
                                                    uid = f.friendUid,
                                                    fullName = f.friendName,
                                                    userId = f.friendUserId,
                                                    profileImage = f.friendProfileImage
                                                )
                                            }
                                        if (memberUsers.isEmpty()) {
                                            snackbarHostState.showSnackbar(
                                                "Kam se kam 1 friend select karo"
                                            )
                                            return@launch
                                        }
                                        val result = withTimeoutOrNull(20_000) {
                                            groupRepository.createGroup(
                                                creator = currentUser,
                                                groupName = groupName.trim(),
                                                description = description.trim(),
                                                groupImage = selectedAvatar,
                                                members = memberUsers
                                            )
                                        }
                                        when {
                                            result == null -> snackbarHostState
                                                .showSnackbar(
                                                    "Network slow/offline hai — group ban raha hai ya nahi, list me check karo"
                                                )
                                            result.isSuccess -> onGroupCreated(
                                                result.getOrThrow(),
                                                groupName.trim(), selectedAvatar
                                            )
                                            else -> snackbarHostState.showSnackbar(
                                                result.exceptionOrNull()
                                                    ?.localizedMessage
                                                    ?: "Failed to create group"
                                            )
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        snackbarHostState.showSnackbar(
                                            "Failed to create group"
                                        )
                                    } finally {
                                        isCreating = false
                                    }
                                }
                            }
                        },
                        enabled = groupName.isNotBlank() && selectedFriends.isNotEmpty() && !isCreating,
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("submit_create_group_button")
                    ) {
                        if (isCreating) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.5.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Groups,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Create Group (${selectedFriends.size + 1} members)",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp)
                            )
                        }
                    }
                }
            }
        },
        modifier = Modifier.testTag("create_group_screen")
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(20.dp)
            ) {
                // Avatar Selection
                item {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        UserAvatar(
                            imageUrl = selectedAvatar,
                            name = groupName.ifBlank { "Group" },
                            size = 80.dp
                        )

                        Spacer(modifier = Modifier.height(14.dp))

                        Text(
                            text = "Choose Group Avatar",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            // Tile 1: Custom Photo Upload Button
                            item {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primaryContainer)
                                        .clickable(enabled = !isUploadingCustom) {
                                            groupPhotoPickerLauncher.launch(
                                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                            )
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isUploadingCustom) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            color = MaterialTheme.colorScheme.primary,
                                            strokeWidth = 2.dp
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.AddAPhoto,
                                            contentDescription = "Upload Photo",
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                }
                            }

                            items(GROUP_AVATAR_PRESETS) { avatarUrl ->
                                val isSelected = avatarUrl == selectedAvatar
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .clickable { selectedAvatar = avatarUrl }
                                        .background(
                                            if (isSelected) MaterialTheme.colorScheme.primary
                                            else Color.Transparent,
                                            CircleShape
                                        )
                                        .padding(if (isSelected) 3.dp else 0.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    UserAvatar(
                                        imageUrl = avatarUrl,
                                        name = "Avatar",
                                        size = 44.dp
                                    )
                                    if (isSelected) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(Color.Black.copy(alpha = 0.4f), CircleShape),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = "Selected",
                                                tint = Color.White,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(20.dp))
                }

                // Name & Description
                item {
                    OutlinedTextField(
                        value = groupName,
                        onValueChange = { if (it.length <= 50) groupName = it },
                        label = { Text("Group Name *") },
                        placeholder = { Text("e.g. Friends Lounge, Developers, Study Group") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("group_name_input")
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    OutlinedTextField(
                        value = description,
                        onValueChange = { if (it.length <= 160) description = it },
                        label = { Text("Group Description (Optional)") },
                        placeholder = { Text("What is this group about?") },
                        maxLines = 3,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("group_desc_input")
                    )

                    Spacer(modifier = Modifier.height(24.dp))
                }

                // Members Header & Search
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "ADD FRIENDS",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            ),
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "${selectedFriends.size} selected",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Selected friends chips row
                    if (selectedFriends.isNotEmpty()) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(bottom = 12.dp)
                        ) {
                            items(selectedFriends, key = { it.friendUid }) { friend ->
                                InputChip(
                                    selected = true,
                                    onClick = {
                                        selectedFriends = selectedFriends.filter { it.friendUid != friend.friendUid }
                                    },
                                    label = { Text(friend.friendName, maxLines = 1) },
                                    trailingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Remove",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    },
                                    colors = InputChipDefaults.inputChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                    ),
                                    shape = RoundedCornerShape(12.dp)
                                )
                            }
                        }
                    }

                    if (friends.size > 4) {
                        OutlinedTextField(
                            value = friendSearchQuery,
                            onValueChange = { friendSearchQuery = it },
                            placeholder = { Text("Filter friends...") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp)
                        )
                    }
                }

                // Friends List Checkboxes
                if (friends.isEmpty()) {
                    item {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "No friends available yet",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Add friends via the Search tab first to invite them to groups.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    items(filteredFriends, key = { it.friendUid }) { friend ->
                        val isSelected = selectedFriends.any { it.friendUid == friend.friendUid }
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected)
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                else
                                    MaterialTheme.colorScheme.surface
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clickable {
                                    selectedFriends = if (isSelected) {
                                        selectedFriends.filter { it.friendUid != friend.friendUid }
                                    } else {
                                        (selectedFriends + friend)
                                            .distinctBy { it.friendUid }
                                    }
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                UserAvatar(
                                    imageUrl = friend.friendProfileImage,
                                    name = friend.friendName,
                                    size = 42.dp
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = friend.friendName,
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "@${friend.friendUserId}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { checked ->
                                        selectedFriends = if (checked) {
                                            (selectedFriends + friend)
                                                .distinctBy { it.friendUid }
                                        } else {
                                            selectedFriends.filter { it.friendUid != friend.friendUid }
                                        }
                                    },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = MaterialTheme.colorScheme.primary,
                                        checkmarkColor = MaterialTheme.colorScheme.onPrimary
                                    )
                                )
                            }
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
}
