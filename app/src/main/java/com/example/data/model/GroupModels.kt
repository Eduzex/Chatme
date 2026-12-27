package com.example.data.model

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.Exclude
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
    // Members an admin removed: uid -> removal record. A uid present
    // here cannot rejoin by invite code (or sit in pendingMembers)
    // until an admin adds them back, which clears the record.
    // Voluntary leavers are never recorded. Absent on old groups.
    val removedMembers: Map<String, RemovedMember> = emptyMap(),
    // uid -> epoch millis they (last) became a member; used to pick
    // the longest-standing member as successor when the last admin
    // leaves. Absent on old groups / for pre-existing members, who
    // count as older than any recorded join.
    val memberJoinedAt: Map<String, Long> = emptyMap(),
    // E2EE key generation; bumped on member removal (key rotation)
    val keyVersion: Long = 0L,
    @ServerTimestamp val lastMessageTime: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
    // Set while the group is being deleted; sends must refuse.
    val deleting: Boolean = false,
    // Group typing: uid -> epoch millis of last typing heartbeat.
    val typing: Map<String, Long> = emptyMap(),
    // Transient per-device lock masking, same contract as Chat.
    @Exclude val previewLocked: Boolean = false
) {
    fun maskedLastMessage(locked: Boolean): String =
        if (locked && lastMessage.isNotBlank()) "🔒 Locked chat" else lastMessage

    fun withMaskedPreview(locked: Boolean): Group =
        if (locked) copy(lastMessage = maskedLastMessage(true), previewLocked = true)
        else this
}

/** One entry of [Group.removedMembers]. */
@IgnoreExtraProperties
data class RemovedMember(
    // Epoch millis of the removal (client clock, like typing/claims).
    val removedAt: Long = 0L,
    // Uid of the admin who removed them.
    val removedBy: String = ""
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
    val seenBy: List<String> = emptyList(),
    // v1.6: which group-key generation encrypted this message (0 = legacy
    // pre-versioning), client idempotency id, forwarded marker, and
    // transient delivery/decrypt state.
    val keyVersion: Long = 0L,
    val clientMessageId: String = "",
    val forwarded: Boolean = false,
    @Exclude val pending: Boolean = false,
    @Exclude val decryptFailed: Boolean = false
) {
    @get:Exclude val isPlaintext: Boolean get() = !encrypted && !deleted
}
