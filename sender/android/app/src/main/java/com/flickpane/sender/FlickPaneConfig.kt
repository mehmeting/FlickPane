package com.flickpane.sender

import java.net.URI
import java.security.SecureRandom
import java.util.Locale

/**
 * FlickPane wire contract v1.2. Keep these values in sync with docs/01-architecture-contract.md
 * and receiver/index.html.
 */
object FlickPaneConfig {

    // Room naming: exactly six decimal digits, leading zeros included (000000–999999).
    const val ROOM_DIGITS = 6
    private const val ROOM_SPACE = 1_000_000
    private val ROOM_REGEX = Regex("^\\d{6}$")
    private val LEGACY_ROOM_PREFIX_REGEX = Regex("^flick-")
    private val NTFY_URL_PREFIX_REGEX = Regex("^https?://ntfy\\.sh/")
    private val URL_TAIL_REGEX = Regex("[?#].*$")

    // Catbox
    const val CATBOX_ENDPOINT = "https://catbox.moe/user/api.php"
    private val CATBOX_URL_REGEX = Regex("^https://files\\.catbox\\.moe/[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")
    private const val CATBOX_RESPONSE_CAP_BYTES = 2048
    private const val CATBOX_URL_MAX_CHARS = 200

    // ntfy
    const val NTFY_ORIGIN = "https://ntfy.sh"
    const val NTFY_CACHE_CONTROL_HEADER = "X-Cache"
    const val NTFY_CACHE_CONTROL_VALUE = "no"

    // Timing budget (milliseconds)
    const val HIDE_SETTLE_MS = 180L
    const val CAPTURE_TIMEOUT_MS = 3000L
    const val TAP_DEBOUNCE_MS = 800L
    const val UPLOAD_CONNECT_TIMEOUT_MS = 15_000L
    const val UPLOAD_WRITE_TIMEOUT_MS = 30_000L
    const val UPLOAD_READ_TIMEOUT_MS = 20_000L
    const val UPLOAD_TOTAL_TIMEOUT_MS = 45_000L
    const val SIGNAL_ATTEMPT_TIMEOUT_MS = 8_000L
    const val SIGNAL_MAX_ATTEMPTS = 3
    val SIGNAL_BACKOFF_MS = longArrayOf(1_000L, 2_000L)
    const val SIGNAL_RETRY_AFTER_CAP_MS = 5_000L
    const val BUBBLE_MODE_RESET_MS = 1400L

    // Limits
    const val MAX_UPLOAD_BYTES = 15 * 1024 * 1024

    // Bubble
    const val BUBBLE_SIZE_DP = 72
    const val BUBBLE_DISMISS_ZONE_DP = 120
    const val BUBBLE_SIDE_LEFT = "left"
    const val BUBBLE_SIDE_RIGHT = "right"

    // Persistence
    const val PREFS_NAME = "flickpane_prefs"
    const val KEY_ROOM = "room"
    const val KEY_BUBBLE_SIDE = "bubble_side"
    const val KEY_BUBBLE_Y = "bubble_y"
    const val KEY_THEME_MODE = "theme_mode"
    const val THEME_LIGHT = "light"
    const val THEME_DARK = "dark"

    // Service
    const val EXTRA_ROOM = "extra_room"
    const val EXTRA_PROJECTION_RESULT_CODE = "extra_projection_result_code"
    const val EXTRA_PROJECTION_DATA = "extra_projection_data"
    const val ACTION_STOP = "com.flickpane.sender.action.STOP"
    const val NOTIFICATION_CHANNEL_ID = "flickpane_bubble"
    const val NOTIFICATION_ID = 4101

    fun isValidRoom(value: String?): Boolean = value != null && ROOM_REGEX.matches(value)

    fun publishUrl(room: String): String = "$NTFY_ORIGIN/$room"

    /**
     * Mirrors the receiver's normalization: trim, lowercase, strip a pasted ntfy.sh URL or /sse
     * suffix, accept an optional legacy flick- prefix, then enforce the six-digit room regex.
     */
    fun normalizeRoomInput(raw: String?): String? {
        var value = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
        value = NTFY_URL_PREFIX_REGEX.replace(value, "")
        value = URL_TAIL_REGEX.replace(value, "")
        value = value.trimEnd('/')
        if (value.endsWith("/sse")) value = value.dropLast(4)
        value = LEGACY_ROOM_PREFIX_REGEX.replace(value, "")
        return if (isValidRoom(value)) value else null
    }

    /** CSPRNG six-digit room generator (000000–999999); kept for tests and local tools. */
    fun generateRoom(random: SecureRandom = SecureRandom()): String {
        return random.nextInt(ROOM_SPACE).toString().padStart(ROOM_DIGITS, '0')
    }

    /**
     * Returns the validated URL, or null when [raw] is not exactly one direct Catbox file link.
     * This rejects empty bodies, error text, HTML, http links, other hosts, queries, fragments,
     * credentials, ports, and responses above the 2,048-byte cap.
     */
    fun validateCatboxResponse(raw: String): String? {
        if (raw.toByteArray(Charsets.UTF_8).size > CATBOX_RESPONSE_CAP_BYTES) return null
        val trimmed = raw.trim { it == ' ' || it == '\t' || it == '\r' || it == '\n' }
        if (trimmed.isEmpty() || trimmed.length > CATBOX_URL_MAX_CHARS) return null
        if (trimmed.any { it.isWhitespace() || it.isISOControl() || it in "<>\"'\\" }) return null
        if (!CATBOX_URL_REGEX.matches(trimmed)) return null

        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            return null
        }
        if (uri.scheme != "https") return null
        if (uri.host != "files.catbox.moe") return null
        if (uri.port != -1) return null
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        val path = uri.path ?: return null
        if (path.contains("..")) return null
        return trimmed
    }

    fun uploadFileName(epochMillis: Long): String {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US)
            .format(java.util.Date(epochMillis))
        return "flick-$stamp.jpg"
    }
}
