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

class GroupRepository(
    private val db: FirebaseFirestore,
    private val appContext: Context? = null
) {

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        ),
        context.applicationContext
    )

    private val groupKeyCache = mutableMapOf<String, javax.crypto.spec.SecretKeySpec>()

    /**
     * Group E2EE key. Created once by the first sender and wrapped for every
     * member with their pairwise ECDH secret (groups/{id}/keys/{uid}).
     * Returns null if a key exists but none was wrapped for me yet (e.g. I was
     * added later and no member has re-wrapped it) — caller then falls back
     * to plaintext instead of destroying the existing key.
     */
    private suspend fun groupKey(groupId: String, createIfMissing: Boolean): javax.crypto.spec.SecretKeySpec? {
        val ctx = appContext ?: return null
        groupKeyCache[groupId]?.let { return it }
        val uid = auth.currentUser?.uid ?: return null
        val keysCol = db.collection("groups").document(groupId).collection("keys")
        return try {
            val myDoc = keysCol.document(uid).get().await()
            if (myDoc.exists()) {
                val wrapperUid = myDoc.getString("wrappedBy").orEmpty()
                val wrapperPub = if (wrapperUid == uid) {
                    com.example.data.util.E2eeManager.ensureKeyPair(ctx)
                } else {
                    db.collection("users").document(wrapperUid).get().await()
                        .getString("publicKey").orEmpty()
                }
                val shared = com.example.data.util.E2eeManager.sharedKey(ctx, wrapperPub)
                    ?: return null
                val rawB64 = com.example.data.util.E2eeManager.decrypt(
                    shared,
                    myDoc.getString("wrappedKey").orEmpty(),
                    myDoc.getString("iv").orEmpty()
                ) ?: return null
                val key = com.example.data.util.E2eeManager.groupKeyFromRawB64(rawB64)
                groupKeyCache[groupId] = key
                return key
            }
            if (!createIfMissing) return null
            val existing = keysCol.limit(1).get().await()
            if (!existing.isEmpty) return null // key exists, just not wrapped for me
            val groupDoc = db.collection("groups").document(groupId).get().await()
            val members = (groupDoc.get("members") as? List<*>)
                ?.mapNotNull { it?.toString() } ?: listOf(uid)
            val key = com.example.data.util.E2eeManager.newGroupKey()
            wrapGroupKeyForMembers(groupId, key, members)
            groupKeyCache[groupId] = key
            key
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Group key unavailable: ${e.message}")
            null
        }
    }

    private suspend fun wrapGroupKeyForMembers(
        groupId: String,
        key: javax.crypto.spec.SecretKeySpec,
        memberUids: List<String>
    ) {
        val ctx = appContext ?: return
        val uid = auth.currentUser?.uid ?: return
        val keysCol = db.collection("groups").document(groupId).collection("keys")
        for (memberUid in memberUids) {
            val pub = if (memberUid == uid) {
                com.example.data.util.E2eeManager.ensureKeyPair(ctx)
            } else {
                try {
                    db.collection("users").document(memberUid).get().await()
                        .getString("publicKey").orEmpty()
                } catch (e: Exception) { "" }
            }
            val shared = com.example.data.util.E2eeManager.sharedKey(ctx, pub) ?: continue
            val wrapped = com.example.data.util.E2eeManager.encrypt(
                shared, com.example.data.util.E2eeManager.rawKeyB64(key)
            )
            keysCol.document(memberUid).set(
                mapOf(
                    "wrappedKey" to wrapped.cipherB64,
                    "iv" to wrapped.ivB64,
                    "wrappedBy" to uid
                )
            ).await()
        }
    }

    private suspend fun applyGroupEncryption(
        groupId: String,
        payload: MutableMap<String, Any>,
        text: String
    ): Boolean {
        if (text.isBlank()) return false
        val key = groupKey(groupId, createIfMissing = true) ?: return false
        val enc = com.example.data.util.E2eeManager.encrypt(key, text)
        payload["text"] = ""
        payload["encrypted"] = true
        payload["encText"] = enc.cipherB64
        payload["encIv"] = enc.ivB64
        payload["replyToText"] =
            if ((payload["replyToText"] as? String).isNullOrBlank()) "" else "🔒"
        return true
    }

    private suspend fun applyGroupExpiry(groupId: String, payload: MutableMap<String, Any>) {
        val seconds = try {
            db.collection("groups").document(groupId).get().await()
                .getLong("disappearingSeconds") ?: 0L
        } catch (e: Exception) { 0L }
        if (seconds > 0) {
            payload["expiresAt"] = com.google.firebase.Timestamp(
                java.util.Date(System.currentTimeMillis() + seconds * 1000)
            )
        }
    }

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
                    snapshot.documents.mapNotNull { doc -> runCatching { doc.toObject(Group::class.java) }.getOrNull() }.sortedByDescending { it.lastMessageTime }
                }
                .catch { error ->
                    if (error is Exception) handleFirestoreError(error, OperationType.LIST, path)
                    emit(emptyList())
                }
        )
    }

    fun observeGroup(groupId: String): Flow<Group?> = flow {
        val path = "groups/$groupId"
        emitAll(
            db.collection("groups").document(groupId)
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) runCatching { snapshot.toObject(Group::class.java) }.getOrNull() else null
                }
                .catch { error ->
                    if (error is Exception) handleFirestoreError(error, OperationType.GET, path)
                    emit(null)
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
                    val now = com.google.firebase.Timestamp.now()
                    val key = groupKey(groupId, createIfMissing = false)
                    snapshot.documents.mapNotNull { doc -> runCatching { doc.toObject(GroupMessage::class.java) }.getOrNull() }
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
                    emit(emptyList())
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
        replyToSenderName: String = "",
        viewOnce: Boolean = false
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

        if (viewOnce) payload["viewOnce"] = true
        return try {
            val wasEncrypted = applyGroupEncryption(groupId, payload, text.trim())
            applyGroupExpiry(groupId, payload)
            // Write message to group subcollection
            db.collection("groups").document(groupId)
                .collection("messages").document(messageId)
                .set(payload).await()

            // Fetch group members to increment unreadCount
            val groupDoc = db.collection("groups").document(groupId).get().await()
            val members = (groupDoc.get("members") as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
            val targetUids = members.filter { it != uid }

            val updateMap = mutableMapOf<String, Any>(
                "lastMessage" to if (wasEncrypted) "🔒 Message" else text.trim(),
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
                        body = if (wasEncrypted) "🔒 New message" else text.ifBlank { "New message" },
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
        replyToSenderName: String = "",
        viewOnce: Boolean = false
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

        if (viewOnce) payload["viewOnce"] = true
        return try {
            val wasEncrypted = applyGroupEncryption(groupId, payload, caption.trim())
            applyGroupExpiry(groupId, payload)
            db.collection("groups").document(groupId)
                .collection("messages").document(messageId)
                .set(payload).await()

            val lastMsgText = "📷 Photo"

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
                        body = "📷 Sent a photo",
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
        replyToSenderName: String = "",
        viewOnce: Boolean = false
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

        if (viewOnce) payload["viewOnce"] = true
        return try {
            val wasEncrypted = applyGroupEncryption(groupId, payload, caption.trim())
            applyGroupExpiry(groupId, payload)
            db.collection("groups").document(groupId)
                .collection("messages").document(messageId)
                .set(payload).await()

            val typeBadge = when (mediaType) {
                "video" -> "🎥 Video"
                "audio" -> "🎵 Voice"
                "document" -> "📄 Document"
                else -> "📷 Photo"
            }
            val lastMsgText = typeBadge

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
                        body = typeBadge,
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
            // Re-wrap the group E2EE key for new members if I have it.
            try {
                groupKey(groupId, createIfMissing = false)?.let { key ->
                    wrapGroupKeyForMembers(groupId, key, newMemberUids)
                }
            } catch (e: Exception) {
                android.util.Log.w("GroupRepo", "Key re-wrap skipped: ${e.message}")
            }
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

    // ---- Batch A message actions ----

    suspend fun setGroupDisappearing(groupId: String, seconds: Long): Result<Unit> = try {
        db.collection("groups").document(groupId)
            .update("disappearingSeconds", seconds).await()
        Result.success(Unit)
    } catch (e: Exception) { Result.failure(e) }

    suspend fun toggleGroupReaction(groupId: String, message: GroupMessage, emoji: String) {
        val uid = requireUserId()
        val ref = db.collection("groups").document(groupId)
            .collection("messages").document(message.messageId)
        try {
            if (message.reactions[uid] == emoji) {
                ref.update("reactions.$uid", FieldValue.delete()).await()
            } else {
                ref.update("reactions.$uid", emoji).await()
            }
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Reaction failed: ${e.message}")
        }
    }

    suspend fun editGroupMessage(groupId: String, message: GroupMessage, newText: String): Result<Unit> {
        val uid = requireUserId()
        if (message.senderId != uid || message.deleted) {
            return Result.failure(IllegalStateException("Only your own message can be edited"))
        }
        return try {
            val payload = mutableMapOf<String, Any>(
                "text" to newText.trim(), "edited" to true
            )
            applyGroupEncryption(groupId, payload, newText.trim())
            db.collection("groups").document(groupId)
                .collection("messages").document(message.messageId)
                .update(payload).await()
            Result.success(Unit)
        } catch (e: Exception) { Result.failure(e) }
    }

    suspend fun deleteGroupMessageForEveryone(groupId: String, message: GroupMessage): Result<Unit> {
        val uid = requireUserId()
        if (message.senderId != uid) {
            return Result.failure(IllegalStateException("Only your own message can be deleted"))
        }
        return try {
            db.collection("groups").document(groupId)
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

    suspend fun markGroupViewOnceOpened(groupId: String, message: GroupMessage) {
        val uid = requireUserId()
        if (uid in message.viewedBy) return
        try {
            db.collection("groups").document(groupId)
                .collection("messages").document(message.messageId)
                .update("viewedBy", FieldValue.arrayUnion(uid)).await()
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "View-once mark failed: ${e.message}")
        }
    }

    suspend fun cleanupExpiredGroupMessages(groupId: String) {
        try {
            val now = com.google.firebase.Timestamp.now()
            val expired = db.collection("groups").document(groupId)
                .collection("messages")
                .whereLessThan("expiresAt", now).get().await()
            if (!expired.isEmpty) {
                val batch = db.batch()
                expired.documents.take(400).forEach { batch.delete(it.reference) }
                batch.commit().await()
            }
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Expiry cleanup skipped: ${e.message}")
        }
    }

    // ---- Batch C: polls, admin permissions, invite/join approval ----

    suspend fun createPoll(groupId: String, question: String, options: List<String>): Result<Unit> {
        val uid = requireUserId()
        val clean = options.map { it.trim() }.filter { it.isNotEmpty() }.take(6)
        if (question.isBlank() || clean.size < 2) {
            return Result.failure(IllegalStateException("Poll me question aur kam se kam 2 options chahiye"))
        }
        return try {
            val me = db.collection("users").document(uid).get().await()
            val messageId = UUID.randomUUID().toString()
            db.collection("groups").document(groupId).collection("messages")
                .document(messageId).set(
                    mapOf(
                        "messageId" to messageId, "groupId" to groupId,
                        "senderId" to uid,
                        "senderName" to (me.getString("fullName") ?: ""),
                        "senderProfileImage" to (me.getString("profileImage") ?: ""),
                        "text" to question.trim(), "messageType" to "poll",
                        "pollQuestion" to question.trim(), "pollOptions" to clean,
                        "pollVotes" to emptyMap<String, Long>(),
                        "timestamp" to FieldValue.serverTimestamp(),
                        "seen" to false, "delivered" to true
                    )
                ).await()
            db.collection("groups").document(groupId).update(
                mapOf(
                    "lastMessage" to "📊 " + question.trim(),
                    "lastMessageSenderId" to uid,
                    "lastMessageTime" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: Exception) { Result.failure(e) }
    }

    suspend fun votePoll(groupId: String, message: GroupMessage, optionIndex: Int) {
        val uid = requireUserId()
        try {
            db.collection("groups").document(groupId).collection("messages")
                .document(message.messageId)
                .update("pollVotes.$uid", optionIndex.toLong()).await()
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Poll vote failed: ${e.message}")
        }
    }

    suspend fun setGroupAdminSettings(
        groupId: String, onlyAdminsMessage: Boolean,
        onlyAdminsEditInfo: Boolean, joinApprovalRequired: Boolean
    ): Result<Unit> = try {
        db.collection("groups").document(groupId).update(
            mapOf(
                "onlyAdminsMessage" to onlyAdminsMessage,
                "onlyAdminsEditInfo" to onlyAdminsEditInfo,
                "joinApprovalRequired" to joinApprovalRequired
            )
        ).await()
        Result.success(Unit)
    } catch (e: Exception) { Result.failure(e) }

    /** Returns existing invite code or creates one + groupInvites lookup doc. */
    suspend fun ensureInviteCode(groupId: String): Result<String> = try {
        val doc = db.collection("groups").document(groupId).get().await()
        val existing = doc.getString("inviteCode").orEmpty()
        if (existing.isNotBlank()) {
            Result.success(existing)
        } else {
            val code = UUID.randomUUID().toString().replace("-", "").take(10).uppercase()
            db.collection("groups").document(groupId).update("inviteCode", code).await()
            db.collection("groupInvites").document(code).set(
                mapOf("groupId" to groupId, "createdAt" to FieldValue.serverTimestamp())
            ).await()
            Result.success(code)
        }
    } catch (e: Exception) { Result.failure(e) }

    /** Join by invite code; returns "joined" or "pending" (approval on). */
    suspend fun joinGroupByInvite(code: String): Result<String> {
        val uid = requireUserId()
        return try {
            val invite = db.collection("groupInvites")
                .document(code.trim().uppercase()).get().await()
            val groupId = invite.getString("groupId")
                ?: return Result.failure(IllegalStateException("Invite code galat hai"))
            val ref = db.collection("groups").document(groupId)
            val group = ref.get().await()
            val members = (group.get("members") as? List<*>)
                ?.mapNotNull { it?.toString() } ?: emptyList()
            if (uid in members) return Result.success("joined")
            if (group.getBoolean("joinApprovalRequired") == true) {
                ref.update("pendingMembers", FieldValue.arrayUnion(uid)).await()
                Result.success("pending")
            } else {
                ref.update(
                    mapOf(
                        "members" to FieldValue.arrayUnion(uid),
                        "memberCount" to (members.size + 1).toLong()
                    )
                ).await()
                Result.success("joined")
            }
        } catch (e: Exception) { Result.failure(e) }
    }

    suspend fun approvePendingMember(groupId: String, memberUid: String, approve: Boolean): Result<Unit> = try {
        val ref = db.collection("groups").document(groupId)
        if (approve) {
            val members = (ref.get().await().get("members") as? List<*>)
                ?.mapNotNull { it?.toString() } ?: emptyList()
            ref.update(
                mapOf(
                    "pendingMembers" to FieldValue.arrayRemove(memberUid),
                    "members" to FieldValue.arrayUnion(memberUid),
                    "memberCount" to (members.size + 1).toLong()
                )
            ).await()
        } else {
            ref.update("pendingMembers", FieldValue.arrayRemove(memberUid)).await()
        }
        Result.success(Unit)
    } catch (e: Exception) { Result.failure(e) }

}
