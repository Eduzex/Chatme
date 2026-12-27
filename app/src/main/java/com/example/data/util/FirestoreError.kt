package com.example.data.util

import android.util.Log
import com.google.firebase.firestore.FirebaseFirestoreException
import org.json.JSONObject

enum class OperationType(val value: String) {
    CREATE("create"),
    UPDATE("update"),
    DELETE("delete"),
    LIST("list"),
    GET("get"),
    WRITE("write"),
}

/**
 * Logs a Firestore failure without leaking PII into logcat.
 *
 * Exception messages and document paths can contain uids, chat ids,
 * emails, or message content, so neither is logged verbatim: only the
 * Firestore error code (or exception type), the operation, and the
 * top-level collection name are recorded. The returned JSON keeps the
 * same shape as before for any caller that inspects it.
 */
fun handleFirestoreError(
    // Throwable, not Exception: Flow.catch hands callers a Throwable.
    exception: Throwable,
    operationType: OperationType,
    path: String?
): String {
    val code = (exception as? FirebaseFirestoreException)?.code?.name
        ?: exception.javaClass.simpleName
    // Collection name only ("chats", "users", ...); document ids in the
    // rest of the path identify people/conversations and are dropped.
    val collection = path
        ?.substringBefore('/')
        ?.takeIf { it.isNotBlank() && it.all { c -> c.isLetterOrDigit() || c == '_' } }
    val errorInfoJson = JSONObject().apply {
        put("error", code)
        put("operationType", operationType.value)
        put("path", collection ?: JSONObject.NULL)
    }
    val jsonString = errorInfoJson.toString()
    // No throwable: its message/stack can embed the same PII.
    Log.e("FirestoreError", "Firestore Error: $jsonString")
    runCatching { com.example.ui.components.ErrorLog.log("FIRESTORE", jsonString) }
    return jsonString
}
