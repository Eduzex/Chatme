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
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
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

    /**
     * True if [otherUid] was removed by the owner of a user doc carrying
     * this `friendRequestCooldowns` map within the last 24 hours.
     */
    private fun removalCooldownActive(rawCooldowns: Any?, otherUid: String): Boolean {
        val at = ((rawCooldowns as? Map<*, *>)?.get(otherUid)
            as? com.google.firebase.Timestamp)?.toDate()?.time ?: return false
        return System.currentTimeMillis() - at < 24 * 60 * 60_000L
    }

    /** Fresh server profile field, falling back to the passed-in object. */
    private fun freshField(
        doc: com.google.firebase.firestore.DocumentSnapshot,
        field: String,
        fallback: String
    ): String = doc.getString(field)?.takeIf { it.isNotBlank() } ?: fallback

    suspend fun sendFriendRequest(sender: User, receiver: User): Result<Unit> {
        return try {
            val uid = requireUserId()
            // The passed-in sender must be the signed-in user; written
            // name/handle/avatar come from the server profile below, so a
            // stale/forged User object can never be stamped into docs.
            if (sender.uid.isNotBlank() && sender.uid != uid) {
                return Result.failure(IllegalStateException("Galat user"))
            }
            if (receiver.uid.isBlank()) {
                return Result.failure(IllegalArgumentException("User nahi mila"))
            }
            if (uid == receiver.uid) {
                return Result.failure(
                    IllegalArgumentException("You cannot send a friend request to yourself.")
                )
            }
            val requestId = "${uid}_${receiver.uid}"

            // Pre-checks: a failed check is a failure, never "all clear"
            // (that used to overwrite accepted requests back to pending).
            val alreadyFriend = db.collection("friends")
                .document("${uid}_${receiver.uid}").get().await().exists()
            if (alreadyFriend) {
                return Result.failure(
                    IllegalStateException("You are already friends with @${receiver.userId}.")
                )
            }
            // Blocked by receiver / I blocked receiver.
            val receiverDoc = db.collection("users").document(receiver.uid).get().await()
            if (!receiverDoc.exists()) {
                return Result.failure(IllegalArgumentException("User nahi mila"))
            }
            // Removal cooldown: if the receiver removed me in the last
            // 24h, re-requesting is blocked (remove -> request spam loop).
            if (removalCooldownActive(receiverDoc.get("friendRequestCooldowns"), uid)) {
                return Result.failure(
                    IllegalStateException(
                        "Request abhi nahi bhej sakte, 24 ghante baad dobara try karo"
                    )
                )
            }
            @Suppress("UNCHECKED_CAST")
            val receiverBlocked = (receiverDoc.get("blockedUserIds") as? List<String>)
                ?: emptyList()
            if (uid in receiverBlocked) {
                return Result.failure(IllegalStateException("Request bhejna possible nahi hai"))
            }
            val myDoc = db.collection("users").document(uid).get().await()
            @Suppress("UNCHECKED_CAST")
            val myBlocked = (myDoc.get("blockedUserIds") as? List<String>) ?: emptyList()
            if (receiver.uid in myBlocked) {
                return Result.failure(
                    IllegalStateException("Pehle is user ko unblock karo")
                )
            }

            val existingReq = db.collection("friendRequests")
                .document(requestId).get().await()
            if (existingReq.exists()) {
                when (existingReq.getString("status")) {
                    "pending" -> return Result.failure(
                        IllegalStateException("Friend request has already been sent.")
                    )
                    "accepted" -> return Result.failure(
                        IllegalStateException("You are already friends with @${receiver.userId}.")
                    )
                    "rejected" -> {
                        // Cooldown after rejection so re-send cannot spam.
                        val updated = existingReq.getTimestamp("updatedAt")
                        if (updated != null &&
                            System.currentTimeMillis() - updated.toDate().time < 24 * 60 * 60_000L
                        ) {
                            return Result.failure(
                                IllegalStateException(
                                    "Request reject hui thi, 24 ghante baad dobara try karo"
                                )
                            )
                        }
                    }
                }
            }

            // Reverse pending request -> accept it instead of duplicating.
            val reverseReq = db.collection("friendRequests")
                .document("${receiver.uid}_$uid").get().await()
            if (reverseReq.exists() && reverseReq.getString("status") == "pending") {
                val reverse = runCatching {
                    reverseReq.toObject(FriendRequest::class.java)
                }.getOrNull()?.let {
                    if (it.requestId.isBlank()) it.copy(requestId = reverseReq.id) else it
                }
                if (reverse != null) return acceptFriendRequest(reverse, sender)
            }

            val requestRef = db.collection("friendRequests").document(requestId)
            val reverseRef = db.collection("friendRequests")
                .document("${receiver.uid}_$uid")
            val friendRef = db.collection("friends")
                .document("${uid}_${receiver.uid}")
            val myRef = db.collection("users").document(uid)
            val receiverRef = db.collection("users").document(receiver.uid)
            var senderNameForPush = sender.fullName
            db.runTransaction { tx ->
                if (tx.get(friendRef).exists()) {
                    throw IllegalStateException(
                        "You are already friends with @${receiver.userId}."
                    )
                }
                val myDocNow = tx.get(myRef)
                val receiverDocNow = tx.get(receiverRef)
                // Receiver must really exist at write time, not just in
                // the (possibly stale/forged) object the caller passed.
                if (!receiverDocNow.exists()) {
                    throw IllegalArgumentException("User nahi mila")
                }
                if (removalCooldownActive(
                        receiverDocNow.get("friendRequestCooldowns"), uid
                    )
                ) {
                    throw IllegalStateException(
                        "Request abhi nahi bhej sakte, 24 ghante baad dobara try karo"
                    )
                }
                @Suppress("UNCHECKED_CAST")
                val myBlockedNow =
                    (myDocNow.get("blockedUserIds") as? List<String>)
                        ?: emptyList()
                if (receiver.uid in myBlockedNow) {
                    throw IllegalStateException("Pehle is user ko unblock karo")
                }
                @Suppress("UNCHECKED_CAST")
                val theirBlockedNow =
                    (receiverDocNow.get("blockedUserIds") as? List<String>)
                        ?: emptyList()
                if (uid in theirBlockedNow) {
                    throw IllegalStateException("Request bhejna possible nahi hai")
                }
                val existingNow = tx.get(requestRef)
                if (existingNow.exists()) {
                    when (existingNow.getString("status")) {
                        "pending" -> throw IllegalStateException(
                            "Friend request has already been sent."
                        )
                        "accepted" -> throw IllegalStateException(
                            "You are already friends with @${receiver.userId}."
                        )
                        "rejected" -> {
                            val updated = existingNow.getTimestamp("updatedAt")
                            if (updated != null &&
                                System.currentTimeMillis() -
                                updated.toDate().time < 24 * 60 * 60_000L
                            ) {
                                throw IllegalStateException(
                                    "Request reject hui thi, 24 ghante baad dobara try karo"
                                )
                            }
                        }
                    }
                }
                val reverseNow = tx.get(reverseRef)
                if (reverseNow.exists() &&
                    reverseNow.getString("status") == "pending"
                ) {
                    throw IllegalStateException(
                        "Is user ki request pehle se aayi hai, use accept karo"
                    )
                }
                // Identity fields from the fresh server profiles, never
                // from the caller-supplied User objects.
                senderNameForPush =
                    freshField(myDocNow, "fullName", sender.fullName)
                tx.set(
                    requestRef,
                    mapOf(
                        "requestId" to requestId,
                        "senderId" to uid,
                        "senderName" to senderNameForPush,
                        "senderUserId" to freshField(myDocNow, "userId", sender.userId),
                        "senderProfileImage" to freshField(
                            myDocNow, "profileImage", sender.profileImage
                        ),
                        "receiverId" to receiver.uid,
                        "receiverName" to freshField(
                            receiverDocNow, "fullName", receiver.fullName
                        ),
                        "receiverUserId" to freshField(
                            receiverDocNow, "userId", receiver.userId
                        ),
                        "receiverProfileImage" to freshField(
                            receiverDocNow, "profileImage", receiver.profileImage
                        ),
                        "status" to "pending",
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                null
            }.await()

            try {
                com.example.data.util.ChatMeCloudClient.sendPushNotification(
                    targetUserId = receiver.uid,
                    title = "New Friend Request",
                    body = "$senderNameForPush sent you a friend request.",
                    data = mapOf(
                        "type" to "friend_request",
                        "senderId" to uid,
                        "requestId" to requestId,
                        "channelId" to com.example.data.util.ChatMeMessagingService.CHANNEL_FRIENDS
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Ignore notification failure
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "friendRequests")
            Result.failure(e)
        }
    }

    fun observeIncomingRequests(uid: String): Flow<List<FriendRequest>> = flow {
        var last: List<FriendRequest> = emptyList()
        var retryDelayMs = 3_000L
        while (true) {
            try {
                emitAll(
                    db.collection("friendRequests")
                        .whereEqualTo("receiverId", uid)
                        .snapshots()
                        .map { snapshot ->
                            val list = snapshot.documents.mapNotNull { doc ->
                                runCatching { doc.toObject(FriendRequest::class.java) }
                                    .getOrNull()?.let {
                                        if (it.requestId.isBlank()) {
                                            it.copy(requestId = doc.id)
                                        } else it
                                    }
                            }.filter { it.status == "pending" }
                                .distinctBy { it.requestId }
                                .sortedByDescending { it.createdAt }
                            last = list
                            list
                        }
                )
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.LIST, "friendRequests")
                emit(last)
                delay(retryDelayMs)
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(60_000L)
            }
        }
    }

    fun observeOutgoingRequests(uid: String): Flow<List<FriendRequest>> = flow {
        var last: List<FriendRequest> = emptyList()
        var retryDelayMs = 3_000L
        while (true) {
            try {
                emitAll(
                    db.collection("friendRequests")
                        .whereEqualTo("senderId", uid)
                        .snapshots()
                        .map { snapshot ->
                            // Pending only: accepted/rejected must not linger
                            // in the sent list forever.
                            val list = snapshot.documents.mapNotNull { doc ->
                                runCatching { doc.toObject(FriendRequest::class.java) }
                                    .getOrNull()?.let {
                                        if (it.requestId.isBlank()) {
                                            it.copy(requestId = doc.id)
                                        } else it
                                    }
                            }.filter { it.status == "pending" }
                                .distinctBy { it.requestId }
                                .sortedByDescending { it.createdAt }
                            last = list
                            list
                        }
                )
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.LIST, "friendRequests")
                emit(last)
                delay(retryDelayMs)
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(60_000L)
            }
        }
    }

    /** Withdraw my own pending sent request. */
    suspend fun cancelFriendRequest(requestId: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (requestId.isBlank()) {
                return Result.failure(IllegalArgumentException("Request nahi mili"))
            }
            val ref = db.collection("friendRequests").document(requestId)
            db.runTransaction { tx ->
                val doc = tx.get(ref)
                if (!doc.exists()) throw IllegalStateException("Request nahi mili")
                if (doc.getString("senderId") != uid) {
                    throw IllegalStateException("Sirf apni bheji request cancel ho sakti hai")
                }
                if (doc.getString("status") != "pending") {
                    throw IllegalStateException("Ye request ab pending nahi hai")
                }
                tx.delete(ref)
                null
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun acceptFriendRequest(request: FriendRequest, currentUser: User): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (currentUser.uid.isNotBlank() && currentUser.uid != uid) {
                return Result.failure(IllegalStateException("Galat user"))
            }
            val requestId = request.requestId.ifBlank {
                "${request.senderId}_$uid"
            }
            if (request.senderId.isBlank() || request.senderId == uid) {
                return Result.failure(
                    IllegalStateException("You cannot accept your own request.")
                )
            }
            val requestRef = db.collection("friendRequests").document(requestId)
            var serverSenderId = request.senderId
            var myNameForPush = currentUser.fullName

            // Transaction: re-check status/receiver on the server copy, and
            // never overwrite an existing chat's metadata.
            db.runTransaction { tx ->
                val doc = tx.get(requestRef)
                if (!doc.exists()) throw IllegalStateException("Request nahi mili")
                if (doc.getString("receiverId") != uid) {
                    throw IllegalStateException(
                        "You can only accept requests sent directly to you."
                    )
                }
                if (doc.getString("status") != "pending") {
                    throw IllegalStateException("Ye request ab pending nahi hai")
                }
                val senderId = doc.getString("senderId").orEmpty()
                if (senderId.isBlank() || senderId == uid) {
                    throw IllegalStateException("Galat request")
                }
                serverSenderId = senderId
                // Block check on server copies: a blocked pair can
                // never become friends via a stale request object.
                val myDocNow = tx.get(db.collection("users").document(uid))
                val senderDocNow =
                    tx.get(db.collection("users").document(senderId))
                if (!senderDocNow.exists()) {
                    throw IllegalStateException("User nahi mila")
                }
                @Suppress("UNCHECKED_CAST")
                val myBlocked =
                    (myDocNow.get("blockedUserIds") as? List<String>)
                        ?: emptyList()
                if (senderId in myBlocked) {
                    throw IllegalStateException(
                        "Tumne is user ko block kiya hai. Pehle unblock karo."
                    )
                }
                @Suppress("UNCHECKED_CAST")
                val theirBlocked =
                    (senderDocNow.get("blockedUserIds") as? List<String>)
                        ?: emptyList()
                if (uid in theirBlocked) {
                    throw IllegalStateException("Request accept possible nahi hai")
                }
                // Fresh profile fields for both sides; the request-time
                // snapshot must not clobber newer name/handle/avatar.
                val myName = freshField(myDocNow, "fullName", currentUser.fullName)
                val myHandle = freshField(myDocNow, "userId", currentUser.userId)
                val myAvatar =
                    freshField(myDocNow, "profileImage", currentUser.profileImage)
                myNameForPush = myName
                val senderName = freshField(
                    senderDocNow, "fullName",
                    doc.getString("senderName") ?: request.senderName
                )
                val senderHandle = freshField(
                    senderDocNow, "userId",
                    doc.getString("senderUserId") ?: request.senderUserId
                )
                val senderAvatar = freshField(
                    senderDocNow, "profileImage",
                    doc.getString("senderProfileImage")
                        ?: request.senderProfileImage
                )
                // Legacy both-directions pending: clear my outgoing
                // request to them so they don't keep an incoming request
                // from someone who is now their friend. A rejected
                // reverse doc is kept (its cooldown still applies if
                // the friendship is later removed).
                val reverseRef = db.collection("friendRequests")
                    .document("${uid}_$senderId")
                val reverseDoc = tx.get(reverseRef)
                // Chat id/participants derived from the SERVER sender,
                // never from the passed-in (possibly stale) object.
                val sortedParticipants = listOf(uid, senderId).sorted()
                val chatId = "${sortedParticipants[0]}_${sortedParticipants[1]}"
                val chatRef = db.collection("chats").document(chatId)
                val chatDoc = tx.get(chatRef)

                tx.update(
                    requestRef,
                    mapOf(
                        "status" to "accepted",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                if (reverseDoc.exists() &&
                    reverseDoc.getString("status") == "pending"
                ) {
                    tx.delete(reverseRef)
                }
                tx.set(
                    db.collection("friends").document("${uid}_$senderId"),
                    mapOf(
                        "uid" to uid,
                        "friendUid" to senderId,
                        "friendName" to senderName,
                        "friendUserId" to senderHandle,
                        "friendProfileImage" to senderAvatar,
                        "createdAt" to FieldValue.serverTimestamp()
                    ),
                    SetOptions.merge()
                )
                tx.set(
                    db.collection("friends").document("${senderId}_$uid"),
                    mapOf(
                        "uid" to senderId,
                        "friendUid" to uid,
                        "friendName" to myName,
                        "friendUserId" to myHandle,
                        "friendProfileImage" to myAvatar,
                        "createdAt" to FieldValue.serverTimestamp()
                    ),
                    SetOptions.merge()
                )
                val participantDetails = mapOf(
                    uid to mapOf(
                        "name" to myName,
                        "userId" to myHandle,
                        "profileImage" to myAvatar
                    ),
                    senderId to mapOf(
                        "name" to senderName,
                        "userId" to senderHandle,
                        "profileImage" to senderAvatar
                    )
                )
                if (!chatDoc.exists()) {
                    tx.set(
                        chatRef,
                        mapOf(
                            "chatId" to chatId,
                            "participants" to sortedParticipants,
                            "chatType" to "direct",
                            "participantDetails" to participantDetails,
                            "lastMessage" to "You are now connected as friends! Say hello 👋",
                            "lastMessageSenderId" to "",
                            "lastMessageTime" to FieldValue.serverTimestamp(),
                            "unreadCount" to mapOf(uid to 0L, senderId to 0L),
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                } else {
                    // Existing chat: refresh names only, keep history metadata.
                    tx.set(
                        chatRef,
                        mapOf(
                            "participants" to sortedParticipants,
                            "participantDetails" to participantDetails,
                            "updatedAt" to FieldValue.serverTimestamp()
                        ),
                        SetOptions.merge()
                    )
                }
                null
            }.await()

            try {
                com.example.data.util.ChatMeCloudClient.sendPushNotification(
                    targetUserId = serverSenderId,
                    title = "Friend Request Accepted",
                    body = "$myNameForPush accepted your friend request!",
                    data = mapOf(
                        "type" to "friend_request_accepted",
                        "senderId" to uid,
                        "channelId" to com.example.data.util.ChatMeMessagingService.CHANNEL_FRIENDS
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Ignore notification failure
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "friendRequests")
            Result.failure(e)
        }
    }

    suspend fun rejectFriendRequest(requestId: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (requestId.isBlank()) {
                return Result.failure(IllegalArgumentException("Request nahi mili"))
            }
            val ref = db.collection("friendRequests").document(requestId)
            db.runTransaction { tx ->
                val doc = tx.get(ref)
                if (!doc.exists()) throw IllegalStateException("Request nahi mili")
                if (doc.getString("receiverId") != uid) {
                    throw IllegalStateException("Only receiver can reject this request")
                }
                if (doc.getString("status") != "pending") {
                    throw IllegalStateException("Ye request ab pending nahi hai")
                }
                tx.update(
                    ref,
                    mapOf(
                        "status" to "rejected",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                null
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, "friendRequests/$requestId")
            Result.failure(e)
        }
    }

    fun observeFriends(uid: String): Flow<List<Friend>> = flow {
        var last: List<Friend> = emptyList()
        var retryDelayMs = 3_000L
        while (true) {
            try {
                emitAll(
                    db.collection("friends")
                        .whereEqualTo("uid", uid)
                        .snapshots()
                        .map { snapshot ->
                            val list = snapshot.documents.mapNotNull { doc ->
                                runCatching { doc.toObject(Friend::class.java) }
                                    .getOrNull()?.let { friend ->
                                        val fid = friend.friendUid.ifBlank {
                                            doc.id.removePrefix("${uid}_")
                                        }
                                        if (fid.isBlank() || fid == doc.id && friend.friendUid.isBlank()) {
                                            null
                                        } else if (friend.friendUid.isBlank()) {
                                            friend.copy(friendUid = fid)
                                        } else friend
                                    }
                            }.distinctBy { it.friendUid }
                            last = list
                            list
                        }
                )
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.LIST, "friends")
                emit(last)
                delay(retryDelayMs)
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(60_000L)
            }
        }
    }

    suspend fun removeFriend(uid: String, friendUid: String): Result<Unit> {
        return try {
            val me = requireUserId()
            if (uid != me || friendUid.isBlank()) {
                return Result.failure(IllegalStateException("Galat user"))
            }
            val myRef = db.collection("users").document(uid)
            val outgoingRef = db.collection("friendRequests")
                .document("${uid}_$friendUid")
            val incomingRef = db.collection("friendRequests")
                .document("${friendUid}_$uid")
            db.runTransaction { tx ->
                val myDoc = tx.get(myRef)
                val outgoing = tx.get(outgoingRef)
                val incoming = tx.get(incomingRef)
                tx.delete(db.collection("friends").document("${uid}_$friendUid"))
                tx.delete(db.collection("friends").document("${friendUid}_$uid"))
                // Accepted/pending request docs go (a fresh request must
                // be able to start clean), but a REJECTED doc is kept:
                // deleting it would erase its 24h re-request cooldown.
                if (outgoing.exists() &&
                    outgoing.getString("status") != "rejected"
                ) {
                    tx.delete(outgoingRef)
                }
                if (incoming.exists() &&
                    incoming.getString("status") != "rejected"
                ) {
                    tx.delete(incomingRef)
                }
                // Stamp a 24h cooldown on my profile so the removed user
                // cannot re-request immediately (remove -> request spam
                // loop); sendFriendRequest checks it. Expired entries
                // are pruned so the map cannot grow without bound.
                if (myDoc.exists()) {
                    val now = System.currentTimeMillis()
                    val kept = ((myDoc.get("friendRequestCooldowns")
                        as? Map<*, *>) ?: emptyMap<Any, Any>())
                        .entries.mapNotNull { (k, v) ->
                            val key = k as? String ?: return@mapNotNull null
                            val at = (v as? com.google.firebase.Timestamp)
                                ?: return@mapNotNull null
                            if (key == friendUid ||
                                now - at.toDate().time >= 24 * 60 * 60_000L
                            ) {
                                null
                            } else {
                                key to at
                            }
                        }
                        .sortedByDescending { it.second.toDate().time }
                        .take(499)
                        .toMap()
                    tx.update(
                        myRef,
                        "friendRequestCooldowns",
                        kept + (friendUid to FieldValue.serverTimestamp())
                    )
                }
                null
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, "friends")
            Result.failure(e)
        }
    }

    suspend fun syncFriendProfile(uid: String, newName: String, newAvatar: String) {
        try {
            // Only ever sync my own profile into friends' docs.
            if (uid.isBlank() || auth.currentUser?.uid != uid) {
                android.util.Log.w(
                    "FriendRepo", "syncFriendProfile skipped: uid is not signed in"
                )
                return
            }
            // Caps match firestore.rules so one oversized value cannot
            // poison every batch.
            val name = newName.take(200)
            val avatar = newAvatar.take(8192)
            // Paginated (bounded pages, cursor) instead of one unbounded
            // query; a failed page is logged and the rest still sync.
            var lastDoc: com.google.firebase.firestore.DocumentSnapshot? = null
            var failures = 0
            while (true) {
                var query = db.collection("friends")
                    .whereEqualTo("friendUid", uid)
                    .limit(450)
                lastDoc?.let { query = query.startAfter(it) }
                val page = query.get().await()
                if (page.isEmpty) break
                lastDoc = page.documents.last()
                try {
                    val batch = db.batch()
                    for (doc in page.documents) {
                        batch.update(
                            doc.reference,
                            mapOf(
                                "friendName" to name,
                                "friendProfileImage" to avatar
                            )
                        )
                    }
                    batch.commit().await()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failures++
                    android.util.Log.w(
                        "FriendRepo",
                        "syncFriendProfile page failed: ${e.message}"
                    )
                }
                if (page.size() < 450) break
            }
            if (failures > 0) {
                android.util.Log.w(
                    "FriendRepo", "syncFriendProfile: $failures page(s) failed"
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("FriendRepo", "syncFriendProfile skipped: ${e.message}")
        }
    }
}
