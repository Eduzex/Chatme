package com.example.data.util

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.RingtoneManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.repository.UserRepository
import com.google.firebase.auth.auth
import com.google.firebase.Firebase
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

class ChatMeMessagingService : FirebaseMessagingService() {

    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.IO + job)

    companion object {
        private const val TAG = "ChatMeFCM"

        // One channel set shared with the Firestore listener path
        // (audit B13/W8): no duplicate channels in system settings.
        const val CHANNEL_CHAT = ChatNotificationManager.CHANNEL_CHATS
        const val CHANNEL_FRIENDS = ChatNotificationManager.CHANNEL_FRIENDS
        const val CHANNEL_GROUPS = ChatNotificationManager.CHANNEL_GROUPS
        private const val MAX_ICON_BYTES = 512 * 1024
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "FCM token refreshed")
        if (Firebase.auth.currentUser != null) {
            scope.launch {
                try {
                    UserRepository(applicationContext).updateFcmToken(token)
                } catch (e: Exception) {
                    Log.w(TAG, "FCM token update failed")
                }
            }
        } else {
            // Logged out: keep the token so the next login can register it
            // instead of dropping it (audit B16). Login code should read
            // and clear "pending_fcm_token" from chatme_batchc_prefs.
            try {
                getSharedPreferences("chatme_batchc_prefs", MODE_PRIVATE)
                    .edit().putString("pending_fcm_token", token).apply()
            } catch (_: Exception) {
            }
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        val notifEnabled = getSharedPreferences("chatme_batchc_prefs", MODE_PRIVATE)
            .getBoolean("notifications_enabled", true)
        if (!notifEnabled) return
        // Never log payload content: titles/bodies/chat ids are private
        // (audit S14).
        if (remoteMessage.data.isNotEmpty()) {
            handleDataMessage(remoteMessage.data)
            return
        }
        // Notification-payload push reaching the service means the app is
        // in the foreground (system shows it itself in background); show
        // it through the same dedupe/masking path instead of dropping it.
        remoteMessage.notification?.let { notification ->
            handleDataMessage(
                mapOf(
                    "type" to "message",
                    "title" to (notification.title ?: getString(R.string.app_name)),
                    "body" to (notification.body ?: "")
                )
            )
        }
    }

    private fun handleDataMessage(data: Map<String, String>) {
        // Signed out: never show stale pushes.
        val currentUid = Firebase.auth.currentUser?.uid ?: return
        // Bound to the current account (audit S15): if the push names a
        // recipient and it is not the signed-in user, drop it.
        val recipientId = data["recipientId"] ?: data["targetUserId"]
            ?: data["receiverId"]
        if (!recipientId.isNullOrBlank() && recipientId != currentUid) return

        val type = data["type"] ?: "message"
        val chatId = data["chatId"]
        val groupId = data["groupId"]
        val senderId = data["senderId"]
        val conversationId = chatId ?: groupId
        val locked = ChatNotificationManager.isConversationLocked(
            this, conversationId
        )
        val encrypted = data["encrypted"] == "true" ||
            (data["body"] ?: "").startsWith("🔒")

        val title = when {
            locked -> "ChatMe"
            else -> data["title"]?.ifBlank { null } ?: getString(R.string.app_name)
        }
        val body = when {
            locked || encrypted -> "🔒 New message"
            else -> ChatNotificationManager.notificationPreview(
                this, conversationId, data["body"] ?: ""
            )
        }

        val channelId = when (type) {
            "friend_request", "friend_request_accepted" -> CHANNEL_FRIENDS
            "group_message" -> CHANNEL_GROUPS
            else -> CHANNEL_CHAT
        }

        // Shared claim: suppresses self-messages, the foreground-open
        // conversation, and duplicates already posted by the Firestore
        // listener path for the same message (audit B13/B14).
        val claimed = ChatNotificationManager.claimMessageNotification(
            messageId = data["messageId"],
            chatId = chatId,
            groupId = groupId,
            senderId = senderId,
            currentUid = currentUid
        )
        if (!claimed) return

        showNotification(title, body, channelId, data, locked)
    }

    private fun showNotification(
        title: String,
        body: String,
        channelId: String,
        data: Map<String, String>,
        locked: Boolean
    ) {
        // Channels are created once, with descriptions/sound/vibration,
        // by ChatNotificationManager.
        ChatNotificationManager.init(this)

        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            // Deep-link extras only; never forward sender image/name for a
            // locked chat.
            data.forEach { (key, value) ->
                if (locked && (key == "senderImage" || key == "senderName" ||
                        key == "groupName" || key == "groupImage")
                ) {
                    putExtra(key, "")
                } else {
                    putExtra(key, value)
                }
            }
        }

        val requestKey = data["chatId"] ?: data["groupId"]
            ?: data["requestId"] ?: data["type"] ?: title
        val pendingIntent = PendingIntent.getActivity(
            this, requestKey.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val defaultSoundUri = RingtoneManager.getDefaultUri(
            RingtoneManager.TYPE_NOTIFICATION
        )

        fun buildBuilder(onlyAlertOnce: Boolean) =
            NotificationCompat.Builder(this, channelId)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setSound(defaultSoundUri)
                .setVibrate(longArrayOf(0, 250, 150, 250))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setOnlyAlertOnce(onlyAlertOnce)
                .setContentIntent(pendingIntent)

        val notificationManager =
            getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
        val notificationId = requestKey.hashCode()

        // Post immediately; the large icon (if any) updates the same
        // notification afterwards without re-alerting, so a slow image
        // fetch can never delay or lose the notification (audit W3).
        try {
            notificationManager.notify(notificationId, buildBuilder(false).build())
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification permission not granted")
            return
        }

        val imageUrl = if (locked) null else data["senderImage"]
        if (!imageUrl.isNullOrBlank() && imageUrl.startsWith("https://")) {
            scope.launch {
                val bitmap = getBitmapFromUrl(imageUrl) ?: return@launch
                try {
                    notificationManager.notify(
                        notificationId,
                        buildBuilder(true).setLargeIcon(bitmap).build()
                    )
                } catch (e: SecurityException) {
                    Log.w(TAG, "Notification permission not granted")
                }
            }
        }
    }

    /**
     * Bounded large-icon fetch (audit C1): at most 512KB downloaded,
     * decoded with bounds + sampling to <=256px, so a huge push image
     * cannot OOM the service. The Firebase token is attached only for the
     * exact storage host, and redirects are not followed, so the token
     * can never be forwarded to another host.
     */
    private fun getBitmapFromUrl(imageUrl: String): Bitmap? {
        return try {
            val connection = URL(imageUrl).openConnection() as HttpURLConnection
            connection.doInput = true
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            if (ChatMeCloudClient.isStorageUrl(imageUrl)) {
                ChatMeCloudClient.getFirebaseTokenBlocking()?.let { token ->
                    connection.setRequestProperty("Authorization", "Bearer $token")
                }
            }
            connection.connect()
            if (connection.responseCode !in 200..299) {
                connection.disconnect()
                return null
            }
            val bytes = connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (total < MAX_ICON_BYTES) {
                    val n = input.read(
                        buffer, 0, minOf(buffer.size, MAX_ICON_BYTES - total)
                    )
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    total += n
                }
                out.toByteArray()
            }
            connection.disconnect()
            if (bytes.isEmpty()) return null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sampleSize * 2) >= 256) {
                sampleSize *= 2
            }
            val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (e: OutOfMemoryError) {
            null
        } catch (e: Exception) {
            Log.w(TAG, "Notification icon fetch failed")
            null
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        job.cancel()
    }

}
