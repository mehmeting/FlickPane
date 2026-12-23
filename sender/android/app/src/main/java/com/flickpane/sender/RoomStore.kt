package com.flickpane.sender

import android.content.Context

/** Persists the single saved room code in private SharedPreferences. */
class RoomStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(FlickPaneConfig.PREFS_NAME, Context.MODE_PRIVATE)

    fun getRoom(): String? {
        val stored = prefs.getString(FlickPaneConfig.KEY_ROOM, null)
        return if (FlickPaneConfig.isValidRoom(stored)) stored else null
    }

    fun saveRoom(room: String) {
        prefs.edit().putString(FlickPaneConfig.KEY_ROOM, room).apply()
    }
}
