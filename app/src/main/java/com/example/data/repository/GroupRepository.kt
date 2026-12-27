package com.example.data.repository

import android.content.Context
import com.example.R
import com.example.data.model.Group
import com.example.data.model.GroupMessage
import com.example.data.model.SendOutcome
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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

    // "myUid|groupId" -> (keyVersion, key). Uid-keyed so an account
    // switch never serves the previous account's group key, and
    // concurrent because collectors/send/approve flows race.
    private val groupKeyCache =
        ConcurrentHashMap<String, Pair<Long, javax.crypto.spec.SecretKeySpec>>()
    // "myUid|groupId" -> (keyVersion -> key) for decrypting history
    // encrypted under older generations after rotation.
    private val groupVersionKeyCache =
        ConcurrentHashMap<String, ConcurrentHashMap<Long, javax.crypto.spec.SecretKeySpec>>()
    private val keyShareAttemptAt = ConcurrentHashMap<String, Long>()
    private val sendsInFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()

    // v1.8: group typing failures logged (code only, deduped like
    // direct chat) instead of being swallowed by the UI.
    @Volatile private var lastTypingErrorCode: String? = null
    @Volatile private var lastTypingErrorLogAt: Long = 0L

    private fun logTypingFailure(e: Exception) {
        val code = (e as? com.google.firebase.firestore
            .FirebaseFirestoreException)?.code?.name
            ?: e.javaClass.simpleName
        val now = System.currentTimeMillis()
        if (code != lastTypingErrorCode ||
            now - lastTypingErrorLogAt > 60_000L
        ) {
            lastTypingErrorCode = code
            lastTypingErrorLogAt = now
            handleFirestoreError(e, OperationType.UPDATE, "groups")
        }
    }

    private fun cacheKey(groupId: String): String =
        "${auth.currentUser?.uid.orEmpty()}|$groupId"

    private fun cacheGroupKey(
        groupId: String, version: Long, key: javax.crypto.spec.SecretKeySpec
    ) {
        val ck = cacheKey(groupId)
        val current = groupKeyCache[ck]
        if (current == null || version >= current.first) {
            groupKeyCache[ck] = version to key
        }
        groupVersionKeyCache.getOrPut(ck) { ConcurrentHashMap() }[version] = key
    }

    private fun membersOf(doc: DocumentSnapshot): List<String> =
        (doc.get("members") as? List<*>)?.mapNotNull { it?.toString() }
            ?.filter { it.isNotBlank() }?.distinct() ?: emptyList()

    private fun adminsOf(doc: DocumentSnapshot): List<String> {
        val admins = (doc.get("adminIds") as? List<*>)
            ?.mapNotNull { it?.toString() }?.filter { it.isNotBlank() }
            ?.distinct() ?: emptyList()
        if (admins.isNotEmpty()) return admins
        // Legacy group with no admin list: creator is the admin. Once
        // adminIds exists it is the only truth, so a creator who left
        // (and was removed from adminIds) does not regain admin.
        val creator = doc.getString("createdBy").orEmpty()
        return listOfNotNull(creator.takeIf { it.isNotBlank() })
    }

    private fun isAdmin(doc: DocumentSnapshot, uid: String): Boolean =
        uid in adminsOf(doc)

    /**
     * Raw removedMembers map (uid -> {removedAt, removedBy}), copied
     * verbatim so entries written by other versions survive a rewrite.
     * Empty for old groups without the field.
     */
    private fun removedMembersOf(doc: DocumentSnapshot): Map<String, Any> {
        val raw = doc.get("removedMembers") as? Map<*, *> ?: return emptyMap()
        return raw.entries.mapNotNull { (k, v) ->
            val key = k?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (v == null) null else key to v
        }.toMap()
    }

    /** uid -> epoch millis they (last) joined; empty on old groups. */
    private fun memberJoinedAtOf(doc: DocumentSnapshot): Map<String, Long> {
        val raw = doc.get("memberJoinedAt") as? Map<*, *> ?: return emptyMap()
        return raw.entries.mapNotNull { (k, v) ->
            val key = k?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val at = (v as? Number)?.toLong() ?: return@mapNotNull null
            key to at
        }.toMap()
    }

    /**
     * Longest-standing member: earliest memberJoinedAt wins; members
     * with no recorded join (pre-existing in an old group) count as
     * older than any recorded join, ties broken by members-list order
     * (which is append/join order, creator first in new groups).
     */
    private fun longestStandingMember(
        members: List<String>,
        joinedAt: Map<String, Long>
    ): String? = members.withIndex()
        .minWithOrNull(
            compareBy<IndexedValue<String>> { joinedAt[it.value] ?: 0L }
                .thenBy { it.index }
        )?.value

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
    /** Unwrap a keys/{uid} or keys/{uid}_v{n} doc with my identity key. */
    private suspend fun unwrapGroupKeyDoc(
        doc: DocumentSnapshot
    ): javax.crypto.spec.SecretKeySpec? {
        val ctx = appContext ?: return null
        val uid = auth.currentUser?.uid ?: return null
        return try {
            val wrapperUid = doc.getString("wrappedBy").orEmpty()
            if (wrapperUid.isBlank()) return null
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
                doc.getString("wrappedKey").orEmpty(),
                doc.getString("iv").orEmpty()
            ) ?: return null
            com.example.data.util.E2eeManager.groupKeyFromRawB64(rawB64)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Key for a specific generation, for decrypting pre-rotation
     * history. Reads my per-version archive wrap keys/{uid}_v{version}
     * (written alongside every current wrap), falling back to the
     * current wrap when it matches. Legacy messages carry version 0
     * and were encrypted under generation 1 (or the current one).
     */
    private suspend fun groupKeyForVersion(
        groupId: String, version: Long, currentVersion: Long
    ): javax.crypto.spec.SecretKeySpec? {
        val uid = auth.currentUser?.uid ?: return null
        val ck = cacheKey(groupId)
        groupVersionKeyCache[ck]?.get(version)?.let { return it }
        val candidates = if (version > 0L) listOf(version)
        else listOf(1L, currentVersion).filter { it > 0L }.distinct()
        val keysCol = db.collection("groups").document(groupId).collection("keys")
        for (candidate in candidates) {
            groupVersionKeyCache[ck]?.get(candidate)?.let {
                groupVersionKeyCache.getOrPut(ck) { ConcurrentHashMap() }[version] = it
                return it
            }
            try {
                val archive = keysCol.document("${uid}_v$candidate").get().await()
                val key = if (archive.exists()) unwrapGroupKeyDoc(archive) else null
                if (key != null) {
                    cacheGroupKey(groupId, candidate, key)
                    groupVersionKeyCache.getOrPut(ck) { ConcurrentHashMap() }[version] = key
                    return key
                }
                if (candidate == currentVersion) {
                    val current = keysCol.document(uid).get().await()
                    if (current.exists() &&
                        (current.getLong("keyVersion") ?: 1L) == candidate
                    ) {
                        val currentKey = unwrapGroupKeyDoc(current)
                        if (currentKey != null) {
                            cacheGroupKey(groupId, candidate, currentKey)
                            return currentKey
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("GroupRepo", "Old key load skipped: ${e.message}")
            }
        }
        return null
    }

    /** Clear a rotation/creation claim only if it is still mine+version. */
    private suspend fun clearKeyClaim(groupId: String, version: Long) {
        val uid = auth.currentUser?.uid ?: return
        val groupRef = db.collection("groups").document(groupId)
        try {
            db.runTransaction { tx ->
                val snap = tx.get(groupRef)
                if (snap.exists() &&
                    snap.getString("keyRotationClaimBy") == uid &&
                    (snap.getLong("keyVersion") ?: 0L) == version
                ) {
                    tx.update(
                        groupRef,
                        mapOf(
                            "keyRotationPending" to false,
                            "keyRotationClaimBy" to "",
                            "keyRotationClaimedAt" to 0L,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
                null
            }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Key claim clear skipped: ${e.message}")
        }
    }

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
            val cached = groupKeyCache[cacheKey(groupId)]
            if (cached != null && version > 0 && cached.first == version) {
                return cached.second
            }
            val myDoc = keysCol.document(uid).get().await()
            if (myDoc.exists()) {
                val wrapVersion = myDoc.getLong("keyVersion") ?: 1L
                if (version == 0L) version = wrapVersion // legacy group
                if (wrapVersion < version) {
                    // Rotated: claim the pending rotation if nobody has.
                    // If rotation already completed and I simply missed
                    // the wrap, claim returns null and a holder re-wraps
                    // via ensureGroupKeyShared — never mint a rival key.
                    return claimPendingRotation(groupId, groupDoc)
                }
                if (cached != null && cached.first == wrapVersion) {
                    return cached.second
                }
                val key = unwrapGroupKeyDoc(myDoc) ?: return null
                cacheGroupKey(groupId, wrapVersion, key)
                return key
            }
            if (version > 0L) {
                // Key exists but no wrap for me; if a rotation/creation
                // claim is pending and stale/unclaimed, I may mint it.
                claimPendingRotation(groupId, groupDoc)?.let { return it }
                return null
            }
            if (!createIfMissing) return null
            // Legacy check: wraps exist but no version field -> never overwrite.
            val existing = keysCol.limit(1).get().await()
            if (!existing.isEmpty) return null
            requireMember(groupDoc, uid)
            // Claim creation atomically, WITH a pending claim: if I die
            // before wrapping, a stale takeover bumps the version and
            // mints instead of the group staying locked forever.
            val claimed = db.runTransaction { tx ->
                val snap = tx.get(groupRef)
                if (!snap.exists()) return@runTransaction false
                if ((snap.getLong("keyVersion") ?: 0L) > 0L) {
                    return@runTransaction false
                }
                if (uid !in membersOf(snap)) return@runTransaction false
                tx.update(
                    groupRef,
                    mapOf(
                        "keyVersion" to 1L,
                        "keyCreatedBy" to uid,
                        "keyRotationPending" to true,
                        "keyRotationClaimBy" to uid,
                        "keyRotationClaimedAt" to System.currentTimeMillis(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                true
            }.await()
            if (!claimed) return null
            val key = com.example.data.util.E2eeManager.newGroupKey()
            cacheGroupKey(groupId, 1L, key)
            wrapGroupKeyForMembers(groupId, key, 1L, membersOf(groupDoc))
            clearKeyClaim(groupId, 1L)
            key
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Group key unavailable: ${e.message}")
            null
        }
    }

    /**
     * Claim a pending rotation/creation exactly once per version.
     *
     * The remover claims in the removal transaction itself, and the
     * creator claims in the creation transaction, so the normal path
     * has exactly one minter per version. The first claim of an
     * unclaimed pending rotation (member left on their own) mints at
     * the already-bumped version. ANY takeover of an existing claim
     * (stale >2 min, claimer died/restarted — even if the claimer was
     * me) BUMPS keyVersion first: the previous claimer may already
     * have wrapped a divergent key for some members at the old
     * version, and minting a second key at that same version is what
     * split groups permanently. Old-version wraps stay readable via
     * per-version archives, so no history is orphaned either way.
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
                members = membersOf(snap)
                if (uid !in members) return@runTransaction false
                val claimBy = snap.getString("keyRotationClaimBy").orEmpty()
                val claimedAt = snap.getLong("keyRotationClaimedAt") ?: 0L
                val stale = System.currentTimeMillis() - claimedAt > 120_000L
                if (claimBy.isNotBlank() && !stale) {
                    // A live claimer (possibly me in another flow) owns
                    // this version; adopt their key via wrap instead.
                    return@runTransaction false
                }
                val version = snap.getLong("keyVersion") ?: 0L
                if (version <= 0L) return@runTransaction false
                claimedVersion = if (claimBy.isNotBlank()) version + 1 else version
                tx.update(
                    groupRef,
                    mapOf(
                        "keyVersion" to claimedVersion,
                        "keyRotationPending" to true,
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
        cacheGroupKey(groupId, claimedVersion, newKey)
        wrapGroupKeyForMembers(groupId, newKey, claimedVersion, members)
        clearKeyClaim(groupId, claimedVersion)
        return newKey
    }

    /**
     * Wrap [key] for members who have no wrap at [version] yet. Writes
     * the current wrap keys/{uid} AND the per-version archive
     * keys/{uid}_v{version} in one transaction, so pre-rotation
     * history stays decryptable after later rotations. Never
     * overwrites a current wrap of the same/newer version, and never
     * overwrites an existing archive (first wrap of a version wins).
     * Returns wraps written.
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
                val fields = mapOf(
                    "wrappedKey" to wrapped.cipherB64,
                    "iv" to wrapped.ivB64,
                    "wrappedBy" to uid,
                    "keyVersion" to version,
                    "uid" to memberUid,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                val didWrite = db.runTransaction { tx ->
                    val ref = keysCol.document(memberUid)
                    val archiveRef = keysCol.document("${memberUid}_v$version")
                    val snap = tx.get(ref)
                    val archive = tx.get(archiveRef)
                    val snapVersion = snap.getLong("keyVersion") ?: 1L
                    // Preserve the outgoing generation: if this member's
                    // current wrap (possibly legacy, pre-archive) has no
                    // per-version archive yet, copy it before upgrading
                    // so their old history stays decryptable.
                    val oldArchiveRef =
                        keysCol.document("${memberUid}_v$snapVersion")
                    val oldArchive = if (snap.exists() && snapVersion < version) {
                        tx.get(oldArchiveRef)
                    } else null
                    if (snap.exists() && snapVersion >= version) {
                        return@runTransaction false
                    }
                    if (oldArchive != null && !oldArchive.exists()) {
                        val oldFields = snap.data?.toMutableMap()
                        if (oldFields != null) {
                            oldFields["uid"] = memberUid
                            oldFields["keyVersion"] = snapVersion
                            tx.set(oldArchiveRef, oldFields)
                        }
                    }
                    tx.set(ref, fields)
                    if (!archive.exists()) tx.set(archiveRef, fields)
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

    suspend fun ensureGroupKeyShared(groupId: String, force: Boolean = false) {
        if (groupId.isBlank() || appContext == null) return
        val last = keyShareAttemptAt[cacheKey(groupId)] ?: 0L
        if (!force && System.currentTimeMillis() - last < 60_000L) return
        keyShareAttemptAt[cacheKey(groupId)] = System.currentTimeMillis()
        try {
            val key = groupKey(groupId, createIfMissing = false) ?: return
            val version = groupKeyCache[cacheKey(groupId)]?.first ?: return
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
        payload["keyVersion"] = groupKeyCache[cacheKey(groupId)]?.first ?: 1L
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
            // Creator first: members order is the join-order tie-break
            // for longest-standing successor picks.
            val allMemberUids = (listOf(uid) + members.map { it.uid })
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
                "removedMembers" to emptyMap<String, Any>(),
                "memberJoinedAt" to allMemberUids.associateWith {
                    System.currentTimeMillis()
                },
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
        var retryDelayMs = 3_000L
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
                                .map { group ->
                                    val locked = appContext?.let {
                                        com.example.data.util.BatchCPrefs
                                            .chatLocked(it, group.groupId)
                                    } == true
                                    group.withMaskedPreview(locked)
                                }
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
                delay(retryDelayMs)
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(60_000L)
            }
        }
    }

    fun observeGroup(groupId: String): Flow<Group?> = flow {
        var last: Group? = null
        var retryDelayMs = 3_000L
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
                delay(retryDelayMs)
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(60_000L)
            }
        }
    }

    fun observeGroupMessages(groupId: String, limit: Long = 40): Flow<List<GroupMessage>> = flow {
        var last: List<GroupMessage> = emptyList()
        var retryDelayMs = 3_000L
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
                            val currentKey = groupKey(groupId, createIfMissing = false)
                            val raw = snapshot.documents.mapNotNull { doc ->
                                runCatching { doc.toObject(GroupMessage::class.java) }
                                    .getOrNull()?.let {
                                        it.copy(
                                            messageId = it.messageId.ifBlank { doc.id },
                                            pending = doc.metadata.hasPendingWrites()
                                        )
                                    }
                            }.distinctBy { it.messageId }
                                .filter { it.expiresAt == null || it.expiresAt > now }
                            // Decrypt each message with ITS key generation:
                            // pre-rotation history uses archived wraps.
                            val currentVersion =
                                groupKeyCache[cacheKey(groupId)]?.first
                                    ?: raw.maxOfOrNull { it.keyVersion } ?: 0L
                            val keysByVersion = mutableMapOf<Long, javax.crypto.spec.SecretKeySpec?>()
                            for (version in raw
                                .filter { it.encrypted && it.encText.isNotBlank() }
                                .map { it.keyVersion }.distinct()
                            ) {
                                keysByVersion[version] =
                                    if (version == currentVersion && currentKey != null) {
                                        currentKey
                                    } else {
                                        groupKeyForVersion(
                                            groupId, version, currentVersion
                                        ) ?: currentKey
                                    }
                            }
                            val list = raw.map { msg ->
                                if (msg.encrypted && msg.encText.isNotBlank()) {
                                    val plain = keysByVersion[msg.keyVersion]?.let {
                                        com.example.data.util.E2eeManager
                                            .decrypt(it, msg.encText, msg.encIv)
                                    }
                                    msg.copy(
                                        text = plain ?: "🔒 Encrypted message",
                                        decryptFailed = plain == null
                                    )
                                } else msg
                            }.sortedWith(
                                compareBy<GroupMessage> { msg ->
                                    val ts = msg.timestamp
                                    when {
                                        ts != null ->
                                            ts.seconds * 1_000_000_000L + ts.nanoseconds
                                        msg.pending -> Long.MAX_VALUE
                                        else -> 0L
                                    }
                                }.thenBy { it.messageId }
                            )
                            last = list
                            list
                        }.flowOn(Dispatchers.Default)
                )
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.LIST, "groups/$groupId/messages")
                emit(last)
                delay(retryDelayMs)
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(60_000L)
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

    private fun validatedClientMessageId(clientMessageId: String): String? {
        val id = clientMessageId.trim()
        if (id.isEmpty()) return UUID.randomUUID().toString()
        if (id.length > 128 || id == "." || id == ".." ||
            !id.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }
        ) return null
        return id
    }

    /** Typing heartbeat for group chat (UI: call debounced, clear on send). */
    suspend fun setGroupTyping(groupId: String, typing: Boolean): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (groupId.isBlank()) {
                return Result.failure(IllegalArgumentException("Group nahi mila"))
            }
            db.collection("groups").document(groupId).update(
                "typing.$uid",
                if (typing) System.currentTimeMillis() else FieldValue.delete()
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logTypingFailure(e)
            Result.failure(e)
        }
    }

    /**
     * Shared send path: membership + onlyAdminsMessage enforcement,
     * message-first commit with best-effort group summary (v1.8,
     * mirroring the direct-chat 1.6 fix), generic push body.
     */
    private suspend fun commitGroupMessage(
        sender: User,
        groupId: String,
        payload: MutableMap<String, Any>,
        preview: String,
        pushBody: String,
        encryptText: String
    ): Result<SendOutcome> {
        val uid = requireUserId()
        if (groupId.isBlank()) {
            return Result.failure(IllegalArgumentException("Group nahi mila"))
        }
        val groupDoc = groupDocOrThrow(groupId)
        requireMember(groupDoc, uid)
        if (groupDoc.getBoolean("deleting") == true) {
            return Result.failure(IllegalStateException("Group delete ho raha hai"))
        }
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
            "lastMessage" to when {
                wasEncrypted -> "🔒 Message"
                preview.trim().startsWith("📍") -> "📍 Location"
                preview.trim().startsWith("📞") ->
                    preview.trim().lineSequence().first().take(120)
                else -> preview.take(120)
            },
            "lastMessageSenderId" to uid,
            "lastMessageSenderName" to sender.fullName,
            "lastMessageTime" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
            "unreadCount.$uid" to 0L
        )
        for (targetUid in targetUids) {
            updateMap["unreadCount.$targetUid"] = FieldValue.increment(1)
        }
        // Idempotent commit, same contract as direct chat: client id
        // is the doc id, retry writes nothing again, the write queues
        // offline and a slow ack is honestly Queued, not Sent.
        val flightKey = "$groupId/$messageId"
        if (!sendsInFlight.add(flightKey)) {
            return Result.failure(
                IllegalStateException("Ye message already bheja ja raha hai")
            )
        }
        val outcome: SendOutcome
        try {
            val msgRef = db.collection("groups").document(groupId)
                .collection("messages").document(messageId)
            val existing = try {
                withTimeoutOrNull(5_000L) { msgRef.get().await() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                try {
                    msgRef.get(com.google.firebase.firestore.Source.CACHE).await()
                } catch (e2: CancellationException) {
                    throw e2
                } catch (e2: Exception) { null }
            }
            if (existing != null && existing.exists()) {
                if (existing.getString("senderId") != uid) {
                    return Result.failure(
                        IllegalStateException("Message id pehle se istemal me hai")
                    )
                }
                return Result.success(SendOutcome.AlreadyAccepted)
            }
            // Core message FIRST, alone (v1.8): the old atomic batch
            // meant a rules denial on the group-summary half
            // (unreadCount increments for every member) killed the
            // message/poll itself. Summary is best-effort afterwards,
            // exactly like direct chat since 1.6.
            val acked = try {
                withTimeoutOrNull(15_000L) {
                    msgRef.set(payload).await()
                    true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Commit rejected: if our message doc is in fact there
                // (create lost the race to an earlier accepted send),
                // this retry is AlreadyAccepted, not a failure.
                val nowExisting = try {
                    withTimeoutOrNull(5_000L) { msgRef.get().await() }
                } catch (e2: CancellationException) {
                    throw e2
                } catch (e2: Exception) { null } ?: try {
                    msgRef.get(
                        com.google.firebase.firestore.Source.CACHE
                    ).await()
                } catch (e2: CancellationException) {
                    throw e2
                } catch (e2: Exception) { null }
                if (nowExisting != null && nowExisting.exists() &&
                    nowExisting.getString("senderId") == uid
                ) {
                    return Result.success(SendOutcome.AlreadyAccepted)
                }
                throw e
            }
            // Best-effort summary: full payload, then reduced payload
            // (no unreadCount increments) on denial. Never fails send.
            runCatching {
                withTimeoutOrNull(5_000L) {
                    db.collection("groups").document(groupId)
                        .update(updateMap).await()
                }
            }.onFailure {
                runCatching {
                    val reduced = updateMap.filterKeys {
                        it in setOf(
                            "lastMessage", "lastMessageSenderId",
                            "lastMessageSenderName", "lastMessageTime",
                            "updatedAt"
                        )
                    }
                    db.collection("groups").document(groupId)
                        .update(reduced).await()
                }
            }
            outcome = if (acked == true) SendOutcome.Sent else SendOutcome.Queued
        } finally {
            sendsInFlight.remove(flightKey)
        }

        if (outcome == SendOutcome.Sent) try {
            if (targetUids.isNotEmpty()) {
                com.example.data.util.ChatMeCloudClient.sendPushNotification(
                    targetUserIds = targetUids,
                    title = "${groupDoc.getString("groupName") ?: "Group"}: ${sender.fullName}",
                    body = if (wasEncrypted) "🔒 New message" else pushBody,
                    data = mapOf(
                        "type" to "group_message",
                        "groupId" to groupId,
                        "groupName" to (groupDoc.getString("groupName") ?: "Group"),
                        "groupImage" to (groupDoc.getString("groupImage") ?: ""),
                        "messageId" to messageId,
                        "senderId" to uid,
                        "senderName" to sender.fullName,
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
        return Result.success(outcome)
    }

    private fun baseGroupPayload(
        sender: User,
        groupId: String,
        uid: String,
        text: String,
        clientMessageId: String = "",
        forwarded: Boolean = false
    ): MutableMap<String, Any> = mutableMapOf(
        "messageId" to (validatedClientMessageId(clientMessageId)
            ?: throw IllegalArgumentException("Galat message id")),
        "groupId" to groupId,
        "senderId" to uid,
        "senderName" to sender.fullName,
        "senderProfileImage" to sender.profileImage,
        "text" to text,
        "timestamp" to FieldValue.serverTimestamp(),
        "seen" to false,
        "delivered" to false
    ).also { payload ->
        payload["clientMessageId"] = payload["messageId"] as String
        if (forwarded) payload["forwarded"] = true
    }

    /**
     * Send a group text message. Stable [clientMessageId] makes
     * timeout/offline retries idempotent; success means sent OR
     * safely queued offline (see SendOutcome via the WithOutcome API).
     */
    suspend fun sendGroupMessage(
        sender: User,
        groupId: String,
        text: String,
        replyToMessageId: String = "",
        replyToText: String = "",
        replyToSenderName: String = "",
        viewOnce: Boolean = false,
        clientMessageId: String = "",
        forwarded: Boolean = false
    ): Result<Unit> = sendGroupMessageWithOutcome(
        sender, groupId, text, replyToMessageId, replyToText,
        replyToSenderName, viewOnce, clientMessageId, forwarded
    ).map { }

    suspend fun sendGroupMessageWithOutcome(
        sender: User,
        groupId: String,
        text: String,
        replyToMessageId: String = "",
        replyToText: String = "",
        replyToSenderName: String = "",
        viewOnce: Boolean = false,
        clientMessageId: String = "",
        forwarded: Boolean = false
    ): Result<SendOutcome> {
        return try {
            val uid = requireUserId()
            if (text.isBlank()) {
                return Result.failure(IllegalArgumentException("Message khaali hai"))
            }
            val payload = baseGroupPayload(
                sender, groupId, uid, text.trim(), clientMessageId, forwarded
            )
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
        viewOnce: Boolean = false,
        clientMessageId: String = "",
        forwarded: Boolean = false
    ): Result<Unit> = sendGroupImageMessageWithOutcome(
        sender, groupId, imageUrl, thumbnailUrl, caption,
        replyToMessageId, replyToText, replyToSenderName, viewOnce,
        clientMessageId, forwarded
    ).map { }

    suspend fun sendGroupImageMessageWithOutcome(
        sender: User,
        groupId: String,
        imageUrl: String,
        thumbnailUrl: String = imageUrl,
        caption: String = "",
        replyToMessageId: String = "",
        replyToText: String = "",
        replyToSenderName: String = "",
        viewOnce: Boolean = false,
        clientMessageId: String = "",
        forwarded: Boolean = false
    ): Result<SendOutcome> {
        return try {
            val uid = requireUserId()
            if (imageUrl.isBlank()) {
                return Result.failure(IllegalArgumentException("Photo nahi mili"))
            }
            val payload = baseGroupPayload(
                sender, groupId, uid, caption.trim(), clientMessageId, forwarded
            )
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
        viewOnce: Boolean = false,
        clientMessageId: String = "",
        forwarded: Boolean = false,
        forceMessageType: String = ""
    ): Result<Unit> = sendGroupMediaMessageWithOutcome(
        sender, groupId, fileResult, caption, replyToMessageId,
        replyToText, replyToSenderName, viewOnce, clientMessageId,
        forwarded, forceMessageType
    ).map { }

    suspend fun sendGroupMediaMessageWithOutcome(
        sender: User,
        groupId: String,
        fileResult: com.example.data.util.ChatMeFileResult,
        caption: String = "",
        replyToMessageId: String = "",
        replyToText: String = "",
        replyToSenderName: String = "",
        viewOnce: Boolean = false,
        clientMessageId: String = "",
        forwarded: Boolean = false,
        forceMessageType: String = ""
    ): Result<SendOutcome> {
        return try {
            val uid = requireUserId()
            val mediaType = if (forceMessageType.isNotBlank()) forceMessageType else when {
                fileResult.mimeType.startsWith("image/") -> "image"
                fileResult.mimeType.startsWith("video/") -> "video"
                fileResult.mimeType.startsWith("audio/") -> "audio"
                else -> "document"
            }
            val payload = baseGroupPayload(
                sender, groupId, uid, caption.trim(), clientMessageId, forwarded
            )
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
                "gif" -> "🎞 GIF"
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

    /** v1.7: group stickers (same payload shape as direct). */
    suspend fun sendGroupStickerMessage(
        sender: User,
        groupId: String,
        sticker: String,
        animated: Boolean = false,
        clientMessageId: String = ""
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (sticker.isBlank()) {
                return Result.failure(IllegalArgumentException("Sticker khaali hai"))
            }
            val payload = baseGroupPayload(
                sender, groupId, uid, sticker, clientMessageId
            )
            payload["messageType"] =
                if (animated) "animated_sticker" else "sticker"
            commitGroupMessage(
                sender, groupId, payload,
                preview = "🎭 Sticker", pushBody = "🎭 Sticker",
                encryptText = sticker
            ).map { }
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
            // Admin-only: adding someone grants them the group key and
            // history, so a random member must not add strangers.
            requireAdmin(doc, uid)
            val userRepo = UserRepository(db, appContext)
            for (targetUid in toAdd) {
                if (targetUid != uid) userRepo.requireNotBlocked(uid, targetUid)
            }
            // Transaction: membership + count + pending together, no lost updates.
            db.runTransaction { tx ->
                val snap = tx.get(ref)
                if (!snap.exists()) throw IllegalStateException("Group nahi mila")
                if (uid !in adminsOf(snap)) {
                    throw IllegalStateException("Sirf admin member add kar sakta hai")
                }
                val members = membersOf(snap)
                val updated = (members + toAdd).distinct()
                if (updated.size > 256) {
                    throw IllegalStateException("Group me zyada se zyada 256 log")
                }
                @Suppress("UNCHECKED_CAST")
                val pending = ((snap.get("pendingMembers") as? List<String>)
                    ?: emptyList()).filter { it !in toAdd }
                val updates = mutableMapOf<String, Any>(
                    "members" to updated,
                    "memberCount" to updated.size.toLong(),
                    "pendingMembers" to pending,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                // Admin adding someone back clears their removed
                // record: that is the only way a removed member
                // returns. Only touch the field when it changes.
                val removed = removedMembersOf(snap)
                if (removed.keys.any { it in toAdd }) {
                    updates["removedMembers"] =
                        removed.filterKeys { it !in toAdd }
                }
                // Stamp join time for genuinely new members only, so
                // re-adding an existing member never resets standing.
                val newlyJoined = toAdd.filter { it !in members }
                if (newlyJoined.isNotEmpty()) {
                    val now = System.currentTimeMillis()
                    updates["memberJoinedAt"] = memberJoinedAtOf(snap) +
                        newlyJoined.associateWith { now }
                }
                tx.update(ref, updates)
                null
            }.await()
            // Re-wrap the group E2EE key for new members if I have it.
            try {
                groupKey(groupId, createIfMissing = false)?.let { key ->
                    val version = groupKeyCache[cacheKey(groupId)]?.first ?: 1L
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

    /**
     * Make [memberUid] an admin ([makeAdmin] true) or remove their
     * admin rights. Admin-only, target must be a current member, the
     * group creator can never be demoted, and the last remaining
     * admin cannot be demoted (group would be left admin-less).
     * Transaction so concurrent admin changes cannot lose updates;
     * authority is rechecked on the server copy.
     */
    suspend fun setMemberAdmin(
        groupId: String,
        memberUid: String,
        makeAdmin: Boolean
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (groupId.isBlank() || memberUid.isBlank()) {
                return Result.failure(IllegalArgumentException("Galat user"))
            }
            val ref = db.collection("groups").document(groupId)
            db.runTransaction { tx ->
                val snap = tx.get(ref)
                if (!snap.exists()) throw IllegalStateException("Group nahi mila")
                val members = membersOf(snap)
                if (uid !in members || uid !in adminsOf(snap)) {
                    throw IllegalStateException("Sirf group admin ye kar sakta hai")
                }
                if (memberUid !in members) {
                    throw IllegalStateException("Ye member group me nahi hai")
                }
                if (!makeAdmin && snap.getString("createdBy") == memberUid) {
                    throw IllegalStateException(
                        "Group banane wale ka admin nahi hataya ja sakta"
                    )
                }
                // adminsOf materialises the legacy creator fallback, so
                // writing this list also upgrades old groups that had
                // no adminIds field. Stale non-member entries drop out.
                val current = adminsOf(snap).filter { it in members }
                val updated = if (makeAdmin) {
                    (current + memberUid).distinct()
                } else {
                    current.filter { it != memberUid }
                }
                if (updated.isEmpty()) {
                    throw IllegalStateException(
                        "Group me kam se kam ek admin rehna chahiye"
                    )
                }
                if (updated != current) {
                    tx.update(
                        ref,
                        mapOf(
                            "adminIds" to updated,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
                null
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, "groups/$groupId")
            Result.failure(e)
        }
    }

    /**
     * Remove [memberUid] (admin only) or leave (memberUid == me).
     *
     * Admin removal records removedMembers[memberUid] so they cannot
     * rejoin by invite code until an admin adds them back; a voluntary
     * leave records nothing. adminIds only ever loses the departing
     * member (plus stale non-member entries): nobody is promoted
     * except when the last admin departs and members remain, in which
     * case exactly one successor is promoted in the same transaction —
     * [successorUid] if the departing admin chose one who is still a
     * member, else the longest-standing remaining member. A
     * successorUid supplied when other admins remain is ignored.
     */
    suspend fun removeMemberFromGroup(
        groupId: String,
        memberUid: String,
        successorUid: String? = null
    ): Result<Unit> {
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

            // One transaction: membership/admins/pending/unread/count,
            // creator transfer, key-version bump AND the rotation claim.
            // When an admin removes someone, the remover claims the
            // rotation here — nobody else can mint a rival key at this
            // version. Authority is rechecked on the server copy.
            // Transactions cannot read queries: whether a legacy
            // (unversioned) key wrap exists is checked up front. If
            // keyVersion moves off 0 before the transaction, the
            // transaction's own version check makes this unused.
            val hasLegacyWraps = (doc.getLong("keyVersion") ?: 0L) == 0L &&
                !ref.collection("keys").limit(1).get().await().isEmpty
            var remaining: List<String> = emptyList()
            var newVersion = 0L
            var iAmRotator = false
            db.runTransaction { tx ->
                val snap = tx.get(ref)
                if (!snap.exists()) throw IllegalStateException("Group nahi mila")
                val membersNow = membersOf(snap)
                if (memberUid !in membersNow) {
                    throw IllegalStateException("Ye member group me nahi hai")
                }
                if (uid !in membersNow) {
                    throw IllegalStateException("Tum is group ke member nahi ho")
                }
                if (!isSelf && uid !in adminsOf(snap)) {
                    throw IllegalStateException("Sirf admin member hata sakta hai")
                }
                if (!isSelf && snap.getString("createdBy") == memberUid) {
                    throw IllegalStateException(
                        "Group banane wale ko nahi hataya ja sakta"
                    )
                }
                val members = membersNow.filter { it != memberUid }
                remaining = members
                // Only the departing member leaves adminIds (stale
                // non-member entries are dropped too, so a re-added
                // ex-admin never silently regains admin). The single
                // allowed addition is the last-admin handover below.
                var admins = adminsOf(snap)
                    .filter { it != memberUid && it in members }
                if (members.isNotEmpty() && admins.isEmpty()) {
                    val successor = successorUid
                        ?.takeIf { it.isNotBlank() && it in members }
                        ?: longestStandingMember(members, memberJoinedAtOf(snap))
                    admins = listOfNotNull(successor)
                }
                @Suppress("UNCHECKED_CAST")
                val pending = ((snap.get("pendingMembers") as? List<String>)
                    ?: emptyList()).filter { it != memberUid }
                val currentVersion = snap.getLong("keyVersion") ?: 0L
                // Legacy unversioned key counts as generation 1.
                newVersion = when {
                    members.isEmpty() -> 0L
                    currentVersion > 0L -> currentVersion + 1
                    hasLegacyWraps -> 2L
                    else -> 0L
                }
                iAmRotator = newVersion > 0L && !isSelf
                val updates = mutableMapOf<String, Any>(
                    "members" to members,
                    "memberCount" to members.size.toLong(),
                    "adminIds" to admins,
                    "pendingMembers" to pending,
                    "unreadCount.$memberUid" to FieldValue.delete(),
                    "typing.$memberUid" to FieldValue.delete(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (snap.getString("createdBy") == memberUid) {
                    // Transfer creator so the leaver cannot regain admin.
                    updates["createdBy"] =
                        admins.firstOrNull() ?: members.firstOrNull() ?: ""
                }
                // Removed-by-admin record blocks invite rejoin until an
                // admin adds them back. A voluntary leave records
                // nothing, and clears any stale record of my own (I am
                // a member right now, so it cannot be a live ban).
                // Field only written when it actually changes, so old
                // groups without it stay untouched on plain leaves.
                val removed = removedMembersOf(snap)
                if (!isSelf) {
                    updates["removedMembers"] = removed + (memberUid to mapOf(
                        "removedAt" to System.currentTimeMillis(),
                        "removedBy" to uid
                    ))
                } else if (memberUid in removed) {
                    updates["removedMembers"] = removed - memberUid
                }
                val joinedAt = memberJoinedAtOf(snap)
                if (memberUid in joinedAt) {
                    updates["memberJoinedAt"] = joinedAt - memberUid
                }
                if (newVersion > 0L) {
                    updates["keyVersion"] = newVersion
                    updates["keyRotationPending"] = true
                    updates["keyRotationClaimBy"] = if (iAmRotator) uid else ""
                    updates["keyRotationClaimedAt"] =
                        if (iAmRotator) System.currentTimeMillis() else 0L
                }
                tx.update(ref, updates)
                null
            }.await()

            // Removed member's wraps (current + archives) are deleted.
            try {
                ref.collection("keys").document(memberUid).delete().await()
                var passes = 0
                while (passes < 5) {
                    passes++
                    val archives = ref.collection("keys")
                        .whereEqualTo("uid", memberUid).limit(400).get().await()
                    if (archives.isEmpty) break
                    val batch = db.batch()
                    archives.documents.forEach { batch.delete(it.reference) }
                    batch.commit().await()
                    if (archives.size() < 400) break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("GroupRepo", "Wrap delete skipped: ${e.message}")
            }

            if (remaining.isEmpty()) {
                deleteGroupInternal(groupId, doc.getString("inviteCode").orEmpty())
                groupKeyCache.remove(cacheKey(groupId))
                groupVersionKeyCache.remove(cacheKey(groupId))
                return Result.success(Unit)
            }

            if (iAmRotator && appContext != null) {
                // I claimed this version in the removal transaction:
                // mint + wrap for remaining members only, then clear
                // my claim. Members missing a wrap are retried by
                // ensureGroupKeyShared. If I die mid-wrap, the stale
                // takeover bumps the version instead of split-braining.
                val newKey = com.example.data.util.E2eeManager.newGroupKey()
                cacheGroupKey(groupId, newVersion, newKey)
                wrapGroupKeyForMembers(groupId, newKey, newVersion, remaining)
                clearKeyClaim(groupId, newVersion)
            } else if (isSelf) {
                groupKeyCache.remove(cacheKey(groupId))
                groupVersionKeyCache.remove(cacheKey(groupId))
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, "groups/$groupId")
            Result.failure(e)
        }
    }

    /**
     * Leave the group. If I am the last admin and members remain,
     * [successorUid] (chosen in the UI) is promoted in the same
     * transaction; without a valid choice the longest-standing
     * remaining member is promoted. Otherwise adminIds only loses me.
     */
    suspend fun leaveGroup(
        groupId: String,
        successorUid: String? = null
    ): Result<Unit> {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return Result.failure(e)
        }
        return removeMemberFromGroup(groupId, uid, successorUid)
    }

    private suspend fun deleteGroupInternal(groupId: String, inviteCode: String) {
        val ref = db.collection("groups").document(groupId)
        // Block sends while deleting so messages cannot be recreated
        // after the sweep.
        try {
            ref.update(
                mapOf(
                    "deleting" to true,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Deleting flag skipped: ${e.message}")
        }
        for (sub in listOf("messages", "keys")) {
            var passes = 0
            while (passes < 20) {
                passes++
                val docs = ref.collection(sub).limit(400).get().await()
                if (docs.isEmpty) break
                val batch = db.batch()
                docs.documents.forEach { batch.delete(it.reference) }
                batch.commit().await()
                if (docs.size() < 400) break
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
        groupKeyCache.remove(cacheKey(groupId))
        groupVersionKeyCache.remove(cacheKey(groupId))
    }

    suspend fun deleteGroup(groupId: String): Result<Unit> {
        return try {
            val uid = requireUserId()
            val doc = groupDocOrThrow(groupId)
            requireAdmin(doc, uid)
            deleteGroupInternal(groupId, doc.getString("inviteCode").orEmpty())
            groupKeyCache.remove(cacheKey(groupId))
            groupVersionKeyCache.remove(cacheKey(groupId))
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

    /** Returns Result so UI can surface failure (was silent Unit). */
    suspend fun toggleGroupReaction(
        groupId: String, message: GroupMessage, emoji: String
    ): Result<Unit> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Login nahi hai"))
        val messageId = message.messageId.ifBlank { message.id }
        if (groupId.isBlank() || messageId.isBlank() || emoji.isBlank() ||
            message.deleted
        ) return Result.failure(IllegalArgumentException("Reaction nahi lag sakta"))
        val ref = db.collection("groups").document(groupId)
            .collection("messages").document(messageId)
        return try {
            requireMember(groupDocOrThrow(groupId), uid)
            db.runTransaction { tx ->
                val doc = tx.get(ref)
                if (!doc.exists() || doc.getBoolean("deleted") == true) {
                    throw IllegalStateException("Message nahi mila")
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
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Reaction failed: ${e.message}")
            Result.failure(e)
        }
    }

    /**
     * Edit own group message (15-minute cap for normal edits).
     * [liveLocationUpdate]: live-location path only, bypasses the age
     * cap when both old and new text are encoded location messages
     * (v1.8; see ChatRepository.editMessage).
     */
    suspend fun editGroupMessage(
        groupId: String,
        message: GroupMessage,
        newText: String,
        liveLocationUpdate: Boolean = false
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
            if (message.messageType == "poll") {
                return Result.failure(
                    IllegalStateException("Poll edit nahi hota")
                )
            }
            if (newText.isBlank()) {
                return Result.failure(IllegalArgumentException("Message khaali nahi ho sakta"))
            }
            if (message.decryptFailed || newText.trim() == "🔒 Encrypted message") {
                return Result.failure(
                    IllegalStateException("Encrypted message abhi khul nahi raha, edit nahi hoga")
                )
            }
            if (liveLocationUpdate) {
                val oldLoc = com.example.data.util.V17Clients
                    .parseLocationMessage(message.text)
                val newLoc = com.example.data.util.V17Clients
                    .parseLocationMessage(newText)
                if (oldLoc == null || newLoc == null) {
                    return Result.failure(
                        IllegalStateException("Live location update nahi ho paya")
                    )
                }
            } else {
                val sentAt = message.timestamp?.toDate()?.time
                if (sentAt != null &&
                    System.currentTimeMillis() - sentAt > 15 * 60_000L
                ) {
                    return Result.failure(
                        IllegalStateException("Message sirf 15 minute ke andar edit hota hai")
                    )
                }
            }
            requireMember(groupDocOrThrow(groupId), uid)
            val payload = mutableMapOf<String, Any>(
                "text" to newText.trim(), "edited" to true
            )
            val encrypted = applyGroupEncryption(groupId, payload, newText.trim())
            if (!encrypted) {
                payload["encrypted"] = false
                payload["encText"] = ""
                payload["encIv"] = ""
            }
            val msgRef = db.collection("groups").document(groupId)
                .collection("messages").document(messageId)
            val groupRef = db.collection("groups").document(groupId)
            // Transactions cannot read queries: latest-check just
            // before, preview write guarded by updatedAt inside.
            val previewStamp = groupRef.get().await().getTimestamp("updatedAt")
            val isLatestMessage = groupRef.collection("messages")
                .orderBy("timestamp", Query.Direction.DESCENDING).limit(1)
                .get().await().documents.firstOrNull()?.id == messageId
            db.runTransaction { tx ->
                val doc = tx.get(msgRef)
                if (!doc.exists() || doc.getString("senderId") != uid ||
                    doc.getBoolean("deleted") == true ||
                    doc.getString("messageType") == "poll"
                ) {
                    throw IllegalStateException("Message edit nahi ho sakta")
                }
                val groupNow = tx.get(groupRef)
                tx.update(msgRef, payload)
                if (isLatestMessage &&
                    groupNow.getTimestamp("updatedAt") == previewStamp
                ) {
                    tx.update(
                        groupRef,
                        mapOf(
                            "lastMessage" to when {
                                encrypted -> "🔒 Message"
                                liveLocationUpdate -> "📍 Live location"
                                else -> newText.trim().take(120)
                            },
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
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
            requireMember(groupDocOrThrow(groupId), uid)
            val msgRef = db.collection("groups").document(groupId)
                .collection("messages").document(messageId)
            val groupRef = db.collection("groups").document(groupId)
            // Transactions cannot read queries: latest-check just
            // before, preview write guarded by updatedAt inside.
            val previewStamp = groupRef.get().await().getTimestamp("updatedAt")
            val isLatestMessage = groupRef.collection("messages")
                .orderBy("timestamp", Query.Direction.DESCENDING).limit(1)
                .get().await().documents.firstOrNull()?.id == messageId
            db.runTransaction { tx ->
                val doc = tx.get(msgRef)
                if (!doc.exists() || doc.getString("senderId") != uid) {
                    throw IllegalStateException("Message delete nahi ho sakta")
                }
                val groupNow = tx.get(groupRef)
                tx.update(
                    msgRef,
                    mapOf(
                        "deleted" to true, "text" to "", "encText" to "",
                        "encIv" to "", "encrypted" to false,
                        "imageUrl" to "", "thumbnailUrl" to "", "fileUrl" to "",
                        "streamUrl" to "", "downloadUrl" to "",
                        "replyToText" to "", "fileId" to "", "fileName" to "",
                        "mimeType" to "", "fileSize" to 0L, "duration" to 0L,
                        "pollQuestion" to "", "pollOptions" to emptyList<String>(),
                        "pollVotes" to emptyMap<String, Long>(),
                        "reactions" to emptyMap<String, String>()
                    )
                )
                if (isLatestMessage &&
                    groupNow.getTimestamp("updatedAt") == previewStamp
                ) {
                    tx.update(
                        groupRef,
                        mapOf(
                            "lastMessage" to "Message deleted",
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
                null
            }.await()
            try {
                val quoting = groupRef.collection("messages")
                    .whereEqualTo("replyToMessageId", messageId)
                    .limit(400).get().await()
                val docs = quoting.documents
                    .filter { it.getBoolean("deleted") != true }
                if (docs.isNotEmpty()) {
                    val batch = db.batch()
                    docs.forEach {
                        batch.update(it.reference, "replyToText", "Deleted message")
                    }
                    batch.commit().await()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("GroupRepo", "Quote scrub skipped: ${e.message}")
            }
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
            requireMember(groupDocOrThrow(groupId), uid)
            db.collection("groups").document(groupId)
                .collection("messages").document(messageId)
                .update("viewedBy", FieldValue.arrayUnion(uid)).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "View-once mark failed: ${e.message}")
        }
    }

    private suspend fun refreshGroupPreview(groupId: String) {
        try {
            val groupRef = db.collection("groups").document(groupId)
            val latest = groupRef.collection("messages")
                .orderBy("timestamp", Query.Direction.DESCENDING)
                .limit(1).get().await()
                .documents.firstOrNull()
            val preview = when {
                latest == null -> ""
                latest.getBoolean("deleted") == true -> "Message deleted"
                latest.getBoolean("encrypted") == true -> "🔒 Message"
                else -> when (latest.getString("messageType")) {
                    "image" -> "📷 Photo"
                    "video" -> "🎥 Video"
                    "audio" -> "🎵 Voice"
                    "document" -> "📄 Document"
                    "poll" -> "📊 Poll"
                    else -> latest.getString("text").orEmpty().take(120)
                }
            }
            val groupDoc = groupRef.get().await()
            if (groupDoc.exists() && groupDoc.getString("lastMessage") != preview) {
                groupRef.update(
                    mapOf(
                        "lastMessage" to preview,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Preview refresh skipped: ${e.message}")
        }
    }

    suspend fun cleanupExpiredGroupMessages(groupId: String) {
        if (groupId.isBlank()) return
        var deletedAny = false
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
                deletedAny = true
                if (expired.size() < 400) return
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("GroupRepo", "Expiry cleanup skipped: ${e.message}")
        }
        if (deletedAny) refreshGroupPreview(groupId)
    }

    // ---- Batch C: polls, admin permissions, invite/join approval ----

    suspend fun createPoll(
        groupId: String, question: String, options: List<String>,
        clientMessageId: String = "",
        multiChoice: Boolean = false
    ): Result<Unit> = createPollWithOutcome(
        groupId, question, options, clientMessageId, multiChoice
    ).map { }

    suspend fun createPollWithOutcome(
        groupId: String, question: String, options: List<String>,
        clientMessageId: String = "",
        multiChoice: Boolean = false
    ): Result<SendOutcome> {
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
            val sender = User(
                uid = uid,
                fullName = me.getString("fullName") ?: "",
                profileImage = me.getString("profileImage") ?: ""
            )
            val payload = baseGroupPayload(
                sender, groupId, uid, question.trim().take(300), clientMessageId
            )
            payload["messageType"] = "poll"
            payload["pollQuestion"] = question.trim().take(300) +
                if (multiChoice) "\u2063multi" else ""
            payload["pollOptions"] = clean
            payload["pollVotes"] = emptyMap<String, Long>()
            // Generic preview/push: poll question never leaks into the
            // chat list or notification. Poll body itself is still
            // plaintext (encryption deferred, needs UI/model design).
            commitGroupMessage(
                sender, groupId, payload,
                preview = "📊 Poll", pushBody = "📊 New poll",
                encryptText = ""
            )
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
                val isMulti = (doc.getString("pollQuestion") ?: "")
                    .endsWith("\u2063multi")
                if (isMulti) {
                    val current = votes[uid] ?: 0L
                    val updated = current xor (1L shl optionIndex)
                    if (updated == 0L) {
                        tx.update(ref, "pollVotes.$uid", FieldValue.delete())
                    } else {
                        tx.update(ref, "pollVotes.$uid", updated)
                    }
                } else if (votes[uid] == optionIndex.toLong()) {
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
                    // Repairing a missing lookup resurrects the code, so
                    // it is admin-only: a revoked code stays revoked
                    // for non-admins.
                    if (!isAdmin(doc, uid)) {
                        return Result.failure(
                            IllegalStateException("Invite code admin se dobara banwao")
                        )
                    }
                    db.collection("groupInvites").document(existing).set(
                        mapOf(
                            "groupId" to groupId,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "expiresAt" to com.google.firebase.Timestamp(
                                java.util.Date(
                                    System.currentTimeMillis() + 7L * 24 * 3600_000L
                                )
                            )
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
                            "createdAt" to FieldValue.serverTimestamp(),
                            "expiresAt" to com.google.firebase.Timestamp(
                                java.util.Date(
                                    System.currentTimeMillis() + 7L * 24 * 3600_000L
                                )
                            )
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
                // Removed by an admin: invite code (the app's only
                // join path) does not bring them back, with approval
                // on or off — only an admin adding them does. Checked
                // on the transaction copy so a removal racing this
                // join still wins.
                if (uid in removedMembersOf(snap)) {
                    throw IllegalStateException(
                        "Tumhe is group se remove kiya gaya tha. " +
                            "Admin dobara add kare tabhi join hoga."
                    )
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
                            "memberJoinedAt" to memberJoinedAtOf(snap) +
                                (uid to System.currentTimeMillis()),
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
                if (uid !in adminsOf(snap)) {
                    throw IllegalStateException("Sirf admin approve kar sakta hai")
                }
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
                    val updates = mutableMapOf<String, Any>(
                        "pendingMembers" to pending.filter { it != memberUid },
                        "members" to updated,
                        "memberCount" to updated.size.toLong(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                    // Approving is an admin adding them back: clear any
                    // removed record (e.g. pending entry predating the
                    // removal) and stamp the join.
                    val removed = removedMembersOf(snap)
                    if (memberUid in removed) {
                        updates["removedMembers"] = removed - memberUid
                    }
                    if (memberUid !in members) {
                        updates["memberJoinedAt"] = memberJoinedAtOf(snap) +
                            (memberUid to System.currentTimeMillis())
                    }
                    tx.update(ref, updates)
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
                        val version = groupKeyCache[cacheKey(groupId)]?.first ?: 1L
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
