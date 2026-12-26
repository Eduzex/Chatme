package com.example.data.repository

import android.content.Context
import com.example.R
import com.example.data.model.Chat
import com.example.data.model.Message
import com.example.data.model.User
import com.example.data.util.OperationType
import com.example.data.util.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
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

    private val partnerKeyCache = mutableMapOf<String, javax.crypto.spec.SecretKeySpec>()

    /** ECDH shared key with the chat partner, or null until they publish a public key. */
    private suspend fun partnerSharedKey(chatId: String): javax.crypto.spec.SecretKeySpec? {
        val ctx = appContext ?: return null
        partnerKeyCache[chatId]?.let { return it }
        val uid = auth.currentUser?.uid ?: return null
        val partnerUid = chatId.split("_").firstOrNull { it != uid } ?: return null
        val partnerDoc = try {
            db.collection("users").document(partnerUid).get().await()
        } catch (e: Exception) { null }
        val pub = partnerDoc?.getString("publicKey").orEmpty()
        val key = com.example.data.util.E2eeManager.sharedKey(ctx, pub) ?: return null
        partnerKeyCache[chatId] = key
        return key
    }

    private suspend fun disappearingSeconds(chatId: String): Long = try {
        db.collection("chats").document(chatId).get().await()
            .getLong("disappearingSeconds") ?: 0L
    } catch (e: Exception) { 0L }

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
        val path = "chats"
        emitAll(
            db.collection("chats")
                .whereArrayContains("participants", uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(Chat::class.java).sortedByDescending { it.lastMessageTime }
                }
                .catch { error ->
                    if (error is Exception) handleFirestoreError(error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    suspend fun getOrCreateChat(currentUser: User, partner: User): Result<String> {
        val uid = requireUserId()
        val participants = listOf(uid, partner.uid).sorted()
        val chatId = "${participants[0]}_${participants[1]}"
        val path = "chats/$chatId"

        return try {
            val doc = db.collection("chats").document(chatId).get().await()
            if (!doc.exists()) {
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

                val chatPayload = mapOf(
                    "chatId" to chatId,
                    "participants" to participants,
                    "chatType" to "direct",
                    "participantDetails" to participantDetails,
                    "lastMessage" to "",
                    "lastMessageSenderId" to "",
                    "lastMessageTime" to null,
                    "unreadCount" to mapOf(uid to 0L, partner.uid to 0L),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                db.collection("chats").document(chatId).set(chatPayload).await()
            }
            Result.success(chatId)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    fun observeMessages(chatId: String, limit: Long = 40): Flow<List<Message>> = flow {
        val path = "chats/$chatId/messages"
        emitAll(
            db.collection("chats").document(chatId).collection("messages")
                .orderBy("timestamp", Query.Direction.DESCENDING)
                .limit(limit)
                .snapshots()
                .map { snapshot ->
                    val now = com.google.firebase.Timestamp.now()
                    val key = partnerSharedKey(chatId)
                    snapshot.toObjects(Message::class.java)
                        .filter { it.expiresAt == null || it.expiresAt > now }
                        .map { msg ->
                            if (msg.encrypted && msg.encText.isNotBlank()) {
                                val plain = key?.let {
                                    com.example.data.util.E2eeManager.decrypt(it, msg.encText, msg.encIv)
                                }
                                msg.copy(text = plain ?: "🔒 Encrypted message")
                            } else msg
                        }
                        .reversed()
                }
                .catch { error ->
                    if (error is Exception) handleFirestoreError(error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    suspend fun clearUnreadCount(chatId: String, currentUserId: String) {
        try {
            db.collection("chats").document(chatId).update(
                "unreadCount.$currentUserId", 0L
            ).await()
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "Failed to clear unread count: ${e.message}")
        }
    }

    suspend fun markAllIncomingSeen(chatId: String, currentUserId: String) {
        try {
            val unreadDocs = db.collection("chats").document(chatId)
                .collection("messages")
                .whereEqualTo("seen", false)
                .get()
                .await()

            if (!unreadDocs.isEmpty) {
                val batch = db.batch()
                var count = 0
                for (doc in unreadDocs.documents) {
                    val sender = doc.getString("senderId")
                    if (sender != currentUserId) {
                        batch.update(doc.reference, mapOf("seen" to true, "delivered" to true))
                        count++
                        if (count >= 400) break
                    }
                }
                if (count > 0) {
                    batch.commit().await()
                }
            }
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
        val uid = requireUserId()
        val messageId = UUID.randomUUID().toString()
        val messagePath = "chats/$chatId/messages/$messageId"
        val chatPath = "chats/$chatId"

        val messagePayload = mutableMapOf<String, Any>(
            "messageId" to messageId,
            "chatId" to chatId,
            "senderId" to uid,
            "text" to text.trim(),
            "timestamp" to FieldValue.serverTimestamp(),
            "seen" to false,
            "delivered" to true
        )
        if (replyToMessageId.isNotEmpty()) {
            messagePayload["replyToMessageId"] = replyToMessageId
            messagePayload["replyToText"] = replyToText.take(200)
        }
        if (viewOnce) messagePayload["viewOnce"] = true

        return try {
            val wasEncrypted = applyEncryption(chatId, messagePayload, text.trim())
            applyExpiry(messagePayload, disappearingSeconds(chatId))
            // Write message to subcollection
            db.collection("chats").document(chatId)
                .collection("messages").document(messageId)
                .set(messagePayload).await()

            // Determine recipient id
            val receiverId = chatId.split("_").firstOrNull { it != uid }

            val updatePayload = mutableMapOf<String, Any>(
                "lastMessage" to if (wasEncrypted) "🔒 Message" else text.trim(),
                "lastMessageSenderId" to uid,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (!receiverId.isNullOrEmpty()) {
                updatePayload["unreadCount.$receiverId"] = FieldValue.increment(1)
            }

            // Update parent chat summary
            db.collection("chats").document(chatId).update(updatePayload).await()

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
                            body = if (wasEncrypted) "🔒 New message" else text.ifBlank { "New message" },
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
            } catch (e: Exception) {
                // Ignore notification error on write failure
            }

            Result.success(Unit)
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
        val uid = requireUserId()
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
            "delivered" to true
        )
        if (replyToMessageId.isNotEmpty()) {
            messagePayload["replyToMessageId"] = replyToMessageId
            messagePayload["replyToText"] = replyToText.take(200)
        }

        if (viewOnce) messagePayload["viewOnce"] = true
        return try {
            applyEncryption(chatId, messagePayload, caption.trim())
            applyExpiry(messagePayload, disappearingSeconds(chatId))
            db.collection("chats").document(chatId)
                .collection("messages").document(messageId)
                .set(messagePayload).await()

            val lastMsgText = if (caption.isNotBlank()) "📷 Photo" else "📷 Photo"
            val receiverId = chatId.split("_").firstOrNull { it != uid }
            val imgUpdatePayload = mutableMapOf<String, Any>(
                "lastMessage" to lastMsgText,
                "lastMessageSenderId" to uid,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (!receiverId.isNullOrEmpty()) {
                imgUpdatePayload["unreadCount.$receiverId"] = FieldValue.increment(1)
            }
            db.collection("chats").document(chatId).update(imgUpdatePayload).await()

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
                            body = if (caption.isNotBlank()) "📷 $caption" else "📷 Sent a photo",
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
            } catch (e: Exception) {
                // Ignore notification error
            }

            Result.success(Unit)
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
        viewOnce: Boolean = false
    ): Result<Unit> {
        val uid = requireUserId()
        val messageId = UUID.randomUUID().toString()
        val messagePath = "chats/$chatId/messages/$messageId"

        val mediaType = when {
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
            "duration" to fileResult.duration,
            "fileUrl" to fileResult.fileUrl,
            "streamUrl" to fileResult.streamUrl,
            "downloadUrl" to fileResult.downloadUrl,
            "timestamp" to FieldValue.serverTimestamp(),
            "seen" to false,
            "delivered" to true
        )
        if (replyToMessageId.isNotEmpty()) {
            messagePayload["replyToMessageId"] = replyToMessageId
            messagePayload["replyToText"] = replyToText.take(200)
        }

        if (viewOnce) messagePayload["viewOnce"] = true
        return try {
            applyEncryption(chatId, messagePayload, caption.trim())
            applyExpiry(messagePayload, disappearingSeconds(chatId))
            db.collection("chats").document(chatId)
                .collection("messages").document(messageId)
                .set(messagePayload).await()

            val typeBadge = when (mediaType) {
                "video" -> "🎥 Video"
                "audio" -> "🎵 Voice"
                "document" -> "📄 Document"
                else -> "📷 Photo"
            }
            val lastMsgText = typeBadge
            val receiverId = chatId.split("_").firstOrNull { it != uid }
            val mediaUpdatePayload = mutableMapOf<String, Any>(
                "lastMessage" to lastMsgText,
                "lastMessageSenderId" to uid,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (!receiverId.isNullOrEmpty()) {
                mediaUpdatePayload["unreadCount.$receiverId"] = FieldValue.increment(1)
            }
            db.collection("chats").document(chatId).update(mediaUpdatePayload).await()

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
            } catch (e: Exception) {
                // Ignore notification failure
            }

            Result.success(Unit)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, messagePath)
            Result.failure(e)
        }
    }

    suspend fun markMessageSeen(chatId: String, messageId: String) {
        val path = "chats/$chatId/messages/$messageId"
        try {
            db.collection("chats").document(chatId)
                .collection("messages").document(messageId)
                .update("seen", true)
                .await()
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
        }
    }

    // ---- Batch A message actions ----

    fun observeChat(chatId: String): Flow<Chat?> = flow {
        emitAll(
            db.collection("chats").document(chatId).snapshots()
                .map { it.toObject(Chat::class.java) }
                .catch { throw it }
        )
    }

    suspend fun setDisappearing(chatId: String, seconds: Long): Result<Unit> = try {
        db.collection("chats").document(chatId)
            .update("disappearingSeconds", seconds).await()
        Result.success(Unit)
    } catch (e: Exception) { Result.failure(e) }

    suspend fun toggleReaction(chatId: String, message: Message, emoji: String) {
        val uid = requireUserId()
        val ref = db.collection("chats").document(chatId)
            .collection("messages").document(message.messageId)
        try {
            if (message.reactions[uid] == emoji) {
                ref.update("reactions.$uid", FieldValue.delete()).await()
            } else {
                ref.update("reactions.$uid", emoji).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "Reaction failed: ${e.message}")
        }
    }

    suspend fun editMessage(chatId: String, message: Message, newText: String): Result<Unit> {
        val uid = requireUserId()
        if (message.senderId != uid || message.deleted) {
            return Result.failure(IllegalStateException("Only your own message can be edited"))
        }
        return try {
            val payload = mutableMapOf<String, Any>(
                "text" to newText.trim(), "edited" to true
            )
            applyEncryption(chatId, payload, newText.trim())
            db.collection("chats").document(chatId)
                .collection("messages").document(message.messageId)
                .update(payload).await()
            Result.success(Unit)
        } catch (e: Exception) { Result.failure(e) }
    }

    suspend fun deleteMessageForEveryone(chatId: String, message: Message): Result<Unit> {
        val uid = requireUserId()
        if (message.senderId != uid) {
            return Result.failure(IllegalStateException("Only your own message can be deleted"))
        }
        return try {
            db.collection("chats").document(chatId)
                .collection("messages").document(message.messageId)
                .update(
                    mapOf(
                        "deleted" to true, "text" to "", "encText" to "",
                        "imageUrl" to "", "thumbnailUrl" to "", "fileUrl" to "",
                        "streamUrl" to "", "downloadUrl" to "", "replyToText" to ""
                    )
                ).await()
            Result.success(Unit)
        } catch (e: Exception) { Result.failure(e) }
    }

    suspend fun markViewOnceOpened(chatId: String, message: Message) {
        val uid = requireUserId()
        if (uid in message.viewedBy) return
        try {
            db.collection("chats").document(chatId)
                .collection("messages").document(message.messageId)
                .update("viewedBy", FieldValue.arrayUnion(uid)).await()
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "View-once mark failed: ${e.message}")
        }
    }

    /** Deletes expired disappearing messages (best effort, on chat open). */
    suspend fun cleanupExpiredMessages(chatId: String) {
        try {
            val now = com.google.firebase.Timestamp.now()
            val expired = db.collection("chats").document(chatId)
                .collection("messages")
                .whereLessThan("expiresAt", now).get().await()
            if (!expired.isEmpty) {
                val batch = db.batch()
                expired.documents.take(400).forEach { batch.delete(it.reference) }
                batch.commit().await()
            }
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "Expiry cleanup skipped: ${e.message}")
        }
    }

    /** In-app forward only — no external share link is ever exposed. */
    suspend fun forwardMessage(targetChatId: String, message: Message): Result<Unit> {
        if (message.deleted) return Result.failure(IllegalStateException("Deleted message"))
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
                caption = message.text
            )
        } else {
            sendMessage(targetChatId, message.text)
        }
    }
}
