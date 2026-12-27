package com.example.data.repository

import android.content.Context
import com.example.R
import com.example.data.model.Chat
import com.example.data.model.Message
import com.example.data.model.SendOutcome
import com.example.data.model.Status
import com.example.data.model.User
import com.example.data.util.OperationType
import com.example.data.util.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class ChatRepository(
    private val db: FirebaseFirestore,
    private val appContext: Context? = null
) {

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        ),
        context.applicationContext
    )

    companion object {
        /** A typing heartbeat counts as "typing now" for this long. */
        const val TYPING_FRESH_MS = 6_000L
    }

    // "myUid|chatId" -> (partnerPublicKey, sharedKey); uid-keyed so an
    // account switch in the same process never serves the previous
    // account's derived key. Concurrent: collectors + send scopes race.
    private val partnerKeyCache =
        ConcurrentHashMap<String, Pair<String, javax.crypto.spec.SecretKeySpec>>()
    private val partnerKeyMissAt = ConcurrentHashMap<String, Long>()
    private val decryptRefreshAt = ConcurrentHashMap<String, Long>()
    private val sendsInFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()
    // Legacy-chat typing membership cache ("uid|chatId" -> verifiedAtMs),
    // so a typing heartbeat does not cost a chat-doc read every time.
    private val typingMemberVerifiedAt = ConcurrentHashMap<String, Long>()

    // v1.8: typing failures were swallowed by the UI runCatching, so a
    // PERMISSION_DENIED heartbeat was invisible. Log to ErrorLog (via
    // handleFirestoreError, code only) at most once a minute per code
    // so the 3s heartbeat cannot flood the 50-entry log.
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
            handleFirestoreError(e, OperationType.UPDATE, "chats")
        }
    }
    // "uid|chatId" -> (typing, lastSuccessfulWriteMs): heartbeat dedupe.
    private val typingLastWrite =
        ConcurrentHashMap<String, Pair<Boolean, Long>>()
    // Bumped by acknowledgePartnerKeyChange so key-state observers
    // re-emit immediately instead of waiting for a partner-doc change.
    private val partnerKeyAckVersion = MutableStateFlow(0L)

    /** ECDH shared key with the chat partner, or null until they publish a public key. */
    private suspend fun partnerSharedKey(
        chatId: String,
        forceRefresh: Boolean = false
    ): javax.crypto.spec.SecretKeySpec? {
        val ctx = appContext ?: return null
        val uid = auth.currentUser?.uid ?: return null
        val partnerUid = chatId.split("_").firstOrNull { it != uid && it.isNotBlank() }
            ?: return null
        val cacheKey = "$uid|$chatId"
        if (!forceRefresh) {
            partnerKeyCache[cacheKey]?.let { return it.second }
            val missAt = partnerKeyMissAt[cacheKey] ?: 0L
            if (System.currentTimeMillis() - missAt < 60_000L) return null
        }
        // A fetch FAILURE is not a key removal: never evict a known
        // shared key (or start a 60 s miss) because one refresh hit a
        // network error — that made every later message undecryptable
        // and every send fail for a minute. Only an authoritative
        // successful read with a blank/missing publicKey evicts.
        var fetchFailed = false
        val partnerDoc = try {
            db.collection("users").document(partnerUid).get().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fetchFailed = true
            null
        }
        if (fetchFailed) {
            // Serve the known key; with none cached, return null
            // WITHOUT a miss stamp so the next attempt retries.
            return partnerKeyCache[cacheKey]?.second
        }
        val pub = partnerDoc?.getString("publicKey").orEmpty()
        if (pub.isNotBlank()) {
            // Records first sighting; flags a changed key (reinstall /
            // new phone / substitution) for the UI notice.
            com.example.data.util.E2eeManager.notePartnerKey(ctx, partnerUid, pub)
        }
        if (pub.isBlank()) {
            partnerKeyCache.remove(cacheKey)
            partnerKeyMissAt[cacheKey] = System.currentTimeMillis()
            return null
        }
        partnerKeyCache[cacheKey]?.let { (cachedPub, cachedKey) ->
            if (cachedPub == pub) return cachedKey
        }
        val key = com.example.data.util.E2eeManager.sharedKey(ctx, pub)
        if (key == null) {
            partnerKeyMissAt[cacheKey] = System.currentTimeMillis()
            // Keep serving the previously derived key (it still opens
            // older messages) rather than dropping to undecryptable.
            return partnerKeyCache[cacheKey]?.second
        }
        partnerKeyCache[cacheKey] = pub to key
        partnerKeyMissAt.remove(cacheKey)
        return key
    }

    private suspend fun disappearingSeconds(chatId: String): Long = chatFlags(chatId).first

    /** (disappearingSeconds, vanishMode) for a chat, one doc read. */
    private suspend fun chatFlags(chatId: String): Pair<Long, Boolean> = try {
        val doc = db.collection("chats").document(chatId).get().await()
        (doc.getLong("disappearingSeconds") ?: 0L) to (doc.getBoolean("vanishMode") ?: false)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) { 0L to false }

    private fun applyVanish(payload: MutableMap<String, Any>, vanish: Boolean) {
        if (vanish) payload["vanish"] = true
    }

    /**
     * Daily streak: a day counts when BOTH participants messaged that local
     * date. Stored on the chat doc (streakDays/streakCount/streakLastDate).
     */
    private suspend fun updateStreak(chatId: String) {
        try {
            val uid = requireUserId()
            // One agreed timezone (UTC) so partners in different zones
            // count the same "today".
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            fmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
            val today = fmt.format(java.util.Date())
            val cal = java.util.Calendar.getInstance(
                java.util.TimeZone.getTimeZone("UTC")
            )
            cal.add(java.util.Calendar.DAY_OF_YEAR, -1)
            val yesterday = fmt.format(cal.time)
            val ref = db.collection("chats").document(chatId)
            db.runTransaction { tx ->
                val snap = tx.get(ref)
                val participants = (snap.get("participants") as? List<*>)
                    ?.mapNotNull { it?.toString() } ?: emptyList()
                @Suppress("UNCHECKED_CAST")
                val days = ((snap.get("streakDays") as? Map<String, List<String>>) ?: emptyMap())
                    .toMutableMap()
                val todayUids = (days[today] ?: emptyList()).toMutableSet()
                todayUids.add(uid)
                days[today] = todayUids.toList()
                // Prune older than yesterday to keep the doc small.
                days.keys.retainAll(setOf(today, yesterday))
                val updates = mutableMapOf<String, Any>("streakDays" to days)
                val lastDate = snap.getString("streakLastDate").orEmpty()
                val bothToday = participants.size >= 2 && todayUids.containsAll(participants)
                if (bothToday && lastDate != today) {
                    val prev = snap.getLong("streakCount") ?: 0L
                    updates["streakCount"] = if (lastDate == yesterday) prev + 1 else 1L
                    updates["streakLastDate"] = today
                }
                tx.update(ref, updates)
                null
            }.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "Streak update skipped: ${e.message}")
        }
    }

    /** Encrypts [text] into payload when a partner key exists. Returns true if encrypted. */
    private suspend fun applyEncryption(
        chatId: String,
        payload: MutableMap<String, Any>,
        text: String
    ): Boolean {
        if (text.isBlank()) return false
        val key = partnerSharedKey(chatId)
        if (key == null) {
            // Never silently downgrade: if this partner ever had a key
            // on this device, a missing key now means fetch failure or
            // key removal — fail retryably instead of sending plaintext.
            val ctx = appContext
            val uid = auth.currentUser?.uid
            val partnerUid = if (uid == null) null else
                chatId.split("_").firstOrNull { it != uid && it.isNotBlank() }
            if (ctx != null && partnerUid != null &&
                com.example.data.util.E2eeManager.hasRecordedPartnerKey(ctx, partnerUid)
            ) {
                throw IllegalStateException(
                    "Encryption key abhi load nahi hui. Internet check karke dobara try karo."
                )
            }
            return false
        }
        val enc = com.example.data.util.E2eeManager.encrypt(key, text)
        payload["text"] = ""
        payload["encrypted"] = true
        payload["encText"] = enc.cipherB64
        payload["encIv"] = enc.ivB64
        payload["replyToText"] = if ((payload["replyToText"] as? String).isNullOrBlank()) "" else "🔒"
        return true
    }

    private fun applyExpiry(payload: MutableMap<String, Any>, seconds: Long) {
        if (seconds > 0) {
            payload["expiresAt"] = com.google.firebase.Timestamp(
                java.util.Date(System.currentTimeMillis() + seconds * 1000)
            )
        }
    }

    /** True when the partner's E2EE key changed vs this device's record. */
    fun partnerKeyChanged(chatId: String): Boolean {
        val ctx = appContext ?: return false
        val uid = auth.currentUser?.uid ?: return false
        val partnerUid = chatId.split("_").firstOrNull { it != uid && it.isNotBlank() }
            ?: return false
        return com.example.data.util.E2eeManager.partnerKeyChanged(ctx, partnerUid)
    }

    fun acknowledgePartnerKeyChange(chatId: String) {
        val ctx = appContext ?: return
        val uid = auth.currentUser?.uid ?: return
        val partnerUid = chatId.split("_").firstOrNull { it != uid && it.isNotBlank() }
            ?: return
        com.example.data.util.E2eeManager.acknowledgePartnerKeyChange(ctx, partnerUid)
        // Wake observePartnerKeyState/Changed collectors at once.
        partnerKeyAckVersion.value = partnerKeyAckVersion.value + 1
    }

    /**
     * Key-change warning state for the chat UI (bug 9 repo side).
     * [changed] is true when the partner's published key differs from
     * the key first recorded on this device; [fingerprint] is the
     * safety number of the partner's CURRENT key ("" if unknown).
     * UI: render a banner when [changed], offer
     * [acknowledgePartnerKeyChange] to dismiss it.
     */
    data class PartnerKeyState(
        val changed: Boolean,
        val fingerprint: String,
        val partnerUid: String?
    )

    private fun partnerUidOf(chatId: String): String? {
        val uid = auth.currentUser?.uid ?: return null
        return chatId.split("_").firstOrNull { it != uid && it.isNotBlank() }
    }

    /** One-shot [PartnerKeyState] (fetches the partner doc). */
    suspend fun partnerKeyState(chatId: String): PartnerKeyState =
        PartnerKeyState(
            changed = partnerKeyChanged(chatId),
            fingerprint = partnerKeyFingerprint(chatId),
            partnerUid = partnerUidOf(chatId)
        )

    /**
     * Live [PartnerKeyState]: re-emits when the partner publishes a
     * (new) key and immediately after [acknowledgePartnerKeyChange].
     * Observing also records the partner key on this device (same as
     * a send/decrypt would), so a change is flagged even if no
     * message arrives first. Never errors: listener failures emit the
     * last known state and resubscribe.
     */
    fun observePartnerKeyState(chatId: String): Flow<PartnerKeyState> {
        val partnerUid = partnerUidOf(chatId)
            ?: return flowOf(PartnerKeyState(false, "", null))
        val uid = auth.currentUser?.uid.orEmpty()
        val initial = PartnerKeyState(partnerKeyChanged(chatId), "", partnerUid)
        return combine(
            db.collection("users").document(partnerUid).snapshots(),
            partnerKeyAckVersion
        ) { snapshot, _ ->
            val pub = if (snapshot.exists()) {
                snapshot.getString("publicKey").orEmpty()
            } else ""
            val ctx = appContext
            if (ctx != null && pub.isNotBlank()) {
                com.example.data.util.E2eeManager
                    .notePartnerKey(ctx, partnerUid, pub)
            }
            val effectivePub = pub.ifBlank {
                partnerKeyCache["$uid|$chatId"]?.first.orEmpty()
            }
            PartnerKeyState(
                changed = partnerKeyChanged(chatId),
                fingerprint = com.example.data.util.E2eeManager
                    .keyFingerprint(effectivePub),
                partnerUid = partnerUid
            )
        }.distinctUntilChanged()
            .retryListenerErrors("users/$partnerUid", initial)
    }

    /** Live key-change flag only; see [observePartnerKeyState]. */
    fun observePartnerKeyChanged(chatId: String): Flow<Boolean> =
        observePartnerKeyState(chatId).map { it.changed }
            .distinctUntilChanged()

    /** Partner safety-number fingerprint for manual verification UI. */
    suspend fun partnerKeyFingerprint(chatId: String): String {
        val uid = auth.currentUser?.uid ?: return ""
        val partnerUid = partnerUidOf(chatId) ?: return ""
        val pub = try {
            db.collection("users").document(partnerUid).get().await()
                .getString("publicKey").orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { "" }
        // Fetch failure must not blank a known safety number.
        val effectivePub = pub.ifBlank {
            partnerKeyCache["$uid|$chatId"]?.first.orEmpty()
        }
        return com.example.data.util.E2eeManager.keyFingerprint(effectivePub)
    }

    /**
     * Block enforcement for direct sends: fails closed. If either side
     * blocked the other (or the block lists cannot be read) the send
     * throws and NO message is written.
     */
    private suspend fun ensureNotBlockedForChat(chatId: String, uid: String) {
        val partnerUid = chatId.split("_").firstOrNull { it != uid && it.isNotBlank() }
            ?: return // legacy chat id shape: partner not derivable
        UserRepository(db, appContext).requireNotBlocked(uid, partnerUid)
    }

    /** Valid client message id, or a fresh UUID when blank; null if invalid. */
    private fun validatedClientMessageId(clientMessageId: String): String? {
        val id = clientMessageId.trim()
        if (id.isEmpty()) return UUID.randomUUID().toString()
        if (id.length > 128 || id == "." || id == ".." ||
            !id.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }
        ) return null
        return id
    }

    /**
     * Idempotent message+summary commit. The client message id IS the
     * Firestore doc id: a retry first checks for the existing doc and
     * writes nothing again (no duplicate, no double unread increment,
     * edited/deleted state never overwritten). A batch (not a
     * transaction) is used so the write still queues in Firestore's
     * persistent offline queue; if the server does not ack within
     * 15 s the outcome is honestly [SendOutcome.Queued], not "sent".
     * Failure means nothing was queued and the composer must keep text.
     */
    private suspend fun commitDirectMessage(
        chatId: String,
        uid: String,
        messageId: String,
        payload: Map<String, Any>,
        updatePayload: Map<String, Any>
    ): SendOutcome {
        val flightKey = "$chatId/$messageId"
        if (!sendsInFlight.add(flightKey)) {
            throw IllegalStateException("Ye message already bheja ja raha hai")
        }
        try {
            val msgRef = db.collection("chats").document(chatId)
                .collection("messages").document(messageId)
            // Existence pre-check. A TIMEOUT is inconclusive, exactly
            // like an exception: fall back to the local cache (which
            // holds our own queued write on a retry) instead of
            // treating "no answer" as "does not exist".
            var existing = try {
                withTimeoutOrNull(5_000L) { msgRef.get().await() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { null }
            if (existing == null) {
                existing = try {
                    msgRef.get(com.google.firebase.firestore.Source.CACHE).await()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) { null }
            }
            if (existing != null && existing.exists()) {
                if (existing.getString("senderId") != uid) {
                    throw IllegalStateException("Message id pehle se istemal me hai")
                }
                return SendOutcome.AlreadyAccepted
            }
            // Core message FIRST, alone. The old atomic batch meant a
            // rules denial on the chat-summary half (unreadCount
            // increment for the partner, typing/unreadClearedAt fields)
            // killed the message itself — video evidence 1.6: every
            // send failed while reads worked. Summary is now
            // best-effort after the message is accepted/queued.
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
                    msgRef.get(com.google.firebase.firestore.Source.CACHE).await()
                } catch (e2: CancellationException) {
                    throw e2
                } catch (e2: Exception) { null }
                if (nowExisting != null && nowExisting.exists() &&
                    nowExisting.getString("senderId") == uid
                ) {
                    return SendOutcome.AlreadyAccepted
                }
                throw e
            }
            // Best-effort summary: full payload, then reduced legacy
            // payload on denial. Never fails the send.
            runCatching {
                withTimeoutOrNull(5_000L) {
                    db.collection("chats").document(chatId)
                        .update(updatePayload).await()
                }
            }.onFailure {
                runCatching {
                    val reduced = updatePayload.filterKeys {
                        it in setOf("lastMessage", "lastMessageSenderId",
                            "lastMessageTime", "updatedAt")
                    }
                    db.collection("chats").document(chatId)
                        .set(reduced, SetOptions.merge()).await()
                }
            }
            return if (acked == true) SendOutcome.Sent else SendOutcome.Queued
        } finally {
            sendsInFlight.remove(flightKey)
        }
    }

    private val auth = Firebase.auth

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    fun observeUserChats(uid: String): Flow<List<Chat>> = flow {
        var last: List<Chat> = emptyList()
        var retryDelayMs = 3_000L
        while (true) {
            try {
                emitAll(
                    db.collection("chats")
                        .whereArrayContains("participants", uid)
                        .snapshots()
                        .map { snapshot ->
                            val list = snapshot.documents.mapNotNull { doc ->
                                runCatching { doc.toObject(Chat::class.java) }
                                    .getOrNull()?.let {
                                        if (it.chatId.isBlank()) it.copy(chatId = doc.id) else it
                                    }
                            }.distinctBy { it.chatId }
                                .map { chat ->
                                    // Locked-chat preview masking at the
                                    // read boundary: list/search/friends
                                    // UI only ever sees the masked text.
                                    val locked = appContext?.let {
                                        com.example.data.util.BatchCPrefs
                                            .chatLocked(it, chat.chatId)
                                    } == true
                                    val partnerUid = chat.participants
                                        .firstOrNull { it != uid && it.isNotBlank() }
                                    val keyChanged = appContext != null &&
                                        partnerUid != null &&
                                        com.example.data.util.E2eeManager
                                            .partnerKeyChanged(appContext, partnerUid)
                                    chat.withMaskedPreview(locked)
                                        .copy(partnerKeyChanged = keyChanged)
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
                handleFirestoreError(e, OperationType.LIST, "chats")
                emit(last)
                delay(retryDelayMs)
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(60_000L)
            }
        }
    }

    /**
     * Fill only missing/blank participantDetails fields from [supplied];
     * an existing non-blank name/avatar/userId is never overwritten by
     * a possibly stale caller-supplied snapshot (bug 10). Profile
     * changes propagate via the profile-sync paths, not chat opening.
     */
    private fun mergedParticipantDetails(
        existing: Any?,
        supplied: Map<String, Map<String, String>>
    ): Map<String, Map<String, String>> {
        @Suppress("UNCHECKED_CAST")
        val existingMap = (existing as? Map<String, Map<String, Any?>>)
            ?: emptyMap()
        val result = mutableMapOf<String, Map<String, String>>()
        for ((memberUid, suppliedEntry) in supplied) {
            val existingEntry = existingMap[memberUid] ?: emptyMap()
            result[memberUid] = suppliedEntry.mapValues { (field, value) ->
                val current = existingEntry[field]?.toString().orEmpty()
                if (current.isNotBlank()) current else value
            }
        }
        // Keep entries for anyone not in [supplied] untouched.
        for ((memberUid, existingEntry) in existingMap) {
            if (memberUid !in result) {
                result[memberUid] = existingEntry.mapValues {
                    it.value?.toString().orEmpty()
                }
            }
        }
        return result
    }

    suspend fun getOrCreateChat(currentUser: User, partner: User): Result<String> {
        return try {
            val uid = requireUserId()
            if (partner.uid.isBlank() || partner.uid == uid ||
                (currentUser.uid.isNotBlank() && currentUser.uid != uid)
            ) {
                return Result.failure(IllegalArgumentException("Galat user"))
            }
            val participants = listOf(uid, partner.uid).sorted()
            val chatId = "${participants[0]}_${participants[1]}"
            val chatRef = db.collection("chats").document(chatId)
            val participantDetails = mapOf(
                uid to mapOf(
                    "name" to currentUser.fullName,
                    "userId" to currentUser.userId,
                    "profileImage" to currentUser.profileImage
                ),
                partner.uid to mapOf(
                    "name" to partner.fullName,
                    "userId" to partner.userId,
                    "profileImage" to partner.profileImage
                )
            )
            // Bounded read with cache fallback: opening a chat must not
            // hang offline. Timeout/exception = inconclusive, not
            // "chat does not exist".
            var existingChat = try {
                withTimeoutOrNull(5_000L) { chatRef.get().await() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { null }
            if (existingChat == null) {
                existingChat = try {
                    chatRef.get(
                        com.google.firebase.firestore.Source.CACHE
                    ).await()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) { null }
            }
            if (existingChat != null && existingChat.exists()) {
                // Existing chat opens even offline / blocked (history
                // and unblock stay reachable; send paths enforce the
                // block). The fill-blank details merge is best effort
                // only — its failure never blocks opening local history.
                try {
                    withTimeoutOrNull(5_000L) {
                        db.runTransaction { tx ->
                            val doc = tx.get(chatRef)
                            if (doc.exists()) {
                                tx.set(
                                    chatRef,
                                    mapOf(
                                        "participants" to participants,
                                        "participantDetails" to
                                            mergedParticipantDetails(
                                                doc.get("participantDetails"),
                                                participantDetails
                                            ),
                                        "updatedAt" to
                                            FieldValue.serverTimestamp()
                                    ),
                                    SetOptions.merge()
                                )
                            }
                            null
                        }.await()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w(
                        "ChatRepo", "Chat details merge skipped: ${e.message}"
                    )
                }
                return Result.success(chatId)
            }
            // New chat (or existence inconclusive): a blocked pair
            // cannot start one. Fail closed before creating.
            UserRepository(db, appContext).requireNotBlocked(uid, partner.uid)
            // Transaction: concurrent creators cannot overwrite each
            // other; a doc that appeared meanwhile only gets its
            // blank details filled, never clobbered.
            db.runTransaction { tx ->
                val doc = tx.get(chatRef)
                if (!doc.exists()) {
                    tx.set(
                        chatRef,
                        mapOf(
                            "chatId" to chatId,
                            "participants" to participants,
                            "chatType" to "direct",
                            "participantDetails" to participantDetails,
                            "lastMessage" to "",
                            "lastMessageSenderId" to "",
                            "unreadCount" to mapOf(uid to 0L, partner.uid to 0L),
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                } else {
                    tx.set(
                        chatRef,
                        mapOf(
                            "participants" to participants,
                            "participantDetails" to mergedParticipantDetails(
                                doc.get("participantDetails"),
                                participantDetails
                            ),
                            "updatedAt" to FieldValue.serverTimestamp()
                        ),
                        SetOptions.merge()
                    )
                }
                null
            }.await()
            Result.success(chatId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "chats")
            Result.failure(e)
        }
    }

    fun observeMessages(chatId: String, limit: Long = 40): Flow<List<Message>> = flow {
        var last: List<Message> = emptyList()
        var retryDelayMs = 3_000L
        while (true) {
            try {
                emitAll(
                    db.collection("chats").document(chatId).collection("messages")
                        .orderBy("timestamp", Query.Direction.DESCENDING)
                        .limit(limit.coerceIn(1, 500))
                        .snapshots()
                        .map { snapshot ->
                            val now = com.google.firebase.Timestamp.now()
                            var key = partnerSharedKey(chatId)
                            val raw = snapshot.documents.mapNotNull { doc ->
                                runCatching { doc.toObject(Message::class.java) }
                                    .getOrNull()?.let {
                                        it.copy(
                                            messageId = it.messageId.ifBlank { doc.id },
                                            pending = doc.metadata.hasPendingWrites()
                                        )
                                    }
                            }.distinctBy { it.messageId }
                                .filter { it.expiresAt == null || it.expiresAt > now }
                            fun decryptAll(
                                k: javax.crypto.spec.SecretKeySpec?
                            ): Map<String, String?> = raw
                                .filter { it.encrypted && it.encText.isNotBlank() }
                                .associate { msg ->
                                    msg.messageId to k?.let {
                                        com.example.data.util.E2eeManager
                                            .decrypt(it, msg.encText, msg.encIv)
                                    }
                                }
                            var plains = decryptAll(key)
                            // Decrypt failure may mean partner rotated their
                            // key: refetch once a minute and retry.
                            if (plains.values.any { it == null }) {
                                val lastTry = decryptRefreshAt[chatId] ?: 0L
                                if (System.currentTimeMillis() - lastTry > 60_000L) {
                                    decryptRefreshAt[chatId] = System.currentTimeMillis()
                                    val refreshed =
                                        partnerSharedKey(chatId, forceRefresh = true)
                                    if (refreshed != null && refreshed !== key) {
                                        key = refreshed
                                        plains = decryptAll(key)
                                    }
                                }
                            }
                            val keyChanged = partnerKeyChanged(chatId)
                            val list = raw.map { msg ->
                                if (msg.encrypted && msg.encText.isNotBlank()) {
                                    val plain = plains[msg.messageId]
                                    msg.copy(
                                        text = plain ?: "🔒 Encrypted message",
                                        decryptFailed = plain == null,
                                        partnerKeyChanged = plain == null && keyChanged
                                    )
                                } else msg
                            }.sortedWith(
                                compareBy<Message> { msg ->
                                    // Secondary order by id: equal server
                                    // timestamps must not flip. Pending
                                    // (unacked) messages sort last.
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
                handleFirestoreError(e, OperationType.LIST, "chats/$chatId/messages")
                emit(last)
                delay(retryDelayMs)
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(60_000L)
            }
        }
    }

    suspend fun clearUnreadCount(chatId: String, currentUserId: String) {
        if (chatId.isBlank() || currentUserId.isBlank()) return
        // Only ever clear my own badge.
        if (auth.currentUser?.uid != currentUserId) return
        try {
            db.collection("chats").document(chatId).update(
                mapOf(
                    "unreadCount.$currentUserId" to 0L,
                    // Stamp WHEN the badge was cleared (additive field):
                    // deleteMessageForEveryone compares a message's
                    // timestamp against this to tell "still counted in
                    // unread" from "already read with hide-seen on"
                    // (seen stays false in that case) — bug 5.
                    "unreadClearedAt.$currentUserId" to
                        FieldValue.serverTimestamp()
                )
            ).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "Failed to clear unread count: ${e.message}")
        }
    }

    suspend fun markAllIncomingSeen(chatId: String, currentUserId: String) {
        if (chatId.isBlank() || currentUserId.isBlank()) return
        if (auth.currentUser?.uid != currentUserId) return
        // Own unread always clears while reading, even with hide-seen on;
        // only the blue ticks to the partner are suppressed.
        clearUnreadCount(chatId, currentUserId)
        if (appContext?.let { com.example.data.util.BatchCPrefs.hideSeen(it) } == true) return
        try {
            val partnerUid = chatId.split("_")
                .firstOrNull { it != currentUserId && it.isNotBlank() }
            // Sender-filtered (two equalities, no composite index) and
            // looped until drained: own unseen messages no longer
            // consume the window, and there is no 4000-message cap
            // (bug 11). Updated docs leave the result set, so every
            // pass makes progress; the pass bound only guards against
            // a pathological endless stream, and the next chat open
            // continues where this left off.
            var passes = 0
            while (passes < 50) {
                passes++
                var query = db.collection("chats").document(chatId)
                    .collection("messages")
                    .whereEqualTo("seen", false)
                if (partnerUid != null) {
                    query = query.whereEqualTo("senderId", partnerUid)
                }
                val unreadDocs = query.limit(400).get().await()
                if (unreadDocs.isEmpty) break
                val targets = unreadDocs.documents.filter {
                    it.getString("senderId") != currentUserId
                }
                if (targets.isEmpty()) break
                fun seenUpdate(
                    doc: com.google.firebase.firestore.DocumentSnapshot
                ): Map<String, Any> {
                    val upd = mutableMapOf<String, Any>(
                        "seen" to true, "delivered" to true
                    )
                    if (doc.getBoolean("vanish") == true) {
                        upd["expiresAt"] = com.google.firebase.Timestamp(
                            java.util.Date(System.currentTimeMillis() + 30000L)
                        )
                    }
                    return upd
                }
                var progressed = 0
                try {
                    val batch = db.batch()
                    targets.forEach { batch.update(it.reference, seenUpdate(it)) }
                    batch.commit().await()
                    progressed = targets.size
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // One poison doc (deleted between query and commit,
                    // rules-rejected, ...) must not fail the whole
                    // batch forever: retry per-doc and skip failures.
                    for (doc in targets) {
                        try {
                            doc.reference.update(seenUpdate(doc)).await()
                            progressed++
                        } catch (e2: CancellationException) {
                            throw e2
                        } catch (e2: Exception) {
                            android.util.Log.w(
                                "ChatRepo",
                                "Seen mark skipped for ${doc.id}: ${e2.message}"
                            )
                        }
                    }
                }
                // No progress = same docs would be re-queried forever.
                if (progressed == 0) break
                if (unreadDocs.size() < 400) break
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "Failed to mark incoming seen: ${e.message}")
        }
    }

    /**
     * Send a direct text message. Pass a stable [clientMessageId]
     * (generated once per composer send) so a retry after timeout /
     * offline reuses the same id and can never duplicate. Success
     * means sent OR safely queued offline; use [sendMessageWithOutcome]
     * to distinguish. Failure means nothing was queued — keep the text.
     */
    suspend fun sendMessage(
        chatId: String,
        text: String,
        replyToMessageId: String = "",
        replyToText: String = "",
        viewOnce: Boolean = false,
        clientMessageId: String = "",
        forwarded: Boolean = false
    ): Result<Unit> = sendMessageWithOutcome(
        chatId, text, replyToMessageId, replyToText, viewOnce,
        clientMessageId, forwarded
    ).map { }

    suspend fun sendMessageWithOutcome(
        chatId: String,
        text: String,
        replyToMessageId: String = "",
        replyToText: String = "",
        viewOnce: Boolean = false,
        clientMessageId: String = "",
        forwarded: Boolean = false
    ): Result<SendOutcome> {
        val uid = try {
            requireUserId()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }
        if (chatId.isBlank() || text.isBlank()) {
            return Result.failure(IllegalArgumentException("Message khaali hai"))
        }
        val messageId = validatedClientMessageId(clientMessageId)
            ?: return Result.failure(IllegalArgumentException("Galat message id"))
        val messagePath = "chats/$chatId/messages/$messageId"

        val messagePayload = mutableMapOf<String, Any>(
            "messageId" to messageId, "clientMessageId" to messageId,
            "chatId" to chatId,
            "senderId" to uid,
            "text" to text.trim(),
            "timestamp" to FieldValue.serverTimestamp(),
            "seen" to false,
            "delivered" to false
        )
        if (replyToMessageId.isNotEmpty()) {
            messagePayload["replyToMessageId"] = replyToMessageId
            messagePayload["replyToText"] = replyToText.take(200)
        }
        if (viewOnce) messagePayload["viewOnce"] = true
        if (forwarded) messagePayload["forwarded"] = true

        return try {
            ensureNotBlockedForChat(chatId, uid)
            val wasEncrypted = applyEncryption(chatId, messagePayload, text.trim())
            val (disSec, vanish) = chatFlags(chatId)
            applyExpiry(messagePayload, disSec)
            applyVanish(messagePayload, vanish)
            val receiverId = chatId.split("_").firstOrNull { it != uid }
            val updatePayload = mutableMapOf<String, Any>(
                "lastMessage" to when {
                    wasEncrypted -> "🔒 Message"
                    text.trim().startsWith("📍") -> "📍 Location"
                    text.trim().startsWith("📞") -> text.trim().lineSequence().first().take(120)
                    else -> text.trim().take(120)
                },
                "lastMessageSenderId" to uid,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
                "unreadCount.$uid" to 0L,
                // Sending also clears my badge + typing (bugs 5/8).
                "unreadClearedAt.$uid" to FieldValue.serverTimestamp(),
                "typing.$uid" to FieldValue.delete()
            )
            if (!receiverId.isNullOrEmpty()) {
                updatePayload["unreadCount.$receiverId"] = FieldValue.increment(1)
            }
            // Atomic: message + chat summary together (no delivered-but-failed).
            val outcome = commitDirectMessage(
                chatId, uid, messageId, messagePayload, updatePayload
            )
            if (outcome == SendOutcome.Sent) updateStreak(chatId)

            // Trigger push notification to recipient (only once
            // the server has the message; queued sends push on sync
            // via the recipient listener, not before delivery).
            if (outcome == SendOutcome.Sent) try {
                val chatDoc = db.collection("chats").document(chatId).get().await()
                if (chatDoc.exists()) {
                    val participants = chatDoc.get("participants") as? List<*>
                    val targetReceiverId = participants?.mapNotNull { it?.toString() }?.firstOrNull { it != uid }
                    if (targetReceiverId != null) {
                        val participantDetails = chatDoc.get("participantDetails") as? Map<*, *>
                        val senderInfo = participantDetails?.get(uid) as? Map<*, *>
                        val senderName = senderInfo?.get("name")?.toString() ?: "Someone"

                        com.example.data.util.ChatMeCloudClient.sendPushNotification(
                            targetUserId = targetReceiverId,
                            title = "New message from $senderName",
                            body = if (wasEncrypted) "🔒 New message" else "New message",
                            data = mapOf(
                                "type" to "message_received",
                                "chatId" to chatId,
                                "messageId" to messageId,
                                "senderId" to uid,
                                "senderName" to senderName,
                                "senderImage" to (senderInfo?.get("profileImage")?.toString() ?: ""),
                                "channelId" to com.example.data.util.ChatMeMessagingService.CHANNEL_CHAT
                            )
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Ignore notification error on write failure
            }

            Result.success(outcome)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, messagePath)
            Result.failure(e)
        }
    }

    suspend fun sendImageMessage(
        chatId: String,
        imageUrl: String,
        thumbnailUrl: String = imageUrl,
        caption: String = "",
        replyToMessageId: String = "",
        replyToText: String = "",
        viewOnce: Boolean = false,
        clientMessageId: String = "",
        forwarded: Boolean = false
    ): Result<Unit> = sendImageMessageWithOutcome(
        chatId, imageUrl, thumbnailUrl, caption, replyToMessageId,
        replyToText, viewOnce, clientMessageId, forwarded
    ).map { }

    suspend fun sendImageMessageWithOutcome(
        chatId: String,
        imageUrl: String,
        thumbnailUrl: String = imageUrl,
        caption: String = "",
        replyToMessageId: String = "",
        replyToText: String = "",
        viewOnce: Boolean = false,
        clientMessageId: String = "",
        forwarded: Boolean = false
    ): Result<SendOutcome> {
        val uid = try {
            requireUserId()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }
        if (chatId.isBlank() || imageUrl.isBlank()) {
            return Result.failure(IllegalArgumentException("Photo nahi mili"))
        }
        val messageId = validatedClientMessageId(clientMessageId)
            ?: return Result.failure(IllegalArgumentException("Galat message id"))
        val messagePath = "chats/$chatId/messages/$messageId"

        val messagePayload = mutableMapOf<String, Any>(
            "messageId" to messageId, "clientMessageId" to messageId,
            "chatId" to chatId,
            "senderId" to uid,
            "text" to caption.trim(),
            "messageType" to "image",
            "imageUrl" to imageUrl,
            "thumbnailUrl" to thumbnailUrl.ifBlank { imageUrl },
            "timestamp" to FieldValue.serverTimestamp(),
            "seen" to false,
            "delivered" to false
        )
        if (replyToMessageId.isNotEmpty()) {
            messagePayload["replyToMessageId"] = replyToMessageId
            messagePayload["replyToText"] = replyToText.take(200)
        }

        if (viewOnce) messagePayload["viewOnce"] = true
        if (forwarded) messagePayload["forwarded"] = true
        return try {
            ensureNotBlockedForChat(chatId, uid)
            applyEncryption(chatId, messagePayload, caption.trim())
            val (disSec, vanish) = chatFlags(chatId)
            applyExpiry(messagePayload, disSec)
            applyVanish(messagePayload, vanish)
            val lastMsgText = "📷 Photo"
            val receiverId = chatId.split("_").firstOrNull { it != uid }
            val imgUpdatePayload = mutableMapOf<String, Any>(
                "lastMessage" to lastMsgText,
                "lastMessageSenderId" to uid,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
                "unreadCount.$uid" to 0L,
                // Sending also clears my badge + typing (bugs 5/8).
                "unreadClearedAt.$uid" to FieldValue.serverTimestamp(),
                "typing.$uid" to FieldValue.delete()
            )
            if (!receiverId.isNullOrEmpty()) {
                imgUpdatePayload["unreadCount.$receiverId"] = FieldValue.increment(1)
            }
            val outcome = commitDirectMessage(
                chatId, uid, messageId, messagePayload, imgUpdatePayload
            )
            if (outcome == SendOutcome.Sent) updateStreak(chatId)

            // Trigger push notification for image
            if (outcome == SendOutcome.Sent) try {
                val chatDoc = db.collection("chats").document(chatId).get().await()
                if (chatDoc.exists()) {
                    val participants = chatDoc.get("participants") as? List<*>
                    val receiverId = participants?.mapNotNull { it?.toString() }?.firstOrNull { it != uid }
                    if (receiverId != null) {
                        val participantDetails = chatDoc.get("participantDetails") as? Map<*, *>
                        val senderInfo = participantDetails?.get(uid) as? Map<*, *>
                        val senderName = senderInfo?.get("name")?.toString() ?: "Someone"

                        com.example.data.util.ChatMeCloudClient.sendPushNotification(
                            targetUserId = receiverId,
                            title = "New photo from $senderName",
                            body = "📷 Sent a photo",
                            data = mapOf(
                                "type" to "message_received",
                                "chatId" to chatId,
                                "messageId" to messageId,
                                "senderId" to uid,
                                "senderName" to senderName,
                                "senderImage" to (senderInfo?.get("profileImage")?.toString() ?: ""),
                                "channelId" to com.example.data.util.ChatMeMessagingService.CHANNEL_CHAT
                            )
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Ignore notification error
            }

            Result.success(outcome)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, messagePath)
            Result.failure(e)
        }
    }

    suspend fun sendMediaMessage(
        chatId: String,
        fileResult: com.example.data.util.ChatMeFileResult,
        caption: String = "",
        replyToMessageId: String = "",
        replyToText: String = "",
        viewOnce: Boolean = false,
        durationOverride: Long = 0L,
        forceMessageType: String = "",
        clientMessageId: String = "",
        forwarded: Boolean = false
    ): Result<Unit> = sendMediaMessageWithOutcome(
        chatId, fileResult, caption, replyToMessageId, replyToText,
        viewOnce, durationOverride, forceMessageType, clientMessageId,
        forwarded
    ).map { }

    suspend fun sendMediaMessageWithOutcome(
        chatId: String,
        fileResult: com.example.data.util.ChatMeFileResult,
        caption: String = "",
        replyToMessageId: String = "",
        replyToText: String = "",
        viewOnce: Boolean = false,
        durationOverride: Long = 0L,
        forceMessageType: String = "",
        clientMessageId: String = "",
        forwarded: Boolean = false
    ): Result<SendOutcome> {
        val uid = try {
            requireUserId()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }
        if (chatId.isBlank()) {
            return Result.failure(IllegalArgumentException("Chat nahi mili"))
        }
        val messageId = validatedClientMessageId(clientMessageId)
            ?: return Result.failure(IllegalArgumentException("Galat message id"))
        val messagePath = "chats/$chatId/messages/$messageId"

        val mediaType = if (forceMessageType.isNotBlank()) forceMessageType else when {
            fileResult.mimeType.startsWith("image/") -> "image"
            fileResult.mimeType.startsWith("video/") -> "video"
            fileResult.mimeType.startsWith("audio/") -> "audio"
            else -> "document"
        }

        val messagePayload = mutableMapOf<String, Any>(
            "messageId" to messageId, "clientMessageId" to messageId,
            "chatId" to chatId,
            "senderId" to uid,
            "text" to caption.trim(),
            "messageType" to mediaType,
            "imageUrl" to fileResult.fileUrl,
            "thumbnailUrl" to fileResult.thumbnailUrl,
            "fileId" to fileResult.fileId,
            "fileName" to fileResult.fileName,
            "fileSize" to fileResult.fileSize,
            "mimeType" to fileResult.mimeType,
            "duration" to if (durationOverride > 0) durationOverride else fileResult.duration,
            "fileUrl" to fileResult.fileUrl,
            "streamUrl" to fileResult.streamUrl,
            "downloadUrl" to fileResult.downloadUrl,
            "timestamp" to FieldValue.serverTimestamp(),
            "seen" to false,
            "delivered" to false
        )
        if (replyToMessageId.isNotEmpty()) {
            messagePayload["replyToMessageId"] = replyToMessageId
            messagePayload["replyToText"] = replyToText.take(200)
        }

        if (viewOnce) messagePayload["viewOnce"] = true
        if (forwarded) messagePayload["forwarded"] = true
        return try {
            ensureNotBlockedForChat(chatId, uid)
            applyEncryption(chatId, messagePayload, caption.trim())
            val (disSec, vanish) = chatFlags(chatId)
            applyExpiry(messagePayload, disSec)
            applyVanish(messagePayload, vanish)
            val typeBadge = when (mediaType) {
                "video" -> "🎥 Video"
                "audio" -> "🎤 Voice note"
                "gif" -> "🎞 GIF"
                "document" -> "📄 Document"
                else -> "📷 Photo"
            }
            val lastMsgText = typeBadge
            val receiverId = chatId.split("_").firstOrNull { it != uid }
            val mediaUpdatePayload = mutableMapOf<String, Any>(
                "lastMessage" to lastMsgText,
                "lastMessageSenderId" to uid,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
                "unreadCount.$uid" to 0L,
                // Sending also clears my badge + typing (bugs 5/8).
                "unreadClearedAt.$uid" to FieldValue.serverTimestamp(),
                "typing.$uid" to FieldValue.delete()
            )
            if (!receiverId.isNullOrEmpty()) {
                mediaUpdatePayload["unreadCount.$receiverId"] = FieldValue.increment(1)
            }
            val outcome = commitDirectMessage(
                chatId, uid, messageId, messagePayload, mediaUpdatePayload
            )
            if (outcome == SendOutcome.Sent) updateStreak(chatId)

            if (outcome == SendOutcome.Sent) try {
                val chatDoc = db.collection("chats").document(chatId).get().await()
                if (chatDoc.exists()) {
                    val participants = chatDoc.get("participants") as? List<*>
                    val receiverId = participants?.mapNotNull { it?.toString() }?.firstOrNull { it != uid }
                    if (receiverId != null) {
                        val participantDetails = chatDoc.get("participantDetails") as? Map<*, *>
                        val senderInfo = participantDetails?.get(uid) as? Map<*, *>
                        val senderName = senderInfo?.get("name")?.toString() ?: "Someone"

                        com.example.data.util.ChatMeCloudClient.sendPushNotification(
                            targetUserId = receiverId,
                            title = "New $mediaType from $senderName",
                            body = lastMsgText,
                            data = mapOf(
                                "type" to "message_received",
                                "chatId" to chatId,
                                "messageId" to messageId,
                                "senderId" to uid,
                                "senderName" to senderName,
                                "senderImage" to (senderInfo?.get("profileImage")?.toString() ?: ""),
                                "channelId" to com.example.data.util.ChatMeMessagingService.CHANNEL_CHAT
                            )
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Ignore notification failure
            }

            Result.success(outcome)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, messagePath)
            Result.failure(e)
        }
    }

    suspend fun markMessageSeen(chatId: String, messageId: String) {
        if (chatId.isBlank() || messageId.isBlank()) return
        if (appContext?.let { com.example.data.util.BatchCPrefs.hideSeen(it) } == true) return
        val path = "chats/$chatId/messages/$messageId"
        try {
            db.collection("chats").document(chatId)
                .collection("messages").document(messageId)
                .update("seen", true)
                .await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
        }
    }

    // ---- Batch A message actions ----

    fun observeChat(chatId: String): Flow<Chat?> = flow {
        var last: Chat? = null
        var retryDelayMs = 3_000L
        while (true) {
            try {
                emitAll(
                    db.collection("chats").document(chatId).snapshots()
                        .map { snapshot ->
                            val chat = if (snapshot.exists()) {
                                runCatching { snapshot.toObject(Chat::class.java) }
                                    .getOrNull()?.let {
                                        if (it.chatId.isBlank()) {
                                            it.copy(chatId = snapshot.id)
                                        } else it
                                    }
                            } else null
                            val flagged = chat?.copy(
                                partnerKeyChanged = partnerKeyChanged(chatId)
                            )
                            last = flagged
                            flagged
                        }
                )
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.GET, "chats/$chatId")
                emit(last)
                delay(retryDelayMs)
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(60_000L)
            }
        }
    }

    private suspend fun requireChatMember(
        chatId: String, uid: String
    ): com.google.firebase.firestore.DocumentSnapshot {
        val doc = db.collection("chats").document(chatId).get().await()
        @Suppress("UNCHECKED_CAST")
        val participants = (doc.get("participants") as? List<String>) ?: emptyList()
        if (participants.isNotEmpty() && uid !in participants) {
            throw IllegalStateException("Tum is chat ke member nahi ho")
        }
        return doc
    }

    /**
     * Apply a chat flag change plus its partner-visible system notice
     * as one honest unit (bug 7): if the notice fails (e.g. blocked
     * pair), the flag is reverted and failure is returned — a timer /
     * vanish change is never silent and never falsely "success".
     */
    private suspend fun setChatFlagWithNotice(
        chatId: String,
        field: String,
        newValue: Any,
        previousValue: Any,
        notice: String
    ): Result<Unit> {
        if (newValue == previousValue) return Result.success(Unit)
        val chatRef = db.collection("chats").document(chatId)
        chatRef.update(field, newValue).await()
        val noticeResult = sendSystemMessage(chatId, notice)
        if (noticeResult.isFailure) {
            try {
                chatRef.update(field, previousValue).await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w(
                    "ChatRepo",
                    "Flag revert after failed notice also failed: ${e.message}"
                )
            }
            return Result.failure(
                noticeResult.exceptionOrNull()
                    ?: IllegalStateException("Notice nahi gaya, change wapas liya gaya")
            )
        }
        return Result.success(Unit)
    }

    suspend fun setDisappearing(chatId: String, seconds: Long): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (chatId.isBlank() || seconds < 0 || seconds > 90L * 24 * 3600) {
                return Result.failure(IllegalArgumentException("Galat time"))
            }
            val doc = requireChatMember(chatId, uid)
            setChatFlagWithNotice(
                chatId = chatId,
                field = "disappearingSeconds",
                newValue = seconds,
                previousValue = doc.getLong("disappearingSeconds") ?: 0L,
                notice = if (seconds > 0) "Disappearing messages on kiye gaye"
                else "Disappearing messages off kiye gaye"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Returns Result so UI can surface failure (was silent Unit). */
    suspend fun toggleReaction(
        chatId: String, message: Message, emoji: String
    ): Result<Unit> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Login nahi hai"))
        val messageId = message.messageId.ifBlank { message.id }
        if (chatId.isBlank() || messageId.isBlank() || emoji.isBlank() ||
            message.deleted
        ) return Result.failure(IllegalArgumentException("Reaction nahi lag sakta"))
        val ref = db.collection("chats").document(chatId)
            .collection("messages").document(messageId)
        return try {
            requireChatMember(chatId, uid)
            // Transaction on the server copy: no stale-snapshot toggle.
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
            android.util.Log.w("ChatRepo", "Reaction failed: ${e.message}")
            Result.failure(e)
        }
    }

    /**
     * Edit own message (15-minute cap for normal edits).
     * [liveLocationUpdate] is the live-location path only: it bypasses
     * the age cap (a 1h/8h live share must keep moving past 15 min —
     * v1.7 froze there) but only when both the existing message and
     * [newText] are encoded location messages, so it cannot be used
     * to rewrite an old text message.
     */
    suspend fun editMessage(
        chatId: String,
        message: Message,
        newText: String,
        liveLocationUpdate: Boolean = false
    ): Result<Unit> {
        return try {
            val uid = requireUserId()
            val messageId = message.messageId.ifBlank { message.id }
            if (chatId.isBlank() || messageId.isBlank() ||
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
            requireChatMember(chatId, uid)
            val payload = mutableMapOf<String, Any>(
                "text" to newText.trim(), "edited" to true
            )
            val encrypted = applyEncryption(chatId, payload, newText.trim())
            if (!encrypted) {
                // Consistent triple: never leave old ciphertext behind to
                // resurrect the pre-edit text.
                payload["encrypted"] = false
                payload["encText"] = ""
                payload["encIv"] = ""
            }
            val msgRef = db.collection("chats").document(chatId)
                .collection("messages").document(messageId)
            val chatRef = db.collection("chats").document(chatId)
            // Firestore transactions can only read DocumentReferences,
            // not queries: check "is this the latest message" just
            // before the transaction, and guard the preview write
            // inside it with the chat's updatedAt stamp so a message
            // arriving in between is never overwritten.
            val previewStamp = chatRef.get().await().getTimestamp("updatedAt")
            val isLatestMessage = chatRef.collection("messages")
                .orderBy("timestamp", Query.Direction.DESCENDING).limit(1)
                .get().await().documents.firstOrNull()?.id == messageId
            db.runTransaction { tx ->
                val doc = tx.get(msgRef)
                if (!doc.exists() || doc.getString("senderId") != uid ||
                    doc.getBoolean("deleted") == true
                ) {
                    throw IllegalStateException("Message edit nahi ho sakta")
                }
                val chatNow = tx.get(chatRef)
                tx.update(msgRef, payload)
                if (isLatestMessage &&
                    chatNow.getTimestamp("updatedAt") == previewStamp
                ) {
                    tx.update(
                        chatRef,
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

    suspend fun deleteMessageForEveryone(chatId: String, message: Message): Result<Unit> {
        return try {
            val uid = requireUserId()
            val messageId = message.messageId.ifBlank { message.id }
            if (chatId.isBlank() || messageId.isBlank() || message.senderId != uid) {
                return Result.failure(
                    IllegalStateException("Only your own message can be deleted")
                )
            }
            requireChatMember(chatId, uid)
            val msgRef = db.collection("chats").document(chatId)
                .collection("messages").document(messageId)
            val chatRef = db.collection("chats").document(chatId)
            // Transactions cannot read queries (see editMessage):
            // latest-check + updatedAt guard instead.
            val chatBefore = runCatching { chatRef.get().await() }.getOrNull()
            val previewStamp = chatBefore?.getTimestamp("updatedAt")
            val isLatestMessage = runCatching {
                chatRef.collection("messages")
                    .orderBy("timestamp", Query.Direction.DESCENDING).limit(1)
                    .get().await().documents.firstOrNull()?.id == messageId
            }.getOrDefault(false)
            val partnerUid = chatId.split("_")
                .firstOrNull { it != uid && it.isNotBlank() }
            // Bug 5: seen=false does NOT prove the message still counts
            // in the partner's unread — with hide-seen on, they read it
            // (badge cleared) while seen stays false, and decrementing
            // then eats a NEWER message's badge. The unreadClearedAt
            // stamp (written by clearUnreadCount and by every send)
            // separates the two. Legacy chats without a stamp: only
            // decrement when the badge exactly equals the number of
            // my unseen, non-deleted messages, i.e. nothing was ever
            // cleared unseen; otherwise leave the badge alone (it
            // clears on the partner's next chat open).
            @Suppress("UNCHECKED_CAST")
            val clearedBefore = partnerUid?.let { puid ->
                (chatBefore?.get("unreadClearedAt")
                    as? Map<String, com.google.firebase.Timestamp>)?.get(puid)
            }
            var legacyDecrementAllowed = false
            if (partnerUid != null && clearedBefore == null) {
                @Suppress("UNCHECKED_CAST")
                val unreadBefore = ((chatBefore?.get("unreadCount")
                    as? Map<String, Long>)?.get(partnerUid)) ?: 0L
                if (unreadBefore > 0L) {
                    legacyDecrementAllowed = try {
                        val unseenMine = chatRef.collection("messages")
                            .whereEqualTo("senderId", uid)
                            .whereEqualTo("seen", false)
                            .limit(401).get().await()
                        unseenMine.size() < 401 &&
                            unseenMine.documents.count {
                                it.getBoolean("deleted") != true
                            }.toLong() == unreadBefore
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) { false }
                }
            }
            try {
            db.runTransaction { tx ->
                val doc = tx.get(msgRef)
                if (!doc.exists() || doc.getString("senderId") != uid) {
                    throw IllegalStateException("Message delete nahi ho sakta")
                }
                val chatDoc = tx.get(chatRef)
                tx.update(
                    msgRef,
                    mapOf(
                        "deleted" to true, "text" to "", "encText" to "",
                        "encIv" to "", "encrypted" to false,
                        "imageUrl" to "", "thumbnailUrl" to "", "fileUrl" to "",
                        "streamUrl" to "", "downloadUrl" to "",
                        "replyToText" to "", "fileId" to "", "fileName" to "",
                        "mimeType" to "", "fileSize" to 0L, "duration" to 0L,
                        "reactions" to emptyMap<String, String>()
                    )
                )
                val chatUpdates = mutableMapOf<String, Any>()
                if (isLatestMessage &&
                    chatDoc.getTimestamp("updatedAt") == previewStamp
                ) {
                    chatUpdates["lastMessage"] = "Message deleted"
                    chatUpdates["updatedAt"] = FieldValue.serverTimestamp()
                }
                // Deleting a still-counted unseen message must not
                // leave a phantom badge — but never decrement for a
                // message the partner already read with hide-seen on
                // (bug 5, see legacyDecrementAllowed above), nor twice
                // for an already-deleted message.
                if (partnerUid != null && doc.getBoolean("seen") != true &&
                    doc.getBoolean("system") != true &&
                    doc.getBoolean("deleted") != true
                ) {
                    @Suppress("UNCHECKED_CAST")
                    val clearedAt = partnerUid?.let { puid ->
                        (chatDoc.get("unreadClearedAt")
                            as? Map<String, com.google.firebase.Timestamp>)
                            ?.get(puid)
                    }
                    val msgTs = doc.getTimestamp("timestamp")
                    val stillCounted = if (clearedAt != null) {
                        msgTs != null && msgTs > clearedAt
                    } else {
                        legacyDecrementAllowed
                    }
                    if (stillCounted) {
                        @Suppress("UNCHECKED_CAST")
                        val unread = (chatDoc.get("unreadCount")
                            as? Map<String, Long>) ?: emptyMap()
                        val current = unread[partnerUid] ?: 0L
                        if (current > 0L) {
                            chatUpdates["unreadCount.$partnerUid"] = current - 1
                        }
                    }
                }
                if (chatUpdates.isNotEmpty()) tx.update(chatRef, chatUpdates)
                null
            }.await()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                // Minimal legacy-shape delete fallback.
                handleFirestoreError(e, OperationType.WRITE, "chats")
                msgRef.update(mapOf(
                    "deleted" to true, "text" to "Deleted message",
                    "encText" to "", "encIv" to "", "encrypted" to false
                )).await()
            }
            // Scrub reply quotes of the deleted text elsewhere (best
            // effort). Vault object deletion needs a worker delete API
            // that does not exist yet — fileId is cleared above.
            try {
                val quoting = chatRef.collection("messages")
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
                android.util.Log.w("ChatRepo", "Quote scrub skipped: ${e.message}")
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun markViewOnceOpened(chatId: String, message: Message) {
        val uid = auth.currentUser?.uid ?: return
        val messageId = message.messageId.ifBlank { message.id }
        if (chatId.isBlank() || messageId.isBlank() || uid in message.viewedBy) return
        try {
            requireChatMember(chatId, uid)
            db.collection("chats").document(chatId)
                .collection("messages").document(messageId)
                .update("viewedBy", FieldValue.arrayUnion(uid)).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "View-once mark failed: ${e.message}")
        }
    }

    /**
     * Recompute the chat-list preview from the latest remaining message
     * after expiry/vanish cleanup, so vanished plaintext does not linger
     * in the list (Wrong 5). No-op when the preview already matches.
     */
    private suspend fun refreshDirectPreview(chatId: String) {
        try {
            val chatRef = db.collection("chats").document(chatId)
            val latest = chatRef.collection("messages")
                .orderBy("timestamp", Query.Direction.DESCENDING)
                .limit(1).get().await()
                .documents.firstOrNull()
            val preview = when {
                latest == null -> ""
                latest.getBoolean("deleted") == true -> "Message deleted"
                latest.getBoolean("system") == true -> "System message"
                latest.getBoolean("encrypted") == true -> "🔒 Message"
                else -> when (latest.getString("messageType")) {
                    "image" -> "📷 Photo"
                    "video" -> "🎥 Video"
                    "audio" -> "🎤 Voice note"
                    "gif" -> "🎞 GIF"
                    "document" -> "📄 Document"
                    "sticker", "animated_sticker" -> "🎭 Sticker"
                    else -> latest.getString("text").orEmpty().take(120)
                }
            }
            val chatDoc = chatRef.get().await()
            if (chatDoc.exists() && chatDoc.getString("lastMessage") != preview) {
                chatRef.update(
                    mapOf(
                        "lastMessage" to preview,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "Preview refresh skipped: ${e.message}")
        }
    }

    /** Deletes expired disappearing messages (best effort, on chat open). */
    suspend fun cleanupExpiredMessages(chatId: String) {
        if (chatId.isBlank()) return
        var deletedAny = false
        try {
            // while+break, never return: the preview refresh below
            // must run in the normal (<2000 expired) case too, or the
            // vanished plaintext stays as the chat-list preview (bug 3).
            var passes = 0
            while (passes < 5) {
                passes++
                val now = com.google.firebase.Timestamp.now()
                val expired = db.collection("chats").document(chatId)
                    .collection("messages")
                    .whereLessThan("expiresAt", now).limit(400).get().await()
                if (expired.isEmpty) break
                val batch = db.batch()
                expired.documents.forEach { batch.delete(it.reference) }
                batch.commit().await()
                deletedAny = true
                if (expired.size() < 400) break
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "Expiry cleanup skipped: ${e.message}")
        }
        if (deletedAny) refreshDirectPreview(chatId)
    }

    /** In-app forward only — no external share link is ever exposed. */
    suspend fun forwardMessage(
        targetChatId: String, message: Message, clientMessageId: String = ""
    ): Result<Unit> =
        forwardMessageWithOutcome(targetChatId, message, clientMessageId).map { }

    suspend fun forwardMessageWithOutcome(
        targetChatId: String, message: Message, clientMessageId: String = ""
    ): Result<SendOutcome> {
        if (message.deleted) return Result.failure(IllegalStateException("Deleted message"))
        if (message.viewOnce) {
            return Result.failure(IllegalStateException("View-once message forward nahi hota"))
        }
        if (message.decryptFailed ||
            (message.encrypted && message.text == "🔒 Encrypted message")
        ) {
            return Result.failure(
                IllegalStateException("Encrypted message abhi khul nahi raha")
            )
        }
        if (message.messageType == "sticker" || message.messageType == "animated_sticker") {
            return sendStickerMessageWithOutcome(
                targetChatId, message.text,
                animated = message.messageType == "animated_sticker",
                clientMessageId = clientMessageId, forwarded = true
            )
        }
        val mediaUrl = message.fileUrl.ifBlank { message.imageUrl }
        // A media message whose attachment URL is missing must fail
        // loudly, never forward as caption-only text silently
        // dropping the attachment (bug 13).
        if (message.messageType !in setOf("text", "system", "") &&
            mediaUrl.isBlank()
        ) {
            return Result.failure(
                IllegalStateException(
                    "Attachment nahi mila, ye message forward nahi hoga"
                )
            )
        }
        return if (message.messageType != "text" && mediaUrl.isNotBlank()) {
            sendMediaMessageWithOutcome(
                chatId = targetChatId,
                fileResult = com.example.data.util.ChatMeFileResult(
                    fileId = message.fileId, fileName = message.fileName,
                    mimeType = message.mimeType, fileSize = message.fileSize,
                    duration = message.duration, fileUrl = mediaUrl,
                    streamUrl = message.streamUrl, downloadUrl = message.downloadUrl,
                    thumbnailUrl = message.thumbnailUrl
                ),
                caption = message.text,
                forceMessageType = if (message.messageType == "gif") "gif" else "",
                clientMessageId = clientMessageId, forwarded = true
            )
        } else if (message.text.isNotBlank()) {
            sendMessageWithOutcome(
                targetChatId, message.text,
                clientMessageId = clientMessageId, forwarded = true
            )
        } else {
            Result.failure(IllegalStateException("Forward karne ke liye kuch nahi hai"))
        }
    }

    suspend fun setVanishMode(chatId: String, on: Boolean): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (chatId.isBlank()) {
                return Result.failure(IllegalArgumentException("Chat nahi mili"))
            }
            val doc = requireChatMember(chatId, uid)
            setChatFlagWithNotice(
                chatId = chatId,
                field = "vanishMode",
                newValue = on,
                previousValue = doc.getBoolean("vanishMode") ?: false,
                notice = if (on) "Vanish mode on kiya gaya"
                else "Vanish mode off kiya gaya"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Deletes seen vanish messages (called when leaving the chat). */
    /** Deletes seen vanish messages (called when leaving the chat). */
    suspend fun cleanupVanishSeen(chatId: String) {
        if (chatId.isBlank()) return
        var deletedAny = false
        try {
            // Two equalities (no composite index), looped past 400.
            var passes = 0
            while (passes < 10) {
                passes++
                val docs = db.collection("chats").document(chatId)
                    .collection("messages")
                    .whereEqualTo("vanish", true)
                    .whereEqualTo("seen", true)
                    .limit(400)
                    .get().await()
                if (docs.isEmpty) break
                val batch = db.batch()
                docs.documents.forEach { batch.delete(it.reference) }
                batch.commit().await()
                deletedAny = true
                if (docs.size() < 400) break
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "Vanish cleanup skipped: ${e.message}")
        }
        if (deletedAny) refreshDirectPreview(chatId)
    }

    suspend fun sendSystemMessage(
        chatId: String, text: String, clientMessageId: String = ""
    ): Result<Unit> =
        sendSystemMessageWithOutcome(chatId, text, clientMessageId).map { }

    /** System notice in chat, e.g. screenshot alert. Not encrypted. */
    suspend fun sendSystemMessageWithOutcome(
        chatId: String, text: String, clientMessageId: String = ""
    ): Result<SendOutcome> {
        return try {
            val uid = requireUserId()
            if (chatId.isBlank() || text.isBlank()) {
                return Result.failure(IllegalArgumentException("Message khaali hai"))
            }
            ensureNotBlockedForChat(chatId, uid)
            // Debounce repeats (screenshot spam): same notice from me
            // within 60 s is already accepted, write nothing again.
            if (clientMessageId.isBlank()) {
                val recent = try {
                    db.collection("chats").document(chatId)
                        .collection("messages")
                        .orderBy("timestamp", Query.Direction.DESCENDING)
                        .limit(5).get().await()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) { null }
                val duplicate = recent?.documents?.any { doc ->
                    doc.getBoolean("system") == true &&
                        doc.getString("senderId") == uid &&
                        doc.getString("text") == text &&
                        (doc.getTimestamp("timestamp")?.toDate()?.time ?: 0L) >
                        System.currentTimeMillis() - 60_000L
                } == true
                if (duplicate) return Result.success(SendOutcome.AlreadyAccepted)
            }
            val messageId = validatedClientMessageId(clientMessageId)
                ?: return Result.failure(IllegalArgumentException("Galat message id"))
            val receiverId = chatId.split("_").firstOrNull { it != uid }
            val upd = mutableMapOf<String, Any>(
                // Generic preview: system text never leaks into the list.
                "lastMessage" to "System message",
                "lastMessageSenderId" to uid,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (!receiverId.isNullOrEmpty()) {
                upd["unreadCount.$receiverId"] = FieldValue.increment(1)
            }
            val outcome = commitDirectMessage(
                chatId, uid, messageId,
                mapOf(
                    "messageId" to messageId, "clientMessageId" to messageId,
                    "chatId" to chatId,
                    "senderId" to uid, "text" to text,
                    "messageType" to "system", "system" to true,
                    "timestamp" to FieldValue.serverTimestamp(),
                    "seen" to false, "delivered" to false
                ),
                upd
            )
            Result.success(outcome)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Typing heartbeat for direct chat (bug 8 repo side).
     * UI contract: call `setTyping(chatId, true)` debounced while the
     * composer has text (a heartbeat every ~3 s keeps it alive; the
     * reader expires it after [TYPING_FRESH_MS]), and
     * `setTyping(chatId, false)` on send / composer clear / leaving
     * the chat. Sending a message also clears typing server-side.
     * Membership is checked before writing `typing.$uid`: the direct
     * chat id itself names both participants, and legacy-shaped ids
     * fall back to a (5-minute-cached) participants read.
     */
    suspend fun setTyping(chatId: String, typing: Boolean): Result<Unit> {
        return try {
            val uid = requireUserId()
            if (chatId.isBlank()) {
                return Result.failure(IllegalArgumentException("Chat nahi mili"))
            }
            if (uid !in chatId.split("_")) {
                val cacheKey = "$uid|$chatId"
                val verifiedAt = typingMemberVerifiedAt[cacheKey] ?: 0L
                if (System.currentTimeMillis() - verifiedAt > 300_000L) {
                    requireChatMember(chatId, uid)
                    typingMemberVerifiedAt[cacheKey] =
                        System.currentTimeMillis()
                }
            }
            // Dedupe heartbeats: same state written <2 s ago is fresh
            // enough for the reader's expiry window.
            val writeKey = "$uid|$chatId"
            val lastWrite = typingLastWrite[writeKey]
            if (lastWrite != null && lastWrite.first == typing &&
                System.currentTimeMillis() - lastWrite.second < 2_000L
            ) {
                return Result.success(Unit)
            }
            db.collection("chats").document(chatId).update(
                "typing.$uid",
                if (typing) System.currentTimeMillis() else FieldValue.delete()
            ).await()
            typingLastWrite[writeKey] = typing to System.currentTimeMillis()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logTypingFailure(e)
            Result.failure(e)
        }
    }

    /**
     * Live fresh typing entries for a chat: uid -> heartbeat epoch ms,
     * containing only entries younger than [TYPING_FRESH_MS] (stale
     * entries from a killed app expire here even though no further
     * doc change arrives — a 2 s ticker re-evaluates freshness).
     * Values are sender-device epoch ms, as written by [setTyping];
     * legacy/server Timestamp values are also understood. Never
     * errors: listener failures emit the last value and resubscribe.
     */
    fun observeTyping(chatId: String): Flow<Map<String, Long>> {
        if (chatId.isBlank()) return flowOf(emptyMap())
        val ticker = flow {
            while (true) {
                emit(System.currentTimeMillis())
                delay(2_000L)
            }
        }
        return combine(
            db.collection("chats").document(chatId).snapshots(),
            ticker
        ) { snapshot, nowMs ->
            @Suppress("UNCHECKED_CAST")
            val raw = (snapshot.get("typing") as? Map<String, Any?>)
                ?: emptyMap()
            raw.mapNotNull { (memberUid, value) ->
                val tsMs = when (value) {
                    is Number -> value.toLong()
                    is com.google.firebase.Timestamp ->
                        value.toDate().time
                    else -> null
                } ?: return@mapNotNull null
                // Fresh, and not implausibly far in the future
                // (sender clock skew must not pin the indicator on).
                if ((nowMs - tsMs) in (-5_000L until TYPING_FRESH_MS)) {
                    memberUid to tsMs
                } else null
            }.toMap()
        }.distinctUntilChanged()
            .retryListenerErrors("chats/$chatId/typing", emptyMap())
    }

    /**
     * True while the PARTNER is typing in this direct chat — the one
     * flow the chat header / chat list UI needs (bug 8). My own
     * heartbeat never counts.
     */
    fun observePartnerTyping(chatId: String): Flow<Boolean> {
        val partnerUid = partnerUidOf(chatId) ?: return flowOf(false)
        return observeTyping(chatId)
            .map { partnerUid in it }
            .distinctUntilChanged()
    }

    suspend fun sendStickerMessage(
        chatId: String, sticker: String, animated: Boolean = false,
        clientMessageId: String = "", forwarded: Boolean = false
    ): Result<Unit> = sendStickerMessageWithOutcome(
        chatId, sticker, animated, clientMessageId, forwarded
    ).map { }

    suspend fun sendStickerMessageWithOutcome(
        chatId: String, sticker: String, animated: Boolean = false,
        clientMessageId: String = "", forwarded: Boolean = false
    ): Result<SendOutcome> {
        val uid = try {
            requireUserId()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }
        if (chatId.isBlank() || sticker.isBlank()) {
            return Result.failure(IllegalArgumentException("Sticker khaali hai"))
        }
        val messageId = validatedClientMessageId(clientMessageId)
            ?: return Result.failure(IllegalArgumentException("Galat message id"))
        val payload = mutableMapOf<String, Any>(
            "messageId" to messageId, "clientMessageId" to messageId, "chatId" to chatId, "senderId" to uid,
            "text" to sticker,
            "messageType" to if (animated) "animated_sticker" else "sticker",
            "timestamp" to FieldValue.serverTimestamp(),
            "seen" to false, "delivered" to false
        )
        if (forwarded) payload["forwarded"] = true
        return try {
            ensureNotBlockedForChat(chatId, uid)
            applyEncryption(chatId, payload, sticker)
            val (disSec, vanish) = chatFlags(chatId)
            applyExpiry(payload, disSec)
            applyVanish(payload, vanish)
            val receiverId = chatId.split("_").firstOrNull { it != uid }
            val upd = mutableMapOf<String, Any>(
                "lastMessage" to "🎭 Sticker", "lastMessageSenderId" to uid,
                "lastMessageTime" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
                "unreadCount.$uid" to 0L,
                // Sending also clears my badge + typing (bugs 5/8).
                "unreadClearedAt.$uid" to FieldValue.serverTimestamp(),
                "typing.$uid" to FieldValue.delete()
            )
            if (!receiverId.isNullOrEmpty()) {
                upd["unreadCount.$receiverId"] = FieldValue.increment(1)
            }
            val outcome = commitDirectMessage(
                chatId, uid, messageId, payload, upd
            )
            if (outcome == SendOutcome.Sent) updateStreak(chatId)
            Result.success(outcome)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ---- Status / Story (24h) ----

    /** Marker: only this (raised by the upstream catch) retries. */
    private class StatusListenerRetry : Exception()

    /**
     * Resubscribe on upstream (Firestore listener) errors only,
     * emitting the last value meanwhile. Downstream collector errors
     * are not seen by the catch operator and propagate untouched
     * instead of being retried as if the listener had failed.
     */
    private fun <T> Flow<T>.retryListenerErrors(path: String, initial: T): Flow<T> =
        flow {
            var last = initial
            var retryDelayMs = 3_000L
            while (true) {
                try {
                    emitAll(
                        this@retryListenerErrors
                            .map { value -> last = value; value }
                            .catch { e ->
                                if (e is CancellationException) throw e
                                handleFirestoreError(e, OperationType.LIST, path)
                                emit(last)
                                delay(retryDelayMs)
                                retryDelayMs =
                                    (retryDelayMs * 2).coerceAtMost(60_000L)
                                throw StatusListenerRetry()
                            }
                    )
                    break
                } catch (e: StatusListenerRetry) {
                    // Upstream listener failed; resubscribe.
                }
            }
        }

    private fun statusesOf(authorUid: String): Flow<List<Status>> =
        db.collection("statuses")
            .whereEqualTo("uid", authorUid)
            .snapshots()
            .map { snapshot ->
                val now = com.google.firebase.Timestamp.now()
                snapshot.documents.mapNotNull { doc ->
                    runCatching { doc.toObject(Status::class.java) }
                        .getOrNull()?.let {
                            if (it.statusId.isBlank()) {
                                it.copy(statusId = doc.id)
                            } else it
                        }
                }.filter {
                    // Belt and braces: query already pins the author.
                    it.uid == authorUid &&
                        (it.expiresAt == null || it.expiresAt > now)
                }
            }
            .retryListenerErrors("statuses", emptyList())

    /**
     * Friends-only statuses (own + friends), live as friendships
     * change. One equality query per author instead of the old global
     * list: rules can then prove each query is own/friend (a global
     * orderBy/limit list cannot be proven and would be denied), and
     * no composite index is needed (sorting/expiry are client-side;
     * statuses die after 24h so per-author volume is small).
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeStatuses(): Flow<List<Status>> = flow {
        val me = auth.currentUser?.uid
        if (me.isNullOrBlank()) {
            emit(emptyList())
            return@flow
        }
        val authorIds: Flow<List<String>> = db.collection("friends")
            .whereEqualTo("uid", me)
            .snapshots()
            .map { snapshot ->
                val friendUids = snapshot.documents.mapNotNull { doc ->
                    val fid = doc.getString("friendUid").orEmpty()
                        .ifBlank { doc.id.removePrefix("${me}_") }
                    fid.takeIf { it.isNotBlank() && it != doc.id && it != me }
                }
                (friendUids + me).distinct().sorted()
            }
            .distinctUntilChanged()
            .retryListenerErrors("friends", listOf(me))
        emitAll(
            authorIds.flatMapLatest { authors ->
                if (authors.isEmpty()) {
                    flowOf(emptyList())
                } else {
                    combine(authors.map { statusesOf(it) }) { perAuthor ->
                        val now = com.google.firebase.Timestamp.now()
                        perAuthor.flatMap { it }
                            .distinctBy { it.statusId }
                            .filter {
                                it.uid in authors &&
                                    (it.expiresAt == null || it.expiresAt > now)
                            }
                            .sortedByDescending { it.createdAt?.seconds ?: 0L }
                            .take(100)
                    }
                }
            }
        )
    }

    /**
     * Post a status. Success means sent OR safely queued offline;
     * use [postStatusWithOutcome] to distinguish (bug 12) — a write
     * the server has not acked in 15 s is [SendOutcome.Queued],
     * never silently "lag gaya", and a rejected write is failure.
     */
    suspend fun postStatus(
        user: User, text: String, bgColor: Long, imageUrl: String = "",
        clientMessageId: String = ""
    ): Result<Unit> =
        postStatusWithOutcome(user, text, bgColor, imageUrl, clientMessageId)
            .map { }

    suspend fun postStatusWithOutcome(
        user: User, text: String, bgColor: Long, imageUrl: String = "",
        clientMessageId: String = ""
    ): Result<SendOutcome> {
        return try {
            val uid = requireUserId()
            // Identity must be the signed-in user: a stale/forged User
            // object must not post under someone else's name/avatar.
            if (user.uid.isNotBlank() && user.uid != uid) {
                return Result.failure(
                    IllegalArgumentException("Galat user, dobara login karo")
                )
            }
            if (text.isBlank() && imageUrl.isBlank()) {
                return Result.failure(IllegalArgumentException("Status khaali hai"))
            }
            val statusId = validatedClientMessageId(clientMessageId)
                ?: return Result.failure(IllegalArgumentException("Galat status id"))
            val statusRef = db.collection("statuses").document(statusId)
            // Idempotency pre-check; timeout is inconclusive exactly
            // like an exception, so fall back to cache (bug 4).
            var existingStatus = try {
                withTimeoutOrNull(5_000L) { statusRef.get().await() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { null }
            if (existingStatus == null) {
                existingStatus = try {
                    statusRef.get(
                        com.google.firebase.firestore.Source.CACHE
                    ).await()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) { null }
            }
            if (existingStatus != null && existingStatus.exists()) {
                if (existingStatus.getString("uid") != uid) {
                    return Result.failure(
                        IllegalStateException("Status id pehle se istemal me hai")
                    )
                }
                return Result.success(SendOutcome.AlreadyAccepted)
            }
            // Android Firestore has no create() (server SDK only);
            // set() keeps the offline queue, and the existence
            // pre-check above stops a retry resetting seenBy.
            val statusWrite = statusRef.set(
                mapOf(
                    "statusId" to statusId, "clientMessageId" to statusId, "uid" to uid,
                    "userName" to user.fullName, "userAvatar" to user.profileImage,
                    "text" to text.trim().take(500), "imageUrl" to imageUrl,
                    "bgColor" to bgColor,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "expiresAt" to com.google.firebase.Timestamp(
                        java.util.Date(System.currentTimeMillis() + 86400000L)
                    ),
                    "seenBy" to listOf(uid)
                )
            )
            val acked = try {
                withTimeoutOrNull(15_000L) {
                    statusWrite.await()
                    true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Rejected: if our status is in fact there (create
                // lost to an earlier accepted post), it is accepted.
                val nowExisting = try {
                    withTimeoutOrNull(5_000L) { statusRef.get().await() }
                } catch (e2: CancellationException) {
                    throw e2
                } catch (e2: Exception) { null } ?: try {
                    statusRef.get(
                        com.google.firebase.firestore.Source.CACHE
                    ).await()
                } catch (e2: CancellationException) {
                    throw e2
                } catch (e2: Exception) { null }
                if (nowExisting != null && nowExisting.exists() &&
                    nowExisting.getString("uid") == uid
                ) {
                    return Result.success(SendOutcome.AlreadyAccepted)
                }
                // Legacy-rules fallback: retry minimal original shape
                // (no clientMessageId) before giving up.
                handleFirestoreError(e, OperationType.WRITE, "statuses")
                statusRef.set(mapOf(
                    "statusId" to statusId, "uid" to uid,
                    "userName" to user.fullName,
                    "userAvatar" to user.profileImage,
                    "text" to text.trim().take(500),
                    "imageUrl" to imageUrl, "bgColor" to bgColor,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "expiresAt" to com.google.firebase.Timestamp(
                        java.util.Date(System.currentTimeMillis() + 86400000L)),
                    "seenBy" to listOf(uid)
                )).await()
                true
            }
            Result.success(
                if (acked == true) SendOutcome.Sent else SendOutcome.Queued
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // v1.8: status post failures must reach the Settings
            // error log (code only, no status text/uid).
            handleFirestoreError(e, OperationType.WRITE, "statuses")
            Result.failure(e)
        }
    }

    suspend fun markStatusSeen(statusId: String) {
        if (statusId.isBlank()) return
        // Hide-seen also applies to status views.
        if (appContext?.let { com.example.data.util.BatchCPrefs.hideSeen(it) } == true) return
        try {
            val uid = requireUserId()
            db.collection("statuses").document(statusId)
                .update("seenBy", FieldValue.arrayUnion(uid)).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepo", "Status seen skipped: ${e.message}")
        }
    }
}
