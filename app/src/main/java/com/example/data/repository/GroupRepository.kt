package com.example.data.repository

import android.content.Context
import com.example.R
import com.example.data.model.Group
import com.example.data.model.GroupMessage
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

class GroupRepository(private val db: FirebaseFirestore) {

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private val auth = Firebase.auth

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in before accessing Firestore.")
    }

    suspend fun createGroup(
        creator: User,
        groupName: String,
        description: String,
        groupImage: String,
        members: List<User>
    ): Result<String> {
        val uid = requireUserId()
        val groupId = UUID.randomUUID().toString()
        val allMemberUids = (members.map { it.uid } + uid).distinct()
        val path = "groups/$groupId"

        return try {
            val payload = mapOf(
                "groupId" to groupId,
                "groupName" to groupName.trim(),
                "description" to description.trim(),
                "groupImage" to groupImage,
                "createdBy" to uid,
                "adminIds" to listOf(uid),
                "members" to allMemberUids,
                "memberCount" to allMemberUids.size.toLong(),
                "lastMessage" to "Group created by ${creator.fullName}",
                "lastMessageSenderId" to uid,
                "lastMessageSenderName" to creator.fullName,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection("groups").document(groupId).set(payload).await()
            Result.success(groupId)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    fun observeUserGroups(uid: String): Flow<List<Group>> = flow {
        val path = "groups"
        emitAll(
            db.collection("groups")
                .whereArrayContains("members", uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(Group::class.java).sortedByDescending { it.lastMessageTime }
                }
                .catch { error ->
                    if (error is Exception) handleFirestoreError(error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    fun observeGroup(groupId: String): Flow<Group?> = flow {
        val path = "groups/$groupId"
        emitAll(
            db.collection("groups").document(groupId)
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) snapshot.toObject(Group::class.java) else null
                }
                .catch { error ->
                    if (error is Exception) handleFirestoreError(error, OperationType.GET, path)
                    throw error
                }
        )
    }

    fun observeGroupMessages(groupId: String, limit: Long = 40): Flow<List<GroupMessage>> = flow {
        val path = "groups/$groupId/messages"
        emitAll(
            db.collection("groups").document(groupId).collection("messages")
                .orderBy("timestamp", Query.Direction.DESCENDING)
                .limit(limit)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(GroupMessage::class.java).reversed()
                }
                .catch { error ->
                    if (error is Exception) handleFirestoreError(error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    suspend fun clearGroupUnreadCount(groupId: String, currentUserId: String) {
        try {
            db.collection("groups").document(groupId).update(
                "unreadCount.$currentUserId", 0L
            ).await()
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Failed to clear group unread: ${e.message}")
        }
    }

    suspend fun updateGroupImage(groupId: String, groupImage: String): Result<Unit> {
        val path = "groups/$groupId"
        return try {
            db.collection("groups").document(groupId).update(
                mapOf(
                    "groupImage" to groupImage,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun sendGroupMessage(
        sender: User,
        groupId: String,
        text: String,
        replyToMessageId: String = "",
        replyToText: String = "",
        replyToSenderName: String = ""
    ): Result<Unit> {
        val uid = requireUserId()
        val messageId = UUID.randomUUID().toString()
        val messagePath = "groups/$groupId/messages/$messageId"

        val payload = mutableMapOf<String, Any>(
            "messageId" to messageId,
            "groupId" to groupId,
            "senderId" to uid,
            "senderName" to sender.fullName,
            "senderProfileImage" to sender.profileImage,
            "text" to text.trim(),
            "timestamp" to FieldValue.serverTimestamp(),
            "seen" to false,
            "delivered" to true
        )
        if (replyToMessageId.isNotEmpty()) {
            payload["replyToMessageId"] = replyToMessageId
            payload["replyToText"] = replyToText.take(200)
            payload["replyToSenderName"] = replyToSenderName
        }

        return try {
            // Write message to group subcollection
            db.collection("groups").document(groupId)
                .collection("messages").document(messageId)
                .set(payload).await()

            // Fetch group members to increment unreadCount
            val groupDoc = db.collection("groups").document(groupId).get().await()
            val members = (groupDoc.get("members") as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
            val targetUids = members.filter { it != uid }

            val updateMap = mutableMapOf<String, Any>(
                "lastMessage" to text.trim(),
                "lastMessageSenderId" to uid,
                "lastMessageSenderName" to sender.fullName,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            for (targetUid in targetUids) {
                updateMap["unreadCount.$targetUid"] = FieldValue.increment(1)
            }

            // Update parent group latest message and unread counts
            db.collection("groups").document(groupId).update(updateMap).await()

            // Trigger group notifications
            try {
                if (targetUids.isNotEmpty()) {
                    com.example.data.util.ChatMeCloudClient.sendPushNotification(
                        targetUserIds = targetUids,
                        title = "${groupDoc.getString("groupName") ?: "Group"}: ${sender.fullName}",
                        body = text.ifBlank { "New message" },
                        data = mapOf(
                            "type" to "group_message",
                            "groupId" to groupId,
                            "senderId" to uid,
                            "senderImage" to sender.profileImage,
                            "channelId" to com.example.data.util.ChatMeMessagingService.CHANNEL_GROUPS
                        )
                    )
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

    suspend fun sendGroupImageMessage(
        sender: User,
        groupId: String,
        imageUrl: String,
        thumbnailUrl: String = imageUrl,
        caption: String = "",
        replyToMessageId: String = "",
        replyToText: String = "",
        replyToSenderName: String = ""
    ): Result<Unit> {
        val uid = requireUserId()
        val messageId = UUID.randomUUID().toString()
        val messagePath = "groups/$groupId/messages/$messageId"

        val payload = mutableMapOf<String, Any>(
            "messageId" to messageId,
            "groupId" to groupId,
            "senderId" to uid,
            "senderName" to sender.fullName,
            "senderProfileImage" to sender.profileImage,
            "text" to caption.trim(),
            "messageType" to "image",
            "imageUrl" to imageUrl,
            "thumbnailUrl" to thumbnailUrl.ifBlank { imageUrl },
            "timestamp" to FieldValue.serverTimestamp(),
            "seen" to false,
            "delivered" to true
        )
        if (replyToMessageId.isNotEmpty()) {
            payload["replyToMessageId"] = replyToMessageId
            payload["replyToText"] = replyToText.take(200)
            payload["replyToSenderName"] = replyToSenderName
        }

        return try {
            db.collection("groups").document(groupId)
                .collection("messages").document(messageId)
                .set(payload).await()

            val lastMsgText = if (caption.isNotBlank()) "📷 $caption" else "📷 Photo"

            val groupDoc = db.collection("groups").document(groupId).get().await()
            val members = (groupDoc.get("members") as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
            val targetUids = members.filter { it != uid }

            val updateMap = mutableMapOf<String, Any>(
                "lastMessage" to lastMsgText,
                "lastMessageSenderId" to uid,
                "lastMessageSenderName" to sender.fullName,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            for (targetUid in targetUids) {
                updateMap["unreadCount.$targetUid"] = FieldValue.increment(1)
            }

            db.collection("groups").document(groupId).update(updateMap).await()

            // Trigger group notifications for image
            try {
                val groupDoc = db.collection("groups").document(groupId).get().await()
                val members = (groupDoc.get("members") as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
                val targetUids = members.filter { it != uid }
                
                if (targetUids.isNotEmpty()) {
                    com.example.data.util.ChatMeCloudClient.sendPushNotification(
                        targetUserIds = targetUids,
                        title = "${groupDoc.getString("groupName") ?: "Group"}: ${sender.fullName}",
                        body = if (caption.isNotBlank()) "📷 $caption" else "📷 Sent a photo",
                        data = mapOf(
                            "type" to "group_message",
                            "groupId" to groupId,
                            "senderId" to uid,
                            "senderImage" to sender.profileImage,
                            "channelId" to com.example.data.util.ChatMeMessagingService.CHANNEL_GROUPS
                        )
                    )
                }
            } catch (e: Exception) {
                // Ignore
            }

            Result.success(Unit)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, messagePath)
            Result.failure(e)
        }
    }

    suspend fun sendGroupMediaMessage(
        sender: User,
        groupId: String,
        fileResult: com.example.data.util.ChatMeFileResult,
        caption: String = "",
        replyToMessageId: String = "",
        replyToText: String = "",
        replyToSenderName: String = ""
    ): Result<Unit> {
        val uid = requireUserId()
        val messageId = UUID.randomUUID().toString()
        val messagePath = "groups/$groupId/messages/$messageId"

        val mediaType = when {
            fileResult.mimeType.startsWith("image/") -> "image"
            fileResult.mimeType.startsWith("video/") -> "video"
            fileResult.mimeType.startsWith("audio/") -> "audio"
            else -> "document"
        }

        val payload = mutableMapOf<String, Any>(
            "messageId" to messageId,
            "groupId" to groupId,
            "senderId" to uid,
            "senderName" to sender.fullName,
            "senderProfileImage" to sender.profileImage,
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
            payload["replyToMessageId"] = replyToMessageId
            payload["replyToText"] = replyToText.take(200)
            payload["replyToSenderName"] = replyToSenderName
        }

        return try {
            db.collection("groups").document(groupId)
                .collection("messages").document(messageId)
                .set(payload).await()

            val typeBadge = when (mediaType) {
                "video" -> "🎥 Video"
                "audio" -> "🎵 Voice"
                "document" -> "📄 Document"
                else -> "📷 Photo"
            }
            val lastMsgText = if (caption.isNotBlank()) "$typeBadge $caption" else typeBadge

            val groupDoc = db.collection("groups").document(groupId).get().await()
            val members = (groupDoc.get("members") as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
            val targetUids = members.filter { it != uid }

            val updateMap = mutableMapOf<String, Any>(
                "lastMessage" to lastMsgText,
                "lastMessageSenderId" to uid,
                "lastMessageSenderName" to sender.fullName,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            for (targetUid in targetUids) {
                updateMap["unreadCount.$targetUid"] = FieldValue.increment(1)
            }

            db.collection("groups").document(groupId).update(updateMap).await()

            // Trigger group notifications for media
            try {
                if (targetUids.isNotEmpty()) {
                    val typeBadge = when (mediaType) {
                        "video" -> "🎥 Video"
                        "audio" -> "🎵 Voice"
                        "document" -> "📄 Document"
                        else -> "📷 Photo"
                    }
                    com.example.data.util.ChatMeCloudClient.sendPushNotification(
                        targetUserIds = targetUids,
                        title = "${groupDoc.getString("groupName") ?: "Group"}: ${sender.fullName}",
                        body = if (caption.isNotBlank()) "$typeBadge $caption" else typeBadge,
                        data = mapOf(
                            "type" to "group_message",
                            "groupId" to groupId,
                            "senderId" to uid,
                            "senderImage" to sender.profileImage,
                            "channelId" to com.example.data.util.ChatMeMessagingService.CHANNEL_GROUPS
                        )
                    )
                }
            } catch (e: Exception) {
                // Ignore
            }

            Result.success(Unit)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, messagePath)
            Result.failure(e)
        }
    }

    suspend fun updateGroupInfo(
        groupId: String,
        groupName: String,
        description: String,
        groupImage: String
    ): Result<Unit> {
        val path = "groups/$groupId"
        return try {
            db.collection("groups").document(groupId).update(
                mapOf(
                    "groupName" to groupName.trim(),
                    "description" to description.trim(),
                    "groupImage" to groupImage,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun addMembersToGroup(groupId: String, newMemberUids: List<String>): Result<Unit> {
        val path = "groups/$groupId"
        return try {
            val doc = db.collection("groups").document(groupId).get().await()
            val currentMembers = (doc.get("members") as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
            val updatedMembers = (currentMembers + newMemberUids).distinct()

            db.collection("groups").document(groupId).update(
                mapOf(
                    "members" to updatedMembers,
                    "memberCount" to updatedMembers.size.toLong(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun removeMemberFromGroup(groupId: String, memberUid: String): Result<Unit> {
        val path = "groups/$groupId"
        return try {
            val doc = db.collection("groups").document(groupId).get().await()
            val currentMembers = (doc.get("members") as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
            val updatedMembers = currentMembers.filter { it != memberUid }

            db.collection("groups").document(groupId).update(
                mapOf(
                    "members" to updatedMembers,
                    "memberCount" to updatedMembers.size.toLong(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun leaveGroup(groupId: String): Result<Unit> {
        val uid = requireUserId()
        return removeMemberFromGroup(groupId, uid)
    }

    suspend fun deleteGroup(groupId: String): Result<Unit> {
        val path = "groups/$groupId"
        return try {
            db.collection("groups").document(groupId).delete().await()
            Result.success(Unit)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }
}
