package com.example

import android.app.Application
import com.example.data.util.ChatNotificationManager
import com.example.ui.components.ErrorLog

class ChatMeApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching { ErrorLog.install(this) }
        // Create the high-importance notification channels at process
        // start, not only after login: a data push that wakes a
        // killed app (and any tray-rendered push using the manifest
        // default channel) must find channel_direct_messages etc.
        // already existing with HIGH importance.
        runCatching { ChatNotificationManager.init(this) }
    }
}
