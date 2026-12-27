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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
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
    var showDeleteDialog by remember { mutableStateOf(false) }
    var memberToRemove by remember { mutableStateOf<User?>(null) }

    var isProcessing by remember { mutableStateOf(false) }

    // Observe group details
    LaunchedEffect(groupId) {
        groupRepository.observeGroup(groupId).collectLatest { g ->
            group = g
            if (g != null) {
                editName = g.groupName
                editDesc = g.description
                membersList = userRepository.getUsersByIds(g.members)
            }
        }
    }

    // Observe friends for "Add Members" dialog
    LaunchedEffect(currentUser.uid) {
        friendRepository.observeFriends(currentUser.uid).collectLatest {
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
                val cloudRes = com.example.data.util.AttachmentUploadManager.uploadFile(context, uri, "image")
                isUploadingGroupImage = false
                cloudRes.fold(
                    onSuccess = { res ->
                        scope.launch {
                            val updateRes = groupRepository.updateGroupImage(groupId, res.fileUrl)
                            if (updateRes.isSuccess) {
                                Toast.makeText(context, "Group photo updated!", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "Failed to update group photo", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    onFailure = { err ->
                        Toast.makeText(context, "Image upload failed: ${err.message}", Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }
    }

    val isAdmin = group?.adminIds?.contains(currentUser.uid) == true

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
                    containerColor = MaterialTheme.colorScheme.background,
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
                .background(MaterialTheme.colorScheme.background)
        ) {
            if (group == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            } else {
                val currentGroup = group!!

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
                                    if (isAdmin) {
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
                                    if (isAdmin) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        IconButton(
                                            onClick = {
                                                if (currentGroup.onlyAdminsEditInfo && !isAdmin) {
                                                    Toast.makeText(
                                                        context,
                                                        "Sirf admin group info badal sakta hai",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                } else {
                                                    showEditDialog = true
                                                }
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
                            groupRepository = groupRepository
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

                        Spacer(modifier = Modifier.height(20.dp))
                    }

                    // Members Header
                    item {
                        Text(
                            text = "MEMBERS (${currentGroup.memberCount})",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            ),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                    }

                    // Members list
                    items(membersList, key = { it.uid }) { member ->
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
                                    isOnline = member.isOnline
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

                                if (isAdmin && !isSelf && !isMemberAdmin) {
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
                                onValueChange = { editName = it },
                                label = { Text("Group Name") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            OutlinedTextField(
                                value = editDesc,
                                onValueChange = { editDesc = it },
                                label = { Text("Description") },
                                maxLines = 3,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                if (editName.isNotBlank()) {
                                    showEditDialog = false
                                    scope.launch {
                                        val res = groupRepository.updateGroupInfo(
                                            groupId = groupId,
                                            groupName = editName,
                                            description = editDesc,
                                            groupImage = group?.groupImage.orEmpty()
                                        )
                                        if (res.isSuccess) {
                                            snackbarHostState.showSnackbar("Group updated successfully")
                                        } else {
                                            snackbarHostState.showSnackbar("Failed to update group")
                                        }
                                    }
                                }
                            }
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
                                    if (selectedFriendsToAdd.isNotEmpty()) {
                                        val uids = selectedFriendsToAdd.map { it.friendUid }
                                        showAddMembersDialog = false
                                        scope.launch {
                                            val res = groupRepository.addMembersToGroup(groupId, uids)
                                            if (res.isSuccess) {
                                                snackbarHostState.showSnackbar("Added ${uids.size} member(s)")
                                            } else {
                                                snackbarHostState.showSnackbar("Failed to add members")
                                            }
                                        }
                                    }
                                },
                                enabled = selectedFriendsToAdd.isNotEmpty()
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
                    text = { Text("Are you sure you want to remove ${targetMember.fullName} from the group?") },
                    confirmButton = {
                        Button(
                            onClick = {
                                val toRemoveUid = targetMember.uid
                                memberToRemove = null
                                scope.launch {
                                    val res = groupRepository.removeMemberFromGroup(groupId, toRemoveUid)
                                    if (res.isSuccess) {
                                        snackbarHostState.showSnackbar("Removed ${targetMember.fullName}")
                                    }
                                }
                            },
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

            // Leave Group Dialog
            if (showLeaveDialog) {
                AlertDialog(
                    onDismissRequest = { showLeaveDialog = false },
                    title = { Text("Leave Group") },
                    text = { Text("Are you sure you want to leave this group?") },
                    confirmButton = {
                        Button(
                            onClick = {
                                showLeaveDialog = false
                                scope.launch {
                                    val res = groupRepository.leaveGroup(groupId)
                                    if (res.isSuccess) {
                                        onLeaveOrDeleted()
                                    } else {
                                        snackbarHostState.showSnackbar("Failed to leave group")
                                    }
                                }
                            },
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
                                showDeleteDialog = false
                                scope.launch {
                                    val res = groupRepository.deleteGroup(groupId)
                                    if (res.isSuccess) {
                                        onLeaveOrDeleted()
                                    } else {
                                        snackbarHostState.showSnackbar("Failed to delete group")
                                    }
                                }
                            },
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
