package com.example.data.util

import android.content.Context

/**
 * v1.7 per-device chat preferences (WhatsApp-like, local only):
 * mute chat, starred messages, pinned message per chat, clear-chat
 * hide-before timestamp. Local by design: Firestore rules whitelist
 * message/chat fields, and these are personal-device choices anyway.
 */
object V17Prefs {
    private fun prefs(context: Context) =
        context.getSharedPreferences("chatme_v17", Context.MODE_PRIVATE)

    fun isMuted(context: Context, chatKey: String): Boolean =
        prefs(context).getBoolean("mute_$chatKey", false)

    fun setMuted(context: Context, chatKey: String, muted: Boolean) {
        prefs(context).edit().putBoolean("mute_$chatKey", muted).apply()
    }

    fun starredIds(context: Context): Set<String> =
        prefs(context).getStringSet("starred", emptySet()) ?: emptySet()

    fun isStarred(context: Context, messageId: String): Boolean =
        messageId in starredIds(context)

    fun toggleStarred(context: Context, messageId: String): Boolean {
        val current = starredIds(context).toMutableSet()
        val nowStarred = if (messageId in current) {
            current.remove(messageId); false
        } else {
            current.add(messageId); true
        }
        prefs(context).edit().putStringSet("starred", current).apply()
        return nowStarred
    }

    fun pinnedMessageId(context: Context, chatKey: String): String =
        prefs(context).getString("pin_$chatKey", "") ?: ""

    fun setPinned(context: Context, chatKey: String, messageId: String) {
        prefs(context).edit().putString("pin_$chatKey", messageId).apply()
    }

    /** Messages at/before this epoch-ms are hidden on this device. */
    fun clearedBeforeMs(context: Context, chatKey: String): Long =
        prefs(context).getLong("clear_$chatKey", 0L)

    fun clearChat(context: Context, chatKey: String) {
        prefs(context).edit()
            .putLong("clear_$chatKey", System.currentTimeMillis())
            .apply()
    }
}
