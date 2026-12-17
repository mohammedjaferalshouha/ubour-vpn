package com.ubour.vpn.ui

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.ubour.vpn.R
import com.ubour.vpn.UbourApplication
import com.ubour.vpn.adblock.AdBlockEngine
import com.ubour.vpn.adblock.FilterUpdateService
import com.ubour.vpn.core.AppOperationMode
import com.ubour.vpn.core.DiagnosticLogManager
import com.ubour.vpn.core.SingboxManager
import com.ubour.vpn.core.TrafficStats
import com.ubour.vpn.core.VpnState
import com.ubour.vpn.core.VpnStateManager
import com.ubour.vpn.databinding.ActivityMainBinding
import com.ubour.vpn.databinding.DialogAppsSelectorBinding
import com.ubour.vpn.databinding.DialogBatteryPromptBinding
import com.ubour.vpn.databinding.DialogLogsBinding
import com.ubour.vpn.databinding.DialogSettingsBinding
import com.ubour.vpn.databinding.DialogUpdateBinding
import com.ubour.vpn.databinding.DialogWarpEndpointsBinding
import com.ubour.vpn.receiver.BatteryPromptReceiver
import com.ubour.vpn.service.UbourVpnService
import com.ubour.vpn.service.UpdateService
import com.ubour.vpn.warp.EndpointCheckState
import com.ubour.vpn.warp.WarpEndpointStatus
import com.ubour.vpn.warp.WarpManager
import com.ubour.vpn.warp.WarpSelectionMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: SharedPreferences
    private var errorDialog: AlertDialog? = null
    private var batteryPromptDialog: AlertDialog? = null
    private var hasShownBatteryPromptThisLaunch: Boolean = false
    private var lastAdBlockOpModeOrdinal: Int = AppOperationMode.WARP_AND_ADBLOCK.ordinal

    private val vpnPrepareLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            startVpnService()
        } else {
            Toast.makeText(this, R.string.vpn_permission_required, Toast.LENGTH_SHORT).show()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (!isGranted) {
            Toast.makeText(this, R.string.notification_permission_required, Toast.LENGTH_SHORT).show()
        } else if (shouldShowBatteryPrompt() && batteryPromptDialog?.isShowing == true) {
            postBatteryOptimizationNotification()
        }
    }

    private val saveDiagnosticLogLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(DiagnosticLogManager.buildExportText(this).toByteArray(Charsets.UTF_8))
                out.flush()
            }
            Toast.makeText(this, R.string.logs_saved_toast, Toast.LENGTH_SHORT).show()
        } catch (ex: Exception) {
            DiagnosticLogManager.e("MainActivity", "Failed to save diagnostic log file: ${ex.message}", ex)
            Toast.makeText(this, R.string.logs_save_failed_toast, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Apply saved theme before view creation
        prefs = getSharedPreferences("ubour_settings", Context.MODE_PRIVATE)
        val savedTheme = prefs.getInt("app_theme", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        AppCompatDelegate.setDefaultNightMode(savedTheme)

        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Ensure status bar and navigation bar icons contrast properly in Light and Dark themes
        val isNightMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isNightMode
            isAppearanceLightNavigationBars = !isNightMode
        }

        // Ensure header layout has comfortable spacing below Android status bar
        ViewCompat.setOnApplyWindowInsetsListener(binding.headerLayout) { view, insets ->
            val statusBarInsets = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            view.setPadding(
                view.paddingLeft,
                statusBarInsets.top.coerceAtLeast(16),
                view.paddingRight,
                view.paddingBottom
            )
            insets
        }

        // Initialize AdBlock rules in background & check online updates in app-scoped coroutine
        WarpManager.ensureEndpointsLoaded(applicationContext)
        FilterUpdateService.triggerBackgroundUpdateIfNeeded(applicationContext)
        lifecycleScope.launch {
            // Auto check app update in background
            val update = UpdateService.checkForAppUpdate(applicationContext)
            if (update.hasUpdate) {
                binding.btnCheckUpdates.setColorFilter(ContextCompat.getColor(this@MainActivity, R.color.accent_amber))
            }
        }

        checkPermissions()
        setupUI()
        observeVpnState()
        handleAutoConnectIntent(intent)
        checkAndShowBatteryOptimizationPrompt()
    }

    override fun onResume() {
        super.onResume()
        if (isBatteryOptimizationExempted()) {
            batteryPromptDialog?.dismiss()
            batteryPromptDialog = null
            BatteryPromptReceiver.cancelBatteryNotification(this)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAutoConnectIntent(intent)
    }

    private fun handleAutoConnectIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(BatteryPromptReceiver.EXTRA_BATTERY_PROMPT_APPROVE, false) == true) {
            intent.removeExtra(BatteryPromptReceiver.EXTRA_BATTERY_PROMPT_APPROVE)
            hasShownBatteryPromptThisLaunch = true
            batteryPromptDialog?.dismiss()
            batteryPromptDialog = null
            BatteryPromptReceiver.cancelBatteryNotification(this)
            requestIgnoreBatteryOptimization()
        }
        if (intent?.getBooleanExtra(UbourVpnService.EXTRA_AUTO_CONNECT_WARP, false) == true) {
            intent.removeExtra(UbourVpnService.EXTRA_AUTO_CONNECT_WARP)
            binding.rbOpWarp.isChecked = true
            if (VpnStateManager.state.value == VpnState.DISCONNECTED) {
                prepareAndStartVpn()
            }
        }
    }

    private fun isBatteryOptimizationExempted(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun shouldShowBatteryPrompt(): Boolean {
        if (isBatteryOptimizationExempted()) return false
        val dontShowAgain = prefs.getBoolean(BatteryPromptReceiver.KEY_BATTERY_DONT_SHOW_AGAIN, false)
        return !dontShowAgain
    }

    private fun checkAndShowBatteryOptimizationPrompt() {
        if (isBatteryOptimizationExempted()) {
            batteryPromptDialog?.dismiss()
            batteryPromptDialog = null
            BatteryPromptReceiver.cancelBatteryNotification(this)
            return
        }
        if (hasShownBatteryPromptThisLaunch || !shouldShowBatteryPrompt()) return
        hasShownBatteryPromptThisLaunch = true

        postBatteryOptimizationNotification()

        batteryPromptDialog?.dismiss()
        val dialogBinding = DialogBatteryPromptBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .setCancelable(false)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        dialogBinding.btnApproveBattery.setOnClickListener {
            if (dialogBinding.cbDontShowBatteryPromptAgain.isChecked) {
                prefs.edit().putBoolean(BatteryPromptReceiver.KEY_BATTERY_DONT_SHOW_AGAIN, true).apply()
            }
            BatteryPromptReceiver.cancelBatteryNotification(this)
            dialog.dismiss()
            requestIgnoreBatteryOptimization()
        }

        dialogBinding.btnIgnoreBattery.setOnClickListener {
            if (dialogBinding.cbDontShowBatteryPromptAgain.isChecked) {
                prefs.edit().putBoolean(BatteryPromptReceiver.KEY_BATTERY_DONT_SHOW_AGAIN, true).apply()
            }
            BatteryPromptReceiver.cancelBatteryNotification(this)
            dialog.dismiss()
        }

        dialog.show()
        batteryPromptDialog = dialog
    }

    private fun postBatteryOptimizationNotification() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    return
                }
            }
            val approveIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(BatteryPromptReceiver.EXTRA_BATTERY_PROMPT_APPROVE, true)
            }
            val approvePendingIntent = PendingIntent.getActivity(
                this,
                201,
                approveIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val ignoreIntent = Intent(this, BatteryPromptReceiver::class.java).apply {
                action = BatteryPromptReceiver.ACTION_BATTERY_IGNORE
            }
            val ignorePendingIntent = PendingIntent.getBroadcast(
                this,
                202,
                ignoreIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val dontShowIntent = Intent(this, BatteryPromptReceiver::class.java).apply {
                action = BatteryPromptReceiver.ACTION_BATTERY_DONT_SHOW
            }
            val dontShowPendingIntent = PendingIntent.getBroadcast(
                this,
                203,
                dontShowIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val msg = getString(R.string.battery_prompt_message)
            val notification = NotificationCompat.Builder(this, UbourApplication.ALERT_CHANNEL_ID)
                .setContentTitle(getString(R.string.battery_prompt_title))
                .setContentText(msg)
                .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
                .setSmallIcon(R.drawable.ic_ubour_logo)
                .setContentIntent(approvePendingIntent)
                .setAutoCancel(true)
                .setOngoing(false)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .addAction(0, getString(R.string.battery_prompt_approve), approvePendingIntent)
                .addAction(0, getString(R.string.battery_prompt_ignore), ignorePendingIntent)
                .addAction(0, getString(R.string.battery_prompt_dont_show_again), dontShowPendingIntent)
                .build()

            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.notify(UbourApplication.BATTERY_PROMPT_NOTIFICATION_ID, notification)
        } catch (_: Exception) {
        }
    }

    private fun checkPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun setupUI() {
        // Restore saved settings
        val isAdBlockEnabled = prefs.getBoolean("adblock_enabled", true)
        binding.switchAdBlock.isChecked = isAdBlockEnabled

        val savedBypassMode = prefs.getInt("bypass_mode", 1)
        when (savedBypassMode) {
            2 -> binding.rbModeFast.isChecked = true
            3 -> binding.rbModeAggressive.isChecked = true
            else -> binding.rbModeStandard.isChecked = true
        }

        val savedOpMode = prefs.getInt("op_mode", AppOperationMode.WARP_AND_ADBLOCK.ordinal)
        lastAdBlockOpModeOrdinal = prefs.getInt("last_adblock_op_mode", AppOperationMode.WARP_AND_ADBLOCK.ordinal)
        if (savedOpMode == AppOperationMode.WARP_AND_ADBLOCK.ordinal ||
            savedOpMode == AppOperationMode.VPN_AND_ADBLOCK.ordinal ||
            savedOpMode == AppOperationMode.ADBLOCK_ONLY.ordinal
        ) {
            lastAdBlockOpModeOrdinal = savedOpMode
        }
        when (savedOpMode) {
            AppOperationMode.VPN_AND_ADBLOCK.ordinal -> {
                binding.rbOpFull.isChecked = true
                binding.warpEndpointCard.visibility = View.GONE
                binding.bypassModeCard.visibility = View.VISIBLE
                binding.ivShieldIcon.setColorFilter(ContextCompat.getColor(this, R.color.accent_emerald))
            }
            AppOperationMode.ADBLOCK_ONLY.ordinal -> {
                binding.rbOpAdBlockOnly.isChecked = true
                binding.warpEndpointCard.visibility = View.GONE
                binding.bypassModeCard.visibility = View.GONE
                binding.ivShieldIcon.setColorFilter(ContextCompat.getColor(this, R.color.accent_shield))
            }
            AppOperationMode.VPN_ONLY.ordinal -> {
                binding.rbOpVpnOnly.isChecked = true
                binding.warpEndpointCard.visibility = View.GONE
                binding.bypassModeCard.visibility = View.VISIBLE
                binding.ivShieldIcon.setColorFilter(ContextCompat.getColor(this, R.color.accent_cyan))
            }
            else -> {
                binding.rbOpWarp.isChecked = true
                binding.warpEndpointCard.visibility = View.VISIBLE
                binding.bypassModeCard.visibility = View.GONE
                binding.ivShieldIcon.setColorFilter(ContextCompat.getColor(this, R.color.cloudflare_orange))
            }
        }
        refreshWarpEndpointSummary()

        binding.switchAdBlock.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("adblock_enabled", isChecked).apply()
            if (!isChecked) {
                val currentMode = getSelectedOpMode()
                if (currentMode != AppOperationMode.VPN_ONLY) {
                    lastAdBlockOpModeOrdinal = currentMode.ordinal
                    prefs.edit().putInt("last_adblock_op_mode", lastAdBlockOpModeOrdinal).apply()
                }
                if (!binding.rbOpVpnOnly.isChecked) {
                    binding.rbOpVpnOnly.isChecked = true
                }
            } else if (binding.rbOpVpnOnly.isChecked) {
                when (lastAdBlockOpModeOrdinal) {
                    AppOperationMode.VPN_AND_ADBLOCK.ordinal -> binding.rbOpFull.isChecked = true
                    AppOperationMode.ADBLOCK_ONLY.ordinal -> binding.rbOpAdBlockOnly.isChecked = true
                    else -> binding.rbOpWarp.isChecked = true
                }
            }
        }

        binding.rgOpModes.setOnCheckedChangeListener { _, checkedId ->
            val opMode = when (checkedId) {
                R.id.rbOpFull -> {
                    binding.warpEndpointCard.visibility = View.GONE
                    binding.bypassModeCard.visibility = View.VISIBLE
                    binding.ivShieldIcon.setColorFilter(ContextCompat.getColor(this, R.color.accent_emerald))
                    if (!binding.switchAdBlock.isChecked) {
                        binding.switchAdBlock.isChecked = true
                    }
                    AppOperationMode.VPN_AND_ADBLOCK
                }
                R.id.rbOpAdBlockOnly -> {
                    binding.warpEndpointCard.visibility = View.GONE
                    binding.bypassModeCard.visibility = View.GONE
                    binding.ivShieldIcon.setColorFilter(ContextCompat.getColor(this, R.color.accent_shield))
                    if (!binding.switchAdBlock.isChecked) {
                        binding.switchAdBlock.isChecked = true
                    }
                    AppOperationMode.ADBLOCK_ONLY
                }
                R.id.rbOpVpnOnly -> {
                    binding.warpEndpointCard.visibility = View.GONE
                    binding.bypassModeCard.visibility = View.VISIBLE
                    binding.ivShieldIcon.setColorFilter(ContextCompat.getColor(this, R.color.accent_cyan))
                    if (binding.switchAdBlock.isChecked) {
                        binding.switchAdBlock.isChecked = false
                    }
                    AppOperationMode.VPN_ONLY
                }
                else -> {
                    binding.warpEndpointCard.visibility = View.VISIBLE
                    binding.bypassModeCard.visibility = View.GONE
                    binding.ivShieldIcon.setColorFilter(ContextCompat.getColor(this, R.color.cloudflare_orange))
                    if (!binding.switchAdBlock.isChecked) {
                        binding.switchAdBlock.isChecked = true
                    }
                    refreshWarpEndpointSummary()
                    AppOperationMode.WARP_AND_ADBLOCK
                }
            }
            val editor = prefs.edit().putInt("op_mode", opMode.ordinal)
            if (opMode != AppOperationMode.VPN_ONLY) {
                lastAdBlockOpModeOrdinal = opMode.ordinal
                editor.putInt("last_adblock_op_mode", opMode.ordinal)
            }
            editor.apply()
        }

        binding.rgBypassModes.setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                R.id.rbModeFast -> 2
                R.id.rbModeAggressive -> 3
                else -> 1
            }
            prefs.edit().putInt("bypass_mode", mode).apply()
        }

        binding.btnPower.setOnClickListener {
            when (VpnStateManager.state.value) {
                VpnState.DISCONNECTED -> prepareAndStartVpn()
                VpnState.CONNECTED -> stopVpnService()
                VpnState.CONNECTING, VpnState.DISCONNECTING -> { /* Ignore */ }
            }
        }

        binding.btnFastestWarp.setOnClickListener {
            if (VpnStateManager.state.value == VpnState.CONNECTED &&
                VpnStateManager.currentMode.value == AppOperationMode.WARP_AND_ADBLOCK &&
                !VpnStateManager.isOptimizingWarp.value &&
                !VpnStateManager.isRecoveringWarp.value
            ) {
                val serviceIntent = Intent(this, UbourVpnService::class.java).apply {
                    action = UbourVpnService.ACTION_SWITCH_FASTEST_WARP
                }
                startService(serviceIntent)
            }
        }

        binding.btnTheme.setOnClickListener {
            showThemeSelectionDialog()
        }

        binding.btnSettings.setOnClickListener {
            showSettingsDialog()
        }

        binding.btnCheckUpdates.setOnClickListener {
            showUpdateDialog()
        }

        binding.btnManageWarpEndpoints.setOnClickListener {
            showWarpEndpointsDialog()
        }
    }

    private fun showThemeSelectionDialog() {
        val themes = arrayOf(
            getString(R.string.theme_system),
            getString(R.string.theme_dark),
            getString(R.string.theme_light)
        )
        val modeValues = arrayOf(
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
            AppCompatDelegate.MODE_NIGHT_YES,
            AppCompatDelegate.MODE_NIGHT_NO
        )

        val currentTheme = prefs.getInt("app_theme", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        val currentIdx = modeValues.indexOf(currentTheme).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle(R.string.settings_theme_title)
            .setSingleChoiceItems(themes, currentIdx) { dialog, which ->
                val selectedMode = modeValues[which]
                prefs.edit().putInt("app_theme", selectedMode).apply()
                AppCompatDelegate.setDefaultNightMode(selectedMode)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.btn_close, null)
            .show()
    }

    private fun prepareAndStartVpn() {
        val vpnIntent = VpnService.prepare(this)
        if (vpnIntent != null) {
            vpnPrepareLauncher.launch(vpnIntent)
        } else {
            startVpnService()
        }
    }

    private fun getSelectedBypassMode(): Int {
        return when {
            binding.rbModeFast.isChecked -> 2
            binding.rbModeAggressive.isChecked -> 3
            else -> 1
        }
    }

    private fun getSelectedOpMode(): AppOperationMode {
        return when {
            binding.rbOpFull.isChecked -> AppOperationMode.VPN_AND_ADBLOCK
            binding.rbOpAdBlockOnly.isChecked -> AppOperationMode.ADBLOCK_ONLY
            binding.rbOpVpnOnly.isChecked -> AppOperationMode.VPN_ONLY
            else -> AppOperationMode.WARP_AND_ADBLOCK
        }
    }

    private fun startVpnService() {
        val bypassMode = getSelectedBypassMode()
        val opMode = getSelectedOpMode()
        val isAdBlockEnabled = binding.switchAdBlock.isChecked
        val dns = prefs.getString("selected_dns", "8.8.8.8") ?: "8.8.8.8"

        val serviceIntent = Intent(this, UbourVpnService::class.java).apply {
            action = UbourVpnService.ACTION_START
            putExtra(UbourVpnService.EXTRA_MODE, bypassMode)
            putExtra(UbourVpnService.EXTRA_DNS, dns)
            putExtra(UbourVpnService.EXTRA_OP_MODE, opMode.ordinal)
            putExtra(UbourVpnService.EXTRA_ADBLOCK_ENABLED, isAdBlockEnabled)
        }
        ContextCompat.startForegroundService(this, serviceIntent)
    }

    private fun stopVpnService() {
        val serviceIntent = Intent(this, UbourVpnService::class.java).apply {
            action = UbourVpnService.ACTION_STOP
        }
        startService(serviceIntent)
    }

    private fun observeVpnState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    VpnStateManager.state.collect { state ->
                        updateUIForState(state)
                    }
                }
                launch {
                    VpnStateManager.stats.collect { stats ->
                        updateStatsUI(stats)
                    }
                }
                launch {
                    while (true) {
                        if (VpnStateManager.state.value == VpnState.CONNECTED) {
                            updateStatsUI(VpnStateManager.stats.value)
                        }
                        kotlinx.coroutines.delay(1000)
                    }
                }
                launch {
                    VpnStateManager.errorMessage.collect { errorMsg ->
                        if (!errorMsg.isNullOrBlank()) {
                            binding.tvStatusDesc.text = errorMsg
                            errorDialog?.dismiss()
                            errorDialog = AlertDialog.Builder(this@MainActivity)
                                .setTitle(R.string.warp_error_title)
                                .setMessage(errorMsg)
                                .setPositiveButton(R.string.btn_close, null)
                                .show()
                            VpnStateManager.clearError()
                        }
                    }
                }
                launch {
                    VpnStateManager.activeWarpEndpoint.collect {
                        refreshWarpEndpointSummary()
                        refreshConnectedStatusDesc()
                    }
                }
                launch {
                    VpnStateManager.activeWarpLocation.collect {
                        refreshWarpEndpointSummary()
                        refreshConnectedStatusDesc()
                    }
                }
                launch {
                    VpnStateManager.activeWarpLatencyMs.collect {
                        refreshConnectedStatusDesc()
                    }
                }
                launch {
                    WarpManager.scanState.collect {
                        refreshWarpEndpointSummary()
                    }
                }
                launch {
                    VpnStateManager.isRecoveringWarp.collect {
                        refreshWarpEndpointSummary()
                        refreshConnectedStatusDesc()
                        updateFastestWarpButtonState()
                    }
                }
                launch {
                    VpnStateManager.isOptimizingWarp.collect {
                        refreshWarpEndpointSummary()
                        refreshConnectedStatusDesc()
                        updateFastestWarpButtonState()
                    }
                }
                launch {
                    VpnStateManager.warpProbeProgress.collect { prog ->
                        updateFastestWarpButtonState()
                        if (VpnStateManager.state.value == VpnState.CONNECTING &&
                            VpnStateManager.currentMode.value == AppOperationMode.WARP_AND_ADBLOCK &&
                            prog != null
                        ) {
                            binding.tvStatusDesc.text = getString(
                                R.string.status_connecting_warp_scan_progress,
                                prog.first,
                                prog.second
                            )
                        } else if (VpnStateManager.state.value == VpnState.CONNECTED) {
                            refreshConnectedStatusDesc()
                        }
                    }
                }
                launch {
                    VpnStateManager.statusNoticeMessage.collect { notice ->
                        if (!notice.isNullOrBlank()) {
                            Toast.makeText(this@MainActivity, notice, Toast.LENGTH_LONG).show()
                            VpnStateManager.clearStatusNotice()
                        }
                    }
                }
                launch {
                    var initialDismissVersion = BatteryPromptReceiver.dismissVersion.value
                    BatteryPromptReceiver.dismissVersion.collect { ver ->
                        if (ver != initialDismissVersion) {
                            initialDismissVersion = ver
                            batteryPromptDialog?.dismiss()
                            batteryPromptDialog = null
                        }
                    }
                }
            }
        }
    }

    private fun updateFastestWarpButtonState() {
        val state = VpnStateManager.state.value
        val opMode = VpnStateManager.currentMode.value
        if (state == VpnState.CONNECTED && opMode == AppOperationMode.WARP_AND_ADBLOCK) {
            binding.btnFastestWarp.visibility = View.VISIBLE
            val optimizing = VpnStateManager.isOptimizingWarp.value
            val recovering = VpnStateManager.isRecoveringWarp.value
            val prog = VpnStateManager.warpProbeProgress.value
            binding.btnFastestWarp.isEnabled = !optimizing && !recovering
            binding.btnFastestWarp.text = when {
                optimizing && prog != null -> getString(R.string.btn_fastest_warp_scanning_progress, prog.first, prog.second)
                optimizing -> getString(R.string.btn_fastest_warp_scanning)
                else -> getString(R.string.btn_fastest_warp)
            }
        } else {
            binding.btnFastestWarp.visibility = View.GONE
        }
    }

    private fun refreshConnectedStatusDesc() {
        if (VpnStateManager.state.value != VpnState.CONNECTED) return
        val opMode = VpnStateManager.currentMode.value
        if (opMode == AppOperationMode.WARP_AND_ADBLOCK) {
            val recovering = VpnStateManager.isRecoveringWarp.value
            val optimizing = VpnStateManager.isOptimizingWarp.value
            val prog = VpnStateManager.warpProbeProgress.value
            val loc = VpnStateManager.activeWarpLocation.value
            val lat = VpnStateManager.activeWarpLatencyMs.value
            binding.tvStatusTitle.text = if (!loc.isNullOrBlank()) {
                getString(R.string.status_connected_warp_location, loc)
            } else {
                getString(R.string.status_connected_warp)
            }
            binding.tvStatusDesc.text = when {
                recovering -> getString(R.string.status_recovering_warp)
                optimizing && prog != null -> getString(R.string.status_connecting_warp_scan_progress, prog.first, prog.second)
                optimizing -> getString(R.string.status_optimizing_warp)
                !loc.isNullOrBlank() && lat > 0L -> getString(R.string.status_desc_on_warp_location_latency, loc, lat)
                !loc.isNullOrBlank() -> getString(R.string.status_desc_on_warp_location, loc)
                else -> getString(R.string.status_desc_on)
            }
        } else {
            binding.tvStatusDesc.text = when (opMode) {
                AppOperationMode.ADBLOCK_ONLY -> getString(R.string.status_desc_on_adblock_only)
                AppOperationMode.VPN_ONLY -> getString(R.string.status_desc_on_vpn_only)
                else -> getString(R.string.status_desc_on)
            }
        }
    }

    private fun updateUIForState(state: VpnState) {
        val emerald = ContextCompat.getColor(this, R.color.accent_emerald)
        val crimson = ContextCompat.getColor(this, R.color.status_disconnected)
        val muted = ContextCompat.getColor(this, R.color.power_btn_off_ring)
        val amber = ContextCompat.getColor(this, R.color.accent_amber)

        when (state) {
            VpnState.DISCONNECTED -> {
                binding.tvStatusTitle.text = getString(R.string.status_disconnected)
                binding.tvStatusDesc.text = getString(R.string.status_desc_off)
                binding.statusDot.backgroundTintList = ColorStateList.valueOf(crimson)
                binding.powerGlow.visibility = View.INVISIBLE
                binding.btnPower.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.power_btn_off_bg))
                binding.btnPower.setColorFilter(muted)
                binding.btnPower.contentDescription = getString(R.string.btn_connect)
                binding.statsCard.visibility = View.GONE
                setModeControlsEnabled(true)
            }
            VpnState.CONNECTING -> {
                errorDialog?.dismiss()
                binding.tvStatusTitle.text = getString(R.string.status_connecting)
                binding.tvStatusDesc.text = getString(R.string.status_desc_off)
                binding.statusDot.backgroundTintList = ColorStateList.valueOf(amber)
                binding.powerGlow.visibility = View.VISIBLE
                binding.powerGlow.backgroundTintList = ColorStateList.valueOf(amber)
                binding.btnPower.setColorFilter(amber)
                binding.btnPower.contentDescription = getString(R.string.btn_connect)
                binding.statsCard.visibility = View.GONE
                setModeControlsEnabled(false)
            }
            VpnState.CONNECTED -> {
                val opMode = VpnStateManager.currentMode.value
                val loc = VpnStateManager.activeWarpLocation.value
                val statusText = when (opMode) {
                    AppOperationMode.WARP_AND_ADBLOCK -> {
                        if (!loc.isNullOrBlank()) {
                            getString(R.string.status_connected_warp_location, loc)
                        } else {
                            getString(R.string.status_connected_warp)
                        }
                    }
                    AppOperationMode.VPN_AND_ADBLOCK -> getString(R.string.status_connected_full)
                    AppOperationMode.ADBLOCK_ONLY -> getString(R.string.status_connected_adblock_only)
                    AppOperationMode.VPN_ONLY -> getString(R.string.status_connected)
                    AppOperationMode.CUSTOM_VLESS -> getString(R.string.status_connected_vless)
                }
                binding.tvStatusTitle.text = statusText
                refreshConnectedStatusDesc()
                binding.statusDot.backgroundTintList = ColorStateList.valueOf(emerald)
                binding.powerGlow.visibility = View.VISIBLE
                binding.powerGlow.backgroundTintList = ColorStateList.valueOf(crimson)
                binding.btnPower.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.power_btn_on_bg))
                binding.btnPower.setColorFilter(emerald)
                binding.btnPower.contentDescription = getString(R.string.btn_disconnect)
                val showAdBlockStats = opMode != AppOperationMode.VPN_ONLY && AdBlockEngine.isAdBlockActive
                val adBlockStatsVisibility = if (showAdBlockStats) View.VISIBLE else View.GONE
                binding.statsAdBlockDivider.visibility = adBlockStatsVisibility
                binding.statsAdBlockRow.visibility = adBlockStatsVisibility
                binding.statsCard.visibility = View.VISIBLE
                setModeControlsEnabled(false)
            }
            VpnState.DISCONNECTING -> {
                binding.tvStatusTitle.text = getString(R.string.status_disconnecting)
                binding.statusDot.backgroundTintList = ColorStateList.valueOf(amber)
                binding.powerGlow.visibility = View.INVISIBLE
                binding.btnPower.setColorFilter(amber)
                binding.btnPower.contentDescription = getString(R.string.btn_disconnect)
                setModeControlsEnabled(false)
            }
        }
        updateFastestWarpButtonState()
        refreshWarpEndpointSummary()
    }

    private fun updateStatsUI(stats: TrafficStats) {
        val elapsedSec = if (stats.connectedSince > 0) {
            ((System.currentTimeMillis() - stats.connectedSince) / 1000).coerceAtLeast(stats.elapsedSeconds)
        } else {
            stats.elapsedSeconds
        }
        val hours = elapsedSec / 3600
        val mins = (elapsedSec % 3600) / 60
        val secs = elapsedSec % 60
        binding.tvDuration.text = String.format(Locale.US, "%02d:%02d:%02d", hours, mins, secs)

        binding.tvDownload.text = formatBytes(stats.rxBytes)
        binding.tvUpload.text = formatBytes(stats.txBytes)
        binding.tvBlockedAds.text = stats.blockedAds.toString()
        binding.tvBlockedTrackers.text = stats.blockedTrackers.toString()
    }

    private fun formatBytes(bytes: Long): String {
        return when {
            bytes >= 1024 * 1024 * 1024 -> String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
            bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }

    private fun setModeControlsEnabled(enabled: Boolean) {
        binding.switchAdBlock.isEnabled = enabled
        binding.rbOpWarp.isEnabled = enabled
        binding.rbOpFull.isEnabled = enabled
        binding.rbOpAdBlockOnly.isEnabled = enabled
        binding.rbOpVpnOnly.isEnabled = enabled
        binding.rbModeStandard.isEnabled = enabled
        binding.rbModeFast.isEnabled = enabled
        binding.rbModeAggressive.isEnabled = enabled
        val vpnState = VpnStateManager.state.value
        binding.btnManageWarpEndpoints.isEnabled =
            (vpnState == VpnState.DISCONNECTED || vpnState == VpnState.CONNECTED)
    }

    private fun refreshWarpEndpointSummary() {
        val state = VpnStateManager.state.value
        val activeEp = VpnStateManager.activeWarpEndpoint.value
        val activeLoc = VpnStateManager.activeWarpLocation.value
        val recovering = VpnStateManager.isRecoveringWarp.value
        val optimizing = VpnStateManager.isOptimizingWarp.value
        val mode = WarpManager.getSelectionMode(this)
        val manualEp = WarpManager.getManualEndpoint(this)
        val lastEp = WarpManager.getLastWorkingEndpoint(this)
        val scanSt = WarpManager.scanState.value
        val bestScanned = WarpManager.getBestKnownWorkingEndpoints(this).firstOrNull()

        binding.tvWarpEndpointSummary.text = when {
            recovering -> getString(R.string.status_recovering_warp)
            optimizing -> getString(R.string.status_optimizing_warp)
            state == VpnState.CONNECTED &&
                VpnStateManager.currentMode.value == AppOperationMode.WARP_AND_ADBLOCK &&
                !activeEp.isNullOrBlank() -> {
                if (mode == WarpSelectionMode.MANUAL) {
                    if (!activeLoc.isNullOrBlank()) {
                        getString(R.string.warp_summary_manual_connected_location, activeEp, activeLoc)
                    } else {
                        getString(R.string.warp_summary_manual_connected, activeEp)
                    }
                } else {
                    if (!activeLoc.isNullOrBlank()) {
                        getString(R.string.warp_summary_auto_connected_location, activeEp, activeLoc)
                    } else {
                        getString(R.string.warp_summary_auto_connected, activeEp)
                    }
                }
            }
            scanSt.isFullScanRunning -> {
                getString(
                    R.string.warp_summary_background_scanning,
                    scanSt.scannedCount,
                    scanSt.totalCount.coerceAtLeast(1),
                    scanSt.workingCount
                )
            }
            mode == WarpSelectionMode.MANUAL && manualEp != null -> {
                val loc = WarpManager.getEndpointLocationArabic(this, manualEp.first, manualEp.second)
                if (!loc.isNullOrBlank()) {
                    getString(R.string.warp_summary_manual_location, "${manualEp.first}:${manualEp.second}", loc)
                } else {
                    getString(R.string.warp_summary_manual, "${manualEp.first}:${manualEp.second}")
                }
            }
            lastEp != null || bestScanned != null -> {
                val targetHost = lastEp?.first ?: bestScanned!!.host
                val targetPort = lastEp?.second ?: bestScanned!!.port
                val loc = WarpManager.getEndpointLocationArabic(this, targetHost, targetPort)
                if (!loc.isNullOrBlank()) {
                    getString(R.string.warp_summary_auto_last_location, "$targetHost:$targetPort", loc)
                } else {
                    getString(R.string.warp_summary_auto_last, "$targetHost:$targetPort")
                }
            }
            else -> {
                getString(R.string.warp_summary_auto_default)
            }
        }
    }

    private fun showWarpEndpointsDialog() {
        val dialogBinding = DialogWarpEndpointsBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .create()

        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val initialItems = WarpManager.prepareEndpointsForDialog(applicationContext).toMutableList()
        val existingManual = WarpManager.getManualEndpoint(this)

        val textMuted = ContextCompat.getColor(this, R.color.text_muted)
        val emerald = ContextCompat.getColor(this, R.color.accent_emerald)
        val amber = ContextCompat.getColor(this, R.color.accent_amber)

        lateinit var adapter: WarpEndpointsAdapter

        fun updateModeTabsAndHeader() {
            val mode = WarpManager.getSelectionMode(this)
            val manual = WarpManager.getManualEndpoint(this)
            if (mode == WarpSelectionMode.AUTO) {
                dialogBinding.btnWarpModeAuto.setBackgroundResource(R.drawable.bg_tab_selected)
                dialogBinding.btnWarpModeAuto.setTextColor(Color.WHITE)
                dialogBinding.btnWarpModeManual.setBackgroundResource(0)
                dialogBinding.btnWarpModeManual.setTextColor(textMuted)
                dialogBinding.tvWarpDialogModeStatus.setTextColor(emerald)
                dialogBinding.tvWarpDialogModeStatus.text = getString(R.string.warp_dialog_status_auto)
                adapter.setSelectedManualEndpoint(null)
            } else {
                val key = if (manual != null) "${manual.first}:${manual.second}" else ""
                dialogBinding.btnWarpModeManual.setBackgroundResource(R.drawable.bg_tab_selected)
                dialogBinding.btnWarpModeManual.setTextColor(Color.WHITE)
                dialogBinding.btnWarpModeAuto.setBackgroundResource(0)
                dialogBinding.btnWarpModeAuto.setTextColor(textMuted)
                dialogBinding.tvWarpDialogModeStatus.setTextColor(amber)
                dialogBinding.tvWarpDialogModeStatus.text = getString(R.string.warp_dialog_status_manual, key)
                adapter.setSelectedManualEndpoint(key)
            }
            refreshWarpEndpointSummary()
        }

        fun notifyReconnectIfActive() {
            if (VpnStateManager.state.value == VpnState.CONNECTED &&
                VpnStateManager.currentMode.value == AppOperationMode.WARP_AND_ADBLOCK
            ) {
                Toast.makeText(this, R.string.warp_selection_saved_reconnect, Toast.LENGTH_SHORT).show()
            }
        }

        val currentActiveKey = if (
            VpnStateManager.state.value == VpnState.CONNECTED &&
            VpnStateManager.currentMode.value == AppOperationMode.WARP_AND_ADBLOCK
        ) {
            VpnStateManager.activeWarpEndpoint.value
        } else {
            null
        }

        adapter = WarpEndpointsAdapter(
            items = initialItems,
            selectedManualKey = if (WarpManager.getSelectionMode(this) == WarpSelectionMode.MANUAL && existingManual != null) {
                "${existingManual.first}:${existingManual.second}"
            } else {
                null
            },
            activeConnectedKey = currentActiveKey,
            onSelectEndpoint = { chosen ->
                WarpManager.setManualEndpoint(this, chosen.host, chosen.port)
                updateModeTabsAndHeader()
                notifyReconnectIfActive()
            },
            onTestSingleEndpoint = { item ->
                WarpManager.testSingleEndpoint(applicationContext, item.host, item.port)
            },
            onMeasureSpeed = { item ->
                WarpManager.testSingleEndpointSpeed(applicationContext, item.host, item.port)
            }
        )

        dialogBinding.rvWarpEndpoints.layoutManager = LinearLayoutManager(this)
        (dialogBinding.rvWarpEndpoints.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)?.supportsChangeAnimations = false
        dialogBinding.rvWarpEndpoints.adapter = adapter
        dialogBinding.rvWarpEndpoints.scrollToPosition(0)
        updateModeTabsAndHeader()

        var wasFullScanning = WarpManager.scanState.value.isFullScanRunning
        val uiCollectJob: Job = lifecycleScope.launch {
            WarpManager.scanState.collect { st ->
                adapter.isFullScanRunning = st.isFullScanRunning
                adapter.updateItems(st.items)
                if (st.isFullScanRunning) {
                    dialogBinding.pbScanEndpoints.max = st.totalCount.coerceAtLeast(1)
                    dialogBinding.pbScanEndpoints.progress = st.scannedCount
                    dialogBinding.pbScanEndpoints.visibility = View.VISIBLE
                    dialogBinding.btnScanEndpoints.text = getString(R.string.btn_stop_scan_warp)
                    dialogBinding.tvScanSummary.text = getString(
                        R.string.warp_scan_progress,
                        st.scannedCount,
                        st.totalCount,
                        st.workingCount
                    )
                } else {
                    dialogBinding.pbScanEndpoints.visibility = View.GONE
                    dialogBinding.btnScanEndpoints.text = getString(R.string.btn_scan_warp_endpoints)
                    if (st.scannedCount > 0) {
                        dialogBinding.tvScanSummary.text = getString(
                            R.string.warp_scan_completed_summary,
                            st.workingCount,
                            st.scannedCount
                        )
                    } else {
                        dialogBinding.tvScanSummary.text = getString(R.string.warp_scan_hint)
                    }
                    if (wasFullScanning) {
                        dialogBinding.rvWarpEndpoints.scrollToPosition(0)
                    }
                }
                wasFullScanning = st.isFullScanRunning
            }
        }

        dialogBinding.btnWarpModeAuto.setOnClickListener {
            WarpManager.setAutoSelectionMode(this)
            updateModeTabsAndHeader()
            notifyReconnectIfActive()
        }

        dialogBinding.btnWarpModeManual.setOnClickListener {
            val currentManual = WarpManager.getManualEndpoint(this)
            val currentItems = WarpManager.scanState.value.items
            val fallbackItem = currentItems.firstOrNull { it.checkState == EndpointCheckState.WORKING }
                ?: currentItems.firstOrNull()
            val host = currentManual?.first ?: fallbackItem?.host ?: "162.159.195.1"
            val port = currentManual?.second ?: fallbackItem?.port ?: 4500
            WarpManager.setManualEndpoint(this, host, port)
            updateModeTabsAndHeader()
            notifyReconnectIfActive()
        }

        dialogBinding.btnScanEndpoints.setOnClickListener {
            if (WarpManager.scanState.value.isFullScanRunning) {
                WarpManager.stopBackgroundFullScan(applicationContext)
            } else {
                WarpManager.startBackgroundFullScan(applicationContext)
            }
        }

        dialogBinding.btnCloseWarpDialog.setOnClickListener {
            dialog.dismiss()
        }

        dialog.setOnDismissListener {
            // Only detach the dialog's UI observer; background scan in WarpManager continues!
            uiCollectJob.cancel()
        }

        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92f).toInt(),
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun showSettingsDialog() {
        val dialogBinding = DialogSettingsBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .create()

        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        // Theme Options
        val themeOptions = listOf(
            getString(R.string.theme_system),
            getString(R.string.theme_dark),
            getString(R.string.theme_light)
        )
        val themeModes = listOf(
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
            AppCompatDelegate.MODE_NIGHT_YES,
            AppCompatDelegate.MODE_NIGHT_NO
        )

        val themeAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, themeOptions)
        dialogBinding.spTheme.adapter = themeAdapter

        val currentTheme = prefs.getInt("app_theme", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        val currentThemeIdx = themeModes.indexOf(currentTheme).coerceAtLeast(0)
        dialogBinding.spTheme.setSelection(currentThemeIdx)

        dialogBinding.spTheme.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selectedTheme = themeModes[position]
                if (selectedTheme != currentTheme) {
                    prefs.edit().putInt("app_theme", selectedTheme).apply()
                    AppCompatDelegate.setDefaultNightMode(selectedTheme)
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // DNS Options
        val dnsOptions = listOf(
            "Google DNS (8.8.8.8) - القياسي السريع",
            "AdGuard DNS (94.140.14.14) - حماية إضافية",
            "Quad9 (9.9.9.9) - حماية الخصوصية",
            "Cloudflare (1.1.1.1)"
        )
        val dnsIps = listOf("8.8.8.8", "94.140.14.14", "9.9.9.9", "1.1.1.1")

        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, dnsOptions)
        dialogBinding.spDns.adapter = adapter

        var savedDns = prefs.getString("selected_dns", "8.8.8.8") ?: "8.8.8.8"
        val selectedIdx = dnsIps.indexOf(savedDns).coerceAtLeast(0)
        dialogBinding.spDns.setSelection(selectedIdx)

        dialogBinding.spDns.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position in dnsIps.indices) {
                    val chosenDns = dnsIps[position]
                    if (chosenDns != savedDns) {
                        savedDns = chosenDns
                        prefs.edit().putString("selected_dns", chosenDns).apply()
                    }
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        dialogBinding.tvFilterStatus.text = getString(R.string.filter_update_success, AdBlockEngine.totalRules)

        dialogBinding.btnUpdateFilters.setOnClickListener {
            dialogBinding.pbFilterUpdate.visibility = View.VISIBLE
            dialogBinding.btnUpdateFilters.isEnabled = false
            lifecycleScope.launch {
                val result = FilterUpdateService.updateFiltersOnline(applicationContext)
                dialogBinding.pbFilterUpdate.visibility = View.GONE
                dialogBinding.btnUpdateFilters.isEnabled = true
                if (result.success) {
                    dialogBinding.tvFilterStatus.text = getString(R.string.filter_update_success, result.rulesCount)
                    Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_SHORT).show()
                } else {
                    dialogBinding.tvFilterStatus.text = getString(R.string.filter_update_failed)
                    Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_SHORT).show()
                }
            }
        }

        // Split Tunneling
        fun updateExcludedAppsLabel() {
            val excludedCount = (prefs.getStringSet("excluded_apps", emptySet()) ?: emptySet()).size
            dialogBinding.tvSplitTunnelStatus.text = if (excludedCount > 0) {
                getString(R.string.apps_excluded_count, excludedCount)
            } else {
                getString(R.string.settings_split_tunnel_desc)
            }
        }
        updateExcludedAppsLabel()

        dialogBinding.btnSelectExcludedApps.setOnClickListener {
            showExcludedAppsDialog {
                updateExcludedAppsLabel()
            }
        }

        // Custom VLESS Config
        dialogBinding.btnVlessConfig.setOnClickListener {
            showVlessConfigDialog()
        }

        // Diagnostic Logs Viewer
        dialogBinding.btnViewDiagnosticLogs.setOnClickListener {
            showDiagnosticLogsDialog()
        }

        fun updateBatteryUI() {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            val isExempted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                pm?.isIgnoringBatteryOptimizations(packageName) == true
            } else {
                true
            }

            val emerald = ContextCompat.getColor(this@MainActivity, R.color.accent_emerald)
            if (isExempted) {
                dialogBinding.btnBatteryOptimization.text = getString(R.string.battery_already_optimized)
                dialogBinding.btnBatteryOptimization.backgroundTintList = ColorStateList.valueOf(emerald)
                dialogBinding.btnBatteryOptimization.setTextColor(Color.WHITE)
            } else {
                dialogBinding.btnBatteryOptimization.text = getString(R.string.btn_fix_battery)
                dialogBinding.btnBatteryOptimization.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this@MainActivity, R.color.surface_soft))
                dialogBinding.btnBatteryOptimization.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            }
        }
        updateBatteryUI()

        dialogBinding.btnBatteryOptimization.setOnClickListener {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && pm?.isIgnoringBatteryOptimizations(packageName) == true) {
                Toast.makeText(this, "التطبيق مستثنى حالياً من قيود توفير البطارية", Toast.LENGTH_SHORT).show()
            } else {
                requestIgnoreBatteryOptimization()
            }
        }

        dialogBinding.btnCloseSettings.setOnClickListener {
            val selectedPosition = dialogBinding.spDns.selectedItemPosition
            if (selectedPosition in dnsIps.indices) {
                prefs.edit().putString("selected_dns", dnsIps[selectedPosition]).apply()
            }
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun showDiagnosticLogsDialog() {
        val logBinding = DialogLogsBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setView(logBinding.root)
            .create()

        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        fun renderLogs(scrollToEnd: Boolean = true) {
            val count = DiagnosticLogManager.getLineCount()
            val formatted = DiagnosticLogManager.buildExportText(this)
            logBinding.tvLogsSummary.text = if (count > 0) {
                getString(R.string.logs_count_summary, count)
            } else {
                getString(R.string.logs_empty)
            }
            logBinding.tvLogContent.text = formatted
            if (scrollToEnd) {
                logBinding.svLogs.post {
                    logBinding.svLogs.fullScroll(View.FOCUS_DOWN)
                }
            }
        }

        renderLogs(scrollToEnd = true)

        logBinding.btnRefreshLogs.setOnClickListener {
            renderLogs(scrollToEnd = true)
        }

        logBinding.btnCopyLogs.setOnClickListener {
            val text = DiagnosticLogManager.buildExportText(this)
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Ubour Diagnostic Log", text))
            Toast.makeText(this, R.string.logs_copied_toast, Toast.LENGTH_SHORT).show()
        }

        logBinding.btnClearLogs.setOnClickListener {
            DiagnosticLogManager.clearLogs()
            renderLogs(scrollToEnd = true)
            Toast.makeText(this, R.string.logs_cleared_toast, Toast.LENGTH_SHORT).show()
        }

        logBinding.btnSaveLogs.setOnClickListener {
            if (DiagnosticLogManager.getLineCount() == 0) {
                Toast.makeText(this, R.string.logs_nothing_to_export, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            saveDiagnosticLogLauncher.launch(DiagnosticLogManager.suggestedExportFileName())
        }

        logBinding.btnShareLogs.setOnClickListener {
            val file = DiagnosticLogManager.prepareShareFile(this)
            if (file == null || !file.exists()) {
                Toast.makeText(this, R.string.logs_save_failed_toast, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, file.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, getString(R.string.logs_share_chooser)))
        }

        logBinding.btnCloseLogs.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun showVlessConfigDialog() {
        val currentUrl = prefs.getString("custom_vless_url", "") ?: ""
        val density = resources.displayMetrics.density
        val horizPadding = (24 * density).toInt()
        val topPadding = (8 * density).toInt()
        val bottomPadding = (4 * density).toInt()
        val inputPadding = (12 * density).toInt()

        val input = android.widget.EditText(this).apply {
            hint = "vless://uuid@host:port?security=reality&sni=...&pbk=...&sid=..."
            setText(currentUrl)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_muted))
            textDirection = View.TEXT_DIRECTION_LTR
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(inputPadding, inputPadding, inputPadding, inputPadding)
        }

        val container = FrameLayout(this).apply {
            setPadding(horizPadding, topPadding, horizPadding, bottomPadding)
            addView(
                input,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.dialog_vless_title)
            .setMessage(R.string.settings_vless_desc)
            .setView(container)
            .setPositiveButton(R.string.btn_save) { _, _ ->
                val text = input.text.toString().trim()
                prefs.edit().putString("custom_vless_url", text).apply()
                Toast.makeText(this, "تم حفظ إعدادات خادم VLESS بنجاح", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun showExcludedAppsDialog(onAppsUpdated: () -> Unit) {
        val dialogBinding = DialogAppsSelectorBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .create()

        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val pm = packageManager
        val savedExcluded = prefs.getStringSet("excluded_apps", emptySet()) ?: emptySet()

        val installedApps = pm.getInstalledApplications(0)
            .filter { app ->
                app.packageName != packageName && (
                    (app.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM == 0) ||
                    (app.flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0) ||
                    pm.getLaunchIntentForPackage(app.packageName) != null
                )
            }
            .distinctBy { it.packageName }
            .sortedBy { it.loadLabel(pm).toString().lowercase() }
            .map { app ->
                AppItem(
                    name = app.loadLabel(pm).toString(),
                    packageName = app.packageName,
                    icon = app.loadIcon(pm),
                    isExcluded = savedExcluded.contains(app.packageName)
                )
            }

        var currentMode = AppFilterMode.ALL

        fun updateUI(excludedCount: Int, totalCount: Int) {
            dialogBinding.tvSelectedCount.text = getString(R.string.selected_apps_count, excludedCount)
            dialogBinding.btnTabAll.text = getString(R.string.tab_all_apps, totalCount)
            dialogBinding.btnTabExcluded.text = getString(R.string.tab_excluded_apps, excludedCount)

            if (currentMode == AppFilterMode.EXCLUDED_ONLY && excludedCount == 0) {
                dialogBinding.tvEmptyList.visibility = View.VISIBLE
                dialogBinding.rvApps.visibility = View.GONE
            } else {
                dialogBinding.tvEmptyList.visibility = View.GONE
                dialogBinding.rvApps.visibility = View.VISIBLE
            }
        }

        val adapter = AppsAdapter(installedApps) { excludedCount, totalCount ->
            updateUI(excludedCount, totalCount)
        }

        dialogBinding.rvApps.layoutManager = LinearLayoutManager(this)
        dialogBinding.rvApps.adapter = adapter
        updateUI(adapter.getSelectedCount(), adapter.getTotalCount())

        val textMuted = ContextCompat.getColor(this, R.color.text_muted)

        fun setTab(mode: AppFilterMode) {
            currentMode = mode
            adapter.setFilterMode(mode)
            if (mode == AppFilterMode.ALL) {
                dialogBinding.btnTabAll.setBackgroundResource(R.drawable.bg_tab_selected)
                dialogBinding.btnTabAll.setTextColor(Color.WHITE)
                dialogBinding.btnTabExcluded.setBackgroundResource(0)
                dialogBinding.btnTabExcluded.setTextColor(textMuted)
            } else {
                dialogBinding.btnTabExcluded.setBackgroundResource(R.drawable.bg_tab_selected)
                dialogBinding.btnTabExcluded.setTextColor(Color.WHITE)
                dialogBinding.btnTabAll.setBackgroundResource(0)
                dialogBinding.btnTabAll.setTextColor(textMuted)
            }
            updateUI(adapter.getSelectedCount(), adapter.getTotalCount())
        }

        dialogBinding.btnTabAll.setOnClickListener { setTab(AppFilterMode.ALL) }
        dialogBinding.btnTabExcluded.setOnClickListener { setTab(AppFilterMode.EXCLUDED_ONLY) }

        dialogBinding.etSearchApps.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                adapter.filter(s.toString())
                if (adapter.itemCount == 0) {
                    dialogBinding.tvEmptyList.visibility = View.VISIBLE
                    dialogBinding.rvApps.visibility = View.GONE
                } else {
                    dialogBinding.tvEmptyList.visibility = View.GONE
                    dialogBinding.rvApps.visibility = View.VISIBLE
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        dialogBinding.btnCancelApps.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnSaveApps.setOnClickListener {
            val selectedPackages = adapter.getSelectedPackages()
            prefs.edit().putStringSet("excluded_apps", selectedPackages).apply()
            onAppsUpdated()
            dialog.dismiss()
            Toast.makeText(this, getString(R.string.apps_excluded_count, selectedPackages.size), Toast.LENGTH_SHORT).show()
        }

        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92f).toInt(),
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun requestIgnoreBatteryOptimization() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } else {
                Toast.makeText(this, "تم استثناء التطبيق مسبقاً من تحسين البطارية", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showUpdateDialog() {
        val dialogBinding = DialogUpdateBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .create()

        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        dialogBinding.btnCloseUpdate.setOnClickListener {
            dialog.dismiss()
        }

        fun refreshUpstreamText(status: com.ubour.vpn.service.FullSystemUpdateStatus?) {
            val upstreamSb = StringBuilder()
            upstreamSb.append("• قواعد AdGuard & uBlock: نشطة (${AdBlockEngine.totalRules} قاعدة)\n")
            if (status != null) {
                for (up in status.upstreams) {
                    val stateText = if (up.isUpToDate) "محدث ✓" else "متوفر (${up.latestVersion})"
                    upstreamSb.append("• ${up.name}: v${up.currentVersion} ($stateText)\n")
                }
            }
            dialogBinding.tvUpstreamDetails.text = upstreamSb.toString().trimEnd()
        }

        var currentStatus: com.ubour.vpn.service.FullSystemUpdateStatus? = null

        dialogBinding.btnUpdateFilters.setOnClickListener {
            dialogBinding.progressBarUpdate.visibility = View.VISIBLE
            dialogBinding.tvUpdateProgressStatus.visibility = View.VISIBLE
            dialogBinding.tvUpdateProgressStatus.text = "جاري تحميل وتحديث أحدث قواعد التصفية..."
            dialogBinding.btnUpdateFilters.isEnabled = false

            lifecycleScope.launch {
                val result = FilterUpdateService.updateFiltersOnline(applicationContext)
                dialogBinding.progressBarUpdate.visibility = View.GONE
                dialogBinding.btnUpdateFilters.isEnabled = true

                if (result.success) {
                    dialogBinding.tvUpdateProgressStatus.text = "تم التحديث بنجاح (${result.rulesCount} نطاق وقاعدة)"
                    Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_SHORT).show()
                } else {
                    dialogBinding.tvUpdateProgressStatus.text = "تعذر التحديث الحي، تم استخدام القواعد المخزنة"
                    Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_SHORT).show()
                }
                refreshUpstreamText(currentStatus)
            }
        }

        dialog.show()

        lifecycleScope.launch {
            val status = UpdateService.checkAllSystemUpstreams(applicationContext)
            currentStatus = status
            dialogBinding.pbUpdate.visibility = View.GONE
            dialogBinding.layoutUpstreams.visibility = View.VISIBLE

            val appResult = status.appUpdate

            if (appResult.hasUpdate) {
                dialogBinding.tvUpdateMsg.text = getString(R.string.update_available_msg, appResult.latestVersion ?: "")
                dialogBinding.btnDownloadUpdate.visibility = View.VISIBLE
                dialogBinding.btnDownloadUpdate.setOnClickListener {
                    val url = appResult.downloadUrl ?: appResult.releasePageUrl ?: "https://github.com/mohammedjaferalshouha/ubour-vpn/releases"
                    val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    startActivity(browserIntent)
                    dialog.dismiss()
                }
            } else {
                dialogBinding.tvUpdateMsg.text = "تطبيق عبور محدث لآخر إصدار (v${UpdateService.getAppVersion(applicationContext)})."
                dialogBinding.btnDownloadUpdate.visibility = View.GONE
            }

            refreshUpstreamText(status)
        }
    }
}
