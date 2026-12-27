package com.example.data.repository

import android.content.Context
import com.example.R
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
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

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

    fun observeUser(uid: String): Flow<User?> = flow {
        val path = "users/$uid"
        var last: User? = null
        // Listener errors never crash collectors and never look like
        // "profile deleted": keep last value, resubscribe after a pause.
        while (true) {
            try {
                emitAll(
                    db.collection("users").document(uid)
                        .snapshots()
                        .map { snapshot ->
                            val user = if (snapshot.exists()) {
                                runCatching { snapshot.toObject(User::class.java) }
                                    .getOrNull()?.normalised(snapshot.id)
                            } else null
                            last = user
                            user
                        }
                )
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.GET, path)
                emit(last)
                delay(3_000)
            }
        }
    }

    suspend fun getUserOnce(uid: String): User? {
        val path = "users/$uid"
        return try {
            val doc = db.collection("users").document(uid).get().await()
            if (doc.exists()) {
                runCatching { doc.toObject(User::class.java) }
                    .getOrNull()?.normalised(doc.id)
            } else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            null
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
            // profile (fcmToken/privacy/backup/archived are preserved).
            val userRef = db.collection("users").document(uid)
            val newHandleRef = db.collection("usernames").document(cleanHandle)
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
                tx.set(
                    newHandleRef,
                    mapOf(
                        "userId" to cleanHandle,
                        "uid" to uid,
                        "createdAt" to FieldValue.serverTimestamp()
                    ),
                    SetOptions.merge()
                )
                val payload = mutableMapOf<String, Any>(
                    "uid" to uid,
                    "fullName" to fullName.trim().take(50),
                    "email" to email,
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
            // Merge-set (not update) so presence lands even if the profile
            // doc was just created / does not exist yet.
            db.collection("users").document(uid).set(
                mapOf(
                    "isOnline" to isOnline,
                    "lastSeen" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                SetOptions.merge()
            ).await()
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

    /** Block/unblock a user for me (users/{uid}.blockedUserIds). */
    suspend fun setUserBlocked(targetUid: String, blocked: Boolean): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (targetUid.isBlank() || targetUid == uid) {
                return Result.failure(IllegalArgumentException("Galat user"))
            }
            db.collection("users").document(uid).set(
                mapOf(
                    "blockedUserIds" to if (blocked) {
                        FieldValue.arrayUnion(targetUid)
                    } else {
                        FieldValue.arrayRemove(targetUid)
                    },
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                SetOptions.merge()
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getUsersByIds(uids: List<String>): List<User> {
        val clean = uids.filter { it.isNotBlank() }.distinct()
        if (clean.isEmpty()) return emptyList()
        val result = mutableListOf<User>()
        for (chunk in clean.chunked(10)) {
            try {
                val snapshot = db.collection("users")
                    .whereIn("uid", chunk)
                    .get()
                    .await()
                result.addAll(
                    snapshot.documents.mapNotNull { doc ->
                        runCatching { doc.toObject(User::class.java) }
                            .getOrNull()?.normalised(doc.id)
                    }
                )
                // Legacy docs with blank uid field are missed by whereIn;
                // fetch those directly.
                val found = result.map { it.uid }.toSet()
                for (missing in chunk.filter { it !in found }) {
                    getUserOnce(missing)?.let { result.add(it) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.LIST, "users")
            }
        }
        return result.distinctBy { it.uid }
    }

    suspend fun updateFcmToken(token: String) {
        val uid = auth.currentUser?.uid ?: return
        val path = "users/$uid"
        try {
            // Merge-set so a brand-new user (profile not created yet when the
            // token arrived) still gets the token stored.
            db.collection("users").document(uid).set(
                mapOf(
                    "fcmToken" to token,
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                SetOptions.merge()
            ).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
        }
    }

    /** Call before sign-out so pushes stop for the logged-out account. */
    suspend fun clearFcmToken() {
        val uid = auth.currentUser?.uid ?: return
        try {
            db.collection("users").document(uid).set(
                mapOf(
                    "fcmToken" to "",
                    "isOnline" to false,
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                SetOptions.merge()
            ).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("UserRepo", "FCM token clear skipped: ${e.message}")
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
            db.collection("users").document(uid).set(
                mapOf(
                    "backupFileId" to fileId,
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                SetOptions.merge()
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        val HANDLE_REGEX = Regex("^[a-z0-9_]{3,30}$")
    }
}
