package com.example.call

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.repository.ChatRepository
import com.example.data.util.ChatNotificationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Missed-call alert + call history. Replaces the ringing notification
 * (same id) only when the call ended unanswered by timeout or caller
 * cancel. Declined/answered calls are recorded in history silently —
 * never a missed alert.
 */
object MissedCallNotifier {

    private const val PREFS = "chatme_call_history"
    private const val KEY_HISTORY = "history_json"
    private const val KEY_SEEN = "seen_call_ids"

    fun onUnanswered(
        context: Context, callId: String, callerId: String,
        callerName: String, chatId: String, groupId: String,
        isVideo: Boolean, status: String
    ) {
        // Declined by me / answered (here or another device): no alert.
        if (status == "declined" || status == "active") {
            record(context, callId, callerId, callerName, isVideo, status)
            return
        }
        if (!markSeen(context, callId)) return // already alerted
        record(context, callId, callerId, callerName, isVideo, "missed")
        showMissedNotification(context, callerId, callerName, chatId, groupId, isVideo)
        // Save in chat (callee side; caller already logs their side).
        if (chatId.isNotBlank() && groupId.isBlank()) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching {
                    ChatRepository(context.applicationContext)
                        .sendMessage(chatId, "📞 Missed call")
                }
            }
        }
    }

    fun recordOutcome(
        context: Context, callId: String, peerId: String,
        peerName: String, isVideo: Boolean, outcome: String
    ) = record(context, callId, peerId, peerName, isVideo, outcome)

    private fun showMissedNotification(
        context: Context, callerId: String, callerName: String,
        chatId: String, groupId: String, isVideo: Boolean
    ) {
        ChatNotificationManager.init(context)
        fun activityPi(request: Int, action: String): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
                putExtra("type", "missed_call")
                putExtra("callAction", action)
                putExtra("chatId", chatId)
                putExtra("groupId", groupId)
                putExtra("senderId", callerId)
                putExtra("senderName", callerName)
                putExtra("isVideo", isVideo.toString())
            }
            return PendingIntent.getActivity(
                context, request, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val notification = NotificationCompat.Builder(
            context, ChatNotificationManager.CHANNEL_CALLS
        )
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Missed call from $callerName")
            .setContentText(
                if (isVideo) "Missed video call" else "Missed voice call"
            )
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(activityPi(77002, "message"))
            .addAction(0, "Call back", activityPi(77003, "callback"))
            .addAction(0, "Message", activityPi(77004, "message"))
            .build()
        try {
            context.getSystemService(NotificationManager::class.java)
                ?.notify(IncomingCallService.NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
        }
    }

    private fun markSeen(context: Context, callId: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = prefs.getStringSet(KEY_SEEN, emptySet()) ?: emptySet()
        if (callId in seen) return false
        prefs.edit().putStringSet(
            KEY_SEEN, (seen + callId).toList().takeLast(200).toSet()
        ).apply()
        return true
    }

    private fun record(
        context: Context, callId: String, peerId: String,
        peerName: String, isVideo: Boolean, outcome: String
    ) {
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val arr = JSONArray(prefs.getString(KEY_HISTORY, "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                if (arr.optJSONObject(i)?.optString("callId") == callId) return
            }
            arr.put(
                JSONObject()
                    .put("callId", callId).put("peerId", peerId)
                    .put("peerName", peerName).put("isVideo", isVideo)
                    .put("outcome", outcome)
                    .put("at", System.currentTimeMillis())
            )
            val trimmed = JSONArray()
            for (i in maxOf(0, arr.length() - 200) until arr.length()) {
                trimmed.put(arr.get(i))
            }
            prefs.edit().putString(KEY_HISTORY, trimmed.toString()).apply()
        } catch (_: Exception) {
        }
    }
}
