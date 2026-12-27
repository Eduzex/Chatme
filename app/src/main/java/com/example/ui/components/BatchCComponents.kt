package com.example.ui.components

import android.widget.Toast
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.example.data.model.Group
import com.example.data.model.GroupMessage
import com.example.data.model.User
import com.example.data.repository.GroupRepository
import com.example.data.repository.UserRepository
import com.example.data.util.BackupManager
import com.example.data.util.BatchCPrefs
import com.example.data.util.qrBitmap
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.launch

@Composable
fun QrImage(content: String, modifier: Modifier = Modifier) {
    val bmp = remember(content) { qrBitmap(content) }
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = "QR code",
            modifier = modifier.clip(RoundedCornerShape(16.dp))
        )
    } else {
        Text("QR nahi ban paya")
    }
}

/** Tablet/TV detail-pane empty state with a subtle Cream Honey doodle pattern. */
@Composable
fun EmptyDetailPane(title: String = "No chat selected", subtitle: String = "Left side se koi chat chuno") {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val step = 72.dp.toPx()
            var row = 0
            var y = step / 2
            while (y < size.height) {
                var x = step / 2 + if (row % 2 == 0) 0f else step / 2
                while (x < size.width) {
                    drawCircle(
                        color = Color(0xFFF2B705).copy(alpha = 0.10f),
                        radius = 5.dp.toPx(),
                        center = Offset(x, y)
                    )
                    drawCircle(
                        color = Color(0xFF0E7C66).copy(alpha = 0.07f),
                        radius = 2.5.dp.toPx(),
                        center = Offset(x + 14.dp.toPx(), y + 10.dp.toPx())
                    )
                    x += step
                }
                y += step
                row++
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier.size(92.dp).clip(CircleShape)
                    .background(Color(0xFFFFE9A8).copy(alpha = 0.75f)),
                contentAlignment = Alignment.Center
            ) { Text("💬", style = MaterialTheme.typography.displaySmall) }
            Spacer(Modifier.height(16.dp))
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "🔒 Your personal messages are end-to-end encrypted",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF0E7C66)
            )
        }
    }
}

@Composable
fun PollBubble(
    message: GroupMessage,
    currentUid: String,
    onVote: (Int) -> Unit
) {
    val total = message.pollVotes.size.coerceAtLeast(1)
    val myVote = message.pollVotes[currentUid]
    Column(modifier = Modifier.fillMaxWidth().padding(4.dp)) {
        Text("📊 ${message.pollQuestion}", fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        message.pollOptions.forEachIndexed { index, option ->
            val votes = message.pollVotes.values.count { it == index.toLong() }
            val fraction = votes.toFloat() / total.toFloat()
            Column(
                modifier = Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.55f))
                    .clickable { onVote(index) }
                    .focusable()
                    .padding(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        (if (myVote == index.toLong()) "✓ " else "") + option,
                        fontWeight = if (myVote == index.toLong()) FontWeight.Bold else FontWeight.Normal
                    )
                    Text("$votes")
                }
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                )
            }
            Spacer(Modifier.height(6.dp))
        }
        Text(
            "${message.pollVotes.size} votes • tap karke vote karo",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun CreatePollDialog(
    onDismiss: () -> Unit,
    onCreate: (String, List<String>) -> Unit
) {
    var question by remember { mutableStateOf("") }
    var options by remember { mutableStateOf(listOf("", "")) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("📊 Poll banao") },
        text = {
            Column {
                OutlinedTextField(
                    value = question, onValueChange = { question = it },
                    label = { Text("Question") }, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                options.forEachIndexed { index, value ->
                    OutlinedTextField(
                        value = value,
                        onValueChange = { new ->
                            options = options.toMutableList().also { it[index] = new }
                        },
                        label = { Text("Option ${index + 1}") },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                    )
                }
                if (options.size < 6) {
                    TextButton(onClick = { options = options + "" }) { Text("+ Option add karo") }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onCreate(question, options) }) { Text("Poll bhejo") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/**
 * PIN/biometric gate. Shows children only after unlock when [locked].
 * If no PIN is set yet, it never blocks (settings sets the PIN first).
 */
@Composable
fun LockGate(
    locked: Boolean,
    title: String = "Chat locked hai",
    onBack: () -> Unit,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    var unlocked by remember(locked) { mutableStateOf(!locked || !BatchCPrefs.hasPin(context)) }
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }

    fun tryBiometric() {
        val activity = context as? FragmentActivity ?: return
        val can = BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        )
        if (can != BiometricManager.BIOMETRIC_SUCCESS) return
        val prompt = BiometricPrompt(
            activity, ContextCompat.getMainExecutor(context),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    unlocked = true
                }
            }
        )
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("ChatMe unlock karo")
                .setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
                )
                .build()
        )
    }

    LaunchedEffect(locked) { if (locked && !unlocked) tryBiometric() }

    if (unlocked) {
        content()
    } else {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = GlassWhite),
                modifier = Modifier.padding(24.dp)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("🔒", style = MaterialTheme.typography.displayMedium)
                    Spacer(Modifier.height(8.dp))
                    Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = pin,
                        onValueChange = { if (it.length <= 8) pin = it.filter { c -> c.isDigit() } },
                        label = { Text("PIN daalo") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        singleLine = true
                    )
                    if (error.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(error, color = MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = {
                            if (BatchCPrefs.checkPin(context, pin)) unlocked = true
                            else error = "PIN galat hai"
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Unlock") }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { tryBiometric() }, modifier = Modifier.fillMaxWidth()) {
                        Text("Fingerprint / face se unlock")
                    }
                    TextButton(onClick = onBack) { Text("Wapas jao") }
                }
            }
        }
    }
}

@Composable
fun ProfileQrCard(currentUser: User, onScanResult: (String) -> Unit) {
    val context = LocalContext.current
    var showQr by remember { mutableStateOf(false) }
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = GlassWhite),
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Mera QR code", fontWeight = FontWeight.Bold)
            Text(
                "Dost scan karke tumhe add kar sakta hai",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            if (showQr) {
                QrImage(
                    content = "chatme://user/${currentUser.userId}",
                    modifier = Modifier.size(220.dp)
                )
                Spacer(Modifier.height(8.dp))
                Text("@${currentUser.userId}", fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { showQr = !showQr }) {
                    Text(if (showQr) "QR chhupao" else "QR dikhao")
                }
                OutlinedButton(onClick = {
                    val options = GmsBarcodeScannerOptions.Builder()
                        .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                        .enableAutoZoom()
                        .build()
                    GmsBarcodeScanning.getClient(context, options)
                        .startScan()
                        .addOnSuccessListener { barcode ->
                            barcode.rawValue?.let(onScanResult)
                        }
                        .addOnFailureListener {
                            Toast.makeText(context, "Scan nahi hua, dobara try karo", Toast.LENGTH_SHORT).show()
                        }
                }) { Text("QR scan karo") }
            }
        }
    }
}

@Composable
fun GroupBatchCSection(
    group: Group,
    currentUser: User,
    groupRepository: GroupRepository
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isAdmin = currentUser.uid in group.adminIds || currentUser.uid == group.createdBy
    var onlyAdminsMessage by remember(group.groupId, group.onlyAdminsMessage) {
        mutableStateOf(group.onlyAdminsMessage)
    }
    var onlyAdminsEditInfo by remember(group.groupId, group.onlyAdminsEditInfo) {
        mutableStateOf(group.onlyAdminsEditInfo)
    }
    var joinApproval by remember(group.groupId, group.joinApprovalRequired) {
        mutableStateOf(group.joinApprovalRequired)
    }
    var inviteCode by remember(group.groupId, group.inviteCode) {
        mutableStateOf(group.inviteCode)
    }

    fun saveSettings() {
        scope.launch {
            groupRepository.setGroupAdminSettings(
                group.groupId, onlyAdminsMessage, onlyAdminsEditInfo, joinApproval
            )
        }
    }

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = GlassWhite),
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp)
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text("Group settings (Batch C)", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))

            @Composable
            fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(label, modifier = Modifier.weight(1f))
                    Switch(
                        checked = checked,
                        onCheckedChange = { if (isAdmin) onChange(it) },
                        enabled = isAdmin
                    )
                }
            }

            ToggleRow("Sirf admins message bhej sakte hain", onlyAdminsMessage) {
                onlyAdminsMessage = it; saveSettings()
            }
            ToggleRow("Sirf admins group info badal sakte hain", onlyAdminsEditInfo) {
                onlyAdminsEditInfo = it; saveSettings()
            }
            ToggleRow("Join karne par admin approval chahiye", joinApproval) {
                joinApproval = it; saveSettings()
            }
            if (!isAdmin) {
                Text(
                    "Ye settings sirf admin badal sakta hai",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(14.dp))
            Text("Invite code / QR", fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            if (inviteCode.isBlank()) {
                Button(onClick = {
                    scope.launch {
                        groupRepository.ensureInviteCode(group.groupId).fold(
                            onSuccess = { inviteCode = it },
                            onFailure = {
                                Toast.makeText(context, "Invite code nahi bana", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                }) { Text("Invite code banao") }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    QrImage("chatme://group/$inviteCode", Modifier.size(200.dp))
                    Spacer(Modifier.height(8.dp))
                    Text("Code: $inviteCode", fontWeight = FontWeight.Bold)
                    Text(
                        "Dost ye code/QR se group join kar sakta hai",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (isAdmin && group.pendingMembers.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Text("Join requests (${group.pendingMembers.size})", fontWeight = FontWeight.SemiBold)
                group.pendingMembers.forEach { memberUid ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(memberUid.take(12) + "…", modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            scope.launch { groupRepository.approvePendingMember(group.groupId, memberUid, true) }
                        }) { Text("Approve") }
                        TextButton(onClick = {
                            scope.launch { groupRepository.approvePendingMember(group.groupId, memberUid, false) }
                        }) { Text("Reject") }
                    }
                }
            }
        }
    }
}

@Composable
fun BatchCSettingsSection(
    currentUser: User,
    userRepository: UserRepository,
    onAppearanceChanged: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var wallpaper by remember { mutableStateOf(BatchCPrefs.wallpaper(context)) }
    var fontScale by remember { mutableStateOf(BatchCPrefs.fontScale(context)) }
    var hideSeen by remember { mutableStateOf(currentUser.hideSeen || BatchCPrefs.hideSeen(context)) }
    var hideLastSeen by remember {
        mutableStateOf(currentUser.hideLastSeen || BatchCPrefs.hideLastSeen(context))
    }
    var appLock by remember { mutableStateOf(BatchCPrefs.appLockEnabled(context)) }
    var showPinDialog by remember { mutableStateOf(false) }
    var pinInput by remember { mutableStateOf("") }
    var showBackupDialog by remember { mutableStateOf<String?>(null) }
    var backupPassword by remember { mutableStateOf("") }
    var cacheBytes by remember { mutableStateOf(BackupManager.cacheSizeBytes(context)) }
    var busy by remember { mutableStateOf(false) }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_LONG).show()

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = GlassWhite),
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp)
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text("ChatMe naye features", fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))

            Text("Wallpaper", fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                listOf(
                    "cream" to "Cream", "mint" to "Mint",
                    "peach" to "Peach", "pattern" to "Pattern"
                ).forEach { (value, label) ->
                    FilterChip(
                        selected = wallpaper == value,
                        onClick = {
                            wallpaper = value
                            BatchCPrefs.setWallpaper(context, value)
                            onAppearanceChanged()
                        },
                        label = { Text(label) }
                    )
                }
            }

            Text("Font size", fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                listOf(0.9f to "Chhota", 1.0f to "Normal", 1.15f to "Bada", 1.3f to "Bahut bada")
                    .forEach { (value, label) ->
                        FilterChip(
                            selected = fontScale == value,
                            onClick = {
                                fontScale = value
                                BatchCPrefs.setFontScale(context, value)
                                onAppearanceChanged()
                            },
                            label = { Text(label) }
                        )
                    }
            }

            @Composable
            fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(label, modifier = Modifier.weight(1f))
                    Switch(checked = checked, onCheckedChange = onChange)
                }
            }

            ToggleRow("Seen tick chhupao (blue tick nahi jayega)", hideSeen) {
                hideSeen = it
                BatchCPrefs.setHideSeen(context, it)
                scope.launch { userRepository.updatePrivacy(hideLastSeen, it) }
            }
            ToggleRow("Last seen / online chhupao", hideLastSeen) {
                hideLastSeen = it
                BatchCPrefs.setHideLastSeen(context, it)
                scope.launch { userRepository.updatePrivacy(it, hideSeen) }
            }
            ToggleRow("App lock (PIN / fingerprint)", appLock) { on ->
                if (on && !BatchCPrefs.hasPin(context)) {
                    showPinDialog = true
                } else {
                    appLock = on
                    BatchCPrefs.setAppLockEnabled(context, on)
                }
            }
            OutlinedButton(onClick = { showPinDialog = true }) {
                Text(if (BatchCPrefs.hasPin(context)) "PIN badlo" else "PIN set karo")
            }

            Spacer(Modifier.height(16.dp))
            Text("Encrypted backup", fontWeight = FontWeight.SemiBold)
            Text(
                "Profile + settings password se encrypt hokar tumhare vault me jayegi. Koi link nahi dikhega.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { showBackupDialog = "create" }, enabled = !busy) {
                    Text("Backup banao")
                }
                OutlinedButton(
                    onClick = { showBackupDialog = "restore" },
                    enabled = !busy && currentUser.backupFileId.isNotBlank()
                ) { Text("Restore karo") }
            }
            if (currentUser.backupFileId.isBlank()) {
                Text(
                    "Abhi koi backup nahi hai",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(16.dp))
            Text("Storage", fontWeight = FontWeight.SemiBold)
            Text(
                "App cache: ${"%.1f".format(cacheBytes / 1024.0 / 1024.0)} MB",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = {
                BackupManager.clearCache(context)
                cacheBytes = BackupManager.cacheSizeBytes(context)
                toast("Cache saaf ho gaya")
            }) { Text("Cache saaf karo") }
        }
    }

    if (showPinDialog) {
        AlertDialog(
            onDismissRequest = { showPinDialog = false },
            title = { Text("PIN set karo") },
            text = {
                Column {
                    Text("4-8 digit ka PIN rakho. Chat lock aur app lock isi se khulega.")
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { if (it.length <= 8) pinInput = it.filter { c -> c.isDigit() } },
                        label = { Text("PIN") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (pinInput.length >= 4) {
                        BatchCPrefs.setPin(context, pinInput)
                        pinInput = ""
                        showPinDialog = false
                        toast("PIN set ho gaya")
                    } else {
                        toast("PIN kam se kam 4 digit ka rakho")
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showPinDialog = false }) { Text("Cancel") } }
        )
    }

    showBackupDialog?.let { mode ->
        AlertDialog(
            onDismissRequest = { showBackupDialog = null },
            title = { Text(if (mode == "create") "Backup banao" else "Backup restore karo") },
            text = {
                Column {
                    Text(
                        if (mode == "create")
                            "Ek password rakho — restore ke time yahi lagega. Bhool gaye toh backup nahi khulega."
                        else "Backup wala password daalo."
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = backupPassword,
                        onValueChange = { backupPassword = it },
                        label = { Text("Password") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !busy && backupPassword.length >= 4,
                    onClick = {
                        val password = backupPassword
                        backupPassword = ""
                        showBackupDialog = null
                        busy = true
                        scope.launch {
                            if (mode == "create") {
                                BackupManager.createBackup(context, currentUser, password).fold(
                                    onSuccess = { fileId ->
                                        userRepository.setBackupFileId(fileId)
                                        toast("Backup ban gaya ✅")
                                    },
                                    onFailure = { toast("Backup nahi bana: ${it.message}") }
                                )
                            } else {
                                BackupManager.restoreBackup(
                                    context, currentUser.backupFileId, password
                                ).fold(
                                    onSuccess = { json ->
                                        BatchCPrefs.setWallpaper(
                                            context, json.optString("wallpaper", "cream")
                                        )
                                        BatchCPrefs.setFontScale(
                                            context, json.optDouble("fontScale", 1.0).toFloat()
                                        )
                                        BatchCPrefs.setHideSeen(context, json.optBoolean("hideSeen"))
                                        BatchCPrefs.setHideLastSeen(
                                            context, json.optBoolean("hideLastSeen")
                                        )
                                        wallpaper = BatchCPrefs.wallpaper(context)
                                        fontScale = BatchCPrefs.fontScale(context)
                                        onAppearanceChanged()
                                        toast("Backup restore ho gaya ✅")
                                    },
                                    onFailure = { toast("Restore nahi hua — password check karo") }
                                )
                            }
                            busy = false
                        }
                    }
                ) { Text(if (mode == "create") "Banao" else "Restore") }
            },
            dismissButton = { TextButton(onClick = { showBackupDialog = null }) { Text("Cancel") } }
        )
    }
}
