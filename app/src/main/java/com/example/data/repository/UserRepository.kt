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
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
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

    /** Publishes my E2EE public key (private key never leaves the device). */
    suspend fun publishPublicKey() {
        val ctx = appContext ?: return
        val uid = auth.currentUser?.uid ?: return
        try {
            val pub = com.example.data.util.E2eeManager.ensureKeyPair(ctx)
            db.collection("users").document(uid)
                .update("publicKey", pub).await()
        } catch (e: Exception) {
            android.util.Log.w("UserRepo", "Public key publish skipped: ${e.message}")
        }
    }

    private val auth = Firebase.auth

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    fun observeUser(uid: String): Flow<User?> = flow {
        val path = "users/$uid"
        emitAll(
            db.collection("users").document(uid)
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) runCatching { snapshot.toObject(User::class.java) }.getOrNull() else null
                }
                .catch { error ->
                    if (error is Exception) handleFirestoreError(error, OperationType.GET, path)
                    throw error
                }
        )
    }

    suspend fun getUserOnce(uid: String): User? {
        val path = "users/$uid"
        return try {
            val doc = db.collection("users").document(uid).get().await()
            if (doc.exists()) runCatching { doc.toObject(User::class.java) }.getOrNull() else null
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            null
        }
    }

    suspend fun isHandleAvailable(handle: String): Boolean {
        val cleanHandle = handle.trim().removePrefix("@").lowercase()
        if (cleanHandle.length < 3) return false
        val path = "usernames/$cleanHandle"
        return try {
            val doc = db.collection("usernames").document(cleanHandle).get().await()
            if (!doc.exists()) {
                true
            } else {
                // Available if already owned by current user
                val currentUid = auth.currentUser?.uid
                doc.getString("uid") == currentUid
            }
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
        val uid = requireUserId()
        val cleanHandle = userId.trim().removePrefix("@").lowercase()
        val email = auth.currentUser?.email.orEmpty()
        val userPath = "users/$uid"
        val usernamePath = "usernames/$cleanHandle"

        return try {
            // Check handle reservation first
            val usernameDoc = db.collection("usernames").document(cleanHandle).get().await()
            if (usernameDoc.exists() && usernameDoc.getString("uid") != uid) {
                return Result.failure(IllegalArgumentException("User ID @$cleanHandle is already taken"))
            }

            // Reserve username only if changed or doesn't exist
            val existing = getUserOnce(uid)
            val cleanCurrentHandle = existing?.userId?.lowercase()
            
            if (cleanHandle != cleanCurrentHandle) {
                val usernamePayload = mapOf(
                    "userId" to cleanHandle,
                    "uid" to uid,
                    "createdAt" to FieldValue.serverTimestamp()
                )
                db.collection("usernames").document(cleanHandle).set(usernamePayload).await()
            }
            
            val createdAt = existing?.createdAt ?: FieldValue.serverTimestamp()
            val pinned = existing?.pinnedChatIds ?: emptyList()

            val userPayload = mapOf(
                "uid" to uid,
                "fullName" to fullName.trim(),
                "email" to email,
                "userId" to cleanHandle,
                "bio" to bio.trim(),
                "profileImage" to profileImage,
                "isOnline" to true,
                "lastSeen" to FieldValue.serverTimestamp(),
                "createdAt" to createdAt,
                "updatedAt" to FieldValue.serverTimestamp(),
                "pinnedChatIds" to pinned,
                "publicKey" to (appContext?.let { com.example.data.util.E2eeManager.ensureKeyPair(it) } ?: (existing?.publicKey ?: ""))
            )
            db.collection("users").document(uid).set(userPayload).await()

            // Synchronize updated avatar and name to friends collection
            try {
                val friendDocs = db.collection("friends").whereEqualTo("friendUid", uid).get().await()
                if (!friendDocs.isEmpty) {
                    val batch = db.batch()
                    for (doc in friendDocs.documents) {
                        batch.update(
                            doc.reference,
                            mapOf(
                                "friendName" to fullName.trim(),
                                "friendProfileImage" to profileImage
                            )
                        )
                    }
                    batch.commit().await()
                }
            } catch (e: Exception) {
                android.util.Log.w("UserRepo", "Friend avatar sync skipped: ${e.message}")
            }

            Result.success(Unit)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, userPath)
            Result.failure(e)
        }
    }

    suspend fun updatePresence(isOnline: Boolean) {
        val uid = auth.currentUser?.uid ?: return
        // Batch C: hide last-seen/online -> never publish presence.
        if (appContext?.let { com.example.data.util.BatchCPrefs.hideLastSeen(it) } == true) {
            try {
                db.collection("users").document(uid)
                    .update("isOnline", false).await()
            } catch (e: Exception) { /* best effort */ }
            return
        }
        val path = "users/$uid"
        try {
            db.collection("users").document(uid).update(
                mapOf(
                    "isOnline" to isOnline,
                    "lastSeen" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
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
                    if (user != null) return user
                }
            }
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
                return querySnapshot.documents[0].toObject(User::class.java)
            }
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "users")
        }

        return null
    }

    suspend fun togglePinChat(chatId: String): Result<Unit> {
        val uid = requireUserId()
        val path = "users/$uid"
        return try {
            val user = getUserOnce(uid) ?: return Result.failure(IllegalStateException("User not found"))
            val currentPinned = user.pinnedChatIds.toMutableList()
            if (currentPinned.contains(chatId)) {
                currentPinned.remove(chatId)
            } else {
                if (currentPinned.size >= 3) {
                    return Result.failure(IllegalStateException("Maximum 3 pinned chats allowed"))
                }
                currentPinned.add(0, chatId)
            }
            db.collection("users").document(uid).update(
                mapOf(
                    "pinnedChatIds" to currentPinned,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun getUsersByIds(uids: List<String>): List<User> {
        if (uids.isEmpty()) return emptyList()
        val result = mutableListOf<User>()
        for (chunk in uids.chunked(10)) {
            try {
                val snapshot = db.collection("users")
                    .whereIn("uid", chunk)
                    .get()
                    .await()
                result.addAll(snapshot.documents.mapNotNull { doc -> runCatching { runCatching { doc.toObject(User::class.java) }.getOrNull() }.getOrNull() })
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.LIST, "users")
            }
        }
        return result
    }
    suspend fun updateFcmToken(token: String) {
        val uid = auth.currentUser?.uid ?: return
        val path = "users/$uid"
        try {
            db.collection("users").document(uid).update(
                mapOf(
                    "fcmToken" to token,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            android.util.Log.d("UserRepo", "FCM token updated for $uid")
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
        }
    }

    // ---- Batch C privacy + backup pointer ----
    suspend fun updatePrivacy(hideLastSeen: Boolean, hideSeen: Boolean): Result<Unit> {
        val uid = auth.currentUser?.uid ?: return Result.failure(IllegalStateException("Login required"))
        return try {
            db.collection("users").document(uid).update(
                mapOf("hideLastSeen" to hideLastSeen, "hideSeen" to hideSeen)
            ).await()
            Result.success(Unit)
        } catch (e: Exception) { Result.failure(e) }
    }

    suspend fun setBackupFileId(fileId: String): Result<Unit> {
        val uid = auth.currentUser?.uid ?: return Result.failure(IllegalStateException("Login required"))
        return try {
            db.collection("users").document(uid).update("backupFileId", fileId).await()
            Result.success(Unit)
        } catch (e: Exception) { Result.failure(e) }
    }

}
