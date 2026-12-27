package com.example.data.model

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@IgnoreExtraProperties
data class Group(
    @DocumentId val id: String = "",
    val groupId: String = "",
    val groupName: String = "",
    val groupImage: String = "",
    val description: String = "",
    val createdBy: String = "",
    val adminIds: List<String> = emptyList(),
    val members: List<String> = emptyList(),
    val memberCount: Long = 0L,
    val lastMessage: String = "",
    val lastMessageSenderId: String = "",
    val lastMessageSenderName: String = "",
    val unreadCount: Map<String, Long> = emptyMap(),
    val disappearingSeconds: Long = 0L,
    // Batch C: admin permissions + invite/join approval
    val onlyAdminsMessage: Boolean = false,
    val onlyAdminsEditInfo: Boolean = false,
    val inviteCode: String = "",
    val joinApprovalRequired: Boolean = false,
    val pendingMembers: List<String> = emptyList(),
    // E2EE key generation; bumped on member removal (key rotation)
    val keyVersion: Long = 0L,
    @ServerTimestamp val lastMessageTime: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@IgnoreExtraProperties
data class GroupMessage(
    @DocumentId val id: String = "",
    val messageId: String = "",
    val groupId: String = "",
    val senderId: String = "",
    val senderName: String = "",
    val senderProfileImage: String = "",
    val text: String = "",
    val messageType: String = "text", // "text" | "image" | "video" | "audio" | "document"
    val imageUrl: String = "",
    val thumbnailUrl: String = "",
    val fileId: String = "",
    val fileName: String = "",
    val fileSize: Long = 0L,
    val mimeType: String = "",
    val duration: Long = 0L,
    val fileUrl: String = "",
    val streamUrl: String = "",
    val downloadUrl: String = "",
    @ServerTimestamp val timestamp: Timestamp? = null,
    val seen: Boolean = false,
    val delivered: Boolean = false,
    val replyToMessageId: String = "",
    val replyToText: String = "",
    val replyToSenderName: String = "",
    val encrypted: Boolean = false,
    val encText: String = "",
    val encIv: String = "",
    val reactions: Map<String, String> = emptyMap(),
    val edited: Boolean = false,
    val deleted: Boolean = false,
    val viewOnce: Boolean = false,
    val viewedBy: List<String> = emptyList(),
    val expiresAt: Timestamp? = null,
    // Batch C poll (messageType == "poll")
    val pollQuestion: String = "",
    val pollOptions: List<String> = emptyList(),
    val pollVotes: Map<String, Long> = emptyMap(),
    val seenBy: List<String> = emptyList()
)
