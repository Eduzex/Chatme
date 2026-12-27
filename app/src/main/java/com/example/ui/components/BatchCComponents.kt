package com.example.ui.components

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Stable client-message-id for one attempt: retrying the SAME attempt
 * (same [key]) reuses [previousId] so the repo dedupes instead of
 * duplicating; a different attempt gets a fresh id from [newId].
 * Returns (key, id) to store for the next retry.
 */
internal fun attemptClientMessageId(
    previousKey: String?,
    previousId: String,
    key: String,
    newId: () -> String
): Pair<String, String> =
    if (previousKey == key && previousId.isNotBlank()) key to previousId
    else key to newId()

/** Typing heartbeat freshness: 3s heartbeat, stale after 6s. A partner
 * clock slightly ahead still counts; far-future stamps do not stick. */
internal fun isTypingFresh(heartbeatMs: Long, nowMs: Long): Boolean {
    if (heartbeatMs <= 0L) return false
    val age = nowMs - heartbeatMs
    return age in -10_000L..10_000L
}

/**
 * Streak alive = last streak date is today or yesterday in UTC, matching
 * ChatRepository.updateStreak (which stores UTC dates). Device-local
 * dates hid/showed the flame wrongly near midnight.
 */
internal fun streakAliveUtc(lastDate: String, nowMs: Long): Boolean {
    if (lastDate.isBlank()) return false
    val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
    fmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
    val cal = java.util.Calendar.getInstance(
        java.util.TimeZone.getTimeZone("UTC")
    )
    cal.timeInMillis = nowMs
    val today = fmt.format(cal.time)
    cal.add(java.util.Calendar.DAY_OF_YEAR, -1)
    return lastDate == today || lastDate == fmt.format(cal.time)
}

/**
 * PIN lockout remaining on the monotonic clock. [untilElapsedMs] is a
 * SystemClock.elapsedRealtime() deadline, so moving the wall clock
 * forward cannot bypass it. elapsedRealtime resets on reboot: when the
 * boot count changed (or is unknown) the stored deadline is meaningless,
 * so the full [durationMs] restarts instead of trusting wall time
 * (caller re-persists the new deadline). -1 = no lockout stored.
 */
internal fun lockoutRemainingMs(
    untilElapsedMs: Long,
    nowElapsedMs: Long,
    storedBootCount: Int,
    currentBootCount: Int,
    durationMs: Long
): Long {
    if (untilElapsedMs <= 0L || durationMs <= 0L) return 0L
    if (storedBootCount < 0 || currentBootCount < 0 ||
        storedBootCount != currentBootCount
    ) {
        return durationMs
    }
    return (untilElapsedMs - nowElapsedMs).coerceAtLeast(0L)
}

/** Exponential PIN lockout: 30s, 60s, 120s, ... capped at 15 minutes. */
internal fun pinLockoutMs(failedAttempts: Int): Long {
    if (failedAttempts < 5) return 0L
    val shift = (failedAttempts - 5).coerceAtMost(5)
    return (30_000L shl shift).coerceAtMost(15 * 60_000L)
}

/**
 * Process-wide claim so nested app+chat LockGates cannot both fire a
 * biometric prompt at once. The gate that loses the claim retries its
 * auto prompt after the winner finishes (unless the user cancelled).
 */
private object BiometricPromptClaim {
    private val claimed = java.util.concurrent.atomic.AtomicBoolean(false)
    fun tryClaim(): Boolean = claimed.compareAndSet(false, true)
    fun release() { claimed.set(false) }
}

@Composable
fun QrImage(content: String, modifier: Modifier = Modifier) {
    // 640x640 pixel loop must not run on the main thread during composition.
    val bmpState = produceState<Bitmap?>(initialValue = null, content) {
        value = withContext(Dispatchers.Default) { qrBitmap(content) }
    }
    val bmp = bmpState.value
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = "QR code",
            modifier = modifier.clip(RoundedCornerShape(16.dp))
        )
    } else {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(modifier = Modifier.size(28.dp))
        }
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
    pendingVote: Int? = null,
    onVote: (Int) -> Unit
) {
    // v1.7 multi-choice polls: question carries an invisible marker and
    // pollVotes[uid] is a bitmask of chosen options.
    val isMulti = message.pollQuestion.endsWith("\u2063multi")
    val displayQuestion = message.pollQuestion.removeSuffix("\u2063multi")
    fun votedFor(uidVote: Long?, index: Int): Boolean = when {
        uidVote == null -> false
        isMulti -> (uidVote shr index) and 1L == 1L
        else -> uidVote == index.toLong()
    }
    val validVotes = message.pollVotes.values.count { it > 0 || !isMulti && it >= 0 }
    val total = validVotes.coerceAtLeast(1)
    val myVote = pendingVote?.toLong() ?: message.pollVotes[currentUid]
    Column(modifier = Modifier.fillMaxWidth().padding(4.dp)) {
        if (message.deleted) {
            Text("📊 Poll delete ho gaya hai", fontWeight = FontWeight.Bold)
            return@Column
        }
        Text("📊 $displayQuestion", fontWeight = FontWeight.Bold)
        if (isMulti) Text("Multiple options chun sakte ho", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        message.pollOptions.forEachIndexed { index, option ->
            val votes = message.pollVotes.values.count { votedFor(it, index) }
            val fraction = (votes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
            Column(
                modifier = Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.55f))
                    // clickable is already focusable; an extra focusable()
                    // created a second D-pad stop with no visible ring.
                    .clickable { onVote(index) }
                    .padding(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        (if (votedFor(myVote, index)) "✓ " else "") + option,
                        fontWeight = if (votedFor(myVote, index)) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    // Results stay hidden until this user has voted.
                    if (myVote != null) {
                        Text("$votes • ${(fraction * 100).toInt()}%")
                    }
                }
                if (myVote != null) {
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        Text(
            if (myVote == null) "Vote karke result dekho"
            else "$validVotes votes • tap karke vote badlo",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun CreatePollDialog(
    onDismiss: () -> Unit,
    onCreate: (String, List<String>, Boolean) -> Unit
) {
    var question by remember { mutableStateOf("") }
    var multiChoice by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf(listOf("", "")) }
    val cleanOptions = options.map { it.trim() }.filter { it.isNotEmpty() }
    val hasDuplicates = cleanOptions.size != cleanOptions.distinctBy { it.lowercase() }.size
    val isValid = question.isNotBlank() && cleanOptions.size >= 2 && !hasDuplicates
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("📊 Poll banao") },
        text = {
            Column {
                OutlinedTextField(
                    value = question,
                    onValueChange = { if (it.length <= 200) question = it },
                    label = { Text("Question") }, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                options.forEachIndexed { index, value ->
                    OutlinedTextField(
                        value = value,
                        onValueChange = { new ->
                            if (new.length <= 80) {
                                options = options.toMutableList().also { it[index] = new }
                            }
                        },
                        label = { Text("Option ${index + 1}") },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                    )
                }
                if (options.size < 6) {
                    TextButton(onClick = { options = options + "" }) { Text("+ Option add karo") }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Multiple options allow karo",
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = multiChoice,
                        onCheckedChange = { multiChoice = it }
                    )
                }
                if (hasDuplicates) {
                    Text(
                        "Options alag-alag rakho, duplicate nahi chalega",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = isValid,
                onClick = { onCreate(question.trim(), cleanOptions, multiChoice) }
            ) { Text("Poll bhejo") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/**
 * PIN/biometric gate. Shows children only after unlock when [locked].
 * If no PIN is set yet, it never blocks (settings sets the PIN first).
 *
 * Security behaviour:
 * - Re-locks after the app has been in the background longer than
 *   [RELOCK_GRACE_MS] (lifecycle observer; short trips to a picker or the
 *   biometric sheet do not force a re-unlock).
 * - Wrong PINs are counted persistently with an exponential lockout, and
 *   the PIN field is cleared on every failure / backgrounding.
 * - FLAG_SECURE is set while the gate is showing, so the locked content
 *   does not appear in Recents thumbnails or screenshots.
 */
private const val RELOCK_GRACE_MS = 30_000L
private const val LOCK_ATTEMPTS_PREFS = "chatme_lock_attempts"

@Composable
fun LockGate(
    locked: Boolean,
    title: String = "Chat locked hai",
    onBack: () -> Unit,
    // Lets the caller keep its data effects off while gated and react
    // to a background re-lock. Optional; existing callers unaffected.
    onUnlockedChange: ((Boolean) -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    var unlocked by remember(locked) {
        mutableStateOf(!locked || !BatchCPrefs.hasPin(context))
    }
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var backgroundedAt by remember { mutableLongStateOf(0L) }

    val attemptsPrefs = remember(context) {
        context.getSharedPreferences(LOCK_ATTEMPTS_PREFS, Context.MODE_PRIVATE)
    }
    var failedAttempts by remember {
        mutableIntStateOf(attemptsPrefs.getInt("failed", 0))
    }
    // Monotonic lockout deadline (elapsedRealtime + boot count), NOT
    // wall clock: setting the device clock forward must not bypass it.
    fun bootCount(): Int = try {
        android.provider.Settings.Global.getInt(
            context.contentResolver,
            android.provider.Settings.Global.BOOT_COUNT, -1
        )
    } catch (_: Exception) { -1 }
    var lockoutUntilElapsed by remember {
        mutableLongStateOf(
            attemptsPrefs.getLong("lockout_until_elapsed", 0L)
        )
    }
    var lockoutDurationMs by remember {
        mutableLongStateOf(attemptsPrefs.getLong("lockout_duration", 0L))
    }
    var nowElapsedMs by remember {
        mutableLongStateOf(SystemClock.elapsedRealtime())
    }
    val lockoutRemainingSec = (
        (lockoutRemainingMs(
            lockoutUntilElapsed, nowElapsedMs,
            attemptsPrefs.getInt("lockout_boot", -1), bootCount(),
            lockoutDurationMs
        ) + 999) / 1000
        ).coerceAtLeast(0L)

    // Reboot since the lockout was stored: elapsedRealtime restarted,
    // so restart the full duration on this boot and re-persist it.
    LaunchedEffect(Unit) {
        val storedBoot = attemptsPrefs.getInt("lockout_boot", -1)
        if (lockoutUntilElapsed > 0L && lockoutDurationMs > 0L &&
            (storedBoot < 0 || storedBoot != bootCount())
        ) {
            lockoutUntilElapsed =
                SystemClock.elapsedRealtime() + lockoutDurationMs
            attemptsPrefs.edit()
                .putLong("lockout_until_elapsed", lockoutUntilElapsed)
                .putInt("lockout_boot", bootCount())
                .apply()
        }
    }

    LaunchedEffect(lockoutUntilElapsed) {
        while (SystemClock.elapsedRealtime() < lockoutUntilElapsed) {
            nowElapsedMs = SystemClock.elapsedRealtime()
            delay(500)
        }
        nowElapsedMs = SystemClock.elapsedRealtime()
    }

    LaunchedEffect(unlocked) { onUnlockedChange?.invoke(unlocked) }

    fun recordSuccess() {
        failedAttempts = 0
        lockoutUntilElapsed = 0L
        lockoutDurationMs = 0L
        attemptsPrefs.edit().putInt("failed", 0)
            .putLong("lockout_until_elapsed", 0L)
            .putLong("lockout_duration", 0L)
            .remove("lockout_until")
            .apply()
        pin = ""
        error = ""
        unlocked = true
    }

    fun recordFailure() {
        failedAttempts += 1
        pin = ""
        if (failedAttempts >= 5) {
            lockoutDurationMs = pinLockoutMs(failedAttempts)
            lockoutUntilElapsed =
                SystemClock.elapsedRealtime() + lockoutDurationMs
            nowElapsedMs = SystemClock.elapsedRealtime()
            error = "Bahut galat try ho gaya — thodi der baad try karo"
        } else {
            error = "PIN galat hai (${5 - failedAttempts} try bache hain)"
        }
        attemptsPrefs.edit()
            .putInt("failed", failedAttempts)
            .putLong("lockout_until_elapsed", lockoutUntilElapsed)
            .putLong("lockout_duration", lockoutDurationMs)
            .putInt("lockout_boot", bootCount())
            .remove("lockout_until")
            .apply()
    }

    // Re-lock on background (after the grace period).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, locked) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    backgroundedAt = SystemClock.elapsedRealtime()
                    pin = ""
                }
                Lifecycle.Event.ON_START -> {
                    if (locked && unlocked && backgroundedAt > 0L &&
                        SystemClock.elapsedRealtime() - backgroundedAt > RELOCK_GRACE_MS &&
                        BatchCPrefs.hasPin(context)
                    ) {
                        unlocked = false
                        pin = ""
                        error = ""
                    }
                    backgroundedAt = 0L
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // FLAG_SECURE while the gate is showing (restored afterwards only if
    // we were the ones who set it, so a per-chat screenshot block survives).
    val gateShowing = locked && !unlocked
    DisposableEffect(gateShowing) {
        val window = (context as? Activity)?.window
        var weSetSecure = false
        if (gateShowing && window != null) {
            val alreadySecure =
                (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
            if (!alreadySecure) {
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                weSetSecure = true
            }
        }
        onDispose {
            if (weSetSecure) {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    val biometricAvailable = remember(locked, unlocked) {
        BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        ) == BiometricManager.BIOMETRIC_SUCCESS
    }

    // Set when the user cancels the auto prompt: never re-fire it for
    // this gate instance (manual button still works).
    var autoBiometricSuppressed by remember { mutableStateOf(false) }

    fun tryBiometric(auto: Boolean) {
        val activity = context as? FragmentActivity
        if (activity == null) {
            if (!auto) error = "Biometric is phone par available nahi hai"
            return
        }
        if (!biometricAvailable) {
            if (!auto) error = "Fingerprint/face set nahi hai — PIN daalo"
            return
        }
        // Nested app+chat gates: only one prompt process-wide. The
        // losing gate's auto effect below retries once this releases.
        if (!BiometricPromptClaim.tryClaim()) {
            // Marker read by the auto-retry effect; cleared there.
            error = "Ek unlock prompt pehle se khula hai"
            return
        }
        val prompt = BiometricPrompt(
            activity, ContextCompat.getMainExecutor(context),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult
                ) {
                    BiometricPromptClaim.release()
                    recordSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    BiometricPromptClaim.release()
                    if (errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                        errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON
                    ) {
                        autoBiometricSuppressed = true
                    } else if (errorCode != BiometricPrompt.ERROR_CANCELED) {
                        error = "Biometric nahi chala — PIN daalo"
                    }
                }

                override fun onAuthenticationFailed() {
                    error = "Fingerprint match nahi hua, dobara try karo"
                }
            }
        )
        try {
            prompt.authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle("ChatMe unlock karo")
                    .setAllowedAuthenticators(
                        BiometricManager.Authenticators.BIOMETRIC_WEAK or
                            BiometricManager.Authenticators.DEVICE_CREDENTIAL
                    )
                    .build()
            )
        } catch (_: Exception) {
            BiometricPromptClaim.release()
            if (!auto) error = "Biometric nahi chala — PIN daalo"
        }
    }

    // Auto prompt once per lock episode. If a nested gate holds the
    // claim, wait and retry after it finishes instead of stacking a
    // second prompt; stop retrying once the user cancels.
    LaunchedEffect(locked, unlocked) {
        if (locked && !unlocked && !autoBiometricSuppressed) {
            var waitedMs = 0L
            while (!autoBiometricSuppressed && waitedMs <= 30_000L) {
                tryBiometric(auto = true)
                // tryBiometric claimed+showed, or was suppressed by
                // availability: either way one attempt per episode,
                // unless another gate held the claim.
                if (error != "Ek unlock prompt pehle se khula hai") break
                error = ""
                delay(700)
                waitedMs += 700
            }
        }
    }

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
                        onValueChange = {
                            if (it.length <= 8) pin = it.filter { c -> c.isDigit() }
                        },
                        label = { Text("PIN daalo") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        singleLine = true,
                        enabled = lockoutRemainingSec <= 0
                    )
                    if (lockoutRemainingSec > 0) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "PIN lock hai — $lockoutRemainingSec second baad try karo",
                            color = MaterialTheme.colorScheme.error
                        )
                    } else if (error.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(error, color = MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = {
                            if (lockoutRemainingSec > 0) return@Button
                            if (BatchCPrefs.checkPin(context, pin)) recordSuccess()
                            else recordFailure()
                        },
                        enabled = lockoutRemainingSec <= 0 && pin.length >= 4,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Unlock") }
                    if (biometricAvailable) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { tryBiometric(auto = false) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Fingerprint / face se unlock")
                        }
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
                            val value = barcode.rawValue
                            if (value.isNullOrBlank()) {
                                Toast.makeText(
                                    context, "QR padha nahi gaya",
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                onScanResult(value)
                            }
                        }
                        .addOnCanceledListener {
                            Toast.makeText(
                                context, "Scan cancel ho gaya",
                                Toast.LENGTH_SHORT
                            ).show()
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
    groupRepository: GroupRepository,
    userRepository: UserRepository? = null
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

    var savingSettings by remember { mutableStateOf(false) }
    var pendingActionUid by remember { mutableStateOf<String?>(null) }
    // Resolve join-request uids to names so admins don't approve blind.
    var pendingNames by remember(group.groupId) {
        mutableStateOf<Map<String, String>>(emptyMap())
    }
    LaunchedEffect(group.pendingMembers, userRepository) {
        val repo = userRepository
        if (repo != null && group.pendingMembers.isNotEmpty()) {
            val fetched = runCatching {
                repo.getUsersByIds(group.pendingMembers)
            }.getOrDefault(emptyList())
            pendingNames = fetched.associate { user ->
                user.uid to user.fullName.ifBlank {
                    user.userId.ifBlank { "User" }
                }
            }
        }
    }

    fun saveSettings(prevMessage: Boolean, prevEdit: Boolean, prevJoin: Boolean) {
        if (savingSettings) return
        savingSettings = true
        val msg = onlyAdminsMessage
        val edit = onlyAdminsEditInfo
        val join = joinApproval
        scope.launch {
            groupRepository.setGroupAdminSettings(group.groupId, msg, edit, join).fold(
                onSuccess = {},
                onFailure = {
                    // Revert the switches instead of silently snapping back
                    // on the next snapshot with no explanation.
                    onlyAdminsMessage = prevMessage
                    onlyAdminsEditInfo = prevEdit
                    joinApproval = prevJoin
                    Toast.makeText(
                        context, "Setting save nahi hui, dobara try karo",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )
            savingSettings = false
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
                        onCheckedChange = { if (isAdmin && !savingSettings) onChange(it) },
                        enabled = isAdmin && !savingSettings
                    )
                }
            }

            ToggleRow("Sirf admins message bhej sakte hain", onlyAdminsMessage) {
                val prev = onlyAdminsMessage
                onlyAdminsMessage = it
                saveSettings(prev, onlyAdminsEditInfo, joinApproval)
            }
            ToggleRow("Sirf admins group info badal sakte hain", onlyAdminsEditInfo) {
                val prev = onlyAdminsEditInfo
                onlyAdminsEditInfo = it
                saveSettings(onlyAdminsMessage, prev, joinApproval)
            }
            ToggleRow("Join karne par admin approval chahiye", joinApproval) {
                val prev = joinApproval
                joinApproval = it
                saveSettings(onlyAdminsMessage, onlyAdminsEditInfo, prev)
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
                if (!isAdmin) {
                    Text(
                        "Invite code sirf admin bana sakta hai",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else Button(onClick = {
                    scope.launch {
                        groupRepository.ensureInviteCode(group.groupId).fold(
                            onSuccess = { inviteCode = it },
                            onFailure = {
                                Toast.makeText(context, "Invite code nahi bana", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                }) { Text("Invite code banao") }
            } else if (!isAdmin) {
                // Invite code/QR is admin-only; members must not be able
                // to invite anyone by sharing it.
                Text(
                    "Invite code sirf admin dekh sakta hai",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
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
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(onClick = {
                        scope.launch {
                            groupRepository.revokeInviteCode(group.groupId).fold(
                                onSuccess = {
                                    inviteCode = ""
                                    Toast.makeText(
                                        context,
                                        "Invite code band ho gaya",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                onFailure = {
                                    Toast.makeText(
                                        context,
                                        "Invite code band nahi hua",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            )
                        }
                    }) { Text("Invite code band karo (revoke)") }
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
                        Text(
                            pendingNames[memberUid]
                                ?: ("User " + memberUid.take(6) + "…"),
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            enabled = pendingActionUid == null,
                            onClick = {
                                pendingActionUid = memberUid
                                scope.launch {
                                    groupRepository.approvePendingMember(
                                        group.groupId, memberUid, true
                                    ).onFailure {
                                        Toast.makeText(
                                            context, "Approve nahi hua",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                    pendingActionUid = null
                                }
                            }
                        ) { Text("Approve") }
                        TextButton(
                            enabled = pendingActionUid == null,
                            onClick = {
                                pendingActionUid = memberUid
                                scope.launch {
                                    groupRepository.approvePendingMember(
                                        group.groupId, memberUid, false
                                    ).onFailure {
                                        Toast.makeText(
                                            context, "Reject nahi hua",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                    pendingActionUid = null
                                }
                            }
                        ) { Text("Reject") }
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
    var pinDialogForAppLock by remember { mutableStateOf(false) }
    var pinInput by remember { mutableStateOf("") }
    var pinConfirm by remember { mutableStateOf("") }
    var currentPinInput by remember { mutableStateOf("") }
    var showDisableLockDialog by remember { mutableStateOf(false) }
    var showBackupDialog by remember { mutableStateOf<String?>(null) }
    var backupPassword by remember { mutableStateOf("") }
    var backupConfirm by remember { mutableStateOf("") }
    // Cache size is a disk walk: compute it off the main thread, not in
    // composition. null = still measuring.
    var cacheBytes by remember { mutableStateOf<Long?>(null) }
    var clearingCache by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var privacySeq by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        cacheBytes = withContext(Dispatchers.IO) { BackupManager.cacheSizeBytes(context) }
    }

    fun closePinDialog() {
        showPinDialog = false
        pinDialogForAppLock = false
        pinInput = ""
        pinConfirm = ""
        currentPinInput = ""
    }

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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp).horizontalScroll(rememberScrollState())) {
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp).horizontalScroll(rememberScrollState())) {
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

            ToggleRow("Seen tick chhupao (blue tick nahi jayega)", hideSeen) { on ->
                val prev = hideSeen
                val seq = ++privacySeq
                hideSeen = on
                BatchCPrefs.setHideSeen(context, on)
                scope.launch {
                    userRepository.updatePrivacy(hideLastSeen, on).onFailure {
                        // Only the latest toggle may revert state; a
                        // stale failure must not undo a newer choice.
                        if (seq == privacySeq) {
                            hideSeen = prev
                            BatchCPrefs.setHideSeen(context, prev)
                            toast("Setting save nahi hui, dobara try karo")
                        }
                    }
                }
            }
            ToggleRow("Last seen / online chhupao", hideLastSeen) { on ->
                val prev = hideLastSeen
                val seq = ++privacySeq
                hideLastSeen = on
                BatchCPrefs.setHideLastSeen(context, on)
                scope.launch {
                    val res = userRepository.updatePrivacy(on, hideSeen)
                    if (seq == privacySeq) {
                        if (res.isFailure) {
                            hideLastSeen = prev
                            BatchCPrefs.setHideLastSeen(context, prev)
                            toast("Setting save nahi hui, dobara try karo")
                        } else {
                            // Presence follows only a saved setting.
                            userRepository.updatePresence(!on)
                        }
                    }
                }
            }
            ToggleRow("App lock (PIN / fingerprint)", appLock) { on ->
                when {
                    on && !BatchCPrefs.hasPin(context) -> {
                        pinDialogForAppLock = true
                        showPinDialog = true
                    }
                    !on && BatchCPrefs.hasPin(context) -> {
                        // Turning the lock off needs the current PIN.
                        currentPinInput = ""
                        showDisableLockDialog = true
                    }
                    else -> {
                        appLock = on
                        BatchCPrefs.setAppLockEnabled(context, on)
                    }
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
                if (cacheBytes == null) "App cache: gin rahe hain…"
                else "App cache: ${"%.1f".format((cacheBytes ?: 0L) / 1024.0 / 1024.0)} MB",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                enabled = !clearingCache,
                onClick = {
                    clearingCache = true
                    scope.launch {
                        val freed = withContext(Dispatchers.IO) {
                            val before = BackupManager.cacheSizeBytes(context)
                            // Clear Coil's memory + disk cache too, otherwise
                            // images reappear instantly and size looks wrong.
                            try {
                                val loader = coil.Coil.imageLoader(context)
                                loader.memoryCache?.clear()
                                loader.diskCache?.clear()
                            } catch (_: Exception) {}
                            BackupManager.clearCache(context)
                            val after = BackupManager.cacheSizeBytes(context)
                            cacheBytes = after
                            (before - after).coerceAtLeast(0L)
                        }
                        clearingCache = false
                        toast(
                            "Cache saaf ho gaya (${"%.1f".format(freed / 1024.0 / 1024.0)} MB)"
                        )
                    }
                }
            ) { Text(if (clearingCache) "Saaf ho raha hai…" else "Cache saaf karo") }
        }
    }

    if (showPinDialog) {
        val changingPin = BatchCPrefs.hasPin(context)
        AlertDialog(
            onDismissRequest = { closePinDialog() },
            title = { Text(if (changingPin) "PIN badlo" else "PIN set karo") },
            text = {
                Column {
                    Text("4-8 digit ka PIN rakho. Chat lock aur app lock isi se khulega.")
                    if (changingPin) {
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = currentPinInput,
                            onValueChange = {
                                if (it.length <= 8) {
                                    currentPinInput = it.filter { c -> c.isDigit() }
                                }
                            },
                            label = { Text("Purana PIN") },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.NumberPassword
                            ),
                            singleLine = true
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = {
                            if (it.length <= 8) pinInput = it.filter { c -> c.isDigit() }
                        },
                        label = { Text("Naya PIN") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword
                        ),
                        singleLine = true
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = pinConfirm,
                        onValueChange = {
                            if (it.length <= 8) pinConfirm = it.filter { c -> c.isDigit() }
                        },
                        label = { Text("PIN dobara daalo") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword
                        ),
                        singleLine = true,
                        isError = pinConfirm.isNotEmpty() && pinConfirm != pinInput,
                        supportingText = {
                            if (pinConfirm.isNotEmpty() && pinConfirm != pinInput) {
                                Text("Dono PIN ek jaise nahi hain")
                            }
                        }
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = pinInput.length >= 4 && pinInput == pinConfirm &&
                        (!changingPin || currentPinInput.length >= 4),
                    onClick = {
                        when {
                            changingPin &&
                                !BatchCPrefs.checkPin(context, currentPinInput) ->
                                toast("Purana PIN galat hai")
                            pinInput.length < 4 ->
                                toast("PIN kam se kam 4 digit ka rakho")
                            pinInput != pinConfirm ->
                                toast("Dono PIN ek jaise nahi hain")
                            else -> {
                                BatchCPrefs.setPin(context, pinInput)
                                if (pinDialogForAppLock) {
                                    // Setting a PIN from the app-lock toggle
                                    // must actually turn app lock on.
                                    appLock = true
                                    BatchCPrefs.setAppLockEnabled(context, true)
                                }
                                closePinDialog()
                                toast("PIN set ho gaya")
                            }
                        }
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { closePinDialog() }) { Text("Cancel") }
            }
        )
    }

    if (showDisableLockDialog) {
        AlertDialog(
            onDismissRequest = {
                showDisableLockDialog = false
                currentPinInput = ""
            },
            title = { Text("App lock band karo") },
            text = {
                Column {
                    Text("Band karne ke liye apna PIN daalo.")
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = currentPinInput,
                        onValueChange = {
                            if (it.length <= 8) {
                                currentPinInput = it.filter { c -> c.isDigit() }
                            }
                        },
                        label = { Text("PIN") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword
                        ),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = currentPinInput.length >= 4,
                    onClick = {
                        if (BatchCPrefs.checkPin(context, currentPinInput)) {
                            appLock = false
                            BatchCPrefs.setAppLockEnabled(context, false)
                            showDisableLockDialog = false
                            currentPinInput = ""
                            toast("App lock band ho gaya")
                        } else {
                            currentPinInput = ""
                            toast("PIN galat hai")
                        }
                    }
                ) { Text("Band karo") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showDisableLockDialog = false
                    currentPinInput = ""
                }) { Text("Cancel") }
            }
        )
    }

    showBackupDialog?.let { mode ->
        AlertDialog(
            onDismissRequest = {
                showBackupDialog = null
                backupPassword = ""
                backupConfirm = ""
            },
            title = { Text(if (mode == "create") "Backup banao" else "Backup restore karo") },
            text = {
                Column {
                    Text(
                        if (mode == "create")
                            "Ek password rakho (kam se kam 6 character) — restore ke time yahi lagega. Bhool gaye toh backup nahi khulega."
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
                    if (mode == "create") {
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = backupConfirm,
                            onValueChange = { backupConfirm = it },
                            label = { Text("Password dobara daalo") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            isError = backupConfirm.isNotEmpty() &&
                                backupConfirm != backupPassword,
                            supportingText = {
                                if (backupConfirm.isNotEmpty() &&
                                    backupConfirm != backupPassword
                                ) {
                                    Text("Dono password ek jaise nahi hain")
                                }
                            }
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    // New backups need 6+; restore still accepts older
                    // 4-character passwords so old backups stay openable.
                    enabled = !busy && (if (mode == "create") {
                        backupPassword.length >= 6 && backupPassword == backupConfirm
                    } else {
                        backupPassword.length >= 4
                    }),
                    onClick = {
                        val password = backupPassword
                        backupPassword = ""
                        backupConfirm = ""
                        showBackupDialog = null
                        busy = true
                        scope.launch {
                            if (mode == "create") {
                                BackupManager.createBackup(context, currentUser, password).fold(
                                    onSuccess = { fileId ->
                                        // Only claim success once the pointer
                                        // is saved; otherwise Restore stays
                                        // disabled and the file is orphaned.
                                        userRepository.setBackupFileId(fileId).fold(
                                            onSuccess = { toast("Backup ban gaya ✅") },
                                            onFailure = {
                                                toast(
                                                    "Backup bana par save nahi hua — dobara try karo"
                                                )
                                            }
                                        )
                                    },
                                    onFailure = { toast("Backup nahi bana: ${it.message}") }
                                )
                            } else {
                                BackupManager.restoreBackup(
                                    context, currentUser.backupFileId, password
                                ).fold(
                                    onSuccess = { json ->
                                        val backupUid = json.optString("uid")
                                        if (backupUid.isNotBlank() &&
                                            backupUid != currentUser.uid
                                        ) {
                                            toast("Ye backup kisi aur account ka hai")
                                        } else {
                                            val restoredWallpaper =
                                                json.optString("wallpaper", "cream")
                                            BatchCPrefs.setWallpaper(
                                                context,
                                                if (restoredWallpaper in
                                                    listOf("cream", "mint", "peach", "pattern")
                                                ) restoredWallpaper else "cream"
                                            )
                                            val restoredScale = json
                                                .optDouble("fontScale", 1.0).toFloat()
                                            BatchCPrefs.setFontScale(
                                                context,
                                                if (restoredScale.isNaN()) 1.0f
                                                else restoredScale.coerceIn(0.8f, 1.5f)
                                            )
                                            val restoredHideSeen =
                                                json.optBoolean("hideSeen")
                                            val restoredHideLastSeen =
                                                json.optBoolean("hideLastSeen")
                                            BatchCPrefs.setHideSeen(
                                                context, restoredHideSeen
                                            )
                                            BatchCPrefs.setHideLastSeen(
                                                context, restoredHideLastSeen
                                            )
                                            hideSeen = restoredHideSeen
                                            hideLastSeen = restoredHideLastSeen
                                            userRepository.updatePrivacy(
                                                restoredHideLastSeen, restoredHideSeen
                                            )
                                            wallpaper = BatchCPrefs.wallpaper(context)
                                            fontScale = BatchCPrefs.fontScale(context)
                                            onAppearanceChanged()
                                            toast("Backup restore ho gaya ✅")
                                        }
                                    },
                                    onFailure = { toast("Restore nahi hua — password check karo") }
                                )
                            }
                            busy = false
                        }
                    }
                ) { Text(if (mode == "create") "Banao" else "Restore") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showBackupDialog = null
                    backupPassword = ""
                    backupConfirm = ""
                }) { Text("Cancel") }
            }
        )
    }
}
