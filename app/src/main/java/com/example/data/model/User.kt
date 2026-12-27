package com.example.data.model

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@IgnoreExtraProperties
data class User(
    @DocumentId val id: String = "",
    val uid: String = "",
    val fullName: String = "",
    val email: String = "",
    val userId: String = "", // Unique username e.g. "dhiraj247"
    val profileImage: String = "",
    val bio: String = "",
    val isOnline: Boolean = false,
    @ServerTimestamp val lastSeen: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
    val pinnedChatIds: List<String> = emptyList(),
    // Per-user archive (personal, never on the shared chat doc)
    val archivedChatIds: List<String> = emptyList(),
    val blockedUserIds: List<String> = emptyList(),
    val fcmToken: String = "",
    val publicKey: String = "",
    // Batch C privacy + backup pointer (fileId only, never a link)
    val hideLastSeen: Boolean = false,
    val hideSeen: Boolean = false,
    val backupFileId: String = "",
    // Last presence heartbeat; UI should treat isOnline as stale when
    // this is old (killed app never writes offline).
    @ServerTimestamp val presenceUpdatedAt: Timestamp? = null
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "uid" to uid,
        "fullName" to fullName,
        "email" to email,
        "userId" to userId,
        "profileImage" to profileImage,
        "bio" to bio,
        "isOnline" to isOnline,
        "lastSeen" to lastSeen,
        "createdAt" to createdAt,
        "updatedAt" to updatedAt,
        "pinnedChatIds" to pinnedChatIds,
        "archivedChatIds" to archivedChatIds,
        "blockedUserIds" to blockedUserIds,
        "fcmToken" to fcmToken,
        "publicKey" to publicKey,
        "hideLastSeen" to hideLastSeen,
        "hideSeen" to hideSeen,
        "backupFileId" to backupFileId
    ).filterValues { it != null }
}

/** Block relationship between me and another user, from stored block lists. */
enum class BlockState { NONE, I_BLOCKED_THEM, THEY_BLOCKED_ME, BOTH }
