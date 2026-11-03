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

class ChatRepository(private val db: FirebaseFirestore) {

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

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
                    snapshot.toObjects(Message::class.java).reversed()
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
        replyToText: String = ""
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

        return try {
            // Write message to subcollection
            db.collection("chats").document(chatId)
                .collection("messages").document(messageId)
                .set(messagePayload).await()

            // Determine recipient id
            val receiverId = chatId.split("_").firstOrNull { it != uid }

            val updatePayload = mutableMapOf<String, Any>(
                "lastMessage" to text.trim(),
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
                            body = text.ifBlank { "New message" },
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
        replyToText: String = ""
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

        return try {
            db.collection("chats").document(chatId)
                .collection("messages").document(messageId)
                .set(messagePayload).await()

            val lastMsgText = if (caption.isNotBlank()) "📷 $caption" else "📷 Photo"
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
        replyToText: String = ""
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

        return try {
            db.collection("chats").document(chatId)
                .collection("messages").document(messageId)
                .set(messagePayload).await()

            val typeBadge = when (mediaType) {
                "video" -> "🎥 Video"
                "audio" -> "🎵 Voice"
                "document" -> "📄 Document"
                else -> "📷 Photo"
            }
            val lastMsgText = if (caption.isNotBlank()) "$typeBadge $caption" else typeBadge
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
}
