package com.example.data.repository

import android.content.Context
import com.example.R
import com.example.data.model.Friend
import com.example.data.model.FriendRequest
import com.example.data.model.User
import com.example.data.util.OperationType
import com.example.data.util.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class FriendRepository(private val db: FirebaseFirestore) {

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

    suspend fun sendFriendRequest(sender: User, receiver: User): Result<Unit> {
        val uid = requireUserId()
        if (uid == receiver.uid) {
            return Result.failure(IllegalArgumentException("You cannot send a friend request to yourself."))
        }

        val requestId = "${uid}_${receiver.uid}"
        val path = "friendRequests/$requestId"
        return try {
            // Check if already friends
            val isAlreadyFriend = runCatching {
                val friendshipCheck = db.collection("friends").document("${uid}_${receiver.uid}").get().await()
                friendshipCheck.exists()
            }.getOrDefault(false)

            if (isAlreadyFriend) {
                return Result.failure(IllegalStateException("You are already friends with @${receiver.userId}."))
            }

            // Check if existing pending request exists
            val isAlreadySent = runCatching {
                val existingReq = db.collection("friendRequests").document(requestId).get().await()
                existingReq.exists() && existingReq.getString("status") == "pending"
            }.getOrDefault(false)

            if (isAlreadySent) {
                return Result.failure(IllegalStateException("Friend request has already been sent."))
            }

            // Check if reverse request exists (receiver already sent request to us)
            val reversePendingRequest = runCatching {
                val reverseRequestId = "${receiver.uid}_${uid}"
                val reverseReq = db.collection("friendRequests").document(reverseRequestId).get().await()
                if (reverseReq.exists() && reverseReq.getString("status") == "pending") {
                    reverseReq.toObject(FriendRequest::class.java)
                } else null
            }.getOrNull()

            if (reversePendingRequest != null) {
                return acceptFriendRequest(reversePendingRequest, sender)
            }

            val payload = mapOf(
                "requestId" to requestId,
                "senderId" to uid,
                "senderName" to sender.fullName,
                "senderUserId" to sender.userId,
                "senderProfileImage" to sender.profileImage,
                "receiverId" to receiver.uid,
                "receiverName" to receiver.fullName,
                "receiverUserId" to receiver.userId,
                "receiverProfileImage" to receiver.profileImage,
                "status" to "pending",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            android.util.Log.d("FriendRepo", "Sending friend request: $requestId")
            db.collection("friendRequests").document(requestId).set(payload).await()
            android.util.Log.d("FriendRepo", "Friend request document set successfully")

            // Trigger push notification to receiver
            try {
                com.example.data.util.ChatMeCloudClient.sendPushNotification(
                    targetUserId = receiver.uid,
                    title = "New Friend Request",
                    body = "${sender.fullName} sent you a friend request.",
                    data = mapOf(
                        "type" to "friend_request",
                        "senderId" to sender.uid,
                        "requestId" to requestId,
                        "channelId" to com.example.data.util.ChatMeMessagingService.CHANNEL_FRIENDS
                    )
                )
            } catch (e: Exception) {
                // Ignore notification failure
            }

            Result.success(Unit)
        } catch (e: Exception) {
            android.util.Log.e("FriendRepo", "Critical error in sendFriendRequest", e)
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    fun observeIncomingRequests(uid: String): Flow<List<FriendRequest>> = flow {
        val path = "friendRequests"
        emitAll(
            db.collection("friendRequests")
                .whereEqualTo("receiverId", uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.documents.mapNotNull { doc -> runCatching { doc.toObject(FriendRequest::class.java) }.getOrNull() }.filter { it.status == "pending" }
                }
                .catch { error ->
                    if (error is Exception) handleFirestoreError(error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    fun observeOutgoingRequests(uid: String): Flow<List<FriendRequest>> = flow {
        val path = "friendRequests"
        emitAll(
            db.collection("friendRequests")
                .whereEqualTo("senderId", uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.documents.mapNotNull { doc -> runCatching { doc.toObject(FriendRequest::class.java) }.getOrNull() }
                }
                .catch { error ->
                    if (error is Exception) handleFirestoreError(error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    suspend fun acceptFriendRequest(request: FriendRequest, currentUser: User): Result<Unit> {
        val uid = requireUserId()
        if (request.receiverId != uid) {
            return Result.failure(IllegalStateException("You can only accept requests sent directly to you."))
        }
        if (request.senderId == uid) {
            return Result.failure(IllegalStateException("You cannot accept your own request."))
        }
        if (request.status == "accepted") {
            return Result.failure(IllegalStateException("This request is already accepted."))
        }

        val requestPath = "friendRequests/${request.requestId}"
        return try {
            val batch = db.batch()

            // 1. Update friend request status to "accepted"
            val requestRef = db.collection("friendRequests").document(request.requestId)
            batch.update(
                requestRef,
                mapOf(
                    "status" to "accepted",
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )

            // 2. Mutual friendship record for receiver (current user)
            val myFriendDoc = "${uid}_${request.senderId}"
            val myFriendRef = db.collection("friends").document(myFriendDoc)
            val myFriendPayload = mapOf(
                "uid" to uid,
                "friendUid" to request.senderId,
                "friendName" to request.senderName,
                "friendUserId" to request.senderUserId,
                "friendProfileImage" to request.senderProfileImage,
                "createdAt" to FieldValue.serverTimestamp()
            )
            batch.set(myFriendRef, myFriendPayload)

            // 3. Mutual friendship record for sender
            val theirFriendDoc = "${request.senderId}_${uid}"
            val theirFriendRef = db.collection("friends").document(theirFriendDoc)
            val theirFriendPayload = mapOf(
                "uid" to request.senderId,
                "friendUid" to uid,
                "friendName" to currentUser.fullName,
                "friendUserId" to currentUser.userId,
                "friendProfileImage" to currentUser.profileImage,
                "createdAt" to FieldValue.serverTimestamp()
            )
            batch.set(theirFriendRef, theirFriendPayload)

            // 4. Initialize private 1-on-1 chat
            val sortedParticipants = listOf(uid, request.senderId).sorted()
            val chatId = "${sortedParticipants[0]}_${sortedParticipants[1]}"
            val chatRef = db.collection("chats").document(chatId)

            val chatPayload = mapOf(
                "chatId" to chatId,
                "participants" to sortedParticipants,
                "chatType" to "direct",
                "participantDetails" to mapOf(
                    uid to mapOf(
                        "name" to currentUser.fullName,
                        "userId" to currentUser.userId,
                        "profileImage" to currentUser.profileImage
                    ),
                    request.senderId to mapOf(
                        "name" to request.senderName,
                        "userId" to request.senderUserId,
                        "profileImage" to request.senderProfileImage
                    )
                ),
                "lastMessage" to "You are now connected as friends! Say hello 👋",
                "lastMessageSenderId" to "",
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "unreadCount" to mapOf(uid to 0L, request.senderId to 0L),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            batch.set(chatRef, chatPayload)

            // Commit atomic batch
            batch.commit().await()

            // Trigger notification to request sender
            try {
                com.example.data.util.ChatMeCloudClient.sendPushNotification(
                    targetUserId = request.senderId,
                    title = "Friend Request Accepted",
                    body = "${currentUser.fullName} accepted your friend request!",
                    data = mapOf(
                        "type" to "friend_request_accepted",
                        "senderId" to currentUser.uid,
                        "channelId" to com.example.data.util.ChatMeMessagingService.CHANNEL_FRIENDS
                    )
                )
            } catch (e: Exception) {
                // Ignore notification failure
            }

            Result.success(Unit)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, requestPath)
            Result.failure(e)
        }
    }

    suspend fun rejectFriendRequest(requestId: String): Result<Unit> {
        val uid = requireUserId()
        val path = "friendRequests/$requestId"
        return try {
            val doc = db.collection("friendRequests").document(requestId).get().await()
            val receiverId = doc.getString("receiverId")
            if (receiverId != uid) {
                return Result.failure(IllegalStateException("Only receiver can reject this request"))
            }

            db.collection("friendRequests").document(requestId).update(
                mapOf(
                    "status" to "rejected",
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    fun observeFriends(uid: String): Flow<List<Friend>> = flow {
        val path = "friends"
        emitAll(
            db.collection("friends")
                .whereEqualTo("uid", uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.documents.mapNotNull { doc -> runCatching { doc.toObject(Friend::class.java) }.getOrNull() }
                }
                .catch { error ->
                    if (error is Exception) handleFirestoreError(error, OperationType.LIST, path)
                    throw error
                }
        )
    }

    suspend fun removeFriend(uid: String, friendUid: String): Result<Unit> {
        val myFriendDoc = "${uid}_${friendUid}"
        val theirFriendDoc = "${friendUid}_${uid}"
        return try {
            val batch = db.batch()
            batch.delete(db.collection("friends").document(myFriendDoc))
            batch.delete(db.collection("friends").document(theirFriendDoc))
            batch.commit().await()
            Result.success(Unit)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, "friends/$myFriendDoc")
            Result.failure(e)
        }
    }

    suspend fun syncFriendProfile(uid: String, newName: String, newAvatar: String) {
        try {
            val docs = db.collection("friends")
                .whereEqualTo("friendUid", uid)
                .get()
                .await()
            if (!docs.isEmpty) {
                val batch = db.batch()
                for (doc in docs.documents) {
                    batch.update(
                        doc.reference,
                        mapOf(
                            "friendName" to newName,
                            "friendProfileImage" to newAvatar
                        )
                    )
                }
                batch.commit().await()
            }
        } catch (e: Exception) {
            android.util.Log.w("FriendRepo", "syncFriendProfile skipped: ${e.message}")
        }
    }
}
