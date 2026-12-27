package com.example.data.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.RingtoneManager
import android.os.Build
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
import java.net.HttpURLConnection
import java.net.URL

class ChatMeMessagingService : FirebaseMessagingService() {

    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.IO + job)

    companion object {
        private const val TAG = "ChatMeFCM"
        const val CHANNEL_CHAT = "chat_messages"
        const val CHANNEL_FRIENDS = "friend_requests"
        const val CHANNEL_GROUPS = "group_messages"
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "FCM token refreshed")
        
        // Save token to Firestore if user is logged in
        val user = Firebase.auth.currentUser
        if (user != null) {
            scope.launch {
                val repository = UserRepository(applicationContext)
                repository.updateFcmToken(token)
            }
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        val notifEnabled = getSharedPreferences("chatme_batchc_prefs", MODE_PRIVATE)
            .getBoolean("notifications_enabled", true)
        if (!notifEnabled) return
        Log.d(TAG, "From: ${remoteMessage.from}")

        // Check if message contains a data payload.
        if (remoteMessage.data.isNotEmpty()) {
            Log.d(TAG, "Message data payload: ${remoteMessage.data}")
            handleDataMessage(remoteMessage.data)
        }

        // Check if message contains a notification payload.
        remoteMessage.notification?.let {
            Log.d(TAG, "Message Notification Body: ${it.body}")
            // Typically we handle data-only messages for more control, 
            // but if there's a notification object, system handles background.
            // We only need to show it manually if app is in foreground.
        }
    }

    private fun handleDataMessage(data: Map<String, String>) {
        // Signed out (or a different account now): never show stale pushes.
        if (Firebase.auth.currentUser == null) return
        val type = data["type"] ?: "message"
        val title = data["title"] ?: getString(R.string.app_name)
        val body = data["body"] ?: ""
        val chatId = data["chatId"]
        val groupId = data["groupId"]
        val senderId = data["senderId"]
        val senderImage = data["senderImage"]

        val channelId = when (type) {
            "friend_request", "friend_request_accepted" -> CHANNEL_FRIENDS
            "group_message" -> CHANNEL_GROUPS
            else -> CHANNEL_CHAT
        }

        showNotification(title, body, channelId, data)
    }

    private fun showNotification(
        title: String,
        body: String,
        channelId: String,
        data: Map<String, String>
    ) {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            // Add all data to intent for deep linking
            data.forEach { (key, value) -> putExtra(key, value) }
        }

        // Unique request code per conversation so intents don't overwrite
        // each other; FLAG_UPDATE_CURRENT keeps the latest extras.
        val requestCode = (data["chatId"] ?: data["groupId"] ?: data["type"] ?: title)
            .hashCode()
        val pendingIntent = PendingIntent.getActivity(
            this, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val defaultSoundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        
        val notificationBuilder = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_launcher_foreground) // Use app icon
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setSound(defaultSoundUri)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_HIGH)

        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Since android Oreo notification channel is needed.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channelName = when (channelId) {
                CHANNEL_FRIENDS -> "Friend Requests"
                CHANNEL_GROUPS -> "Group Messages"
                else -> "Chat Messages"
            }
            val channel = NotificationChannel(
                channelId,
                channelName,
                NotificationManager.IMPORTANCE_HIGH
            )
            notificationManager.createNotificationChannel(channel)
        }

        val notificationId = (data["chatId"] ?: data["groupId"] ?: title).hashCode()
        // Large-icon bitmap loads on IO, never on the FCM/main thread.
        val imageUrl = data["senderImage"]
        if (!imageUrl.isNullOrBlank() && imageUrl.startsWith("https://")) {
            scope.launch {
                val bitmap = getBitmapFromUrl(imageUrl)
                if (bitmap != null) notificationBuilder.setLargeIcon(bitmap)
                try {
                    notificationManager.notify(notificationId, notificationBuilder.build())
                } catch (e: SecurityException) {
                    Log.w(TAG, "Notification permission not granted")
                }
            }
        } else {
            try {
                notificationManager.notify(notificationId, notificationBuilder.build())
            } catch (e: SecurityException) {
                Log.w(TAG, "Notification permission not granted")
            }
        }
    }

    private fun getBitmapFromUrl(imageUrl: String): Bitmap? {
        return try {
            val url = URL(imageUrl)
            val connection = url.openConnection() as HttpURLConnection
            connection.doInput = true
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.connect()
            connection.inputStream.use { input ->
                BitmapFactory.decodeStream(input)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting notification bitmap", e)
            null
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        job.cancel()
    }
}
