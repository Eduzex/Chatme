package com.example.data.model

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@IgnoreExtraProperties
data class Username(
    @DocumentId val id: String = "",
    val userId: String = "",
    val uid: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@IgnoreExtraProperties
data class FriendRequest(
    @DocumentId val id: String = "",
    val requestId: String = "",
    val senderId: String = "",
    val senderName: String = "",
    val senderUserId: String = "",
    val senderProfileImage: String = "",
    val receiverId: String = "",
    val receiverName: String = "",
    val receiverUserId: String = "",
    val receiverProfileImage: String = "",
    val status: String = "pending", // "pending", "accepted", "rejected"
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@IgnoreExtraProperties
data class Friend(
    @DocumentId val id: String = "",
    val uid: String = "",
    val friendUid: String = "",
    val friendName: String = "",
    val friendUserId: String = "",
    val friendProfileImage: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)
