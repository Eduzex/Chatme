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
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.security.SecureRandom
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

    private val auth = Firebase.auth

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in before accessing Firestore.")
    }

    // groupId -> (keyVersion, key)
    private val groupKeyCache =
        mutableMapOf<String, Pair<Long, javax.crypto.spec.SecretKeySpec>>()
    private val keyShareAttemptAt = mutableMapOf<String, Long>()

    private fun membersOf(doc: DocumentSnapshot): List<String> =
        (doc.get("members") as? List<*>)?.mapNotNull { it?.toString() }
            ?.filter { it.isNotBlank() }?.distinct() ?: emptyList()

    private fun adminsOf(doc: DocumentSnapshot): List<String> {
        val admins = (doc.get("adminIds") as? List<*>)
            ?.mapNotNull { it?.toString() }?.filter { it.isNotBlank() }
            ?: emptyList()
        val creator = doc.getString("createdBy").orEmpty()
        return (admins + listOfNotNull(creator.takeIf { it.isNotBlank() })).distinct()
    }

    private fun isAdmin(doc: DocumentSnapshot, uid: String): Boolean =
        uid in adminsOf(doc)

    private suspend fun groupDocOrThrow(groupId: String): DocumentSnapshot {
        val doc = db.collection("groups").document(groupId).get().await()
        if (!doc.exists()) throw IllegalStateException("Group nahi mila")
        return doc
    }

    private fun requireMember(doc: DocumentSnapshot, uid: String) {
        if (uid !in membersOf(doc)) {
            throw IllegalStateException("Tum is group ke member nahi ho")
        }
    }

    private fun requireAdmin(doc: DocumentSnapshot, uid: String) {
        requireMember(doc, uid)
        if (!isAdmin(doc, uid)) {
            throw IllegalStateException("Sirf group admin ye kar sakta hai")
        }
    }

    /**
     * Group E2EE key, versioned via groups/{id}.keyVersion.
     * Creation is claimed in a transaction on the group doc, so two first
     * senders can never mint divergent keys: the loser discards its key and
     * waits for a wrap. Wraps live in groups/{id}/keys/{uid} with their
     * keyVersion; a wrap older than the group version (post-rotation) is
     * never used.
     */
    private suspend fun groupKey(
        groupId: String,
        createIfMissing: Boolean
    ): javax.crypto.spec.SecretKeySpec? {
        val ctx = appContext ?: return null
        val uid = auth.currentUser?.uid ?: return null
        val groupRef = db.collection("groups").document(groupId)
        val keysCol = groupRef.collection("keys")
        return try {
            val groupDoc = groupRef.get().await()
            if (!groupDoc.exists()) return null
            var version = groupDoc.getLong("keyVersion") ?: 0L
            val cached = groupKeyCache[groupId]
            if (cached != null && version > 0 && cached.first == version) {
                return cached.second
            }
            val myDoc = keysCol.document(uid).get().await()
            if (myDoc.exists()) {
                val wrapVersion = myDoc.getLong("keyVersion") ?: 1L
                if (version == 0L) version = wrapVersion // legacy group
                if (wrapVersion < version) {
                    // Rotated (e.g. someone left): a remaining member claims
                    // the pending rotation and mints the new key.
                    return claimPendingRotation(groupId, groupDoc)
                }
                if (cached != null && cached.first == wrapVersion) {
                    return cached.second
                }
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
                groupKeyCache[groupId] = wrapVersion to key
                return key
            }
            if (version > 0L) {
                // Key exists but no wrap for me; if a rotation is pending I
                // may be the member who must mint the new key.
                claimPendingRotation(groupId, groupDoc)?.let { return it }
                return null
            }
            if (!createIfMissing) return null
            // Legacy check: wraps exist but no version field -> never overwrite.
            val existing = keysCol.limit(1).get().await()
            if (!existing.isEmpty) return null
            requireMember(groupDoc, uid)
            // Claim creation atomically on the group doc.
            val claimed = db.runTransaction { tx ->
                val snap = tx.get(groupRef)
                if (!snap.exists()) return@runTransaction false
                if ((snap.getLong("keyVersion") ?: 0L) > 0L) {
                    return@runTransaction false
                }
                tx.update(
                    groupRef,
                    mapOf(
                        "keyVersion" to 1L,
                        "keyCreatedBy" to uid,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                true
            }.await()
            if (!claimed) return null
            val key = com.example.data.util.E2eeManager.newGroupKey()
            groupKeyCache[groupId] = 1L to key
            wrapGroupKeyForMembers(groupId, key, 1L, membersOf(groupDoc))
            key
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Group key unavailable: ${e.message}")
            null
        }
    }

    /**
     * After a member leaves, keyVersion is bumped and keyRotationPending
     * set; the first remaining member to open/send claims it (transaction,
     * stale-claim takeover after 2 min), mints the new key and wraps it for
     * the remaining members. The leaver never learns the new key.
     */
    private suspend fun claimPendingRotation(
        groupId: String,
        knownDoc: DocumentSnapshot
    ): javax.crypto.spec.SecretKeySpec? {
        val uid = auth.currentUser?.uid ?: return null
        if (knownDoc.getBoolean("keyRotationPending") != true) return null
        if (uid !in membersOf(knownDoc)) return null
        val groupRef = db.collection("groups").document(groupId)
        var claimedVersion = 0L
        var members: List<String> = emptyList()
        val claimed = try {
            db.runTransaction { tx ->
                val snap = tx.get(groupRef)
                if (!snap.exists() ||
                    snap.getBoolean("keyRotationPending") != true
                ) {
                    return@runTransaction false
                }
                val claimBy = snap.getString("keyRotationClaimBy").orEmpty()
                val claimedAt = snap.getLong("keyRotationClaimedAt") ?: 0L
                val stale = System.currentTimeMillis() - claimedAt > 120_000L
                if (claimBy.isNotBlank() && claimBy != uid && !stale) {
                    return@runTransaction false
                }
                claimedVersion = snap.getLong("keyVersion") ?: 0L
                if (claimedVersion <= 0L) return@runTransaction false
                members = membersOf(snap)
                if (uid !in members) return@runTransaction false
                tx.update(
                    groupRef,
                    mapOf(
                        "keyRotationClaimBy" to uid,
                        "keyRotationClaimedAt" to System.currentTimeMillis(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                true
            }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        if (!claimed) return null
        val newKey = com.example.data.util.E2eeManager.newGroupKey()
        groupKeyCache[groupId] = claimedVersion to newKey
        wrapGroupKeyForMembers(groupId, newKey, claimedVersion, members)
        try {
            groupRef.update(
                mapOf(
                    "keyRotationPending" to false,
                    "keyRotationClaimBy" to "",
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Rotation flag clear skipped: ${e.message}")
        }
        return newKey
    }

    /**
     * Wrap [key] for members who have no wrap at [version] yet. Never
     * overwrites a wrap of the same/newer version. Returns wraps written.
     */
    private suspend fun wrapGroupKeyForMembers(
        groupId: String,
        key: javax.crypto.spec.SecretKeySpec,
        version: Long,
        memberUids: List<String>
    ): Int {
        val ctx = appContext ?: return 0
        val uid = auth.currentUser?.uid ?: return 0
        val keysCol = db.collection("groups").document(groupId).collection("keys")
        var written = 0
        for (memberUid in memberUids.distinct()) {
            try {
                val existingWrap = keysCol.document(memberUid).get().await()
                if (existingWrap.exists() &&
                    (existingWrap.getLong("keyVersion") ?: 1L) >= version
                ) {
                    continue
                }
                val pub = if (memberUid == uid) {
                    com.example.data.util.E2eeManager.ensureKeyPair(ctx)
                } else {
                    db.collection("users").document(memberUid).get().await()
                        .getString("publicKey").orEmpty()
                }
                val shared = com.example.data.util.E2eeManager.sharedKey(ctx, pub)
                    ?: continue // no public key yet; ensureGroupKeyShared retries
                val wrapped = com.example.data.util.E2eeManager.encrypt(
                    shared, com.example.data.util.E2eeManager.rawKeyB64(key)
                )
                // Transactional create/upgrade: a concurrent wrapper with the
                // same version cannot be overwritten by a divergent key.
                val didWrite = db.runTransaction { tx ->
                    val ref = keysCol.document(memberUid)
                    val snap = tx.get(ref)
                    if (snap.exists() &&
                        (snap.getLong("keyVersion") ?: 1L) >= version
                    ) {
                        return@runTransaction false
                    }
                    tx.set(
                        ref,
                        mapOf(
                            "wrappedKey" to wrapped.cipherB64,
                            "iv" to wrapped.ivB64,
                            "wrappedBy" to uid,
                            "keyVersion" to version,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    true
                }.await()
                if (didWrite) written++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("GroupRepo", "Key wrap skipped: ${e.message}")
            }
        }
        return written
    }

    /**
     * If I hold the group key, wrap it for members missing a current wrap
     * (invite-join / approval / late public key). Throttled per group.
     * Call on group open; also invoked internally on send/observe.
     */
    suspend fun ensureGroupKeyShared(groupId: String, force: Boolean = false) {
        if (groupId.isBlank() || appContext == null) return
        val last = keyShareAttemptAt[groupId] ?: 0L
        if (!force && System.currentTimeMillis() - last < 60_000L) return
        keyShareAttemptAt[groupId] = System.currentTimeMillis()
        try {
            val key = groupKey(groupId, createIfMissing = false) ?: return
            val version = groupKeyCache[groupId]?.first ?: return
            val groupDoc = groupDocOrThrow(groupId)
            wrapGroupKeyForMembers(groupId, key, version, membersOf(groupDoc))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Key share skipped: ${e.message}")
        }
    }

    private suspend fun applyGroupEncryption(
        groupId: String,
        payload: MutableMap<String, Any>,
        text: String
    ): Boolean {
        if (text.isBlank()) return false
        val key = groupKey(groupId, createIfMissing = true)
        if (key == null) {
            // Never silently downgrade to plaintext in a group that has a
            // key (or a creation claim) — fail with a clear, retryable error.
            if (appContext != null) {
                val version = try {
                    db.collection("groups").document(groupId).get().await()
                        .getLong("keyVersion") ?: 0L
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    0L
                }
                if (version > 0L) {
                    throw IllegalStateException(
                        "Group ki encryption key abhi tumhare liye share nahi hui hai. " +
                            "Kisi member ko group kholne do, phir dobara try karo."
                    )
                }
            }
            return false
        }
        ensureGroupKeyShared(groupId)
        val enc = com.example.data.util.E2eeManager.encrypt(key, text)
        payload["text"] = ""
        payload["encrypted"] = true
        payload["encText"] = enc.cipherB64
        payload["encIv"] = enc.ivB64
        payload["keyVersion"] = groupKeyCache[groupId]?.first ?: 1L
        payload["replyToText"] =
            if ((payload["replyToText"] as? String).isNullOrBlank()) "" else "🔒"
        return true
    }

    private fun applyGroupExpiry(doc: DocumentSnapshot, payload: MutableMap<String, Any>) {
        val seconds = doc.getLong("disappearingSeconds") ?: 0L
        if (seconds > 0) {
            payload["expiresAt"] = com.google.firebase.Timestamp(
                java.util.Date(System.currentTimeMillis() + seconds * 1000)
            )
        }
    }

    suspend fun createGroup(
        creator: User,
        groupName: String,
        description: String,
        groupImage: String,
        members: List<User>
    ): Result<String> {
        return try {
            val uid = requireUserId()
            if (groupName.isBlank()) {
                return Result.failure(IllegalArgumentException("Group ka naam rakho"))
            }
            val allMemberUids = (members.map { it.uid } + uid)
                .filter { it.isNotBlank() }.distinct()
            if (allMemberUids.size > 256) {
                return Result.failure(IllegalArgumentException("Group me zyada se zyada 256 log"))
            }
            val groupId = UUID.randomUUID().toString()
            val payload = mapOf(
                "groupId" to groupId,
                "groupName" to groupName.trim().take(80),
                "description" to description.trim().take(500),
                "groupImage" to groupImage,
                "createdBy" to uid,
                "adminIds" to listOf(uid),
                "members" to allMemberUids,
                "memberCount" to allMemberUids.size.toLong(),
                "keyVersion" to 0L,
                "lastMessage" to "Group created by ${creator.fullName}",
                "lastMessageSenderId" to uid,
                "lastMessageSenderName" to creator.fullName,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection("groups").document(groupId).set(payload).await()
            Result.success(groupId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "groups")
            Result.failure(e)
        }
    }

    fun observeUserGroups(uid: String): Flow<List<Group>> = flow {
        var last: List<Group> = emptyList()
        while (true) {
            try {
                emitAll(
                    db.collection("groups")
                        .whereArrayContains("members", uid)
                        .snapshots()
                        .map { snapshot ->
                            val list = snapshot.documents.mapNotNull { doc ->
                                runCatching { doc.toObject(Group::class.java) }
                                    .getOrNull()?.let {
                                        val withId = if (it.groupId.isBlank()) {
                                            it.copy(groupId = doc.id)
                                        } else it
                                        withId.copy(
                                            members = withId.members.distinct(),
                                            adminIds = withId.adminIds.distinct(),
                                            pendingMembers = withId.pendingMembers.distinct()
                                        )
                                    }
                            }.distinctBy { it.groupId }
                                .sortedByDescending { it.lastMessageTime }
                            last = list
                            list
                        }
                )
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.LIST, "groups")
                emit(last)
                delay(3_000)
            }
        }
    }

    fun observeGroup(groupId: String): Flow<Group?> = flow {
        var last: Group? = null
        while (true) {
            try {
                emitAll(
                    db.collection("groups").document(groupId)
                        .snapshots()
                        .map { snapshot ->
                            val group = if (snapshot.exists()) {
                                runCatching { snapshot.toObject(Group::class.java) }
                                    .getOrNull()?.let {
                                        val withId = if (it.groupId.isBlank()) {
                                            it.copy(groupId = snapshot.id)
                                        } else it
                                        withId.copy(
                                            members = withId.members.distinct(),
                                            adminIds = withId.adminIds.distinct(),
                                            pendingMembers = withId.pendingMembers.distinct()
                                        )
                                    }
                            } else null
                            last = group
                            group
                        }
                )
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.GET, "groups/$groupId")
                emit(last)
                delay(3_000)
            }
        }
    }

    fun observeGroupMessages(groupId: String, limit: Long = 40): Flow<List<GroupMessage>> = flow {
        var last: List<GroupMessage> = emptyList()
        while (true) {
            try {
                emitAll(
                    db.collection("groups").document(groupId).collection("messages")
                        .orderBy("timestamp", Query.Direction.DESCENDING)
                        .limit(limit.coerceIn(1, 500))
                        .snapshots()
                        .map { snapshot ->
                            val now = com.google.firebase.Timestamp.now()
                            // Existing members re-wrap for anyone missing the
                            // key (join/approve/late key) — throttled.
                            ensureGroupKeyShared(groupId)
                            val key = groupKey(groupId, createIfMissing = false)
                            val list = snapshot.documents.mapNotNull { doc ->
                                runCatching { doc.toObject(GroupMessage::class.java) }
                                    .getOrNull()?.let {
                                        if (it.messageId.isBlank()) {
                                            it.copy(messageId = doc.id)
                                        } else it
                                    }
                            }.distinctBy { it.messageId }
                                .filter { it.expiresAt == null || it.expiresAt > now }
                                .map { msg ->
                                    if (msg.encrypted && msg.encText.isNotBlank()) {
                                        val plain = key?.let {
                                            com.example.data.util.E2eeManager
                                                .decrypt(it, msg.encText, msg.encIv)
                                        }
                                        msg.copy(text = plain ?: "🔒 Encrypted message")
                                    } else msg
                                }
                                .reversed()
                            last = list
                            list
                        }
                )
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.LIST, "groups/$groupId/messages")
                emit(last)
                delay(3_000)
            }
        }
    }

    suspend fun clearGroupUnreadCount(groupId: String, currentUserId: String) {
        if (groupId.isBlank() || currentUserId.isBlank()) return
        try {
            db.collection("groups").document(groupId).update(
                "unreadCount.$currentUserId", 0L
            ).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Failed to clear group unread: ${e.message}")
        }
    }

    /** Mark recent incoming group messages seen by me (seenBy), clear unread. */
    suspend fun markGroupMessagesSeen(groupId: String) {
        val uid = auth.currentUser?.uid ?: return
        if (groupId.isBlank()) return
        clearGroupUnreadCount(groupId, uid)
        if (appContext?.let { com.example.data.util.BatchCPrefs.hideSeen(it) } == true) {
            return
        }
        try {
            val docs = db.collection("groups").document(groupId)
                .collection("messages")
                .orderBy("timestamp", Query.Direction.DESCENDING)
                .limit(100)
                .get().await()
            val batch = db.batch()
            var count = 0
            for (doc in docs.documents) {
                if (doc.getString("senderId") == uid) continue
                @Suppress("UNCHECKED_CAST")
                val seenBy = (doc.get("seenBy") as? List<String>) ?: emptyList()
                if (uid !in seenBy) {
                    batch.update(
                        doc.reference,
                        mapOf(
                            "seenBy" to FieldValue.arrayUnion(uid),
                            "seen" to true,
                            "delivered" to true
                        )
                    )
                    count++
                }
            }
            if (count > 0) batch.commit().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Group seen skipped: ${e.message}")
        }
    }

    suspend fun updateGroupImage(groupId: String, groupImage: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            val doc = groupDocOrThrow(groupId)
            requireMember(doc, uid)
            if (doc.getBoolean("onlyAdminsEditInfo") == true && !isAdmin(doc, uid)) {
                return Result.failure(
                    IllegalStateException("Sirf admin group info badal sakta hai")
                )
            }
            db.collection("groups").document(groupId).update(
                mapOf(
                    "groupImage" to groupImage,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, "groups/$groupId")
            Result.failure(e)
        }
    }

    /**
     * Shared send path: membership + onlyAdminsMessage enforcement, atomic
     * message+group-summary batch, generic push body.
     */
    private suspend fun commitGroupMessage(
        sender: User,
        groupId: String,
        payload: MutableMap<String, Any>,
        preview: String,
        pushBody: String,
        encryptText: String
    ): Result<Unit> {
        val uid = requireUserId()
        if (groupId.isBlank()) {
            return Result.failure(IllegalArgumentException("Group nahi mila"))
        }
        val groupDoc = groupDocOrThrow(groupId)
        requireMember(groupDoc, uid)
        if (groupDoc.getBoolean("onlyAdminsMessage") == true && !isAdmin(groupDoc, uid)) {
            return Result.failure(
                IllegalStateException("Is group me sirf admin message bhej sakte hain")
            )
        }
        val wasEncrypted = applyGroupEncryption(groupId, payload, encryptText)
        applyGroupExpiry(groupDoc, payload)
        val messageId = payload["messageId"] as String
        val members = membersOf(groupDoc)
        val targetUids = members.filter { it != uid }
        val updateMap = mutableMapOf<String, Any>(
            "lastMessage" to if (wasEncrypted) "🔒 Message" else preview,
            "lastMessageSenderId" to uid,
            "lastMessageSenderName" to sender.fullName,
            "lastMessageTime" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
            "unreadCount.$uid" to 0L
        )
        for (targetUid in targetUids) {
            updateMap["unreadCount.$targetUid"] = FieldValue.increment(1)
        }
        val batch = db.batch()
        batch.set(
            db.collection("groups").document(groupId)
                .collection("messages").document(messageId),
            payload
        )
        batch.update(db.collection("groups").document(groupId), updateMap)
        batch.commit().await()

        try {
            if (targetUids.isNotEmpty()) {
                com.example.data.util.ChatMeCloudClient.sendPushNotification(
                    targetUserIds = targetUids,
                    title = "${groupDoc.getString("groupName") ?: "Group"}: ${sender.fullName}",
                    body = if (wasEncrypted) "🔒 New message" else pushBody,
                    data = mapOf(
                        "type" to "group_message",
                        "groupId" to groupId,
                        "senderId" to uid,
                        "senderImage" to sender.profileImage,
                        "channelId" to com.example.data.util.ChatMeMessagingService.CHANNEL_GROUPS
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Ignore notification failure
        }
        return Result.success(Unit)
    }

    private fun baseGroupPayload(
        sender: User,
        groupId: String,
        uid: String,
        text: String
    ): MutableMap<String, Any> = mutableMapOf(
        "messageId" to UUID.randomUUID().toString(),
        "groupId" to groupId,
        "senderId" to uid,
        "senderName" to sender.fullName,
        "senderProfileImage" to sender.profileImage,
        "text" to text,
        "timestamp" to FieldValue.serverTimestamp(),
        "seen" to false,
        "delivered" to false
    )

    suspend fun sendGroupMessage(
        sender: User,
        groupId: String,
        text: String,
        replyToMessageId: String = "",
        replyToText: String = "",
        replyToSenderName: String = "",
        viewOnce: Boolean = false
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (text.isBlank()) {
                return Result.failure(IllegalArgumentException("Message khaali hai"))
            }
            val payload = baseGroupPayload(sender, groupId, uid, text.trim())
            if (replyToMessageId.isNotEmpty()) {
                payload["replyToMessageId"] = replyToMessageId
                payload["replyToText"] = replyToText.take(200)
                payload["replyToSenderName"] = replyToSenderName
            }
            if (viewOnce) payload["viewOnce"] = true
            commitGroupMessage(
                sender, groupId, payload,
                preview = text.trim(), pushBody = "New message",
                encryptText = text.trim()
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "groups/$groupId/messages")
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
        return try {
            val uid = requireUserId()
            if (imageUrl.isBlank()) {
                return Result.failure(IllegalArgumentException("Photo nahi mili"))
            }
            val payload = baseGroupPayload(sender, groupId, uid, caption.trim())
            payload["messageType"] = "image"
            payload["imageUrl"] = imageUrl
            payload["thumbnailUrl"] = thumbnailUrl.ifBlank { imageUrl }
            if (replyToMessageId.isNotEmpty()) {
                payload["replyToMessageId"] = replyToMessageId
                payload["replyToText"] = replyToText.take(200)
                payload["replyToSenderName"] = replyToSenderName
            }
            if (viewOnce) payload["viewOnce"] = true
            commitGroupMessage(
                sender, groupId, payload,
                preview = "📷 Photo", pushBody = "📷 Sent a photo",
                encryptText = caption.trim()
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "groups/$groupId/messages")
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
        return try {
            val uid = requireUserId()
            val mediaType = when {
                fileResult.mimeType.startsWith("image/") -> "image"
                fileResult.mimeType.startsWith("video/") -> "video"
                fileResult.mimeType.startsWith("audio/") -> "audio"
                else -> "document"
            }
            val payload = baseGroupPayload(sender, groupId, uid, caption.trim())
            payload["messageType"] = mediaType
            payload["imageUrl"] = fileResult.fileUrl
            payload["thumbnailUrl"] = fileResult.thumbnailUrl
            payload["fileId"] = fileResult.fileId
            payload["fileName"] = fileResult.fileName
            payload["fileSize"] = fileResult.fileSize
            payload["mimeType"] = fileResult.mimeType
            payload["duration"] = fileResult.duration
            payload["fileUrl"] = fileResult.fileUrl
            payload["streamUrl"] = fileResult.streamUrl
            payload["downloadUrl"] = fileResult.downloadUrl
            if (replyToMessageId.isNotEmpty()) {
                payload["replyToMessageId"] = replyToMessageId
                payload["replyToText"] = replyToText.take(200)
                payload["replyToSenderName"] = replyToSenderName
            }
            if (viewOnce) payload["viewOnce"] = true
            val badge = when (mediaType) {
                "video" -> "🎥 Video"
                "audio" -> "🎵 Voice"
                "document" -> "📄 Document"
                else -> "📷 Photo"
            }
            commitGroupMessage(
                sender, groupId, payload,
                preview = badge, pushBody = badge,
                encryptText = caption.trim()
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "groups/$groupId/messages")
            Result.failure(e)
        }
    }

    suspend fun updateGroupInfo(
        groupId: String,
        groupName: String,
        description: String,
        groupImage: String
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (groupName.isBlank()) {
                return Result.failure(IllegalArgumentException("Group ka naam rakho"))
            }
            val doc = groupDocOrThrow(groupId)
            requireMember(doc, uid)
            if (doc.getBoolean("onlyAdminsEditInfo") == true && !isAdmin(doc, uid)) {
                return Result.failure(
                    IllegalStateException("Sirf admin group info badal sakta hai")
                )
            }
            db.collection("groups").document(groupId).update(
                mapOf(
                    "groupName" to groupName.trim().take(80),
                    "description" to description.trim().take(500),
                    "groupImage" to groupImage,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, "groups/$groupId")
            Result.failure(e)
        }
    }

    suspend fun addMembersToGroup(groupId: String, newMemberUids: List<String>): Result<Unit> {
        return try {
            val uid = requireUserId()
            val toAdd = newMemberUids.filter { it.isNotBlank() }.distinct()
            if (toAdd.isEmpty()) return Result.success(Unit)
            val ref = db.collection("groups").document(groupId)
            val doc = groupDocOrThrow(groupId)
            requireMember(doc, uid)
            // Transaction: membership + count + pending together, no lost updates.
            db.runTransaction { tx ->
                val snap = tx.get(ref)
                if (!snap.exists()) throw IllegalStateException("Group nahi mila")
                val members = membersOf(snap)
                val updated = (members + toAdd).distinct()
                if (updated.size > 256) {
                    throw IllegalStateException("Group me zyada se zyada 256 log")
                }
                @Suppress("UNCHECKED_CAST")
                val pending = ((snap.get("pendingMembers") as? List<String>)
                    ?: emptyList()).filter { it !in toAdd }
                tx.update(
                    ref,
                    mapOf(
                        "members" to updated,
                        "memberCount" to updated.size.toLong(),
                        "pendingMembers" to pending,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                null
            }.await()
            // Re-wrap the group E2EE key for new members if I have it.
            try {
                groupKey(groupId, createIfMissing = false)?.let { key ->
                    val version = groupKeyCache[groupId]?.first ?: 1L
                    wrapGroupKeyForMembers(groupId, key, version, toAdd)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("GroupRepo", "Key re-wrap skipped: ${e.message}")
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, "groups/$groupId")
            Result.failure(e)
        }
    }

    suspend fun removeMemberFromGroup(groupId: String, memberUid: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (groupId.isBlank() || memberUid.isBlank()) {
                return Result.failure(IllegalArgumentException("Galat user"))
            }
            val ref = db.collection("groups").document(groupId)
            val doc = groupDocOrThrow(groupId)
            requireMember(doc, uid)
            val isSelf = memberUid == uid
            if (!isSelf && !isAdmin(doc, uid)) {
                return Result.failure(
                    IllegalStateException("Sirf admin member hata sakta hai")
                )
            }
            if (!isSelf && doc.getString("createdBy") == memberUid) {
                return Result.failure(
                    IllegalStateException("Group banane wale ko nahi hataya ja sakta")
                )
            }
            if (memberUid !in membersOf(doc)) {
                return Result.failure(IllegalStateException("Ye member group me nahi hai"))
            }

            // Transaction: members/admins/pending/unread/count + key-version
            // bump (rotation claim) atomically.
            var remaining: List<String> = emptyList()
            var newVersion = 0L
            db.runTransaction { tx ->
                val snap = tx.get(ref)
                if (!snap.exists()) throw IllegalStateException("Group nahi mila")
                val members = membersOf(snap).filter { it != memberUid }
                remaining = members
                var admins = adminsOf(snap).filter { it != memberUid }
                // Never leave a non-empty group admin-less: promote the
                // longest-standing remaining member.
                if (members.isNotEmpty() && admins.none { it in members }) {
                    admins = listOf(members.first())
                }
                @Suppress("UNCHECKED_CAST")
                val pending = ((snap.get("pendingMembers") as? List<String>)
                    ?: emptyList()).filter { it != memberUid }
                val currentVersion = snap.getLong("keyVersion") ?: 0L
                newVersion = if (currentVersion > 0L) currentVersion + 1 else 0L
                val updates = mutableMapOf<String, Any>(
                    "members" to members,
                    "memberCount" to members.size.toLong(),
                    "adminIds" to admins.filter { it in members },
                    "pendingMembers" to pending,
                    "unreadCount.$memberUid" to FieldValue.delete(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (newVersion > 0L) {
                    updates["keyVersion"] = newVersion
                    updates["keyRotationPending"] = true
                    updates["keyRotationClaimBy"] = ""
                    updates["keyRotationClaimedAt"] = 0L
                }
                tx.update(ref, updates)
                null
            }.await()

            // Removed member's wrap is deleted either way.
            try {
                ref.collection("keys").document(memberUid).delete().await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("GroupRepo", "Wrap delete skipped: ${e.message}")
            }

            if (remaining.isEmpty()) {
                // Last member gone: delete the whole group, no resurrectable shell.
                deleteGroupInternal(groupId, doc.getString("inviteCode").orEmpty())
                groupKeyCache.remove(groupId)
                return Result.success(Unit)
            }

            // Rotate: fresh key wrapped for remaining members only. Members
            // whose wrap could not be written yet are retried by
            // ensureGroupKeyShared (their wrap version is now stale).
            if (newVersion > 0L && appContext != null && !isSelf) {
                val newKey = com.example.data.util.E2eeManager.newGroupKey()
                groupKeyCache[groupId] = newVersion to newKey
                wrapGroupKeyForMembers(groupId, newKey, newVersion, remaining)
                try {
                    ref.update(
                        mapOf(
                            "keyRotationPending" to false,
                            "keyRotationClaimBy" to "",
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("GroupRepo", "Rotation flag clear skipped")
                }
            } else if (newVersion > 0L) {
                // I left: drop my cached key; the first remaining member to
                // open/send claims the pending rotation and mints a key I
                // never see (claimPendingRotation).
                groupKeyCache.remove(groupId)
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, "groups/$groupId")
            Result.failure(e)
        }
    }

    suspend fun leaveGroup(groupId: String): Result<Unit> {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return Result.failure(e)
        }
        return removeMemberFromGroup(groupId, uid)
    }

    private suspend fun deleteGroupInternal(groupId: String, inviteCode: String) {
        val ref = db.collection("groups").document(groupId)
        for (sub in listOf("messages", "keys")) {
            repeat(20) {
                val docs = ref.collection(sub).limit(400).get().await()
                if (docs.isEmpty) return@repeat
                val batch = db.batch()
                docs.documents.forEach { batch.delete(it.reference) }
                batch.commit().await()
                if (docs.size() < 400) return@repeat
            }
        }
        if (inviteCode.isNotBlank()) {
            try {
                db.collection("groupInvites").document(inviteCode).delete().await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("GroupRepo", "Invite delete skipped: ${e.message}")
            }
        }
        ref.delete().await()
    }

    suspend fun deleteGroup(groupId: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            val doc = groupDocOrThrow(groupId)
            requireAdmin(doc, uid)
            deleteGroupInternal(groupId, doc.getString("inviteCode").orEmpty())
            groupKeyCache.remove(groupId)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, "groups/$groupId")
            Result.failure(e)
        }
    }

    // ---- Batch A message actions ----

    suspend fun setGroupDisappearing(groupId: String, seconds: Long): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (seconds < 0 || seconds > 90L * 24 * 3600) {
                return Result.failure(IllegalArgumentException("Galat time"))
            }
            val doc = groupDocOrThrow(groupId)
            requireAdmin(doc, uid)
            db.collection("groups").document(groupId)
                .update("disappearingSeconds", seconds).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun toggleGroupReaction(groupId: String, message: GroupMessage, emoji: String) {
        val uid = auth.currentUser?.uid ?: return
        val messageId = message.messageId.ifBlank { message.id }
        if (groupId.isBlank() || messageId.isBlank() || emoji.isBlank() ||
            message.deleted
        ) return
        val ref = db.collection("groups").document(groupId)
            .collection("messages").document(messageId)
        try {
            db.runTransaction { tx ->
                val doc = tx.get(ref)
                if (!doc.exists() || doc.getBoolean("deleted") == true) {
                    return@runTransaction null
                }
                @Suppress("UNCHECKED_CAST")
                val reactions = (doc.get("reactions") as? Map<String, String>)
                    ?: emptyMap()
                if (reactions[uid] == emoji) {
                    tx.update(ref, "reactions.$uid", FieldValue.delete())
                } else {
                    tx.update(ref, "reactions.$uid", emoji)
                }
                null
            }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Reaction failed: ${e.message}")
        }
    }

    suspend fun editGroupMessage(
        groupId: String,
        message: GroupMessage,
        newText: String
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            val messageId = message.messageId.ifBlank { message.id }
            if (groupId.isBlank() || messageId.isBlank() ||
                message.senderId != uid || message.deleted
            ) {
                return Result.failure(
                    IllegalStateException("Only your own message can be edited")
                )
            }
            if (newText.isBlank()) {
                return Result.failure(IllegalArgumentException("Message khaali nahi ho sakta"))
            }
            if (newText.trim() == "🔒 Encrypted message") {
                return Result.failure(
                    IllegalStateException("Encrypted message abhi khul nahi raha, edit nahi hoga")
                )
            }
            val payload = mutableMapOf<String, Any>(
                "text" to newText.trim(), "edited" to true
            )
            val encrypted = applyGroupEncryption(groupId, payload, newText.trim())
            if (!encrypted) {
                payload["encrypted"] = false
                payload["encText"] = ""
                payload["encIv"] = ""
            }
            val batch = db.batch()
            batch.update(
                db.collection("groups").document(groupId)
                    .collection("messages").document(messageId),
                payload
            )
            val latest = db.collection("groups").document(groupId)
                .collection("messages")
                .orderBy("timestamp", Query.Direction.DESCENDING)
                .limit(1).get().await()
            if (latest.documents.firstOrNull()?.id == messageId) {
                batch.update(
                    db.collection("groups").document(groupId),
                    mapOf(
                        "lastMessage" to if (encrypted) "🔒 Message" else newText.trim(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun deleteGroupMessageForEveryone(
        groupId: String,
        message: GroupMessage
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            val messageId = message.messageId.ifBlank { message.id }
            if (groupId.isBlank() || messageId.isBlank() || message.senderId != uid) {
                return Result.failure(
                    IllegalStateException("Only your own message can be deleted")
                )
            }
            val batch = db.batch()
            batch.update(
                db.collection("groups").document(groupId)
                    .collection("messages").document(messageId),
                mapOf(
                    "deleted" to true, "text" to "", "encText" to "", "encIv" to "",
                    "encrypted" to false,
                    "imageUrl" to "", "thumbnailUrl" to "", "fileUrl" to "",
                    "streamUrl" to "", "downloadUrl" to "", "replyToText" to "",
                    "fileId" to "", "fileName" to "", "mimeType" to "",
                    "fileSize" to 0L, "duration" to 0L,
                    "pollQuestion" to "", "pollOptions" to emptyList<String>(),
                    "pollVotes" to emptyMap<String, Long>(),
                    "reactions" to emptyMap<String, String>()
                )
            )
            val latest = db.collection("groups").document(groupId)
                .collection("messages")
                .orderBy("timestamp", Query.Direction.DESCENDING)
                .limit(1).get().await()
            if (latest.documents.firstOrNull()?.id == messageId) {
                batch.update(
                    db.collection("groups").document(groupId),
                    mapOf(
                        "lastMessage" to "Message deleted",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun markGroupViewOnceOpened(groupId: String, message: GroupMessage) {
        val uid = auth.currentUser?.uid ?: return
        val messageId = message.messageId.ifBlank { message.id }
        if (groupId.isBlank() || messageId.isBlank() || uid in message.viewedBy) return
        try {
            db.collection("groups").document(groupId)
                .collection("messages").document(messageId)
                .update("viewedBy", FieldValue.arrayUnion(uid)).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "View-once mark failed: ${e.message}")
        }
    }

    suspend fun cleanupExpiredGroupMessages(groupId: String) {
        if (groupId.isBlank()) return
        try {
            repeat(5) {
                val now = com.google.firebase.Timestamp.now()
                val expired = db.collection("groups").document(groupId)
                    .collection("messages")
                    .whereLessThan("expiresAt", now).limit(400).get().await()
                if (expired.isEmpty) return
                val batch = db.batch()
                expired.documents.forEach { batch.delete(it.reference) }
                batch.commit().await()
                if (expired.size() < 400) return
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Expiry cleanup skipped: ${e.message}")
        }
    }

    // ---- Batch C: polls, admin permissions, invite/join approval ----

    suspend fun createPoll(groupId: String, question: String, options: List<String>): Result<Unit> {
        return try {
            val uid = requireUserId()
            val clean = options.map { it.trim().take(80) }
                .filter { it.isNotEmpty() }.distinct().take(6)
            if (question.isBlank() || clean.size < 2) {
                return Result.failure(
                    IllegalStateException("Poll me question aur kam se kam 2 alag options chahiye")
                )
            }
            val groupDoc = groupDocOrThrow(groupId)
            requireMember(groupDoc, uid)
            if (groupDoc.getBoolean("onlyAdminsMessage") == true && !isAdmin(groupDoc, uid)) {
                return Result.failure(
                    IllegalStateException("Is group me sirf admin message bhej sakte hain")
                )
            }
            val me = db.collection("users").document(uid).get().await()
            val messageId = UUID.randomUUID().toString()
            val payload = mutableMapOf<String, Any>(
                "messageId" to messageId, "groupId" to groupId,
                "senderId" to uid,
                "senderName" to (me.getString("fullName") ?: ""),
                "senderProfileImage" to (me.getString("profileImage") ?: ""),
                "text" to question.trim().take(300), "messageType" to "poll",
                "pollQuestion" to question.trim().take(300), "pollOptions" to clean,
                "pollVotes" to emptyMap<String, Long>(),
                "timestamp" to FieldValue.serverTimestamp(),
                "seen" to false, "delivered" to false
            )
            applyGroupExpiry(groupDoc, payload)
            val members = membersOf(groupDoc)
            val updateMap = mutableMapOf<String, Any>(
                "lastMessage" to "📊 " + question.trim().take(100),
                "lastMessageSenderId" to uid,
                "lastMessageSenderName" to (me.getString("fullName") ?: ""),
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
                "unreadCount.$uid" to 0L
            )
            for (targetUid in members.filter { it != uid }) {
                updateMap["unreadCount.$targetUid"] = FieldValue.increment(1)
            }
            val batch = db.batch()
            batch.set(
                db.collection("groups").document(groupId)
                    .collection("messages").document(messageId),
                payload
            )
            batch.update(db.collection("groups").document(groupId), updateMap)
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun votePollResult(
        groupId: String,
        message: GroupMessage,
        optionIndex: Int
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            val messageId = message.messageId.ifBlank { message.id }
            if (groupId.isBlank() || messageId.isBlank() || message.deleted ||
                message.messageType != "poll"
            ) {
                return Result.failure(IllegalStateException("Poll nahi mila"))
            }
            val groupDoc = groupDocOrThrow(groupId)
            requireMember(groupDoc, uid)
            val ref = db.collection("groups").document(groupId)
                .collection("messages").document(messageId)
            // Bounds/type/deleted checked on the server copy; tapping the
            // same option again retracts the vote.
            db.runTransaction { tx ->
                val doc = tx.get(ref)
                if (!doc.exists() || doc.getBoolean("deleted") == true ||
                    doc.getString("messageType") != "poll"
                ) {
                    throw IllegalStateException("Poll nahi mila")
                }
                @Suppress("UNCHECKED_CAST")
                val options = (doc.get("pollOptions") as? List<String>) ?: emptyList()
                if (optionIndex !in options.indices) {
                    throw IllegalArgumentException("Galat option")
                }
                @Suppress("UNCHECKED_CAST")
                val votes = (doc.get("pollVotes") as? Map<String, Long>) ?: emptyMap()
                if (votes[uid] == optionIndex.toLong()) {
                    tx.update(ref, "pollVotes.$uid", FieldValue.delete())
                } else {
                    tx.update(ref, "pollVotes.$uid", optionIndex.toLong())
                }
                null
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun votePoll(groupId: String, message: GroupMessage, optionIndex: Int) {
        val result = votePollResult(groupId, message, optionIndex)
        result.exceptionOrNull()?.let {
            android.util.Log.w("GroupRepo", "Poll vote failed: ${it.message}")
        }
    }

    suspend fun setGroupAdminSettings(
        groupId: String, onlyAdminsMessage: Boolean,
        onlyAdminsEditInfo: Boolean, joinApprovalRequired: Boolean
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            val doc = groupDocOrThrow(groupId)
            requireAdmin(doc, uid)
            db.collection("groups").document(groupId).update(
                mapOf(
                    "onlyAdminsMessage" to onlyAdminsMessage,
                    "onlyAdminsEditInfo" to onlyAdminsEditInfo,
                    "joinApprovalRequired" to joinApprovalRequired,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun newInviteCode(): String {
        val alphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        val random = SecureRandom()
        return (1..16).map { alphabet[random.nextInt(alphabet.length)] }
            .joinToString("")
    }

    /**
     * Returns existing invite code (repairing a missing lookup doc) or
     * creates a collision-safe 16-char code. Creating/rotating is admin-only;
     * members may read the existing code.
     */
    suspend fun ensureInviteCode(groupId: String): Result<String> {
        return try {
            val uid = requireUserId()
            val groupRef = db.collection("groups").document(groupId)
            val doc = groupDocOrThrow(groupId)
            requireMember(doc, uid)
            val existing = doc.getString("inviteCode").orEmpty()
            if (existing.isNotBlank()) {
                val lookup = db.collection("groupInvites").document(existing)
                    .get().await()
                if (lookup.exists() && lookup.getString("groupId") == groupId) {
                    return Result.success(existing)
                }
                if (!lookup.exists()) {
                    // Repair broken code (lookup write died earlier).
                    db.collection("groupInvites").document(existing).set(
                        mapOf(
                            "groupId" to groupId,
                            "createdAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                    return Result.success(existing)
                }
                // Code now points at another group: fall through and rotate.
                if (!isAdmin(doc, uid)) {
                    return Result.failure(
                        IllegalStateException("Invite code admin se dobara banwao")
                    )
                }
            } else if (!isAdmin(doc, uid)) {
                return Result.failure(
                    IllegalStateException("Sirf admin invite code bana sakta hai")
                )
            }
            // Collision-safe create: lookup doc claimed in a transaction,
            // group field only set if it still holds the old value.
            repeat(5) {
                val code = newInviteCode()
                val lookupRef = db.collection("groupInvites").document(code)
                val created = db.runTransaction { tx ->
                    val lookup = tx.get(lookupRef)
                    if (lookup.exists()) return@runTransaction false
                    val group = tx.get(groupRef)
                    if (!group.exists()) throw IllegalStateException("Group nahi mila")
                    if (group.getString("inviteCode").orEmpty() != existing) {
                        return@runTransaction false
                    }
                    tx.set(
                        lookupRef,
                        mapOf(
                            "groupId" to groupId,
                            "createdAt" to FieldValue.serverTimestamp()
                        )
                    )
                    tx.update(
                        groupRef,
                        mapOf(
                            "inviteCode" to code,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    true
                }.await()
                if (created) {
                    if (existing.isNotBlank() && existing != code) {
                        try {
                            val oldLookup = db.collection("groupInvites")
                                .document(existing).get().await()
                            if (oldLookup.getString("groupId") == groupId) {
                                oldLookup.reference.delete().await()
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            android.util.Log.w("GroupRepo", "Old invite cleanup skipped")
                        }
                    }
                    return Result.success(code)
                }
            }
            Result.failure(IllegalStateException("Invite code nahi ban paya, dobara try karo"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Admin: revoke the invite code (lookup + group field). */
    suspend fun revokeInviteCode(groupId: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            val doc = groupDocOrThrow(groupId)
            requireAdmin(doc, uid)
            val code = doc.getString("inviteCode").orEmpty()
            val batch = db.batch()
            batch.update(
                db.collection("groups").document(groupId),
                mapOf(
                    "inviteCode" to "",
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )
            if (code.isNotBlank()) {
                batch.delete(db.collection("groupInvites").document(code))
            }
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Join by invite code; returns "joined" or "pending" (approval on). */
    suspend fun joinGroupByInvite(code: String): Result<String> {
        return try {
            val uid = requireUserId()
            val cleanCode = code.trim().uppercase()
            if (cleanCode.isBlank()) {
                return Result.failure(IllegalStateException("Invite code galat hai"))
            }
            val invite = db.collection("groupInvites")
                .document(cleanCode).get().await()
            val groupId = invite.getString("groupId")
                ?: return Result.failure(IllegalStateException("Invite code galat hai"))
            val expiresAt = invite.getTimestamp("expiresAt")
            if (expiresAt != null &&
                expiresAt.toDate().time < System.currentTimeMillis()
            ) {
                return Result.failure(IllegalStateException("Invite code expire ho gaya"))
            }
            val ref = db.collection("groups").document(groupId)
            var outcome = "joined"
            // Transaction: membership + count + pending, no drift on races.
            db.runTransaction { tx ->
                val snap = tx.get(ref)
                if (!snap.exists()) throw IllegalStateException("Group nahi mila")
                val members = membersOf(snap)
                if (uid in members) {
                    outcome = "joined"
                    return@runTransaction null
                }
                if (snap.getBoolean("joinApprovalRequired") == true) {
                    @Suppress("UNCHECKED_CAST")
                    val pending = ((snap.get("pendingMembers") as? List<String>)
                        ?: emptyList())
                    if (uid !in pending) {
                        tx.update(
                            ref,
                            mapOf(
                                "pendingMembers" to (pending + uid),
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        )
                    }
                    outcome = "pending"
                } else {
                    val updated = members + uid
                    if (updated.size > 256) {
                        throw IllegalStateException("Group full hai")
                    }
                    @Suppress("UNCHECKED_CAST")
                    val pending = ((snap.get("pendingMembers") as? List<String>)
                        ?: emptyList()).filter { it != uid }
                    tx.update(
                        ref,
                        mapOf(
                            "members" to updated,
                            "memberCount" to updated.size.toLong(),
                            "pendingMembers" to pending,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    outcome = "joined"
                }
                null
            }.await()
            if (outcome == "joined") {
                // I cannot wrap the key for myself; existing members wrap on
                // next group open (ensureGroupKeyShared). If I somehow hold
                // the key already, share it now.
                ensureGroupKeyShared(groupId, force = true)
            }
            Result.success(outcome)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun approvePendingMember(
        groupId: String,
        memberUid: String,
        approve: Boolean
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (memberUid.isBlank()) {
                return Result.failure(IllegalArgumentException("Galat user"))
            }
            val doc = groupDocOrThrow(groupId)
            requireAdmin(doc, uid)
            val ref = db.collection("groups").document(groupId)
            db.runTransaction { tx ->
                val snap = tx.get(ref)
                if (!snap.exists()) throw IllegalStateException("Group nahi mila")
                @Suppress("UNCHECKED_CAST")
                val pending = ((snap.get("pendingMembers") as? List<String>)
                    ?: emptyList())
                if (memberUid !in pending) {
                    throw IllegalStateException("Ye user pending list me nahi hai")
                }
                val members = membersOf(snap)
                if (approve) {
                    val updated = (members + memberUid).distinct()
                    if (updated.size > 256) {
                        throw IllegalStateException("Group full hai")
                    }
                    tx.update(
                        ref,
                        mapOf(
                            "pendingMembers" to pending.filter { it != memberUid },
                            "members" to updated,
                            "memberCount" to updated.size.toLong(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                } else {
                    tx.update(
                        ref,
                        mapOf(
                            "pendingMembers" to pending.filter { it != memberUid },
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
                null
            }.await()
            if (approve) {
                // Approver re-wraps the group key for the new member.
                try {
                    groupKey(groupId, createIfMissing = false)?.let { key ->
                        val version = groupKeyCache[groupId]?.first ?: 1L
                        wrapGroupKeyForMembers(
                            groupId, key, version, listOf(memberUid)
                        )
                    }
                    ensureGroupKeyShared(groupId, force = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("GroupRepo", "Approve key wrap skipped: ${e.message}")
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
