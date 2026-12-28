package com.example.call

import android.content.Context

/** Filled in by the missed-call fix; kept separate so ringing stops cleanly. */
object MissedCallNotifier {
    fun onUnanswered(
        context: Context, callId: String, callerId: String,
        callerName: String, chatId: String, groupId: String,
        isVideo: Boolean, status: String
    ) {
        // Implemented in the next commit.
    }
}
