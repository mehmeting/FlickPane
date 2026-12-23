package com.flickpane.sender

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.snackbar.Snackbar
import com.flickpane.sender.databinding.ActivityMainBinding
import com.flickpane.sender.databinding.ItemPermissionBinding

/**
 * Setup screen: room code entry, live permission checklist, OEM keep-alive guidance, and the
 * Start/Stop toggle for FlickPaneBubbleService.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var roomStore: RoomStore

    private val mainHandler = Handler(Looper.getMainLooper())
    private var savedRoom: String? = null
    private var serviceStartRequestedAt: Long = 0L
    private var pendingStartRoom: String? = null
    private var consentInFlight: Boolean = false

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) showMessage(getString(R.string.toast_notifications_off))
        refreshUi()
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        consentInFlight = false
        val room = pendingStartRoom
        pendingStartRoom = null
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null && room != null) {
            serviceStartRequestedAt = SystemClock.elapsedRealtime()
            startBubbleService(room, result.resultCode, data)
        } else {
            serviceStartRequestedAt = 0L
            showMessage(getString(R.string.toast_projection_denied))
        }
        refreshUi()
        binding.root.postDelayed({ refreshUi() }, 700L)
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            refreshUi()
            mainHandler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets()

        roomStore = RoomStore(this)
        savedRoom = roomStore.getRoom()
        binding.roomInput.setText(savedRoom.orEmpty())

        setupPermissionRows()
        bindActions()
        refreshThemeButton()
        refreshUi()
    }

    /** Keeps content below the status bar and cutout, above the navigation bar and keyboard. */
    private fun applySystemBarInsets() {
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val controller = WindowCompat.getInsetsController(window, binding.root)
        controller.isAppearanceLightStatusBars = !night
        controller.isAppearanceLightNavigationBars = !night

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }
        ViewCompat.requestApplyInsets(binding.root)
    }

    override fun onResume() {
        super.onResume()
        mainHandler.removeCallbacks(pollRunnable)
        mainHandler.post(pollRunnable)
    }

    override fun onPause() {
        super.onPause()
        mainHandler.removeCallbacks(pollRunnable)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------------------------------------------------------------------------------------------
    // Wiring
    // ---------------------------------------------------------------------------------------------

    private fun setupPermissionRows() {
        configureStaticRow(
            binding.permOverlay,
            R.string.perm_overlay_title,
            R.string.perm_overlay_desc
        ) { openOverlaySettings() }

        configureStaticRow(
            binding.permScreenCapture,
            R.string.perm_screen_capture_title,
            R.string.perm_screen_capture_desc
        ) {
            // The system consent dialog is opened by Start FlickPane, not from this row.
        }

        configureStaticRow(
            binding.permBattery,
            R.string.perm_battery_title,
            R.string.perm_battery_desc
        ) { openBatterySettings() }

        configureStaticRow(
            binding.permNotifications,
            R.string.perm_notifications_title,
            R.string.perm_notifications_desc
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun configureStaticRow(
        row: ItemPermissionBinding,
        titleRes: Int,
        descriptionRes: Int,
        onAction: () -> Unit
    ) {
        row.rowTitle.setText(titleRes)
        row.rowDescription.setText(descriptionRes)
        row.rowAction.setOnClickListener { onAction() }
    }

    private fun bindActions() {
        binding.roomInput.doAfterTextChanged {
            if (binding.roomInputLayout.error != null) binding.roomInputLayout.error = null
            refreshServiceUi()
        }

        binding.btnPasteRoom.setOnClickListener { pasteRoomFromClipboard() }
        binding.btnSaveRoom.setOnClickListener { attemptSaveRoom(showSuccess = true) }
        binding.btnToggleService.setOnClickListener { handleToggleService() }
        binding.btnAppSettings.setOnClickListener { openAppDetails() }
        binding.btnTheme.setOnClickListener { toggleDarkMode() }
    }

    // ---------------------------------------------------------------------------------------------
    // Appearance
    // ---------------------------------------------------------------------------------------------

    private fun isNightMode(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun refreshThemeButton() {
        val night = isNightMode()
        binding.btnTheme.setText(if (night) R.string.theme_switch_to_light else R.string.theme_switch_to_dark)
        binding.btnTheme.contentDescription = getString(
            if (night) R.string.theme_switch_to_light_desc else R.string.theme_switch_to_dark_desc
        )
    }

    private fun toggleDarkMode() {
        val target = if (isNightMode()) FlickPaneConfig.THEME_LIGHT else FlickPaneConfig.THEME_DARK
        getSharedPreferences(FlickPaneConfig.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(FlickPaneConfig.KEY_THEME_MODE, target)
            .apply()
        AppCompatDelegate.setDefaultNightMode(
            if (target == FlickPaneConfig.THEME_DARK) {
                AppCompatDelegate.MODE_NIGHT_YES
            } else {
                AppCompatDelegate.MODE_NIGHT_NO
            }
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Polling refresh
    // ---------------------------------------------------------------------------------------------

    private fun refreshUi() {
        refreshRoomUi()
        refreshPermissions()
        refreshServiceUi()
    }

    private fun refreshRoomUi() {
        val room = savedRoom
        val running = FlickPaneBubbleService.isRunning
        binding.roomStatusChip.setText(if (room == null) R.string.room_chip_none else R.string.room_chip_saved)
        if (room == null) {
            binding.roomSavedLabel.setText(R.string.room_none_title)
            binding.roomSavedDetail.setText(R.string.room_none_detail)
        } else {
            binding.roomSavedLabel.text = getString(R.string.room_saved_title, room)
            binding.roomSavedDetail.text = getString(
                if (running) R.string.room_running_detail else R.string.room_saved_detail,
                room
            )
        }
    }

    private fun refreshPermissions() {
        val overlayOk = PermissionChecks.hasOverlayPermission(this)
        renderRow(
            row = binding.permOverlay,
            ok = overlayOk,
            status = statusText(overlayOk),
            actionText = getString(R.string.perm_overlay_action),
            infoOnly = false
        )

        renderRow(
            row = binding.permScreenCapture,
            ok = false,
            status = getString(R.string.perm_screen_capture_status),
            actionText = "",
            infoOnly = true
        )

        val batteryOk = PermissionChecks.isIgnoringBatteryOptimizations(this)
        renderRow(
            row = binding.permBattery,
            ok = batteryOk,
            status = statusText(batteryOk),
            actionText = getString(R.string.perm_battery_action),
            infoOnly = false
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val notificationsOk = PermissionChecks.hasNotificationPermission(this)
            renderRow(
                row = binding.permNotifications,
                ok = notificationsOk,
                status = statusText(notificationsOk),
                actionText = getString(R.string.perm_notifications_action),
                infoOnly = false
            )
        } else {
            renderRow(
                row = binding.permNotifications,
                ok = true,
                status = getString(R.string.perm_status_not_required),
                actionText = "",
                infoOnly = false
            )
        }
    }

    private fun statusText(ok: Boolean): String =
        getString(if (ok) R.string.perm_status_ready else R.string.perm_status_needed)

    private fun renderRow(
        row: ItemPermissionBinding,
        ok: Boolean,
        status: String,
        actionText: String,
        infoOnly: Boolean
    ) {
        val indicatorBackground: Int
        val indicatorTextColor: Int
        val statusColor: Int
        when {
            ok -> {
                row.rowIndicator.text = "✓"
                indicatorBackground = R.color.flick_live
                indicatorTextColor = R.color.flick_on_live
                statusColor = R.color.flick_live
            }
            infoOnly -> {
                row.rowIndicator.text = "i"
                indicatorBackground = R.color.flick_paper
                indicatorTextColor = R.color.flick_muted
                statusColor = R.color.flick_muted
            }
            else -> {
                row.rowIndicator.text = "!"
                indicatorBackground = R.color.flick_amber_tint
                indicatorTextColor = R.color.flick_amber
                statusColor = R.color.flick_amber
            }
        }

        ViewCompat.setBackgroundTintList(
            row.rowIndicator,
            ColorStateList.valueOf(ContextCompat.getColor(this, indicatorBackground))
        )
        row.rowIndicator.setTextColor(ContextCompat.getColor(this, indicatorTextColor))
        row.rowStatus.text = status
        row.rowStatus.setTextColor(ContextCompat.getColor(this, statusColor))
        row.rowAction.text = actionText
        row.rowAction.visibility = if (!ok && !infoOnly) View.VISIBLE else View.GONE
    }

    private fun refreshServiceUi() {
        val running = FlickPaneBubbleService.isRunning
        if (running) serviceStartRequestedAt = 0L

        val elapsed = if (serviceStartRequestedAt > 0L) {
            SystemClock.elapsedRealtime() - serviceStartRequestedAt
        } else {
            Long.MAX_VALUE
        }
        val starting = !running && elapsed < START_GRACE_MS

        val inputRoom = FlickPaneConfig.normalizeRoomInput(binding.roomInput.text?.toString())
        val canStart = inputRoom != null && PermissionChecks.canStart(this)

        val dotRes: Int
        val titleRes: Int
        val badgeRes: Int
        val bodyRes: Int
        val buttonRes: Int
        val buttonTintRes: Int
        val buttonEnabled: Boolean

        when {
            running -> {
                dotRes = R.drawable.bg_live_dot
                titleRes = R.string.service_title_running
                badgeRes = R.string.service_badge_live
                bodyRes = R.string.service_body_running
                buttonRes = R.string.stop_service
                buttonTintRes = R.color.flick_danger_button
                buttonEnabled = true
            }
            starting -> {
                dotRes = R.drawable.bg_stopped_dot
                titleRes = R.string.service_title_starting
                badgeRes = R.string.service_badge_starting
                bodyRes = R.string.service_body_starting
                buttonRes = R.string.start_service
                buttonTintRes = R.color.flick_cobalt
                buttonEnabled = false
            }
            else -> {
                dotRes = R.drawable.bg_stopped_dot
                titleRes = R.string.service_title_stopped
                badgeRes = R.string.service_badge_stopped
                bodyRes = R.string.service_body_stopped
                buttonRes = R.string.start_service
                buttonTintRes = R.color.flick_cobalt
                buttonEnabled = canStart
            }
        }

        binding.serviceDot.setBackgroundResource(dotRes)
        binding.serviceStateTitle.setText(titleRes)
        binding.serviceStateBadge.setText(badgeRes)
        binding.serviceStateBody.setText(bodyRes)
        binding.btnToggleService.setText(buttonRes)
        binding.btnToggleService.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, buttonTintRes))
        binding.btnToggleService.setTextColor(ContextCompat.getColor(this, R.color.flick_white))
        binding.btnToggleService.isEnabled = buttonEnabled
        binding.btnToggleService.alpha = if (buttonEnabled) 1f else 0.45f
    }

    // ---------------------------------------------------------------------------------------------
    // Room handling
    // ---------------------------------------------------------------------------------------------

    private fun pasteRoomFromClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = clipboard?.primaryClip
        val text = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0).coerceToText(this)?.toString().orEmpty()
        } else {
            ""
        }
        if (text.isBlank()) {
            showMessage(getString(R.string.toast_clipboard_empty))
            return
        }
        // Normalize first: the field only holds six digits, so a pasted ntfy.sh URL or legacy
        // flick- code is reduced to the room code before it reaches the input filter.
        val normalized = FlickPaneConfig.normalizeRoomInput(text)
            ?: FlickPaneConfig.normalizeRoomInput(text.replace(Regex("\\s+"), ""))
        if (normalized == null) {
            showMessage(getString(R.string.toast_clipboard_invalid))
            return
        }
        binding.roomInput.setText(normalized)
        binding.roomInput.setSelection(binding.roomInput.text?.length ?: 0)
        binding.roomInputLayout.error = null
        showMessage(getString(R.string.toast_pasted))
        refreshServiceUi()
    }

    private fun attemptSaveRoom(showSuccess: Boolean): String? {
        val raw = binding.roomInput.text?.toString().orEmpty()
        val normalized = FlickPaneConfig.normalizeRoomInput(raw)
        if (normalized == null) {
            binding.roomInputLayout.error = getString(R.string.room_error_format)
            return null
        }
        binding.roomInputLayout.error = null

        if (raw != normalized) {
            binding.roomInput.setText(normalized)
            binding.roomInput.setSelection(normalized.length)
        }

        val changed = savedRoom != normalized
        savedRoom = normalized
        roomStore.saveRoom(normalized)

        // If the bubble is already live, apply the new room immediately by restarting the command.
        if (changed && FlickPaneBubbleService.isRunning) {
            startBubbleService(normalized)
        }

        if (showSuccess) showMessage(getString(R.string.toast_room_saved, normalized))
        refreshUi()
        return normalized
    }

    private fun handleToggleService() {
        if (FlickPaneBubbleService.isRunning) {
            stopService(Intent(this, FlickPaneBubbleService::class.java))
            serviceStartRequestedAt = 0L
            showMessage(getString(R.string.service_body_stopped))
            binding.root.postDelayed({ refreshUi() }, 180L)
            return
        }
        if (consentInFlight) return

        val room = attemptSaveRoom(showSuccess = false) ?: return
        if (!PermissionChecks.canStart(this)) {
            showMessage(getString(R.string.toast_finish_checklist))
            refreshUi()
            return
        }

        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            showMessage(getString(R.string.toast_projection_failed))
            return
        }
        val consentIntent = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                manager.createScreenCaptureIntent()
            }
        } catch (e: Exception) {
            showMessage(getString(R.string.toast_projection_failed))
            return
        }

        pendingStartRoom = room
        consentInFlight = true
        try {
            screenCaptureLauncher.launch(consentIntent)
        } catch (e: Exception) {
            consentInFlight = false
            pendingStartRoom = null
            showMessage(getString(R.string.toast_projection_failed))
        }
        refreshUi()
    }

    /**
     * Starts or updates the bubble service. The projection extras are present only when the
     * service is not running yet; a room change while live reuses the existing capture session.
     */
    private fun startBubbleService(room: String, resultCode: Int? = null, projectionData: Intent? = null) {
        val intent = Intent(this, FlickPaneBubbleService::class.java)
            .putExtra(FlickPaneConfig.EXTRA_ROOM, room)
        if (resultCode != null && projectionData != null) {
            intent.putExtra(FlickPaneConfig.EXTRA_PROJECTION_RESULT_CODE, resultCode)
            intent.putExtra(FlickPaneConfig.EXTRA_PROJECTION_DATA, projectionData)
        }
        try {
            ContextCompat.startForegroundService(this, intent)
        } catch (e: Exception) {
            serviceStartRequestedAt = 0L
            showMessage(getString(R.string.toast_start_failed))
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Android Settings shortcuts
    // ---------------------------------------------------------------------------------------------

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            openAppDetails()
        }
    }

    private fun openBatterySettings() {
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName")
        )
        try {
            startActivity(direct)
            return
        } catch (e: ActivityNotFoundException) {
            // Some OEM builds remove the direct request; open the full list instead.
        }
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (e: ActivityNotFoundException) {
            openAppDetails()
        }
    }

    private fun openAppDetails() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$packageName")
        )
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            showMessage(getString(R.string.toast_settings_unavailable))
        }
    }

    private fun showMessage(message: String) {
        Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
    }

    private companion object {
        const val POLL_INTERVAL_MS = 650L
        const val START_GRACE_MS = 2600L
    }
}
