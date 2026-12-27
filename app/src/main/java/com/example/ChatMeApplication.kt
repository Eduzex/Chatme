package com.example

import android.app.Application
import com.example.ui.components.ErrorLog

class ChatMeApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching { ErrorLog.install(this) }
    }
}
