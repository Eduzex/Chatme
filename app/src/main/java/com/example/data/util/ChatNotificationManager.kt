package com.example.data.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.os.Build
import android.util.Log
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import com.example.MainActivity
import com.example.R
import com.example.data.model.Chat
import com.example.data.model.FriendRequest
import com.example.data.model.Group
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import android.os.Handler
import android.os.Looper
import java.util.Collections

object ChatNotificationManager {

    private const val TAG = "ChatNotificationMgr"
    const val CHANNEL_GROUPS = "channel_group_messages"
    const val CHANNEL_CHATS = "channel_direct_messages"
    const val CHANNEL_FRIENDS = "channel_friend_requests"
    const val CHANNEL_CALLS = "channel_calls"

    @Volatile
    private var activeChatId: String? = null

    @Volatile
    private var activeGroupId: String? = null

    /**
     * Whether the app UI is currently in the foreground. Suppression of
     * the open conversation applies ONLY while foreground (audit B14/W2):
     * backgrounding the app with a chat open must still notify.
     * MainActivity should call [setAppForeground] from onStart/onStop.
     * Until wired, entering a conversation implies foreground (old
     * behaviour), so nothing regresses.
     */
    @Volatile
    private var appInForeground: Boolean = false

    fun setAppForeground(foreground: Boolean) {
        appInForeground = foreground
    }

    fun isAppInForeground(): Boolean = appInForeground

    /** Marks [chatId] as the open direct chat (null = none). */
    fun setActiveChat(chatId: String?, context: Context? = null) {
        setActiveConversation(chatId, null, context)
    }

    /** Marks [groupId] as the open group (null = none). */
    fun setActiveGroup(groupId: String?, context: Context? = null) {
        setActiveConversation(null, groupId, context)
    }

    fun activeChatIdOrNull(): String? = activeChatId
    fun activeGroupIdOrNull(): String? = activeGroupId

    /** True when the user is looking at this conversation right now. */
    fun isViewingConversation(chatId: String?, groupId: String?): Boolean {
        if (!appInForeground) return false
        if (!chatId.isNullOrBlank() && activeChatId == chatId) return true
        if (!groupId.isNullOrBlank() && activeGroupId == groupId) return true
        return false
    }

    private var currentUserId: String? = null
    private var groupsListener: ListenerRegistration? = null
    private var chatsListener: ListenerRegistration? = null
    private var friendRequestsListener: ListenerRegistration? = null

    // Shared FCM + Firestore-listener deduplication (audit B13): whichever
    // path claims a message first posts the notification, the other is
    // dropped. Key -> claim time (ms). Exact messageId keys are kept
    // 10 minutes; fallback conversation keys only dedupe inside a short
    // window so a genuinely new message moments later still notifies.
    private val notifiedEvents =
        Collections.synchronizedMap(LinkedHashMap<String, Long>())
    private const val MAX_NOTIFIED_HISTORY = 500
    private const val DEDUPE_EXACT_TTL_MS = 10 * 60_000L
    private const val DEDUPE_FALLBACK_WINDOW_MS = 8_000L

    /**
     * Claims the right to post a notification for one message. Returns
     * false (do not post) when: the sender is the current user, the user
     * is foreground-viewing that conversation, or the same message was
     * already claimed by the other path (FCM vs listener).
     *
     * Pass [messageId] whenever available for exact dedupe. Senders
     * should include messageId in push data and lastMessageId on the
     * chat/group doc; without it a chat+sender fallback window is used.
     */
    fun claimMessageNotification(
        messageId: String? = null,
        chatId: String? = null,
        groupId: String? = null,
        senderId: String? = null,
        currentUid: String? = null
    ): Boolean {
        if (!senderId.isNullOrBlank() && senderId == currentUid) return false
        if (isViewingConversation(chatId, groupId)) return false
        val now = System.currentTimeMillis()
        synchronized(notifiedEvents) {
            pruneNotifiedLocked(now)
            if (!messageId.isNullOrBlank()) {
                val key = "msg:$messageId"
                if (notifiedEvents.containsKey(key)) return false
                notifiedEvents[key] = now
                // Also seed the fallback key so the listener path (which
                // may not know the messageId) dedupes against this claim.
                fallbackKey(chatId, groupId, senderId)?.let {
                    notifiedEvents[it] = now
                }
                return true
            }
            val key = fallbackKey(chatId, groupId, senderId) ?: return true
            val claimedAt = notifiedEvents[key]
            if (claimedAt != null && now - claimedAt < DEDUPE_FALLBACK_WINDOW_MS) {
                return false
            }
            notifiedEvents[key] = now
            return true
        }
    }

    private fun fallbackKey(
        chatId: String?,
        groupId: String?,
        senderId: String?
    ): String? {
        val conv = when {
            !chatId.isNullOrBlank() -> "chat:$chatId"
            !groupId.isNullOrBlank() -> "grp:$groupId"
            else -> return null
        }
        return "conv:$conv:${senderId.orEmpty()}"
    }

    private fun pruneNotifiedLocked(now: Long) {
        val iterator = notifiedEvents.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (now - entry.value > DEDUPE_EXACT_TTL_MS) iterator.remove()
        }
        while (notifiedEvents.size >= MAX_NOTIFIED_HISTORY) {
            val firstKey = notifiedEvents.keys.iterator().next()
            notifiedEvents.remove(firstKey)
        }
    }

    /** True when this conversation is PIN-locked on this device. */
    fun isConversationLocked(context: Context, conversationId: String?): Boolean {
        if (conversationId.isNullOrBlank()) return false
        return try {
            BatchCPrefs.chatLocked(context, conversationId) &&
                BatchCPrefs.hasPin(context)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Notification-safe preview: locked chats and encrypted messages never
     * show plaintext (or ciphertext) in a notification.
     */
    fun notificationPreview(
        context: Context,
        conversationId: String?,
        rawPreview: String
    ): String {
        if (isConversationLocked(context, conversationId)) return "🔒 New message"
        val preview = rawPreview.trim()
        if (preview.isBlank()) return "New message"
        if (preview.startsWith("🔒")) return "🔒 New message"
        // Ciphertext-looking blob (long, spaceless, base64-ish): mask it.
        if (preview.length >= 40 && !preview.contains(' ') &&
            preview.all { it.isLetterOrDigit() || it in "+/=_-" }
        ) {
            return "🔒 New message"
        }
        return preview
    }


    // ---- Sender avatar (profile pic in notification) ----

    private val avatarScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private const val MAX_ICON_BYTES = 512 * 1024
    private const val AVATAR_PX = 192

    /**
     * Person for MessagingStyle: cached profile pic when available,
     * initials bitmap otherwise, so the notification always shows who
     * sent it (Kuldeep: "notification sender profile pic ke saath
     * aaye"). Never blocks on network.
     */
    fun senderPerson(
        context: Context,
        name: String,
        imageUrl: String?,
        senderId: String? = null
    ): Person {
        val bitmap = cachedAvatarBitmap(context, imageUrl)
            ?: initialsBitmap(name)
        return Person.Builder()
            .setName(name.ifBlank { "ChatMe" })
            .setKey(senderId?.ifBlank { null } ?: name)
            .setIcon(IconCompat.createWithBitmap(circularBitmap(bitmap)))
            .build()
    }

    /** MessagingStyle with the sender's avatar; group = conversation title. */
    fun messagingStyle(
        context: Context,
        senderName: String,
        senderImage: String?,
        senderId: String?,
        body: String,
        conversationTitle: String? = null,
        isGroup: Boolean = false
    ): NotificationCompat.MessagingStyle {
        val person = senderPerson(context, senderName, senderImage, senderId)
        return NotificationCompat.MessagingStyle(person)
            .setConversationTitle(conversationTitle)
            .setGroupConversation(isGroup)
            .addMessage(body, System.currentTimeMillis(), person)
    }

    private fun avatarCacheFile(context: Context, imageUrl: String): File {
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(imageUrl.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val dir = File(context.filesDir, "notif_avatars")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "$hash.png")
    }

    /** Cached avatar only (no network); null when not downloaded yet. */
    fun cachedAvatarBitmap(context: Context, imageUrl: String?): Bitmap? {
        if (imageUrl.isNullOrBlank() || !imageUrl.startsWith("https://")) return null
        return try {
            val file = avatarCacheFile(context, imageUrl)
            if (!file.exists() || file.length() == 0L) return null
            BitmapFactory.decodeFile(file.absolutePath)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Downloads (bounded, https only) and caches the sender avatar.
     * Call from a background thread; returns null on any failure so
     * the initials fallback stays. The Firebase token is attached
     * only for the exact storage host and redirects are not followed,
     * so it can never leak to another host.
     */
    fun fetchAvatarBitmap(context: Context, imageUrl: String?): Bitmap? {
        if (imageUrl.isNullOrBlank() || !imageUrl.startsWith("https://")) return null
        cachedAvatarBitmap(context, imageUrl)?.let { return it }
        return try {
            val connection = URL(imageUrl).openConnection() as HttpURLConnection
            connection.doInput = true
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            if (ChatMeCloudClient.isStorageUrl(imageUrl)) {
                ChatMeCloudClient.getFirebaseTokenBlocking()?.let { token ->
                    connection.setRequestProperty("Authorization", "Bearer $token")
                }
            }
            connection.connect()
            if (connection.responseCode !in 200..299) {
                connection.disconnect()
                return null
            }
            val bytes = connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (total < MAX_ICON_BYTES) {
                    val n = input.read(
                        buffer, 0, minOf(buffer.size, MAX_ICON_BYTES - total)
                    )
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    total += n
                }
                out.toByteArray()
            }
            connection.disconnect()
            if (bytes.isEmpty()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sampleSize * 2) >= AVATAR_PX) {
                sampleSize *= 2
            }
            val bitmap = BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sampleSize }
            ) ?: return null
            // Cache for the next notification from this sender.
            runCatching {
                FileOutputStream(avatarCacheFile(context, imageUrl)).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            }
            bitmap
        } catch (_: OutOfMemoryError) {
            null
        } catch (e: Exception) {
            Log.w(TAG, "Avatar fetch failed")
            null
        }
    }

    /** Circular crop so the avatar renders round like WhatsApp. */
    fun circularBitmap(source: Bitmap): Bitmap {
        val size = minOf(source.width, source.height)
        if (size <= 0) return source
        val squared = Bitmap.createBitmap(
            source,
            (source.width - size) / 2,
            (source.height - size) / 2,
            size, size
        )
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawOval(RectF(0f, 0f, size.toFloat(), size.toFloat()), paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(squared, Rect(0, 0, size, size), Rect(0, 0, size, size), paint)
        return output
    }

    /** Initials avatar when the sender has no (cached) profile pic. */
    fun initialsBitmap(name: String): Bitmap {
        val initials = name.trim().split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .take(2)
            .joinToString("") { it.first().uppercaseChar().toString() }
            .ifBlank { "C" }
        val colors = intArrayOf(
            0xFFEF6C00.toInt(), 0xFF00897B.toInt(), 0xFF3949AB.toInt(),
            0xFF8E24AA.toInt(), 0xFFC62828.toInt(), 0xFF2E7D32.toInt()
        )
        val bitmap = Bitmap.createBitmap(AVATAR_PX, AVATAR_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colors[Math.floorMod(name.hashCode(), colors.size)]
        }
        canvas.drawCircle(AVATAR_PX / 2f, AVATAR_PX / 2f, AVATAR_PX / 2f, bg)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = AVATAR_PX * 0.42f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        val y = AVATAR_PX / 2f - (text.descent() + text.ascent()) / 2f
        canvas.drawText(initials, AVATAR_PX / 2f, y, text)
        return bitmap
    }

    fun init(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return

            val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val vibrationPattern = longArrayOf(0, 250, 150, 250)

            // Group Messages Channel
            val groupChannel = NotificationChannel(
                CHANNEL_GROUPS,
                "Group Messages",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifications for incoming group chat messages"
                enableVibration(true)
                setVibrationPattern(vibrationPattern)
                setSound(soundUri, null)
                setShowBadge(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            }

            // Direct Messages Channel
            val chatChannel = NotificationChannel(
                CHANNEL_CHATS,
                "Direct Messages",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifications for private messages from friends"
                enableVibration(true)
                setVibrationPattern(vibrationPattern)
                setSound(soundUri, null)
                setShowBadge(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            }

            // Friend Requests Channel
            val friendChannel = NotificationChannel(
                CHANNEL_FRIENDS,
                "Friend Requests",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifications for friend requests and updates"
                enableVibration(true)
                setVibrationPattern(vibrationPattern)
                setSound(soundUri, null)
                setShowBadge(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            }

            // Calls Channel (Batch D): ringtone + strong vibration.
            val callChannel = NotificationChannel(
                CHANNEL_CALLS,
                "Calls",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Incoming voice and video calls"
                enableVibration(true)
                setVibrationPattern(longArrayOf(0, 500, 300, 500, 300, 500))
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                    null
                )
                setShowBadge(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }

            notificationManager.createNotificationChannels(
                listOf(groupChannel, chatChannel, friendChannel, callChannel)
            )
            // App-start housekeeping: stale upload/photo/voice temp sweep
            // (audit B3). Cheap directory listing, safe to repeat.
            try { ChatMeCloudClient.cleanupStaleTempFiles(context) } catch (_: Exception) {}
        }
    }

    fun setActiveConversation(chatId: String?, groupId: String?, context: Context? = null) {
        activeChatId = chatId
        activeGroupId = groupId
        // Entering a conversation happens in the foreground; onStop wiring
        // (setAppForeground(false)) is what later re-enables notifications
        // for the still-open chat when the app is backgrounded.
        if (chatId != null || groupId != null) appInForeground = true

        // If user entered a conversation, dismiss its active notifications
        context?.let { ctx ->
            val notificationManager = NotificationManagerCompat.from(ctx)
            if (chatId != null) {
                notificationManager.cancel(chatId.hashCode())
            }
            if (groupId != null) {
                notificationManager.cancel(groupId.hashCode())
            }
        }
    }

    fun startListening(context: Context, uid: String) {
        if (uid.isBlank()) return
        if (currentUserId == uid && groupsListener != null &&
            chatsListener != null && friendRequestsListener != null
        ) {
            Log.d(TAG, "Already listening for notifications")
            return
        }

        stopListening()
        currentUserId = uid
        val appContext = context.applicationContext
        init(appContext)

        val db = FirebaseFirestore.getInstance(
            appContext.getString(R.string.firestore_database_id)
        )
        val startTime = Timestamp.now()

        // 1. Listen for Group Messages
        var isGroupsInitial = true
        groupsListener = db.collection("groups")
            .whereArrayContains("members", uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Error listening to groups for notifications")
                    groupsListener?.remove(); groupsListener = null
                    scheduleListenerRestart(appContext, uid)
                    return@addSnapshotListener
                }
                if (snapshot == null) return@addSnapshotListener
                restartAttempt = 0

                if (isGroupsInitial) {
                    // Record existing states without notifying
                    for (doc in snapshot.documents) {
                        val group = runCatching { doc.toObject(Group::class.java) }
                            .getOrNull() ?: continue
                        group.lastMessageTime?.let { t ->
                            recordEventKey("grp:${group.groupId}:${t.seconds}")
                        }
                    }
                    isGroupsInitial = false
                    return@addSnapshotListener
                }

                for (change in snapshot.documentChanges) {
                    if (change.type == DocumentChange.Type.MODIFIED || change.type == DocumentChange.Type.ADDED) {
                        val group = runCatching {
                            change.document.toObject(Group::class.java)
                        }.getOrNull() ?: continue
                        handleGroupUpdate(appContext, group, uid, startTime)
                    }
                }
            }

        // 2. Listen for Direct 1-on-1 Chats
        var isChatsInitial = true
        chatsListener = db.collection("chats")
            .whereArrayContains("participants", uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Error listening to chats for notifications")
                    chatsListener?.remove(); chatsListener = null
                    scheduleListenerRestart(appContext, uid)
                    return@addSnapshotListener
                }
                if (snapshot == null) return@addSnapshotListener
                restartAttempt = 0

                if (isChatsInitial) {
                    for (doc in snapshot.documents) {
                        val chat = runCatching { doc.toObject(Chat::class.java) }
                            .getOrNull() ?: continue
                        chat.lastMessageTime?.let { t ->
                            recordEventKey("chat:${chat.chatId}:${t.seconds}")
                        }
                    }
                    isChatsInitial = false
                    return@addSnapshotListener
                }

                for (change in snapshot.documentChanges) {
                    if (change.type == DocumentChange.Type.MODIFIED || change.type == DocumentChange.Type.ADDED) {
                        val chat = runCatching {
                            change.document.toObject(Chat::class.java)
                        }.getOrNull() ?: continue
                        handleChatUpdate(appContext, chat, uid, startTime)
                    }
                }
            }

        // 3. Listen for Incoming Friend Requests
        var isRequestsInitial = true
        friendRequestsListener = db.collection("friendRequests")
            .whereEqualTo("receiverId", uid)
            .whereEqualTo("status", "pending")
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Error listening to friend requests for notifications")
                    friendRequestsListener?.remove(); friendRequestsListener = null
                    scheduleListenerRestart(appContext, uid)
                    return@addSnapshotListener
                }
                if (snapshot == null) return@addSnapshotListener
                restartAttempt = 0

                if (isRequestsInitial) {
                    isRequestsInitial = false
                    return@addSnapshotListener
                }

                for (change in snapshot.documentChanges) {
                    if (change.type == DocumentChange.Type.ADDED) {
                        val req = runCatching {
                            change.document.toObject(FriendRequest::class.java)
                        }.getOrNull() ?: continue
                        handleFriendRequest(appContext, req)
                    }
                }
            }

        Log.d(TAG, "Notification manager started")
    }

    private fun handleGroupUpdate(
        context: Context,
        group: Group,
        currentUid: String,
        startTime: Timestamp
    ) {
        val gid = group.groupId.ifBlank { group.id }
        if (gid.isBlank()) return
        if (group.lastMessageSenderId == currentUid ||
            group.lastMessageSenderId.isBlank()
        ) return

        val messageTime = group.lastMessageTime
        if (messageTime != null &&
            messageTime.seconds < startTime.seconds - 5
        ) return
        // Exact replay guard for this listener, then the shared claim that
        // dedupes against FCM and suppresses the open conversation.
        val eventKey = "grp:$gid:${messageTime?.seconds ?: 0}:${group.lastMessageSenderId}"
        if (!recordEventKey(eventKey)) return
        if (!claimMessageNotification(
                chatId = null, groupId = gid,
                senderId = group.lastMessageSenderId, currentUid = currentUid
            )
        ) return

        val locked = isConversationLocked(context, gid)
        val groupTitle = if (locked) "ChatMe"
            else group.groupName.ifBlank { "Group Message" }
        // MessagingStyle shows the sender name itself; no "Name: "
        // prefix needed in the preview any more.
        val preview = if (locked) {
            "🔒 New message"
        } else {
            notificationPreview(
                context, gid, group.lastMessage.ifBlank { "New message in group" }
            )
        }

        showSystemNotification(
            context = context,
            notificationId = gid.hashCode(),
            channelId = CHANNEL_GROUPS,
            title = groupTitle,
            message = preview,
            senderName = if (locked) "ChatMe"
                else group.lastMessageSenderName.ifBlank { groupTitle },
            senderImage = null,
            senderId = group.lastMessageSenderId,
            conversationTitle = groupTitle,
            isGroup = true,
            intentExtras = mapOf(
                "groupId" to gid,
                "groupName" to if (locked) "" else group.groupName,
                "groupImage" to if (locked) "" else group.groupImage
            )
        )
    }

    private fun handleChatUpdate(
        context: Context,
        chat: Chat,
        currentUid: String,
        startTime: Timestamp
    ) {
        val cid = chat.chatId.ifBlank { chat.id }
        if (cid.isBlank()) return
        if (chat.lastMessageSenderId == currentUid ||
            chat.lastMessageSenderId.isBlank()
        ) return

        val messageTime = chat.lastMessageTime
        if (messageTime != null &&
            messageTime.seconds < startTime.seconds - 5
        ) return
        val eventKey = "chat:$cid:${messageTime?.seconds ?: 0}:${chat.lastMessageSenderId}"
        if (!recordEventKey(eventKey)) return
        if (!claimMessageNotification(
                chatId = cid, groupId = null,
                senderId = chat.lastMessageSenderId, currentUid = currentUid
            )
        ) return

        val locked = isConversationLocked(context, cid)
        val partnerUid = chat.participants.firstOrNull { it != currentUid }.orEmpty()
        val partnerData = chat.participantDetails[partnerUid]
        val partnerName = if (locked) {
            "ChatMe"
        } else {
            partnerData?.get("name")?.ifBlank { null }
                ?: partnerData?.get("fullName")?.ifBlank { null }
                ?: partnerData?.get("userId")
                ?: "Friend"
        }
        val partnerAvatar = if (locked) "" else partnerData?.get("profileImage").orEmpty()
        val preview = notificationPreview(
            context, cid, chat.lastMessage.ifBlank { "New message" }
        )

        showSystemNotification(
            context = context,
            notificationId = cid.hashCode(),
            channelId = CHANNEL_CHATS,
            title = partnerName,
            message = preview,
            senderName = partnerName,
            senderImage = partnerAvatar.ifBlank { null },
            senderId = partnerUid,
            intentExtras = mapOf(
                "chatId" to cid,
                "senderId" to partnerUid,
                "senderName" to if (locked) "" else partnerName,
                "senderImage" to partnerAvatar
            )
        )
    }

    private fun handleFriendRequest(context: Context, req: FriendRequest) {
        val eventKey = "freq:${req.requestId}"
        if (!recordEventKey(eventKey)) return

        val sender = req.senderName.ifBlank { req.senderUserId.ifBlank { "Someone" } }
        val title = "New Friend Request"
        val body = "$sender sent you a friend request"

        showSystemNotification(
            context = context,
            notificationId = req.requestId.ifBlank {
                "freq:${req.senderId}:${req.receiverId}"
            }.hashCode(),
            channelId = CHANNEL_FRIENDS,
            title = title,
            message = body,
            senderName = sender,
            senderImage = req.senderProfileImage.ifBlank { null },
            senderId = req.senderId,
            intentExtras = mapOf(
                "type" to "friend_request"
            )
        )
    }

    private fun showSystemNotification(
        context: Context,
        notificationId: Int,
        channelId: String,
        title: String,
        message: String,
        intentExtras: Map<String, String>,
        senderName: String? = null,
        senderImage: String? = null,
        senderId: String? = null,
        conversationTitle: String? = null,
        isGroup: Boolean = false
    ) {
        val notifEnabled = context.getSharedPreferences("chatme_batchc_prefs", Context.MODE_PRIVATE)
            .getBoolean("notifications_enabled", true)
        if (!notifEnabled) return
        try {
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                intentExtras.forEach { (k, v) -> putExtra(k, v) }
            }

            val pendingIntent = PendingIntent.getActivity(
                context,
                notificationId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

            fun buildBuilder(onlyAlertOnce: Boolean): NotificationCompat.Builder {
                val builder = NotificationCompat.Builder(context, channelId)
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setContentTitle(title)
                    .setContentText(message)
                    .setAutoCancel(true)
                    .setSound(soundUri)
                    .setVibrate(longArrayOf(0, 250, 150, 250))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .setOnlyAlertOnce(onlyAlertOnce)
                    .setContentIntent(pendingIntent)
                if (!senderName.isNullOrBlank()) {
                    // Sender profile pic + name (MessagingStyle/Person);
                    // cached pic or initials, never blocks on network.
                    builder.setStyle(
                        messagingStyle(
                            context, senderName, senderImage, senderId,
                            message, conversationTitle, isGroup
                        )
                    )
                    cachedAvatarBitmap(context, senderImage)?.let {
                        builder.setLargeIcon(circularBitmap(it))
                    }
                } else {
                    builder.setStyle(
                        NotificationCompat.BigTextStyle().bigText(message)
                    )
                }
                return builder
            }

            val notificationManager = NotificationManagerCompat.from(context)
            notificationManager.notify(notificationId, buildBuilder(false).build())
            Log.d(TAG, "Notification delivered on channel $channelId")
            // First notification from this sender: download + cache the
            // profile pic, then update the same notification silently.
            if (!senderName.isNullOrBlank() &&
                !senderImage.isNullOrBlank() &&
                cachedAvatarBitmap(context, senderImage) == null
            ) {
                val appContext = context.applicationContext
                avatarScope.launch {
                    if (fetchAvatarBitmap(appContext, senderImage) != null) {
                        try {
                            NotificationManagerCompat.from(appContext)
                                .notify(notificationId, buildBuilder(true).build())
                        } catch (_: SecurityException) {
                        }
                    }
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification permission not granted yet: ${e.message}")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to display notification", e)
        }
    }

    private fun recordEventKey(key: String): Boolean {
        val now = System.currentTimeMillis()
        synchronized(notifiedEvents) {
            pruneNotifiedLocked(now)
            if (notifiedEvents.containsKey(key)) return false
            notifiedEvents[key] = now
            return true
        }
    }

    // Listener restart with backoff (audit B15): a transient Firestore
    // error must not kill notifications until the next login.
    private val restartHandler = Handler(Looper.getMainLooper())
    @Volatile private var restartScheduled: Boolean = false
    @Volatile private var restartAttempt: Int = 0

    private fun scheduleListenerRestart(context: Context, uid: String) {
        if (restartScheduled) return
        restartScheduled = true
        restartAttempt++
        val delayMs = minOf(30_000L * restartAttempt, 5 * 60_000L)
        val appContext = context.applicationContext
        restartHandler.postDelayed({
            restartScheduled = false
            // Only restart for the same signed-in user still being listened to.
            if (currentUserId != uid) return@postDelayed
            groupsListener?.remove(); groupsListener = null
            chatsListener?.remove(); chatsListener = null
            friendRequestsListener?.remove(); friendRequestsListener = null
            currentUserId = null
            startListening(appContext, uid)
        }, delayMs)
    }

    fun stopListening() {
        restartHandler.removeCallbacksAndMessages(null)
        restartScheduled = false
        restartAttempt = 0
        groupsListener?.remove()
        groupsListener = null
        chatsListener?.remove()
        chatsListener = null
        friendRequestsListener?.remove()
        friendRequestsListener = null
        currentUserId = null
        activeChatId = null
        activeGroupId = null
        appInForeground = false
        synchronized(notifiedEvents) { notifiedEvents.clear() }
        Log.d(TAG, "Stopped notification listeners")
    }
}
