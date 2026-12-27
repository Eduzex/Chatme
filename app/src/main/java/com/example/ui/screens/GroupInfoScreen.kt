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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.Security
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.Friend
import com.example.data.model.Group
import com.example.data.model.User
import com.example.data.repository.FriendRepository
import com.example.data.repository.GroupRepository
import com.example.data.repository.UserRepository
import com.example.ui.components.UserAvatar
import com.example.ui.theme.OnlineGreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

@Composable
fun GroupInfoScreen(
    groupId: String,
    currentUser: User,
    groupRepository: GroupRepository,
    friendRepository: FriendRepository,
    userRepository: UserRepository,
    onLeaveOrDeleted: () -> Unit,
    onBack: () -> Unit
) {
    // Keyed by groupId so two-pane switching resets per-group state.
    key(groupId) {
        GroupInfoContent(
            groupId, currentUser, groupRepository, friendRepository,
            userRepository, onLeaveOrDeleted, onBack
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GroupInfoContent(
    groupId: String,
    currentUser: User,
    groupRepository: GroupRepository,
    friendRepository: FriendRepository,
    userRepository: UserRepository,
    onLeaveOrDeleted: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var group by remember { mutableStateOf<Group?>(null) }
    var membersList by remember { mutableStateOf<List<User>>(emptyList()) }
    var userFriends by remember { mutableStateOf<List<Friend>>(emptyList()) }

    var showEditDialog by remember { mutableStateOf(false) }
    var editName by remember { mutableStateOf("") }
    var editDesc by remember { mutableStateOf("") }

    var showAddMembersDialog by remember { mutableStateOf(false) }
    var selectedFriendsToAdd by remember { mutableStateOf<List<Friend>>(emptyList()) }

    var showLeaveDialog by remember { mutableStateOf(false) }
    // Successor chosen when I am the last admin leaving; null = let
    // the repository promote the longest-standing member.
    var leaveSuccessorUid by remember { mutableStateOf<String?>(null) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var memberToRemove by remember { mutableStateOf<User?>(null) }

    var isProcessing by remember { mutableStateOf(false) }
    var groupLoaded by remember { mutableStateOf(false) }
    var lastMemberIds by remember { mutableStateOf<List<String>?>(null) }

    // Observe group details. Edit fields are seeded only when the edit
    // dialog opens (snapshots arrive on every message and must not reset
    // typing); members refetch only when the member list actually changes.
    LaunchedEffect(groupId) {
        groupRepository.observeGroup(groupId)
            .catch { groupLoaded = true }
            .collectLatest { g ->
                group = g
                groupLoaded = true
                if (g != null) {
                    val memberIds = g.members.distinct()
                    if (memberIds != lastMemberIds) {
                        lastMemberIds = memberIds
                        val fetched = runCatching {
                            userRepository.getUsersByIds(memberIds)
                        }.getOrDefault(emptyList())
                        val byUid = fetched.associateBy { it.uid }
                        // Missing user docs get a placeholder row instead of
                        // silently vanishing from the member list.
                        membersList = memberIds.map { uid ->
                            byUid[uid] ?: User(
                                uid = uid, fullName = "Unknown user", userId = ""
                            )
                        }
                    }
                }
            }
    }

    // Observe friends for "Add Members" dialog
    LaunchedEffect(currentUser.uid) {
        friendRepository.observeFriends(currentUser.uid)
            .catch { }
            .collectLatest {
                userFriends = it
            }
    }

    val context = LocalContext.current
    var isUploadingGroupImage by remember { mutableStateOf(false) }

    val groupImagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            isUploadingGroupImage = true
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
                    val cloudRes = com.example.data.util.AttachmentUploadManager
                        .uploadFile(context, preparedUri, "image")
                    cloudRes.fold(
                        onSuccess = { res ->
                            val updateRes = runCatching {
                                groupRepository.updateGroupImage(groupId, res.fileUrl)
                            }.getOrNull()
                            if (updateRes?.isSuccess == true) {
                                Toast.makeText(context, "Group photo updated!", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "Failed to update group photo", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onFailure = { err ->
                            Toast.makeText(context, "Image upload failed: ${err.message}", Toast.LENGTH_SHORT).show()
                        }
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Toast.makeText(context, "Image upload failed", Toast.LENGTH_SHORT).show()
                } finally {
                    isUploadingGroupImage = false
                }
            }
        }
    }

    val isAdmin = group?.adminIds?.contains(currentUser.uid) == true ||
        group?.createdBy == currentUser.uid
    val canEditInfo = isAdmin || group?.onlyAdminsEditInfo != true

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text("Group Info", fontWeight = FontWeight.Bold) },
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
        modifier = Modifier.testTag("group_info_screen")
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                
        ) {
            val loadedGroup = group
            if (loadedGroup == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (!groupLoaded) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    } else {
                        // Deleted group / no access: not an infinite spinner.
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                "Group nahi mila ya access nahi hai",
                                style = MaterialTheme.typography.titleMedium
                                    .copy(fontWeight = FontWeight.Bold)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Button(onClick = onBack) { Text("Back") }
                        }
                    }
                }
            } else {
                val currentGroup = loadedGroup

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(20.dp)
                ) {
                    // Group Header Card
                    item {
                        Card(
                            shape = RoundedCornerShape(24.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(contentAlignment = Alignment.BottomEnd) {
                                    UserAvatar(
                                        imageUrl = currentGroup.groupImage,
                                        name = currentGroup.groupName,
                                        size = 88.dp
                                    )
                                    if (canEditInfo) {
                                        Surface(
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier
                                                .size(28.dp)
                                                .clickable(enabled = !isUploadingGroupImage) {
                                                    groupImagePickerLauncher.launch(
                                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                                    )
                                                }
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                if (isUploadingGroupImage) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(16.dp),
                                                        color = MaterialTheme.colorScheme.onPrimary,
                                                        strokeWidth = 2.dp
                                                    )
                                                } else {
                                                    Icon(
                                                        imageVector = Icons.Default.CameraAlt,
                                                        contentDescription = "Change group photo",
                                                        tint = MaterialTheme.colorScheme.onPrimary,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(14.dp))

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Text(
                                        text = currentGroup.groupName,
                                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (canEditInfo) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        IconButton(
                                            onClick = {
                                                // Seed once on open; snapshots
                                                // must not reset typing.
                                                editName = currentGroup.groupName
                                                editDesc = currentGroup.description
                                                showEditDialog = true
                                            },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Edit,
                                                contentDescription = "Edit Info",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }

                                if (currentGroup.description.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = currentGroup.description,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                    )
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (isAdmin) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                    modifier = Modifier.padding(top = 4.dp)
                                ) {
                                    Text(
                                        text = if (isAdmin) "You are Admin" else "Member",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = if (isAdmin) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(18.dp))
                    }

                    item {
                        com.example.ui.components.GroupBatchCSection(
                            group = currentGroup,
                            currentUser = currentUser,
                            groupRepository = groupRepository,
                            userRepository = userRepository
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                    }

                    // Action buttons
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (isAdmin) {
                                Button(
                                    onClick = {
                                        selectedFriendsToAdd = emptyList()
                                        showAddMembersDialog = true
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary
                                    ),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PersonAdd,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Add Friends", style = MaterialTheme.typography.labelMedium)
                                }
                            }

                            FilledTonalButton(
                                onClick = {
                                    if (isAdmin) showDeleteDialog = true
                                    else showLeaveDialog = true
                                },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                                ),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = if (isAdmin) Icons.Default.Delete else Icons.AutoMirrored.Filled.Logout,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isAdmin) "Delete Group" else "Leave Group",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }

                        if (isAdmin) {
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = { showLeaveDialog = true },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Logout,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Leave Group")
                            }
                        }

                        Spacer(modifier = Modifier.height(20.dp))
                    }

                    // Members Header
                    item {
                        Text(
                            text = "MEMBERS (${currentGroup.members.distinct().size})",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            ),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                    }

                    // Members list
                    items(membersList.distinctBy { it.uid }, key = { it.uid }) { member ->
                        val isMemberAdmin = currentGroup.adminIds.contains(member.uid)
                        val isSelf = member.uid == currentUser.uid

                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                UserAvatar(
                                    imageUrl = member.profileImage,
                                    name = member.fullName,
                                    size = 44.dp,
                                    isOnline = member.isOnline && !member.hideLastSeen
                                )

                                Spacer(modifier = Modifier.width(12.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = if (isSelf) "${member.fullName} (You)" else member.fullName,
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Text(
                                        text = "@${member.userId}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                if (isMemberAdmin) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                                        modifier = Modifier.padding(end = 4.dp)
                                    ) {
                                        Text(
                                            text = "Admin",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                        )
                                    }
                                }

                                if (isAdmin && !isSelf &&
                                    member.fullName != "Unknown user"
                                ) {
                                    TextButton(onClick = {
                                        scope.launch {
                                            val res = groupRepository.setMemberAdmin(
                                                groupId, member.uid, !isMemberAdmin
                                            )
                                            Toast.makeText(
                                                context,
                                                if (res.isSuccess) {
                                                    if (!isMemberAdmin) "Admin ban gaya ✅"
                                                    else "Admin hata diya"
                                                } else res.exceptionOrNull()?.message
                                                    ?: "Admin change nahi hua",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }) {
                                        Text(if (isMemberAdmin) "Admin hatao" else "Admin banao")
                                    }
                                }

                                if (isAdmin && !isSelf && !isMemberAdmin &&
                                    member.fullName != "Unknown user"
                                ) {
                                    IconButton(
                                        onClick = { memberToRemove = member },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.PersonRemove,
                                            contentDescription = "Remove Member",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Edit Info Dialog
            if (showEditDialog) {
                AlertDialog(
                    onDismissRequest = { showEditDialog = false },
                    title = { Text("Edit Group Information") },
                    text = {
                        Column {
                            OutlinedTextField(
                                value = editName,
                                onValueChange = { if (it.length <= 50) editName = it },
                                label = { Text("Group Name") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            OutlinedTextField(
                                value = editDesc,
                                onValueChange = { if (it.length <= 160) editDesc = it },
                                label = { Text("Description") },
                                maxLines = 3,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                if (editName.isNotBlank() && !isProcessing) {
                                    isProcessing = true
                                    scope.launch {
                                        try {
                                            val res = runCatching {
                                                groupRepository.updateGroupInfo(
                                                    groupId = groupId,
                                                    groupName = editName.trim(),
                                                    description = editDesc.trim(),
                                                    groupImage = group?.groupImage.orEmpty()
                                                )
                                            }.getOrNull()
                                            if (res?.isSuccess == true) {
                                                showEditDialog = false
                                                snackbarHostState.showSnackbar("Group updated successfully")
                                            } else {
                                                snackbarHostState.showSnackbar("Failed to update group")
                                            }
                                        } finally {
                                            isProcessing = false
                                        }
                                    }
                                }
                            },
                            enabled = editName.isNotBlank() && !isProcessing
                        ) {
                            Text("Save")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showEditDialog = false }) {
                            Text("Cancel")
                        }
                    }
                )
            }

            // Add Members Dialog
            if (showAddMembersDialog) {
                val nonMemberFriends = userFriends.filter { friend ->
                    group?.members?.contains(friend.friendUid) != true
                }

                AlertDialog(
                    onDismissRequest = { showAddMembersDialog = false },
                    title = { Text("Add Friends to Group") },
                    text = {
                        if (nonMemberFriends.isEmpty()) {
                            Text("All your friends are already in this group!")
                        } else {
                            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                                nonMemberFriends.forEach { friend ->
                                    val isSelected = selectedFriendsToAdd.any { it.friendUid == friend.friendUid }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                selectedFriendsToAdd = if (isSelected) {
                                                    selectedFriendsToAdd.filter { it.friendUid != friend.friendUid }
                                                } else {
                                                    selectedFriendsToAdd + friend
                                                }
                                            }
                                            .padding(vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        UserAvatar(
                                            imageUrl = friend.friendProfileImage,
                                            name = friend.friendName,
                                            size = 36.dp
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = friend.friendName,
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                            )
                                            Text(
                                                text = "@${friend.friendUserId}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            if (group?.removedMembers
                                                    ?.containsKey(friend.friendUid) == true
                                            ) {
                                                Text(
                                                    text = "Pehle remove kiya gaya tha \u2014 add karne se wapas aa jayega",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.error
                                                )
                                            }
                                        }
                                        Checkbox(
                                            checked = isSelected,
                                            onCheckedChange = { checked ->
                                                selectedFriendsToAdd = if (checked) {
                                                    selectedFriendsToAdd + friend
                                                } else {
                                                    selectedFriendsToAdd.filter { it.friendUid != friend.friendUid }
                                                }
                                            },
                                            colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.primary)
                                        )
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        if (nonMemberFriends.isNotEmpty()) {
                            Button(
                                onClick = {
                                    if (selectedFriendsToAdd.isNotEmpty() && !isProcessing) {
                                        val uids = selectedFriendsToAdd
                                            .map { it.friendUid }.distinct()
                                        isProcessing = true
                                        scope.launch {
                                            try {
                                                val res = runCatching {
                                                    groupRepository.addMembersToGroup(groupId, uids)
                                                }.getOrNull()
                                                if (res?.isSuccess == true) {
                                                    showAddMembersDialog = false
                                                    snackbarHostState.showSnackbar("Added ${uids.size} member(s)")
                                                } else {
                                                    snackbarHostState.showSnackbar("Failed to add members")
                                                }
                                            } finally {
                                                isProcessing = false
                                            }
                                        }
                                    }
                                },
                                enabled = selectedFriendsToAdd.isNotEmpty() && !isProcessing
                            ) {
                                Text("Add (${selectedFriendsToAdd.size})")
                            }
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showAddMembersDialog = false }) {
                            Text("Cancel")
                        }
                    }
                )
            }

            // Remove Member Dialog
            memberToRemove?.let { targetMember ->
                AlertDialog(
                    onDismissRequest = { memberToRemove = null },
                    title = { Text("Remove Member") },
                    text = { Text("Are you sure you want to remove ${targetMember.fullName} from the group? Invite code se wapas join nahi kar payega \u2014 admin ko dobara add karna hoga.") },
                    confirmButton = {
                        Button(
                            onClick = {
                                if (!isProcessing) {
                                    val toRemoveUid = targetMember.uid
                                    isProcessing = true
                                    scope.launch {
                                        try {
                                            val res = runCatching {
                                                groupRepository.removeMemberFromGroup(groupId, toRemoveUid)
                                            }.getOrNull()
                                            if (res?.isSuccess == true) {
                                                memberToRemove = null
                                                snackbarHostState.showSnackbar("Removed ${targetMember.fullName}")
                                            } else {
                                                snackbarHostState.showSnackbar("Remove nahi hua")
                                            }
                                        } finally {
                                            isProcessing = false
                                        }
                                    }
                                }
                            },
                            enabled = !isProcessing,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        ) {
                            Text("Remove")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { memberToRemove = null }) {
                            Text("Cancel")
                        }
                    }
                )
            }

            // Leave Group Dialog. If I am the last admin and members
            // remain, I pick the successor admin here (default: the
            // longest-standing member, same rule as the repository);
            // the promotion happens in the leave transaction itself.
            if (showLeaveDialog) {
                // Admins who are still members; legacy groups with no
                // adminIds fall back to the creator (repository rule).
                val rawAdminIds = group?.adminIds
                    ?.filter { it.isNotBlank() }?.distinct() ?: emptyList()
                val memberUidSet = group?.members?.toSet() ?: emptySet()
                val effectiveAdmins = rawAdminIds.filter { it in memberUidSet }
                    .ifEmpty {
                        if (rawAdminIds.isEmpty()) {
                            listOfNotNull(
                                group?.createdBy?.takeIf { it in memberUidSet }
                            )
                        } else emptyList()
                    }
                val successorCandidates = membersList
                    .distinctBy { it.uid }
                    .filter { it.uid != currentUser.uid }
                // Handover happens iff no admin remains after I leave.
                val isLastAdminLeaving = successorCandidates.isNotEmpty() &&
                    effectiveAdmins.none { it != currentUser.uid } &&
                    (isAdmin || effectiveAdmins.isEmpty())
                val memberOrder = group?.members?.distinct() ?: emptyList()
                val defaultSuccessorUid = successorCandidates
                    .minWithOrNull(
                        compareBy<User> { group?.memberJoinedAt?.get(it.uid) ?: 0L }
                            .thenBy { memberOrder.indexOf(it.uid) }
                    )?.uid
                val chosenSuccessorUid = leaveSuccessorUid
                    ?.takeIf { uid -> successorCandidates.any { it.uid == uid } }
                    ?: defaultSuccessorUid
                AlertDialog(
                    onDismissRequest = { showLeaveDialog = false },
                    title = { Text("Leave Group") },
                    text = {
                        if (!isLastAdminLeaving) {
                            Text("Are you sure you want to leave this group?")
                        } else {
                            Column {
                                Text(
                                    "Tum group ke last admin ho. Jaane se pehle " +
                                        "naya admin chuno:"
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Column(
                                    modifier = Modifier
                                        .heightIn(max = 280.dp)
                                        .verticalScroll(rememberScrollState())
                                ) {
                                    successorCandidates.forEach { candidate ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    leaveSuccessorUid = candidate.uid
                                                }
                                                .padding(vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            RadioButton(
                                                selected = candidate.uid == chosenSuccessorUid,
                                                onClick = {
                                                    leaveSuccessorUid = candidate.uid
                                                }
                                            )
                                            UserAvatar(
                                                imageUrl = candidate.profileImage,
                                                name = candidate.fullName,
                                                size = 36.dp
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Text(
                                                text = candidate.fullName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                if (!isProcessing) {
                                    isProcessing = true
                                    val successorUid = if (isLastAdminLeaving) {
                                        chosenSuccessorUid
                                    } else null
                                    scope.launch {
                                        try {
                                            val res = runCatching {
                                                groupRepository.leaveGroup(
                                                    groupId, successorUid
                                                )
                                            }.getOrNull()
                                            if (res?.isSuccess == true) {
                                                showLeaveDialog = false
                                                onLeaveOrDeleted()
                                            } else {
                                                snackbarHostState.showSnackbar("Failed to leave group")
                                            }
                                        } finally {
                                            isProcessing = false
                                        }
                                    }
                                }
                            },
                            enabled = !isProcessing,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        ) {
                            Text("Leave")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showLeaveDialog = false }) {
                            Text("Cancel")
                        }
                    }
                )
            }

            // Delete Group Dialog
            if (showDeleteDialog) {
                AlertDialog(
                    onDismissRequest = { showDeleteDialog = false },
                    title = { Text("Delete Group") },
                    text = { Text("Are you sure you want to permanently delete this group? All messages and membership will be removed.") },
                    confirmButton = {
                        Button(
                            onClick = {
                                if (!isProcessing) {
                                    isProcessing = true
                                    scope.launch {
                                        try {
                                            val res = runCatching {
                                                groupRepository.deleteGroup(groupId)
                                            }.getOrNull()
                                            if (res?.isSuccess == true) {
                                                showDeleteDialog = false
                                                onLeaveOrDeleted()
                                            } else {
                                                snackbarHostState.showSnackbar("Failed to delete group")
                                            }
                                        } finally {
                                            isProcessing = false
                                        }
                                    }
                                }
                            },
                            enabled = !isProcessing,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        ) {
                            Text("Delete")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showDeleteDialog = false }) {
                            Text("Cancel")
                        }
                    }
                )
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }
}
