package com.example.data.model

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.Exclude
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@IgnoreExtraProperties
data class Chat(
    @DocumentId val id: String = "",
    val chatId: String = "",
    val participants: List<String> = emptyList(),
    val participantDetails: Map<String, Map<String, String>> = emptyMap(),
    val lastMessage: String = "",
    val lastMessageSenderId: String = "",
    @ServerTimestamp val lastMessageTime: Timestamp? = null,
    val unreadCount: Map<String, Long> = emptyMap(),
    val disappearingSeconds: Long = 0L,
    // Batch B
    val vanishMode: Boolean = false,
    val streakCount: Long = 0L,
    val streakLastDate: String = "",
    val streakDays: Map<String, List<String>> = emptyMap(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
    // Transient (never stored on the shared doc): set by the repository
    // when this device has the chat locked, so list/search/friends UI
    // cannot leak the preview. Lock state is per-user/per-device.
    @Exclude val previewLocked: Boolean = false,
    // Transient: partner published a different E2EE public key than the
    // one previously seen on this device (reinstall/new phone/MITM).
    @Exclude val partnerKeyChanged: Boolean = false,
    // Direct-chat typing: uid -> epoch millis of last typing heartbeat.
    val typing: Map<String, Long> = emptyMap()
) {
    /** Preview safe to show in lists/search for the given lock state. */
    fun maskedLastMessage(locked: Boolean): String =
        if (locked && lastMessage.isNotBlank()) LOCKED_PREVIEW else lastMessage

    fun withMaskedPreview(locked: Boolean): Chat =
        if (locked) copy(lastMessage = maskedLastMessage(true), previewLocked = true)
        else this

    companion object { const val LOCKED_PREVIEW = "🔒 Locked chat" }
}

/**
 * Honest send outcome. [Queued] means the write is in Firestore's local
 * persistent queue (safe to clear the composer; it will sync when online)
 * but the server has NOT acknowledged it yet — UI must not claim "sent".
 * [AlreadyAccepted] means a retry with the same clientMessageId found the
 * message already present (queued or sent) and wrote nothing again.
 */
enum class SendOutcome { Sent, Queued, AlreadyAccepted }

@IgnoreExtraProperties
data class Message(
    @DocumentId val id: String = "",
    val messageId: String = "",
    val chatId: String = "",
    val senderId: String = "",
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
    // Batch A: E2EE + message actions (backward compatible defaults)
    val encrypted: Boolean = false,
    val encText: String = "",
    val encIv: String = "",
    val reactions: Map<String, String> = emptyMap(),
    val edited: Boolean = false,
    val deleted: Boolean = false,
    val viewOnce: Boolean = false,
    val viewedBy: List<String> = emptyList(),
    val expiresAt: Timestamp? = null,
    // Batch B: vanish-mode message / system notice (screenshot alert etc.)
    val vanish: Boolean = false,
    val system: Boolean = false,
    // v1.6: client-generated idempotency id (also the Firestore doc id),
    // forwarded marker, and transient delivery/decrypt state.
    val clientMessageId: String = "",
    val forwarded: Boolean = false,
    @Exclude val pending: Boolean = false,
    @Exclude val decryptFailed: Boolean = false,
    @Exclude val partnerKeyChanged: Boolean = false
) {
    /** True when this message travelled as plaintext (no partner key yet). */
    @get:Exclude val isPlaintext: Boolean get() = !encrypted && !deleted && !system
}

@IgnoreExtraProperties
data class Status(
    @DocumentId val id: String = "",
    val statusId: String = "",
    val uid: String = "",
    val userName: String = "",
    val userAvatar: String = "",
    val text: String = "",
    val imageUrl: String = "",
    val bgColor: Long = 0xFFF2B705L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    val expiresAt: Timestamp? = null,
    val seenBy: List<String> = emptyList()
)
