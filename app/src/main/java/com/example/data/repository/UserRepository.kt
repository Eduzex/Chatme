package com.example.data.repository

import android.content.Context
import com.example.R
import com.example.data.model.BlockState
import com.example.data.model.User
import com.example.data.util.OperationType
import com.example.data.util.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

class UserRepository(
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
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    /** Normalise legacy docs whose uid field is blank (doc id is the truth). */
    private fun User.normalised(docId: String): User =
        if (uid.isBlank() && docId.isNotBlank()) copy(uid = docId) else this

    /**
     * Publishes my E2EE public key (private key never leaves the device).
     * Merge-set so it also works before the profile doc exists.
     */
    suspend fun publishPublicKey() {
        val ctx = appContext ?: return
        val uid = auth.currentUser?.uid ?: return
        try {
            val pub = com.example.data.util.E2eeManager.ensureKeyPair(ctx)
            val existing = db.collection("users").document(uid).get().await()
            if (existing.exists() && existing.getString("publicKey") == pub) return
            db.collection("users").document(uid).set(
                mapOf(
                    "publicKey" to pub,
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                SetOptions.merge()
            ).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("UserRepo", "Public key publish skipped: ${e.message}")
        }
    }

    /**
     * Re-publish FCM token + presence + public key. Call after profile
     * creation so a brand-new user gets pushes without an app restart
     * (the auth listener fires before users/{uid} exists).
     */
    suspend fun republishAfterProfileCreation(fcmToken: String? = null) {
        publishPublicKey()
        if (!fcmToken.isNullOrBlank()) updateFcmToken(fcmToken)
        updatePresence(true)
    }

    // ---- Private fields: users/{uid}/private/data ----
    // email / fcmToken / backupFileId used to live on the public
    // users/{uid} doc, readable by every signed-in user (search /
    // presence / public keys need that doc public). They now live in
    // the owner-only subdoc above. The User model still carries the
    // fields, but they are only populated for MY OWN profile; other
    // users' copies are always blanked, even if a legacy public doc
    // still contains them. Old app versions writing the public fields
    // again are re-migrated on the next login/profile load here.

    /** Private fields; null = field absent (vs present-but-blank, e.g. a cleared FCM token). */
    private data class PrivateData(
        val email: String? = null,
        val fcmToken: String? = null,
        val backupFileId: String? = null
    )

    private fun privateRef(uid: String) =
        db.collection("users").document(uid).collection("private").document("data")

    private fun parsePrivate(snap: DocumentSnapshot?): PrivateData {
        if (snap == null || !snap.exists()) return PrivateData()
        val data = snap.data ?: return PrivateData()
        return PrivateData(
            email = if ("email" in data) snap.getString("email").orEmpty() else null,
            fcmToken = if ("fcmToken" in data) snap.getString("fcmToken").orEmpty() else null,
            backupFileId = if ("backupFileId" in data) {
                snap.getString("backupFileId").orEmpty()
            } else null
        )
    }

    private fun User.withPrivate(priv: PrivateData, isOwn: Boolean): User =
        if (!isOwn) {
            copy(email = "", fcmToken = "", backupFileId = "")
        } else {
            copy(
                // Private wins when present (even blank = cleared);
                // otherwise fall back to the legacy public value until
                // migration below has copied + deleted it.
                email = priv.email ?: email,
                fcmToken = priv.fcmToken ?: fcmToken,
                backupFileId = priv.backupFileId ?: backupFileId
            )
        }

    private val migrationMutex = Mutex()

    /**
     * If my public doc still carries legacy private fields, copy them
     * to private/data (without clobbering a newer private value) and
     * delete them from the public doc, in one batch. Best effort:
     * failure (e.g. rules not deployed yet) leaves the legacy fields
     * readable by me via the fallback in [withPrivate] and retries on
     * the next profile load. No-op for other users' docs.
     */
    private suspend fun migratePrivateFields(uid: String, publicSnap: DocumentSnapshot) {
        if (auth.currentUser?.uid != uid || !publicSnap.exists()) return
        val data = publicSnap.data ?: return
        // fcmToken is deliberately NOT migrated off the public doc:
        // the external push backend (appmedo) resolves recipients via
        // the legacy public users/{uid}.fcmToken and cannot read the
        // owner-only private/data. Deleting it here silently killed
        // every push while the app was closed (only the in-app
        // Firestore listeners still notified). updateFcmToken
        // dual-writes both copies; email/backupFileId still migrate.
        val legacy = PRIVATE_FIELDS.filter { it != "fcmToken" && it in data }
        if (legacy.isEmpty()) return
        try {
            // Bounded: offline, the batch commit can stay pending and
            // must not stall profile emission (the queued write still
            // syncs later; fields stay readable via the fallback).
            withTimeoutOrNull(5_000L) {
            migrationMutex.withLock {
                val priv = parsePrivate(
                    runCatching { privateRef(uid).get().await() }.getOrNull()
                )
                val privValues = mapOf(
                    "email" to priv.email,
                    "fcmToken" to priv.fcmToken,
                    "backupFileId" to priv.backupFileId
                )
                val copy = mutableMapOf<String, Any>()
                for (field in legacy) {
                    val legacyValue = publicSnap.getString(field).orEmpty()
                    // Only fill a missing/blank private field; a
                    // non-blank private value is newer (written by a
                    // current-version device) and must not be reverted
                    // by a stale public copy from an old-version device.
                    if (legacyValue.isNotBlank() &&
                        privValues[field].isNullOrBlank()
                    ) {
                        copy[field] = legacyValue
                    }
                }
                val batch = db.batch()
                if (copy.isNotEmpty()) {
                    copy["updatedAt"] = FieldValue.serverTimestamp()
                    batch.set(privateRef(uid), copy, SetOptions.merge())
                }
                batch.update(
                    db.collection("users").document(uid),
                    legacy.associateWith { FieldValue.delete() } +
                        ("updatedAt" to FieldValue.serverTimestamp())
                )
                batch.commit().await()
            }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("UserRepo", "Private-field migration skipped: ${e.message}")
        }
    }

    /** Marker: only this (raised by the upstream catch below) retries. */
    private class ListenerRetry : Exception()

    fun observeUser(uid: String): Flow<User?> = flow {
        val path = "users/$uid"
        var last: User? = null
        var retryDelayMs = 3_000L
        // Listener errors never crash collectors and never look like
        // "profile deleted": keep last value, resubscribe after a pause.
        // ONLY upstream (Firestore listener) errors retry: the catch
        // operator sees upstream failures only, so an exception thrown
        // by the downstream collector propagates out of emitAll
        // untouched instead of being mistaken for a listener error and
        // resubscribed in a loop (the old try/catch around emitAll
        // caught collector errors too).
        while (true) {
            val isOwn = auth.currentUser?.uid == uid
            val publicFlow = db.collection("users").document(uid)
                .snapshots()
                .onEach { snapshot -> migratePrivateFields(uid, snapshot) }
            val upstream: Flow<User?> = if (isOwn) {
                // My private subdoc, live. Its listener failing (rules
                // not deployed yet / signed out) must not take the
                // public profile down with it: degrade to legacy
                // public values until the next collection.
                val privateFlow = privateRef(uid).snapshots()
                    .map { parsePrivate(it) }
                    .catch { e ->
                        if (e is CancellationException) throw e
                        android.util.Log.w(
                            "UserRepo", "Private profile read skipped: ${e.message}"
                        )
                        emit(PrivateData())
                    }
                combine(publicFlow, privateFlow) { snapshot, priv ->
                    if (!snapshot.exists()) null else {
                        runCatching { snapshot.toObject(User::class.java) }
                            .getOrNull()?.normalised(snapshot.id)
                            ?.withPrivate(priv, isOwn = true)
                    }
                }
            } else {
                publicFlow.map { snapshot ->
                    if (!snapshot.exists()) null else {
                        runCatching { snapshot.toObject(User::class.java) }
                            .getOrNull()?.normalised(snapshot.id)
                            ?.withPrivate(PrivateData(), isOwn = false)
                    }
                }
            }
            try {
                emitAll(
                    upstream
                        .map { user -> last = user; user }
                        .catch { e ->
                            if (e is CancellationException) throw e
                            handleFirestoreError(e, OperationType.GET, path)
                            emit(last)
                            delay(retryDelayMs)
                            retryDelayMs =
                                (retryDelayMs * 2).coerceAtMost(60_000L)
                            throw ListenerRetry()
                        }
                )
                break
            } catch (e: ListenerRetry) {
                // Upstream listener failed; resubscribe.
            }
        }
    }

    /**
     * One-shot version of the observeUser merge: migrate my legacy
     * public fields if present, then overlay private/data. Other
     * users' private fields are blanked. Private read/migration
     * failure degrades to the legacy public values for my own doc.
     */
    private suspend fun withPrivateFields(
        uid: String,
        publicSnap: DocumentSnapshot,
        user: User
    ): User {
        if (auth.currentUser?.uid != uid) {
            return user.withPrivate(PrivateData(), isOwn = false)
        }
        migratePrivateFields(uid, publicSnap)
        val priv = parsePrivate(
            runCatching { privateRef(uid).get().await() }.getOrNull()
        )
        return user.withPrivate(priv, isOwn = true)
    }

    suspend fun getUserOnce(uid: String): User? {
        val path = "users/$uid"
        return try {
            val doc = db.collection("users").document(uid).get().await()
            if (doc.exists()) {
                runCatching { doc.toObject(User::class.java) }
                    .getOrNull()?.normalised(doc.id)
                    ?.let { withPrivateFields(uid, doc, it) }
            } else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            null
        }
    }

    /** Like [getUserOnce] but distinguishes "no profile" from read error. */
    suspend fun getUserOnceResult(uid: String): Result<User?> {
        return try {
            val doc = db.collection("users").document(uid).get().await()
            Result.success(
                if (doc.exists()) {
                    runCatching { doc.toObject(User::class.java) }
                        .getOrNull()?.normalised(doc.id)
                        ?.let { withPrivateFields(uid, doc, it) }
                } else null
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "users/$uid")
            Result.failure(e)
        }
    }

    /**
     * Like [isHandleAvailable] but a read error is a failure, never
     * "handle taken" (audit round-2 partial fix). UI should use this.
     */
    suspend fun isHandleAvailableResult(handle: String): Result<Boolean> {
        val cleanHandle = handle.trim().removePrefix("@").lowercase()
        if (!HANDLE_REGEX.matches(cleanHandle)) return Result.success(false)
        return try {
            val doc = db.collection("usernames").document(cleanHandle).get().await()
            Result.success(
                if (!doc.exists()) true
                else doc.getString("uid") == auth.currentUser?.uid
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "usernames/$cleanHandle")
            Result.failure(e)
        }
    }

    suspend fun isHandleAvailable(handle: String): Boolean {
        val cleanHandle = handle.trim().removePrefix("@").lowercase()
        if (!HANDLE_REGEX.matches(cleanHandle)) return false
        val path = "usernames/$cleanHandle"
        return try {
            val doc = db.collection("usernames").document(cleanHandle).get().await()
            if (!doc.exists()) {
                true
            } else {
                val currentUid = auth.currentUser?.uid
                doc.getString("uid") == currentUid
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            false
        }
    }

    suspend fun saveProfile(
        fullName: String,
        userId: String,
        bio: String,
        profileImage: String
    ): Result<Unit> {
        val cleanHandle = userId.trim().removePrefix("@").lowercase()
        return try {
            val uid = requireUserId()
            if (!HANDLE_REGEX.matches(cleanHandle)) {
                return Result.failure(
                    IllegalArgumentException("User ID 3-30 characters: sirf a-z, 0-9, _")
                )
            }
            if (fullName.isBlank()) {
                return Result.failure(IllegalArgumentException("Naam khaali nahi ho sakta"))
            }
            val email = auth.currentUser?.email.orEmpty()
            val hideLastSeen = appContext?.let {
                com.example.data.util.BatchCPrefs.hideLastSeen(it)
            } == true
            val publicKey = appContext?.let {
                runCatching { com.example.data.util.E2eeManager.ensureKeyPair(it) }
                    .getOrNull()
            }

            // One transaction: claim new handle, free old handle, merge-write
            // profile (privacy/archived preserved). email goes to
            // private/data; any legacy public email/fcmToken/backupFileId
            // is copied there (if private has none) and deleted from the
            // public doc in the same transaction.
            val userRef = db.collection("users").document(uid)
            val newHandleRef = db.collection("usernames").document(cleanHandle)
            try {
            db.runTransaction { tx ->
                val handleDoc = tx.get(newHandleRef)
                if (handleDoc.exists() && handleDoc.getString("uid") != uid) {
                    throw IllegalArgumentException(
                        "User ID @$cleanHandle is already taken"
                    )
                }
                val existingDoc = tx.get(userRef)
                val oldHandle = existingDoc.getString("userId")
                    ?.trim()?.removePrefix("@")?.lowercase().orEmpty()
                if (oldHandle.isNotBlank() && oldHandle != cleanHandle &&
                    HANDLE_REGEX.matches(oldHandle)
                ) {
                    val oldRef = db.collection("usernames").document(oldHandle)
                    val oldDoc = tx.get(oldRef)
                    if (oldDoc.exists() && oldDoc.getString("uid") == uid) {
                        tx.delete(oldRef)
                    }
                }
                val handlePayload = mutableMapOf<String, Any>(
                    "userId" to cleanHandle, "uid" to uid
                )
                if (!handleDoc.exists()) {
                    handlePayload["createdAt"] = FieldValue.serverTimestamp()
                }
                tx.set(newHandleRef, handlePayload, SetOptions.merge())
                val payload = mutableMapOf<String, Any>(
                    "uid" to uid,
                    "fullName" to fullName.trim().take(50),
                    "userId" to cleanHandle,
                    "bio" to bio.trim().take(300),
                    "profileImage" to profileImage,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (!existingDoc.exists() || existingDoc.get("createdAt") == null) {
                    payload["createdAt"] = FieldValue.serverTimestamp()
                }
                if (hideLastSeen) {
                    // Never republish presence the user asked to hide.
                    payload["isOnline"] = false
                    payload["hideLastSeen"] = true
                } else {
                    payload["isOnline"] = true
                    payload["lastSeen"] = FieldValue.serverTimestamp()
                }
                if (!publicKey.isNullOrBlank()) payload["publicKey"] = publicKey
                tx.set(userRef, payload, SetOptions.merge())
                null
            }.await()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                // usernames collection may be denied by deployed rules;
                // core profile must still save (photo/name/bio).
                handleFirestoreError(e, OperationType.WRITE, "usernames")
                val core = mutableMapOf<String, Any>(
                    "uid" to uid,
                    "fullName" to fullName.trim().take(50),
                    "userId" to cleanHandle,
                    "bio" to bio.trim().take(300),
                    "profileImage" to profileImage,
                    "updatedAt" to FieldValue.serverTimestamp(),
                    "isOnline" to !hideLastSeen
                )
                if (!publicKey.isNullOrBlank()) core["publicKey"] = publicKey
                userRef.set(core, SetOptions.merge()).await()
            }

            // Private-data migration best-effort AFTER profile save, so
            // undeployed/strict rules on private/data can never block
            // saving name/photo/bio.
            runCatching {
                val priv = mutableMapOf<String, Any>(
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (email.isNotBlank()) priv["email"] = email
                privateRef(uid).set(priv, SetOptions.merge()).await()
            }
            // Synchronize updated avatar/name to friends + pending requests,
            // chunked under the 500-write batch limit. Best effort.
            syncProfileEverywhere(uid, fullName.trim().take(50), profileImage)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "users")
            Result.failure(e)
        }
    }

    private suspend fun syncProfileEverywhere(uid: String, name: String, image: String) {
        try {
            val updates = mutableListOf<Pair<com.google.firebase.firestore.DocumentReference, Map<String, Any>>>()
            db.collection("friends").whereEqualTo("friendUid", uid).get().await()
                .documents.forEach { doc ->
                    updates += doc.reference to mapOf(
                        "friendName" to name, "friendProfileImage" to image
                    )
                }
            db.collection("friendRequests").whereEqualTo("senderId", uid).get().await()
                .documents.filter { it.getString("status") == "pending" }
                .forEach { doc ->
                    updates += doc.reference to mapOf(
                        "senderName" to name, "senderProfileImage" to image
                    )
                }
            db.collection("friendRequests").whereEqualTo("receiverId", uid).get().await()
                .documents.filter { it.getString("status") == "pending" }
                .forEach { doc ->
                    updates += doc.reference to mapOf(
                        "receiverName" to name, "receiverProfileImage" to image
                    )
                }
            db.collection("chats").whereArrayContains("participants", uid).get().await()
                .documents.forEach { doc ->
                    updates += doc.reference to mapOf(
                        "participantDetails.$uid.name" to name,
                        "participantDetails.$uid.profileImage" to image
                    )
                }
            for (chunk in updates.chunked(450)) {
                val batch = db.batch()
                for ((ref, fields) in chunk) batch.update(ref, fields)
                batch.commit().await()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("UserRepo", "Profile sync skipped: ${e.message}")
        }
    }

    @Volatile private var lastPresenceState: Boolean? = null
    @Volatile private var lastPresenceAtMs: Long = 0L

    suspend fun updatePresence(isOnline: Boolean) {
        val uid = auth.currentUser?.uid ?: return
        val path = "users/$uid"
        try {
            // Batch C: hide last-seen/online -> never publish presence, and
            // clear any stale lastSeen so it cannot leak.
            if (appContext?.let { com.example.data.util.BatchCPrefs.hideLastSeen(it) } == true) {
                db.collection("users").document(uid).set(
                    mapOf<String, Any>(
                        "isOnline" to false,
                        "lastSeen" to FieldValue.delete(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    ),
                    SetOptions.merge()
                ).await()
                return
            }
            // Skip repeat writes of the same state within a minute
            // (heartbeat callers may invoke this often); going offline
            // always writes so lastSeen is stamped exactly then.
            val nowMs = System.currentTimeMillis()
            if (isOnline && lastPresenceState == true &&
                nowMs - lastPresenceAtMs < 60_000L
            ) return
            // Merge-set (not update) so presence lands even if the profile
            // doc was just created / does not exist yet. lastSeen is only
            // stamped when going OFFLINE; presenceUpdatedAt is the
            // heartbeat UI uses to detect a killed app stuck "online".
            val payload = mutableMapOf<String, Any>(
                "isOnline" to isOnline,
                "presenceUpdatedAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (!isOnline) payload["lastSeen"] = FieldValue.serverTimestamp()
            db.collection("users").document(uid).set(payload, SetOptions.merge()).await()
            lastPresenceState = isOnline
            lastPresenceAtMs = nowMs
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
        }
    }

    suspend fun searchUserByHandle(queryHandle: String): User? {
        val cleanHandle = queryHandle.trim().removePrefix("@").lowercase()
        if (cleanHandle.isEmpty()) return null

        // 1. Primary lookup via usernames handle index
        try {
            val doc = db.collection("usernames").document(cleanHandle).get().await()
            if (doc.exists()) {
                val targetUid = doc.getString("uid")
                if (!targetUid.isNullOrEmpty()) {
                    val user = getUserOnce(targetUid)
                    // Stale-index guard: only return if the profile still
                    // claims this handle.
                    if (user != null &&
                        user.userId.trim().removePrefix("@").lowercase() == cleanHandle
                    ) {
                        return user
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "usernames/$cleanHandle")
        }

        // 2. Secondary fallback via users collection query
        try {
            val querySnapshot = db.collection("users")
                .whereEqualTo("userId", cleanHandle)
                .limit(1)
                .get()
                .await()
            if (!querySnapshot.isEmpty) {
                val doc = querySnapshot.documents[0]
                return runCatching { doc.toObject(User::class.java) }
                    .getOrNull()?.normalised(doc.id)
                    ?.let { withPrivateFields(doc.id, doc, it) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "users")
        }

        return null
    }

    suspend fun togglePinChat(chatId: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (chatId.isBlank()) {
                return Result.failure(IllegalArgumentException("Chat id khaali hai"))
            }
            val userRef = db.collection("users").document(uid)
            // Transaction so concurrent pin/unpin cannot lose updates.
            db.runTransaction { tx ->
                val snap = tx.get(userRef)
                @Suppress("UNCHECKED_CAST")
                val current = ((snap.get("pinnedChatIds") as? List<String>)
                    ?: emptyList()).toMutableList()
                if (current.contains(chatId)) {
                    current.remove(chatId)
                } else {
                    if (current.size >= 3) {
                        throw IllegalStateException("Maximum 3 pinned chats allowed")
                    }
                    current.add(0, chatId)
                }
                tx.set(
                    userRef,
                    mapOf(
                        "pinnedChatIds" to current,
                        "updatedAt" to FieldValue.serverTimestamp()
                    ),
                    SetOptions.merge()
                )
                null
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, "users")
            Result.failure(e)
        }
    }

    /** Archive/unarchive a chat for me only (users/{uid}.archivedChatIds). */
    suspend fun setChatArchived(chatId: String, archived: Boolean): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (chatId.isBlank()) {
                return Result.failure(IllegalArgumentException("Chat id khaali hai"))
            }
            db.collection("users").document(uid).set(
                mapOf(
                    "archivedChatIds" to if (archived) {
                        FieldValue.arrayUnion(chatId)
                    } else {
                        FieldValue.arrayRemove(chatId)
                    },
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                SetOptions.merge()
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, "users")
            Result.failure(e)
        }
    }

    /**
     * Block/unblock a user for me (users/{uid}.blockedUserIds).
     * Blocking also removes the friendship and any pending requests
     * between us, so a blocked user cannot linger in the friends list.
     * Send paths enforce the block (see [requireNotBlocked]).
     */
    suspend fun setUserBlocked(targetUid: String, blocked: Boolean): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (targetUid.isBlank() || targetUid == uid) {
                return Result.failure(IllegalArgumentException("Galat user"))
            }
            val batch = db.batch()
            batch.set(
                db.collection("users").document(uid),
                mapOf(
                    "blockedUserIds" to if (blocked) {
                        FieldValue.arrayUnion(targetUid)
                    } else {
                        FieldValue.arrayRemove(targetUid)
                    },
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                SetOptions.merge()
            )
            if (blocked) {
                batch.delete(db.collection("friends").document("${uid}_$targetUid"))
                batch.delete(db.collection("friends").document("${targetUid}_$uid"))
                batch.delete(db.collection("friendRequests").document("${uid}_$targetUid"))
                batch.delete(db.collection("friendRequests").document("${targetUid}_$uid"))
            }
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Block relationship between [uid] and [otherUid] from both stored
     * block lists. Throws on read failure: callers enforcing blocks
     * must fail closed, never treat "could not check" as "not blocked".
     * Note: this needs the other user's blockedUserIds readable; if
     * rules later split private fields, move this check server-side.
     */
    suspend fun blockState(uid: String, otherUid: String): BlockState {
        if (uid.isBlank() || otherUid.isBlank() || uid == otherUid) {
            return BlockState.NONE
        }
        val myDoc = withTimeoutOrNull(5_000L) {
            db.collection("users").document(uid).get().await()
        } ?: db.collection("users").document(uid)
            .get(com.google.firebase.firestore.Source.CACHE).await()
        // Partner doc may be unreadable under deployed rules; that
        // must not block every send (1.6 video). My own block list
        // still enforces; their block is enforced by rules/server.
        val otherDoc = try {
            withTimeoutOrNull(5_000L) {
                db.collection("users").document(otherUid).get().await()
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "users")
            null
        }
        @Suppress("UNCHECKED_CAST")
        val mine = (myDoc.get("blockedUserIds") as? List<String>) ?: emptyList()
        @Suppress("UNCHECKED_CAST")
        val theirs = (otherDoc?.get("blockedUserIds") as? List<String>) ?: emptyList()
        val iBlocked = otherUid in mine
        val theyBlocked = uid in theirs
        return when {
            iBlocked && theyBlocked -> BlockState.BOTH
            iBlocked -> BlockState.I_BLOCKED_THEM
            theyBlocked -> BlockState.THEY_BLOCKED_ME
            else -> BlockState.NONE
        }
    }

    /**
     * Throws IllegalStateException when either side blocked the other.
     * My own block is named plainly; their block stays generic so the
     * block itself is not revealed. Read errors propagate (fail closed).
     */
    suspend fun requireNotBlocked(uid: String, otherUid: String) {
        when (blockState(uid, otherUid)) {
            BlockState.NONE -> Unit
            BlockState.I_BLOCKED_THEM, BlockState.BOTH -> throw IllegalStateException(
                "Tumne is user ko block kiya hai. Message bhejne ke liye pehle unblock karo."
            )
            BlockState.THEY_BLOCKED_ME -> throw IllegalStateException(
                "Message bhejna possible nahi hai"
            )
        }
    }

    suspend fun getUsersByIds(uids: List<String>): List<User> {
        val clean = uids.filter { it.isNotBlank() }.distinct()
        if (clean.isEmpty()) return emptyList()
        val byUid = coroutineScope {
            clean.chunked(30).map { chunk ->
                async {
                    val found = mutableMapOf<String, User>()
                    try {
                        val snapshot = db.collection("users")
                            .whereIn("uid", chunk)
                            .get()
                            .await()
                        snapshot.documents.mapNotNull { doc ->
                            runCatching { doc.toObject(User::class.java) }
                                .getOrNull()?.normalised(doc.id)
                                // Bulk list (group members etc.): never
                                // surface anyone's private fields, mine
                                // included; own profile comes via
                                // observeUser/getUserOnce.
                                ?.withPrivate(PrivateData(), isOwn = false)
                        }.forEach { found[it.uid] = it }
                        // Legacy docs with blank uid field are missed by
                        // whereIn; fetch those directly.
                        for (missing in chunk.filter { it !in found }) {
                            getUserOnce(missing)?.let { found[missing] = it }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        handleFirestoreError(e, OperationType.LIST, "users")
                    }
                    found
                }
            }.map { it.await() }
        }.fold(mutableMapOf<String, User>()) { acc, m -> acc.putAll(m); acc }
        // Preserve the caller's order (member lists etc.).
        return clean.mapNotNull { byUid[it] }
    }

    /**
     * Write one private field to private/data and delete any legacy
     * public copy, atomically. If that batch is denied (private/data
     * rules not deployed yet), fall back to the legacy public write so
     * pushes/backup keep working during rollout; the value is then
     * migrated on the next profile load. Returns false only if both
     * writes fail. [extraPublic] rides along on the public doc either
     * way (e.g. isOnline=false on sign-out).
     */
    private suspend fun writePrivateField(
        uid: String,
        field: String,
        value: String,
        extraPublic: Map<String, Any> = emptyMap()
    ): Boolean {
        try {
            val batch = db.batch()
            batch.set(
                privateRef(uid),
                mapOf(
                    field to value,
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                SetOptions.merge()
            )
            batch.set(
                db.collection("users").document(uid),
                extraPublic + mapOf(
                    field to FieldValue.delete(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                SetOptions.merge()
            )
            batch.commit().await()
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(
                "UserRepo",
                "Private $field write skipped, legacy fallback: ${e.message}"
            )
        }
        return try {
            db.collection("users").document(uid).set(
                extraPublic + mapOf(
                    field to value,
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                SetOptions.merge()
            ).await()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("UserRepo", "Legacy $field write failed: ${e.message}")
            false
        }
    }

    suspend fun updateFcmToken(token: String) {
        val uid = auth.currentUser?.uid ?: return
        if (token.isBlank()) return
        // Dual-write: private/data (owner-only, canonical) AND the
        // legacy public users/{uid}.fcmToken. The external push
        // backend (appmedo /api/v1/notifications/send) resolves the
        // recipient token server-side from the public field it has
        // always read; it cannot read owner-only private/data, so
        // writing only there (and deleting the public copy) meant no
        // push ever arrived once the app was closed. Merge-set so a
        // brand-new user still gets the token stored. Trade-off: the
        // token is again readable by signed-in users (as it was
        // pre-migration) until the backend reads private/data with
        // admin credentials — then drop the public copy here and in
        // migratePrivateFields.
        val ok = try {
            val batch = db.batch()
            batch.set(
                privateRef(uid),
                mapOf(
                    "fcmToken" to token,
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                SetOptions.merge()
            )
            batch.set(
                db.collection("users").document(uid),
                mapOf(
                    "fcmToken" to token,
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                SetOptions.merge()
            )
            batch.commit().await()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("UserRepo", "FCM dual-write failed: ${e.message}")
            // Best effort: at least the legacy public copy, which is
            // the one the push backend actually reads.
            runCatching {
                db.collection("users").document(uid).set(
                    mapOf(
                        "fcmToken" to token,
                        "updatedAt" to FieldValue.serverTimestamp()
                    ),
                    SetOptions.merge()
                ).await()
            }.isSuccess
        }
        if (!ok) {
            handleFirestoreError(
                IllegalStateException("FCM token write failed"),
                OperationType.UPDATE, "users/$uid"
            )
        }
    }

    /** Call before sign-out so pushes stop for the logged-out account. */
    suspend fun clearFcmToken() {
        val uid = auth.currentUser?.uid ?: return
        // Clear BOTH copies: blank in private/data and delete the
        // legacy public field the backend reads, else pushes keep
        // arriving for the signed-out account.
        try {
            val batch = db.batch()
            batch.set(
                privateRef(uid),
                mapOf(
                    "fcmToken" to "",
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                SetOptions.merge()
            )
            batch.set(
                db.collection("users").document(uid),
                mapOf(
                    "fcmToken" to FieldValue.delete(),
                    "isOnline" to false,
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                SetOptions.merge()
            )
            batch.commit().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("UserRepo", "FCM token clear failed: ${e.message}")
        }
    }

    // ---- Batch C privacy + backup pointer ----
    suspend fun updatePrivacy(hideLastSeen: Boolean, hideSeen: Boolean): Result<Unit> {
        return try {
            val uid = requireUserId()
            val payload = mutableMapOf<String, Any>(
                "hideLastSeen" to hideLastSeen,
                "hideSeen" to hideSeen,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (hideLastSeen) {
                // Hide immediately: offline + no stale lastSeen to display.
                payload["isOnline"] = false
                payload["lastSeen"] = FieldValue.delete()
            }
            db.collection("users").document(uid)
                .set(payload, SetOptions.merge()).await()
            // Keep local enforcement prefs in sync with the server flags.
            appContext?.let { ctx ->
                com.example.data.util.BatchCPrefs.setHideSeen(ctx, hideSeen)
                com.example.data.util.BatchCPrefs.setHideLastSeen(ctx, hideLastSeen)
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Sync server privacy flags into local prefs (new/reinstalled device). */
    fun syncPrivacyPrefsFromProfile(user: User) {
        val ctx = appContext ?: return
        com.example.data.util.BatchCPrefs.setHideSeen(ctx, user.hideSeen)
        com.example.data.util.BatchCPrefs.setHideLastSeen(ctx, user.hideLastSeen)
    }

    suspend fun setBackupFileId(fileId: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (!writePrivateField(uid, "backupFileId", fileId)) {
                return Result.failure(
                    IllegalStateException("Backup pointer save nahi hua")
                )
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        val HANDLE_REGEX = Regex("^[a-z0-9_]{3,30}$")
        private val PRIVATE_FIELDS = listOf("email", "fcmToken", "backupFileId")
    }
}
