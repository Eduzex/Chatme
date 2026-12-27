package com.example.data.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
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
import java.util.Collections

object ChatNotificationManager {

    private const val TAG = "ChatNotificationMgr"
    const val CHANNEL_GROUPS = "channel_group_messages"
    const val CHANNEL_CHATS = "channel_direct_messages"
    const val CHANNEL_FRIENDS = "channel_friend_requests"

    @Volatile
    private var activeChatId: String? = null

    @Volatile
    private var activeGroupId: String? = null

    private var currentUserId: String? = null
    private var groupsListener: ListenerRegistration? = null
    private var chatsListener: ListenerRegistration? = null
    private var friendRequestsListener: ListenerRegistration? = null

    // Deduplication set for already posted notification events
    private val notifiedEvents = Collections.synchronizedSet(LinkedHashSet<String>())
    private const val MAX_NOTIFIED_HISTORY = 200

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

            notificationManager.createNotificationChannels(listOf(groupChannel, chatChannel, friendChannel))
            Log.d(TAG, "Notification channels initialized successfully")
        }
    }

    fun setActiveConversation(chatId: String?, groupId: String?, context: Context? = null) {
        activeChatId = chatId
        activeGroupId = groupId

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
            Log.d(TAG, "Already listening for notifications for uid: $uid")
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
                    Log.e(TAG, "Error listening to groups for notifications", error)
                    groupsListener?.remove(); groupsListener = null
                    return@addSnapshotListener
                }
                if (snapshot == null) return@addSnapshotListener

                if (isGroupsInitial) {
                    // Record existing states without notifying
                    for (doc in snapshot.documents) {
                        val group = runCatching { doc.toObject(Group::class.java) }
                            .getOrNull() ?: continue
                        group.lastMessageTime?.let { t ->
                            recordEventKey("${group.groupId}:${t.seconds}:${group.lastMessage}")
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
                    Log.e(TAG, "Error listening to chats for notifications", error)
                    chatsListener?.remove(); chatsListener = null
                    return@addSnapshotListener
                }
                if (snapshot == null) return@addSnapshotListener

                if (isChatsInitial) {
                    for (doc in snapshot.documents) {
                        val chat = runCatching { doc.toObject(Chat::class.java) }
                            .getOrNull() ?: continue
                        chat.lastMessageTime?.let { t ->
                            recordEventKey("${chat.chatId}:${t.seconds}:${chat.lastMessage}")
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
                    Log.e(TAG, "Error listening to friend requests for notifications", error)
                    friendRequestsListener?.remove(); friendRequestsListener = null
                    return@addSnapshotListener
                }
                if (snapshot == null) return@addSnapshotListener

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

        Log.d(TAG, "Notification manager started for user: $uid")
    }

    private fun handleGroupUpdate(
        context: Context,
        group: Group,
        currentUid: String,
        startTime: Timestamp
    ) {
        val gid = group.groupId.ifBlank { group.id }
        if (gid.isBlank()) return

        // Skip if sender is self
        if (group.lastMessageSenderId == currentUid || group.lastMessageSenderId.isBlank()) return

        // Skip if user is currently inside this group
        if (activeGroupId == gid) return

        val messageTime = group.lastMessageTime
        if (messageTime != null &&
            messageTime.seconds < startTime.seconds - 5
        ) return
        val eventKey = "grp:$gid:${messageTime?.seconds ?: 0}:${group.lastMessage}"
        if (!recordEventKey(eventKey)) {
            return // Already notified
        }

        val groupTitle = group.groupName.ifBlank { "Group Message" }
        val senderLabel = if (group.lastMessageSenderName.isNotBlank()) "${group.lastMessageSenderName}: " else ""
        val preview = senderLabel + group.lastMessage.ifBlank { "New message in group" }

        showSystemNotification(
            context = context,
            notificationId = gid.hashCode(),
            channelId = CHANNEL_GROUPS,
            title = groupTitle,
            message = preview,
            intentExtras = mapOf(
                "groupId" to gid,
                "groupName" to group.groupName,
                "groupImage" to group.groupImage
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

        // Skip if sender is self
        if (chat.lastMessageSenderId == currentUid || chat.lastMessageSenderId.isBlank()) return

        // Skip if user is currently viewing this chat
        if (activeChatId == cid) return

        // Check freshness (ignore stale replays from before listening started)
        val messageTime = chat.lastMessageTime
        if (messageTime != null &&
            messageTime.seconds < startTime.seconds - 5
        ) return
        val eventKey = "chat:$cid:${messageTime?.seconds ?: 0}:${chat.lastMessage}"
        if (!recordEventKey(eventKey)) {
            return // Already notified
        }

        val partnerUid = chat.participants.firstOrNull { it != currentUid }.orEmpty()
        val partnerData = chat.participantDetails[partnerUid]
        val partnerName = partnerData?.get("name")?.ifBlank { null }
            ?: partnerData?.get("fullName")?.ifBlank { null }
            ?: partnerData?.get("userId")
            ?: "Friend"
        val partnerAvatar = partnerData?.get("profileImage").orEmpty()
        val preview = chat.lastMessage.ifBlank { "New message" }

        showSystemNotification(
            context = context,
            notificationId = cid.hashCode(),
            channelId = CHANNEL_CHATS,
            title = partnerName,
            message = preview,
            intentExtras = mapOf(
                "chatId" to cid,
                "senderId" to partnerUid,
                "senderName" to partnerName,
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
            notificationId = req.requestId.hashCode(),
            channelId = CHANNEL_FRIENDS,
            title = title,
            message = body,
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
        intentExtras: Map<String, String>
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

            val builder = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setAutoCancel(true)
                .setSound(soundUri)
                .setVibrate(longArrayOf(0, 250, 150, 250))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setContentIntent(pendingIntent)

            val notificationManager = NotificationManagerCompat.from(context)
            notificationManager.notify(notificationId, builder.build())
            Log.d(TAG, "Notification delivered: [$channelId] $title -> $message")
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification permission not granted yet: ${e.message}")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to display notification", e)
        }
    }

    private fun recordEventKey(key: String): Boolean {
        synchronized(notifiedEvents) {
            if (notifiedEvents.contains(key)) return false
            if (notifiedEvents.size >= MAX_NOTIFIED_HISTORY) {
                val firstKey = notifiedEvents.iterator().next()
                notifiedEvents.remove(firstKey)
            }
            notifiedEvents.add(key)
            return true
        }
    }

    fun stopListening() {
        groupsListener?.remove()
        groupsListener = null
        chatsListener?.remove()
        chatsListener = null
        friendRequestsListener?.remove()
        friendRequestsListener = null
        currentUserId = null
        activeChatId = null
        activeGroupId = null
        synchronized(notifiedEvents) { notifiedEvents.clear() }
        Log.d(TAG, "Stopped notification listeners")
    }
}
