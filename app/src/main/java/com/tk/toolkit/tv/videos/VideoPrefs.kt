package com.tk.toolkit.tv.videos

import android.content.Context
import androidx.core.content.edit

/** A Windows PC's shared folder, reached over SMB. */
data class SmbServer(
    val host: String,
    val user: String,
    val password: String,
    val share: String,
)

/**
 * The video player's own settings, kept apart from the launcher's so the PC password never
 * ends up in the settings backup code: the PC's shared folder, the last folder opened and
 * where each video was left.
 */
class VideoPrefs(context: Context) {

    private val prefs = context.getSharedPreferences("videos", Context.MODE_PRIVATE)

    var server: SmbServer?
        get() {
            val host = prefs.getString(KEY_HOST, null) ?: return null
            val share = prefs.getString(KEY_SHARE, null) ?: return null
            return SmbServer(host, prefs.getString(KEY_USER, "").orEmpty(), prefs.getString(KEY_PASSWORD, "").orEmpty(), share)
        }
        set(value) = prefs.edit {
            if (value == null) {
                remove(KEY_HOST); remove(KEY_SHARE); remove(KEY_USER); remove(KEY_PASSWORD); remove(KEY_FOLDER)
            } else {
                putString(KEY_HOST, value.host)
                putString(KEY_SHARE, value.share)
                putString(KEY_USER, value.user)
                putString(KEY_PASSWORD, value.password)
            }
        }

    /** Folder last browsed inside the share ("" = its root), reopened next time. */
    var lastFolder: String
        get() = prefs.getString(KEY_FOLDER, "").orEmpty()
        set(value) = prefs.edit { putString(KEY_FOLDER, value) }

    /** Where [uri] was left, in ms, or 0 if it was never played or was watched to the end. */
    fun resumePosition(uri: String): Long = prefs.getLong(KEY_POSITION + uri.hashCode(), 0L)

    fun saveResumePosition(uri: String, positionMs: Long, durationMs: Long) = prefs.edit {
        val key = KEY_POSITION + uri.hashCode()
        val nearEnd = durationMs > 0 && positionMs > durationMs - END_MARGIN_MS
        if (positionMs < MIN_RESUME_MS || nearEnd) remove(key) else putLong(key, positionMs)
    }

    private companion object {
        const val KEY_HOST = "smb_host"
        const val KEY_SHARE = "smb_share"
        const val KEY_USER = "smb_user"
        const val KEY_PASSWORD = "smb_password"
        const val KEY_FOLDER = "last_folder"
        const val KEY_POSITION = "pos_"
        /** Not worth resuming before this, and "watched" once this close to the end. */
        const val MIN_RESUME_MS = 30_000L
        const val END_MARGIN_MS = 120_000L
    }
}
