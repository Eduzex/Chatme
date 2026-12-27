package com.example.data.repository

import android.content.Context
import com.example.R
import com.example.data.model.Chat
import com.example.data.model.Message
import com.example.data.model.Status
import com.example.data.model.User
import com.example.data.util.OperationType
import com.example.data.util.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.util.UUID

class ChatRepository(
    private val db: FirebaseFirestore,
    private val appContext: Context? = null
) {

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        ),
        context.applicationContext
    )

    // chatId -> (partnerPublicKey, sharedKey); invalidated when their key changes
    private val partnerKeyCache =
        mutableMapOf<String, Pair<String, javax.crypto.spec.SecretKeySpec>>()
    private val partnerKeyMissAt = mutableMapOf<String, Long>()
    private val decryptRefreshAt = mutableMapOf<String, Long>()

    /** ECDH shared key with the chat partner, or null until they publish a public key. */
    private suspend fun partnerSharedKey(
        chatId: String,
        forceRefresh: Boolean = false
    ): javax.crypto.spec.SecretKeySpec? {
        val ctx = appContext ?: return null
        val uid = auth.currentUser?.uid ?: return null
        val partnerUid = chatId.split("_").firstOrNull { it != uid && it.isNotBlank() }
            ?: return null
        if (!forceRefresh) {
            partnerKeyCache[chatId]?.let { return it.second }
            val missAt = partnerKeyMissAt[chatId] ?: 0L
            if (System.currentTimeMillis() - missAt < 60_000L) return null
        }
        val partnerDoc = try {
            db.collection("users").document(partnerUid).get().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { null }
        val pub = partnerDoc?.getString("publicKey").orEmpty()
        if (pub.isBlank()) {
            partnerKeyCache.remove(chatId)
            partnerKeyMissAt[chatId] = System.currentTimeMillis()
            return null
        }
        partnerKeyCache[chatId]?.let { (cachedPub, cachedKey) ->
            if (cachedPub == pub) return cachedKey
        }
        val key = com.example.data.util.E2eeManager.sharedKey(ctx, pub)
        if (key == null) {
            partnerKeyMissAt[chatId] = System.currentTimeMillis()
            return null
        }
        partnerKeyCache[chatId] = pub to key
        partnerKeyMissAt.remove(chatId)
        return key
    }

    private suspend fun disappearingSeconds(chatId: String): Long = chatFlags(chatId).first

    /** (disappearingSeconds, vanishMode) for a chat, one doc read. */
    private suspend fun chatFlags(chatId: String): Pair<Long, Boolean> = try {
        val doc = db.collection("chats").document(chatId).get().await()
        (doc.getLong("disappearingSeconds") ?: 0L) to (doc.getBoolean("vanishMode") ?: false)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) { 0L to false }

    private fun applyVanish(payload: MutableMap<String, Any>, vanish: Boolean) {
        if (vanish) payload["vanish"] = true
    }

    /**
     * Daily streak: a day counts when BOTH participants messaged that local
     * date. Stored on the chat doc (streakDays/streakCount/streakLastDate).
     */
    private suspend fun updateStreak(chatId: String) {
        try {
            val uid = requireUserId()
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            val today = fmt.format(java.util.Date())
            val cal = java.util.Calendar.getInstance()
            cal.add(java.util.Calendar.DAY_OF_YEAR, -1)
            val yesterday = fmt.format(cal.time)
            val ref = db.collection("chats").document(chatId)
            db.runTransaction { tx ->
                val snap = tx.get(ref)
                val participants = (snap.get("participants") as? List<*>)
                    ?.mapNotNull { it?.toString() } ?: emptyList()
                @Suppress("UNCHECKED_CAST")
                val days = ((snap.get("streakDays") as? Map<String, List<String>>) ?: emptyMap())
                    .toMutableMap()
                val todayUids = (days[today] ?: emptyList()).toMutableSet()
                todayUids.add(uid)
                days[today] = todayUids.toList()
                // Prune older than yesterday to keep the doc small.
                days.keys.retainAll(setOf(today, yesterday))
                val updates = mutableMapOf<String, Any>("streakDays" to days)
                val lastDate = snap.getString("streakLastDate").orEmpty()
                val bothToday = participants.size >= 2 && todayUids.containsAll(participants)
                if (bothToday && lastDate != today) {
                    val prev = snap.getLong("streakCount") ?: 0L
                    updates["streakCount"] = if (lastDate == yesterday) prev + 1 else 1L
                    updates["streakLastDate"] = today
                }
                tx.update(ref, updates)
                null
            }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "Streak update skipped: ${e.message}")
        }
    }

    /** Encrypts [text] into payload when a partner key exists. Returns true if encrypted. */
    private suspend fun applyEncryption(
        chatId: String,
        payload: MutableMap<String, Any>,
        text: String
    ): Boolean {
        if (text.isBlank()) return false
        val key = partnerSharedKey(chatId) ?: return false
        val enc = com.example.data.util.E2eeManager.encrypt(key, text)
        payload["text"] = ""
        payload["encrypted"] = true
        payload["encText"] = enc.cipherB64
        payload["encIv"] = enc.ivB64
        payload["replyToText"] = if ((payload["replyToText"] as? String).isNullOrBlank()) "" else "🔒"
        return true
    }

    private fun applyExpiry(payload: MutableMap<String, Any>, seconds: Long) {
        if (seconds > 0) {
            payload["expiresAt"] = com.google.firebase.Timestamp(
                java.util.Date(System.currentTimeMillis() + seconds * 1000)
            )
        }
    }

    private val auth = Firebase.auth

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    fun observeUserChats(uid: String): Flow<List<Chat>> = flow {
        var last: List<Chat> = emptyList()
        while (true) {
            try {
                emitAll(
                    db.collection("chats")
                        .whereArrayContains("participants", uid)
                        .snapshots()
                        .map { snapshot ->
                            val list = snapshot.documents.mapNotNull { doc ->
                                runCatching { doc.toObject(Chat::class.java) }
                                    .getOrNull()?.let {
                                        if (it.chatId.isBlank()) it.copy(chatId = doc.id) else it
                                    }
                            }.distinctBy { it.chatId }
                                .sortedByDescending { it.lastMessageTime }
                            last = list
                            list
                        }
                )
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.LIST, "chats")
                emit(last)
                delay(3_000)
            }
        }
    }

    suspend fun getOrCreateChat(currentUser: User, partner: User): Result<String> {
        return try {
            val uid = requireUserId()
            if (partner.uid.isBlank() || partner.uid == uid) {
                return Result.failure(IllegalArgumentException("Galat user"))
            }
            val participants = listOf(uid, partner.uid).sorted()
            val chatId = "${participants[0]}_${participants[1]}"
            val chatRef = db.collection("chats").document(chatId)
            val participantDetails = mapOf(
                uid to mapOf(
                    "name" to currentUser.fullName,
                    "userId" to currentUser.userId,
                    "profileImage" to currentUser.profileImage
                ),
                partner.uid to mapOf(
                    "name" to partner.fullName,
                    "userId" to partner.userId,
                    "profileImage" to partner.profileImage
                )
            )
            // Transaction: concurrent creators cannot overwrite each other,
            // and an existing chat only gets fresh names/avatars.
            db.runTransaction { tx ->
                val doc = tx.get(chatRef)
                if (!doc.exists()) {
                    tx.set(
                        chatRef,
                        mapOf(
                            "chatId" to chatId,
                            "participants" to participants,
                            "chatType" to "direct",
                            "participantDetails" to participantDetails,
                            "lastMessage" to "",
                            "lastMessageSenderId" to "",
                            "unreadCount" to mapOf(uid to 0L, partner.uid to 0L),
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                } else {
                    tx.set(
                        chatRef,
                        mapOf(
                            "participants" to participants,
                            "participantDetails" to participantDetails,
                            "updatedAt" to FieldValue.serverTimestamp()
                        ),
                        SetOptions.merge()
                    )
                }
                null
            }.await()
            Result.success(chatId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "chats")
            Result.failure(e)
        }
    }

    fun observeMessages(chatId: String, limit: Long = 40): Flow<List<Message>> = flow {
        var last: List<Message> = emptyList()
        while (true) {
            try {
                emitAll(
                    db.collection("chats").document(chatId).collection("messages")
                        .orderBy("timestamp", Query.Direction.DESCENDING)
                        .limit(limit.coerceIn(1, 500))
                        .snapshots()
                        .map { snapshot ->
                            val now = com.google.firebase.Timestamp.now()
                            var key = partnerSharedKey(chatId)
                            val raw = snapshot.documents.mapNotNull { doc ->
                                runCatching { doc.toObject(Message::class.java) }
                                    .getOrNull()?.let {
                                        if (it.messageId.isBlank()) {
                                            it.copy(messageId = doc.id)
                                        } else it
                                    }
                            }.distinctBy { it.messageId }
                                .filter { it.expiresAt == null || it.expiresAt > now }
                            fun decryptAll(
                                k: javax.crypto.spec.SecretKeySpec?
                            ): Map<String, String?> = raw
                                .filter { it.encrypted && it.encText.isNotBlank() }
                                .associate { msg ->
                                    msg.messageId to k?.let {
                                        com.example.data.util.E2eeManager
                                            .decrypt(it, msg.encText, msg.encIv)
                                    }
                                }
                            var plains = decryptAll(key)
                            // Decrypt failure may mean partner rotated their
                            // key: refetch once a minute and retry.
                            if (plains.values.any { it == null }) {
                                val lastTry = decryptRefreshAt[chatId] ?: 0L
                                if (System.currentTimeMillis() - lastTry > 60_000L) {
                                    decryptRefreshAt[chatId] = System.currentTimeMillis()
                                    val refreshed =
                                        partnerSharedKey(chatId, forceRefresh = true)
                                    if (refreshed != null && refreshed !== key) {
                                        key = refreshed
                                        plains = decryptAll(key)
                                    }
                                }
                            }
                            val list = raw.map { msg ->
                                if (msg.encrypted && msg.encText.isNotBlank()) {
                                    msg.copy(
                                        text = plains[msg.messageId]
                                            ?: "🔒 Encrypted message"
                                    )
                                } else msg
                            }.reversed()
                            last = list
                            list
                        }
                )
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.LIST, "chats/$chatId/messages")
                emit(last)
                delay(3_000)
            }
        }
    }

    suspend fun clearUnreadCount(chatId: String, currentUserId: String) {
        if (chatId.isBlank() || currentUserId.isBlank()) return
        try {
            db.collection("chats").document(chatId).update(
                "unreadCount.$currentUserId", 0L
            ).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "Failed to clear unread count: ${e.message}")
        }
    }

    suspend fun markAllIncomingSeen(chatId: String, currentUserId: String) {
        if (chatId.isBlank() || currentUserId.isBlank()) return
        // Own unread always clears while reading, even with hide-seen on;
        // only the blue ticks to the partner are suppressed.
        clearUnreadCount(chatId, currentUserId)
        if (appContext?.let { com.example.data.util.BatchCPrefs.hideSeen(it) } == true) return
        try {
            val unreadDocs = db.collection("chats").document(chatId)
                .collection("messages")
                .whereEqualTo("seen", false)
                .limit(400)
                .get()
                .await()

            if (!unreadDocs.isEmpty) {
                val batch = db.batch()
                var count = 0
                for (doc in unreadDocs.documents) {
                    val sender = doc.getString("senderId")
                    if (sender != currentUserId) {
                        val upd = mutableMapOf<String, Any>("seen" to true, "delivered" to true)
                        if (doc.getBoolean("vanish") == true) {
                            upd["expiresAt"] = com.google.firebase.Timestamp(
                                java.util.Date(System.currentTimeMillis() + 30000L)
                            )
                        }
                        batch.update(doc.reference, upd)
                        count++
                    }
                }
                if (count > 0) batch.commit().await()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "Failed to mark incoming seen: ${e.message}")
        }
    }

    suspend fun sendMessage(
        chatId: String,
        text: String,
        replyToMessageId: String = "",
        replyToText: String = "",
        viewOnce: Boolean = false
    ): Result<Unit> {
        val uid = try {
            requireUserId()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }
        if (chatId.isBlank() || text.isBlank()) {
            return Result.failure(IllegalArgumentException("Message khaali hai"))
        }
        val messageId = UUID.randomUUID().toString()
        val messagePath = "chats/$chatId/messages/$messageId"

        val messagePayload = mutableMapOf<String, Any>(
            "messageId" to messageId,
            "chatId" to chatId,
            "senderId" to uid,
            "text" to text.trim(),
            "timestamp" to FieldValue.serverTimestamp(),
            "seen" to false,
            "delivered" to false
        )
        if (replyToMessageId.isNotEmpty()) {
            messagePayload["replyToMessageId"] = replyToMessageId
            messagePayload["replyToText"] = replyToText.take(200)
        }
        if (viewOnce) messagePayload["viewOnce"] = true

        return try {
            val wasEncrypted = applyEncryption(chatId, messagePayload, text.trim())
            val (disSec, vanish) = chatFlags(chatId)
            applyExpiry(messagePayload, disSec)
            applyVanish(messagePayload, vanish)
            val receiverId = chatId.split("_").firstOrNull { it != uid }
            val updatePayload = mutableMapOf<String, Any>(
                "lastMessage" to if (wasEncrypted) "🔒 Message" else text.trim(),
                "lastMessageSenderId" to uid,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
                "unreadCount.$uid" to 0L
            )
            if (!receiverId.isNullOrEmpty()) {
                updatePayload["unreadCount.$receiverId"] = FieldValue.increment(1)
            }
            // Atomic: message + chat summary together (no delivered-but-failed).
            val batch = db.batch()
            batch.set(
                db.collection("chats").document(chatId)
                    .collection("messages").document(messageId),
                messagePayload
            )
            batch.update(db.collection("chats").document(chatId), updatePayload)
            batch.commit().await()
            updateStreak(chatId)

            // Trigger push notification to recipient
            try {
                val chatDoc = db.collection("chats").document(chatId).get().await()
                if (chatDoc.exists()) {
                    val participants = chatDoc.get("participants") as? List<*>
                    val targetReceiverId = participants?.mapNotNull { it?.toString() }?.firstOrNull { it != uid }
                    if (targetReceiverId != null) {
                        val participantDetails = chatDoc.get("participantDetails") as? Map<*, *>
                        val senderInfo = participantDetails?.get(uid) as? Map<*, *>
                        val senderName = senderInfo?.get("name")?.toString() ?: "Someone"

                        com.example.data.util.ChatMeCloudClient.sendPushNotification(
                            targetUserId = targetReceiverId,
                            title = "New message from $senderName",
                            body = if (wasEncrypted) "🔒 New message" else "New message",
                            data = mapOf(
                                "type" to "message_received",
                                "chatId" to chatId,
                                "senderId" to uid,
                                "senderImage" to (senderInfo?.get("profileImage")?.toString() ?: ""),
                                "channelId" to com.example.data.util.ChatMeMessagingService.CHANNEL_CHAT
                            )
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Ignore notification error on write failure
            }

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, messagePath)
            Result.failure(e)
        }
    }

    suspend fun sendImageMessage(
        chatId: String,
        imageUrl: String,
        thumbnailUrl: String = imageUrl,
        caption: String = "",
        replyToMessageId: String = "",
        replyToText: String = "",
        viewOnce: Boolean = false
    ): Result<Unit> {
        val uid = try {
            requireUserId()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }
        if (chatId.isBlank() || imageUrl.isBlank()) {
            return Result.failure(IllegalArgumentException("Photo nahi mili"))
        }
        val messageId = UUID.randomUUID().toString()
        val messagePath = "chats/$chatId/messages/$messageId"

        val messagePayload = mutableMapOf<String, Any>(
            "messageId" to messageId,
            "chatId" to chatId,
            "senderId" to uid,
            "text" to caption.trim(),
            "messageType" to "image",
            "imageUrl" to imageUrl,
            "thumbnailUrl" to thumbnailUrl.ifBlank { imageUrl },
            "timestamp" to FieldValue.serverTimestamp(),
            "seen" to false,
            "delivered" to false
        )
        if (replyToMessageId.isNotEmpty()) {
            messagePayload["replyToMessageId"] = replyToMessageId
            messagePayload["replyToText"] = replyToText.take(200)
        }

        if (viewOnce) messagePayload["viewOnce"] = true
        return try {
            applyEncryption(chatId, messagePayload, caption.trim())
            val (disSec, vanish) = chatFlags(chatId)
            applyExpiry(messagePayload, disSec)
            applyVanish(messagePayload, vanish)
            val lastMsgText = "📷 Photo"
            val receiverId = chatId.split("_").firstOrNull { it != uid }
            val imgUpdatePayload = mutableMapOf<String, Any>(
                "lastMessage" to lastMsgText,
                "lastMessageSenderId" to uid,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
                "unreadCount.$uid" to 0L
            )
            if (!receiverId.isNullOrEmpty()) {
                imgUpdatePayload["unreadCount.$receiverId"] = FieldValue.increment(1)
            }
            val batch = db.batch()
            batch.set(
                db.collection("chats").document(chatId)
                    .collection("messages").document(messageId),
                messagePayload
            )
            batch.update(db.collection("chats").document(chatId), imgUpdatePayload)
            batch.commit().await()
            updateStreak(chatId)

            // Trigger push notification for image
            try {
                val chatDoc = db.collection("chats").document(chatId).get().await()
                if (chatDoc.exists()) {
                    val participants = chatDoc.get("participants") as? List<*>
                    val receiverId = participants?.mapNotNull { it?.toString() }?.firstOrNull { it != uid }
                    if (receiverId != null) {
                        val participantDetails = chatDoc.get("participantDetails") as? Map<*, *>
                        val senderInfo = participantDetails?.get(uid) as? Map<*, *>
                        val senderName = senderInfo?.get("name")?.toString() ?: "Someone"

                        com.example.data.util.ChatMeCloudClient.sendPushNotification(
                            targetUserId = receiverId,
                            title = "New photo from $senderName",
                            body = "📷 Sent a photo",
                            data = mapOf(
                                "type" to "message_received",
                                "chatId" to chatId,
                                "senderId" to uid,
                                "senderImage" to (senderInfo?.get("profileImage")?.toString() ?: ""),
                                "channelId" to com.example.data.util.ChatMeMessagingService.CHANNEL_CHAT
                            )
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Ignore notification error
            }

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, messagePath)
            Result.failure(e)
        }
    }

    suspend fun sendMediaMessage(
        chatId: String,
        fileResult: com.example.data.util.ChatMeFileResult,
        caption: String = "",
        replyToMessageId: String = "",
        replyToText: String = "",
        viewOnce: Boolean = false,
        durationOverride: Long = 0L,
        forceMessageType: String = ""
    ): Result<Unit> {
        val uid = try {
            requireUserId()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }
        if (chatId.isBlank()) {
            return Result.failure(IllegalArgumentException("Chat nahi mili"))
        }
        val messageId = UUID.randomUUID().toString()
        val messagePath = "chats/$chatId/messages/$messageId"

        val mediaType = if (forceMessageType.isNotBlank()) forceMessageType else when {
            fileResult.mimeType.startsWith("image/") -> "image"
            fileResult.mimeType.startsWith("video/") -> "video"
            fileResult.mimeType.startsWith("audio/") -> "audio"
            else -> "document"
        }

        val messagePayload = mutableMapOf<String, Any>(
            "messageId" to messageId,
            "chatId" to chatId,
            "senderId" to uid,
            "text" to caption.trim(),
            "messageType" to mediaType,
            "imageUrl" to fileResult.fileUrl,
            "thumbnailUrl" to fileResult.thumbnailUrl,
            "fileId" to fileResult.fileId,
            "fileName" to fileResult.fileName,
            "fileSize" to fileResult.fileSize,
            "mimeType" to fileResult.mimeType,
            "duration" to if (durationOverride > 0) durationOverride else fileResult.duration,
            "fileUrl" to fileResult.fileUrl,
            "streamUrl" to fileResult.streamUrl,
            "downloadUrl" to fileResult.downloadUrl,
            "timestamp" to FieldValue.serverTimestamp(),
            "seen" to false,
            "delivered" to false
        )
        if (replyToMessageId.isNotEmpty()) {
            messagePayload["replyToMessageId"] = replyToMessageId
            messagePayload["replyToText"] = replyToText.take(200)
        }

        if (viewOnce) messagePayload["viewOnce"] = true
        return try {
            applyEncryption(chatId, messagePayload, caption.trim())
            val (disSec, vanish) = chatFlags(chatId)
            applyExpiry(messagePayload, disSec)
            applyVanish(messagePayload, vanish)
            val typeBadge = when (mediaType) {
                "video" -> "🎥 Video"
                "audio" -> "🎤 Voice note"
                "gif" -> "🎞 GIF"
                "document" -> "📄 Document"
                else -> "📷 Photo"
            }
            val lastMsgText = typeBadge
            val receiverId = chatId.split("_").firstOrNull { it != uid }
            val mediaUpdatePayload = mutableMapOf<String, Any>(
                "lastMessage" to lastMsgText,
                "lastMessageSenderId" to uid,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
                "unreadCount.$uid" to 0L
            )
            if (!receiverId.isNullOrEmpty()) {
                mediaUpdatePayload["unreadCount.$receiverId"] = FieldValue.increment(1)
            }
            val batch = db.batch()
            batch.set(
                db.collection("chats").document(chatId)
                    .collection("messages").document(messageId),
                messagePayload
            )
            batch.update(db.collection("chats").document(chatId), mediaUpdatePayload)
            batch.commit().await()
            updateStreak(chatId)

            try {
                val chatDoc = db.collection("chats").document(chatId).get().await()
                if (chatDoc.exists()) {
                    val participants = chatDoc.get("participants") as? List<*>
                    val receiverId = participants?.mapNotNull { it?.toString() }?.firstOrNull { it != uid }
                    if (receiverId != null) {
                        val participantDetails = chatDoc.get("participantDetails") as? Map<*, *>
                        val senderInfo = participantDetails?.get(uid) as? Map<*, *>
                        val senderName = senderInfo?.get("name")?.toString() ?: "Someone"

                        com.example.data.util.ChatMeCloudClient.sendPushNotification(
                            targetUserId = receiverId,
                            title = "New $mediaType from $senderName",
                            body = lastMsgText,
                            data = mapOf(
                                "type" to "message_received",
                                "chatId" to chatId,
                                "senderId" to uid,
                                "senderImage" to (senderInfo?.get("profileImage")?.toString() ?: ""),
                                "channelId" to com.example.data.util.ChatMeMessagingService.CHANNEL_CHAT
                            )
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Ignore notification failure
            }

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, messagePath)
            Result.failure(e)
        }
    }

    suspend fun markMessageSeen(chatId: String, messageId: String) {
        if (chatId.isBlank() || messageId.isBlank()) return
        if (appContext?.let { com.example.data.util.BatchCPrefs.hideSeen(it) } == true) return
        val path = "chats/$chatId/messages/$messageId"
        try {
            db.collection("chats").document(chatId)
                .collection("messages").document(messageId)
                .update("seen", true)
                .await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
        }
    }

    // ---- Batch A message actions ----

    fun observeChat(chatId: String): Flow<Chat?> = flow {
        var last: Chat? = null
        while (true) {
            try {
                emitAll(
                    db.collection("chats").document(chatId).snapshots()
                        .map { snapshot ->
                            val chat = if (snapshot.exists()) {
                                runCatching { snapshot.toObject(Chat::class.java) }
                                    .getOrNull()?.let {
                                        if (it.chatId.isBlank()) {
                                            it.copy(chatId = snapshot.id)
                                        } else it
                                    }
                            } else null
                            last = chat
                            chat
                        }
                )
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.GET, "chats/$chatId")
                emit(last)
                delay(3_000)
            }
        }
    }

    private suspend fun requireChatMember(chatId: String, uid: String) {
        val doc = db.collection("chats").document(chatId).get().await()
        @Suppress("UNCHECKED_CAST")
        val participants = (doc.get("participants") as? List<String>) ?: emptyList()
        if (participants.isNotEmpty() && uid !in participants) {
            throw IllegalStateException("Tum is chat ke member nahi ho")
        }
    }

    suspend fun setDisappearing(chatId: String, seconds: Long): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (chatId.isBlank() || seconds < 0 || seconds > 90L * 24 * 3600) {
                return Result.failure(IllegalArgumentException("Galat time"))
            }
            requireChatMember(chatId, uid)
            db.collection("chats").document(chatId)
                .update("disappearingSeconds", seconds).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun toggleReaction(chatId: String, message: Message, emoji: String) {
        val uid = auth.currentUser?.uid ?: return
        val messageId = message.messageId.ifBlank { message.id }
        if (chatId.isBlank() || messageId.isBlank() || emoji.isBlank() ||
            message.deleted
        ) return
        val ref = db.collection("chats").document(chatId)
            .collection("messages").document(messageId)
        try {
            // Transaction on the server copy: no stale-snapshot toggle.
            db.runTransaction { tx ->
                val doc = tx.get(ref)
                if (!doc.exists() || doc.getBoolean("deleted") == true) {
                    return@runTransaction null
                }
                @Suppress("UNCHECKED_CAST")
                val reactions = (doc.get("reactions") as? Map<String, String>)
                    ?: emptyMap()
                if (reactions[uid] == emoji) {
                    tx.update(ref, "reactions.$uid", FieldValue.delete())
                } else {
                    tx.update(ref, "reactions.$uid", emoji)
                }
                null
            }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "Reaction failed: ${e.message}")
        }
    }

    suspend fun editMessage(chatId: String, message: Message, newText: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            val messageId = message.messageId.ifBlank { message.id }
            if (chatId.isBlank() || messageId.isBlank() ||
                message.senderId != uid || message.deleted
            ) {
                return Result.failure(
                    IllegalStateException("Only your own message can be edited")
                )
            }
            if (newText.isBlank()) {
                return Result.failure(IllegalArgumentException("Message khaali nahi ho sakta"))
            }
            if (newText.trim() == "🔒 Encrypted message") {
                return Result.failure(
                    IllegalStateException("Encrypted message abhi khul nahi raha, edit nahi hoga")
                )
            }
            val payload = mutableMapOf<String, Any>(
                "text" to newText.trim(), "edited" to true
            )
            val encrypted = applyEncryption(chatId, payload, newText.trim())
            if (!encrypted) {
                // Consistent triple: never leave old ciphertext behind to
                // resurrect the pre-edit text.
                payload["encrypted"] = false
                payload["encText"] = ""
                payload["encIv"] = ""
            }
            val batch = db.batch()
            batch.update(
                db.collection("chats").document(chatId)
                    .collection("messages").document(messageId),
                payload
            )
            // Refresh chat-list preview only if this is still the last message.
            val latest = db.collection("chats").document(chatId)
                .collection("messages")
                .orderBy("timestamp", Query.Direction.DESCENDING)
                .limit(1).get().await()
            if (latest.documents.firstOrNull()?.id == messageId) {
                batch.update(
                    db.collection("chats").document(chatId),
                    mapOf(
                        "lastMessage" to if (encrypted) "🔒 Message" else newText.trim(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun deleteMessageForEveryone(chatId: String, message: Message): Result<Unit> {
        return try {
            val uid = requireUserId()
            val messageId = message.messageId.ifBlank { message.id }
            if (chatId.isBlank() || messageId.isBlank() || message.senderId != uid) {
                return Result.failure(
                    IllegalStateException("Only your own message can be deleted")
                )
            }
            val batch = db.batch()
            batch.update(
                db.collection("chats").document(chatId)
                    .collection("messages").document(messageId),
                mapOf(
                    "deleted" to true, "text" to "", "encText" to "", "encIv" to "",
                    "encrypted" to false,
                    "imageUrl" to "", "thumbnailUrl" to "", "fileUrl" to "",
                    "streamUrl" to "", "downloadUrl" to "", "replyToText" to "",
                    "fileId" to "", "fileName" to "", "mimeType" to "",
                    "fileSize" to 0L, "duration" to 0L, "reactions" to emptyMap<String, String>()
                )
            )
            val latest = db.collection("chats").document(chatId)
                .collection("messages")
                .orderBy("timestamp", Query.Direction.DESCENDING)
                .limit(1).get().await()
            if (latest.documents.firstOrNull()?.id == messageId) {
                batch.update(
                    db.collection("chats").document(chatId),
                    mapOf(
                        "lastMessage" to "Message deleted",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun markViewOnceOpened(chatId: String, message: Message) {
        val uid = auth.currentUser?.uid ?: return
        val messageId = message.messageId.ifBlank { message.id }
        if (chatId.isBlank() || messageId.isBlank() || uid in message.viewedBy) return
        try {
            db.collection("chats").document(chatId)
                .collection("messages").document(messageId)
                .update("viewedBy", FieldValue.arrayUnion(uid)).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "View-once mark failed: ${e.message}")
        }
    }

    /** Deletes expired disappearing messages (best effort, on chat open). */
    suspend fun cleanupExpiredMessages(chatId: String) {
        if (chatId.isBlank()) return
        try {
            repeat(5) {
                val now = com.google.firebase.Timestamp.now()
                val expired = db.collection("chats").document(chatId)
                    .collection("messages")
                    .whereLessThan("expiresAt", now).limit(400).get().await()
                if (expired.isEmpty) return
                val batch = db.batch()
                expired.documents.forEach { batch.delete(it.reference) }
                batch.commit().await()
                if (expired.size() < 400) return
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "Expiry cleanup skipped: ${e.message}")
        }
    }

    /** In-app forward only — no external share link is ever exposed. */
    suspend fun forwardMessage(targetChatId: String, message: Message): Result<Unit> {
        if (message.deleted) return Result.failure(IllegalStateException("Deleted message"))
        if (message.viewOnce) {
            return Result.failure(IllegalStateException("View-once message forward nahi hota"))
        }
        if (message.encrypted && message.text == "🔒 Encrypted message") {
            return Result.failure(
                IllegalStateException("Encrypted message abhi khul nahi raha")
            )
        }
        if (message.messageType == "sticker" || message.messageType == "animated_sticker") {
            return sendStickerMessage(
                targetChatId, message.text,
                animated = message.messageType == "animated_sticker"
            )
        }
        val mediaUrl = message.fileUrl.ifBlank { message.imageUrl }
        return if (message.messageType != "text" && mediaUrl.isNotBlank()) {
            sendMediaMessage(
                chatId = targetChatId,
                fileResult = com.example.data.util.ChatMeFileResult(
                    fileId = message.fileId, fileName = message.fileName,
                    mimeType = message.mimeType, fileSize = message.fileSize,
                    duration = message.duration, fileUrl = mediaUrl,
                    streamUrl = message.streamUrl, downloadUrl = message.downloadUrl,
                    thumbnailUrl = message.thumbnailUrl
                ),
                caption = message.text,
                forceMessageType = if (message.messageType == "gif") "gif" else ""
            )
        } else if (message.text.isNotBlank()) {
            sendMessage(targetChatId, message.text)
        } else {
            Result.failure(IllegalStateException("Forward karne ke liye kuch nahi hai"))
        }
    }

    // ---- Batch B ----

    suspend fun setVanishMode(chatId: String, on: Boolean): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (chatId.isBlank()) {
                return Result.failure(IllegalArgumentException("Chat nahi mili"))
            }
            requireChatMember(chatId, uid)
            db.collection("chats").document(chatId).update("vanishMode", on).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Deletes seen vanish messages (called when leaving the chat). */
    suspend fun cleanupVanishSeen(chatId: String) {
        if (chatId.isBlank()) return
        try {
            val docs = db.collection("chats").document(chatId)
                .collection("messages")
                .whereEqualTo("vanish", true)
                .limit(400)
                .get().await()
            val seenDocs = docs.documents.filter { it.getBoolean("seen") == true }
            if (seenDocs.isNotEmpty()) {
                val batch = db.batch()
                seenDocs.forEach { batch.delete(it.reference) }
                batch.commit().await()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "Vanish cleanup skipped: ${e.message}")
        }
    }

    /** System notice in chat, e.g. screenshot alert. Not encrypted. */
    suspend fun sendSystemMessage(chatId: String, text: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (chatId.isBlank() || text.isBlank()) {
                return Result.failure(IllegalArgumentException("Message khaali hai"))
            }
            val messageId = UUID.randomUUID().toString()
            val receiverId = chatId.split("_").firstOrNull { it != uid }
            val upd = mutableMapOf<String, Any>(
                "lastMessage" to text, "lastMessageSenderId" to uid,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (!receiverId.isNullOrEmpty()) {
                upd["unreadCount.$receiverId"] = FieldValue.increment(1)
            }
            val batch = db.batch()
            batch.set(
                db.collection("chats").document(chatId)
                    .collection("messages").document(messageId),
                mapOf(
                    "messageId" to messageId, "chatId" to chatId,
                    "senderId" to uid, "text" to text,
                    "messageType" to "system", "system" to true,
                    "timestamp" to FieldValue.serverTimestamp(),
                    "seen" to false, "delivered" to false
                )
            )
            batch.update(db.collection("chats").document(chatId), upd)
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun sendStickerMessage(
        chatId: String, sticker: String, animated: Boolean = false
    ): Result<Unit> {
        val uid = try {
            requireUserId()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }
        if (chatId.isBlank() || sticker.isBlank()) {
            return Result.failure(IllegalArgumentException("Sticker khaali hai"))
        }
        val messageId = UUID.randomUUID().toString()
        val payload = mutableMapOf<String, Any>(
            "messageId" to messageId, "chatId" to chatId, "senderId" to uid,
            "text" to sticker,
            "messageType" to if (animated) "animated_sticker" else "sticker",
            "timestamp" to FieldValue.serverTimestamp(),
            "seen" to false, "delivered" to false
        )
        return try {
            applyEncryption(chatId, payload, sticker)
            val (disSec, vanish) = chatFlags(chatId)
            applyExpiry(payload, disSec)
            applyVanish(payload, vanish)
            val receiverId = chatId.split("_").firstOrNull { it != uid }
            val upd = mutableMapOf<String, Any>(
                "lastMessage" to "🎭 Sticker", "lastMessageSenderId" to uid,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
                "unreadCount.$uid" to 0L
            )
            if (!receiverId.isNullOrEmpty()) {
                upd["unreadCount.$receiverId"] = FieldValue.increment(1)
            }
            val batch = db.batch()
            batch.set(
                db.collection("chats").document(chatId)
                    .collection("messages").document(messageId),
                payload
            )
            batch.update(db.collection("chats").document(chatId), upd)
            batch.commit().await()
            updateStreak(chatId)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ---- Status / Story (24h) ----

    fun observeStatuses(): Flow<List<Status>> = flow {
        var last: List<Status> = emptyList()
        while (true) {
            try {
                emitAll(
                    db.collection("statuses")
                        .orderBy("createdAt", Query.Direction.DESCENDING)
                        .limit(100)
                        .snapshots()
                        .map { snapshot ->
                            val now = com.google.firebase.Timestamp.now()
                            val list = snapshot.documents.mapNotNull { doc ->
                                runCatching { doc.toObject(Status::class.java) }
                                    .getOrNull()?.let {
                                        if (it.statusId.isBlank()) {
                                            it.copy(statusId = doc.id)
                                        } else it
                                    }
                            }.distinctBy { it.statusId }
                                .filter { it.expiresAt == null || it.expiresAt > now }
                            last = list
                            list
                        }
                )
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.LIST, "statuses")
                emit(last)
                delay(3_000)
            }
        }
    }

    suspend fun postStatus(
        user: User, text: String, bgColor: Long, imageUrl: String = ""
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (text.isBlank() && imageUrl.isBlank()) {
                return Result.failure(IllegalArgumentException("Status khaali hai"))
            }
            val statusId = UUID.randomUUID().toString()
            db.collection("statuses").document(statusId).set(
                mapOf(
                    "statusId" to statusId, "uid" to uid,
                    "userName" to user.fullName, "userAvatar" to user.profileImage,
                    "text" to text.trim().take(500), "imageUrl" to imageUrl,
                    "bgColor" to bgColor,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "expiresAt" to com.google.firebase.Timestamp(
                        java.util.Date(System.currentTimeMillis() + 86400000L)
                    ),
                    "seenBy" to listOf(uid)
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun markStatusSeen(statusId: String) {
        if (statusId.isBlank()) return
        // Hide-seen also applies to status views.
        if (appContext?.let { com.example.data.util.BatchCPrefs.hideSeen(it) } == true) return
        try {
            val uid = requireUserId()
            db.collection("statuses").document(statusId)
                .update("seenBy", FieldValue.arrayUnion(uid)).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "Status seen skipped: ${e.message}")
        }
    }
}
