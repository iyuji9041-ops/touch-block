package com.screen.touchblock

import android.Manifest
import android.animation.ObjectAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    companion object {
        private const val REQUEST_CODE_NOTIFICATIONS = 2001
    }

    private var spinAnim: ObjectAnimator? = null
    private var tvStatus: TextView? = null
    private var isReceiverRegistered = false

    private val serviceStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == TouchBlockService.ACTION_STATE_CHANGED) {
                updateStatusUi()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // --- PURE BLACK STATUS BAR ---
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.parseColor("#000000")

        setContentView(R.layout.activity_main)

        val rootLayout = findViewById<View>(R.id.rootLayout)
        val tvTitle = findViewById<TextView>(R.id.tvTitle)
        val statusView = findViewById<TextView>(R.id.tvStatus)
        val btnStart = findViewById<Button>(R.id.btnStart)
        val btnStop = findViewById<Button>(R.id.btnStop)
        val btnSettings = findViewById<TextView>(R.id.btnSettings)
        tvStatus = statusView

        applySafeSystemInsets(rootLayout)

        // --- SMOOTH ENTRY ANIMATION ---
        tvTitle.translationY = -50f
        tvTitle.alpha = 0f
        statusView.alpha = 0f
        btnStart.translationY = 100f
        btnStart.alpha = 0f
        btnStop.translationY = 100f
        btnStop.alpha = 0f
        btnSettings.alpha = 0f

        val entryInterpolator = DecelerateInterpolator(1.5f)
        tvTitle.animate().translationY(0f).alpha(1f).setDuration(500).setInterpolator(entryInterpolator).start()
        statusView.animate().alpha(1f).setDuration(500).setStartDelay(80).start()
        btnStart.animate().translationY(0f).alpha(1f).setDuration(500).setInterpolator(entryInterpolator).setStartDelay(100).start()
        btnStop.animate().translationY(0f).alpha(1f).setDuration(500).setInterpolator(entryInterpolator).setStartDelay(150).start()
        btnSettings.animate().alpha(1f).setDuration(600).setStartDelay(200).start()

        // --- SPINNING GEAR ---
        spinAnim = ObjectAnimator.ofFloat(btnSettings, "rotation", 0f, 360f).apply {
            duration = 4000
            repeatCount = ObjectAnimator.INFINITE
            setInterpolator(LinearInterpolator())
            start()
        }

        // --- SETTINGS POPUP ---
        val sharedPrefs = getSharedPreferences("TouchBlockPrefs", Context.MODE_PRIVATE)
        btnSettings.setOnClickListener {
            try {
                val dialogView = layoutInflater.inflate(R.layout.dialog_settings, null)
                val checkBox = dialogView.findViewById<CheckBox>(R.id.cbKeepAwake)
                val btnSave = dialogView.findViewById<Button>(R.id.btnSave)
                val btnCancel = dialogView.findViewById<Button>(R.id.btnCancel)

                checkBox.isChecked = sharedPrefs.getBoolean("keep_awake", true)

                val dialog = AlertDialog.Builder(this)
                    .setView(dialogView)
                    .create()

                dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

                btnSave.setOnClickListener {
                    sharedPrefs.edit().putBoolean("keep_awake", checkBox.isChecked).apply()
                    TouchBlockService.refreshSettings(this)
                    Toast.makeText(this, "Settings Saved!", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
                btnCancel.setOnClickListener { dialog.dismiss() }

                dialog.show()
            } catch (e: Exception) {
                Toast.makeText(this, "Couldn't open settings: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

        // --- START BUTTON ---
        btnStart.setOnClickListener { view ->
            applyTouchAnimation(view) {
                if (!Settings.canDrawOverlays(this)) {
                    openOverlayPermissionSettings()
                } else {
                    startWithNotificationCheck()
                }
            }
        }

        // --- STOP BUTTON ---
        btnStop.setOnClickListener { view ->
            applyTouchAnimation(view) {
                runCatching { TouchBlockService.stop(this) }
                updateStatusUi()
            }
        }

        updateStatusUi()
    }

    override fun onStart() {
        super.onStart()
        registerStateReceiver()
        updateStatusUi()
    }

    override fun onResume() {
        super.onResume()
        updateStatusUi()
    }

    override fun onStop() {
        super.onStop()
        if (isReceiverRegistered) {
            runCatching { unregisterReceiver(serviceStateReceiver) }
            isReceiverRegistered = false
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        spinAnim?.cancel()
        spinAnim = null
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_NOTIFICATIONS) {
            launchTouchBlockService()
        }
    }

    private fun startWithNotificationCheck() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQUEST_CODE_NOTIFICATIONS
            )
        } else {
            launchTouchBlockService()
        }
    }

    private fun launchTouchBlockService() {
        try {
            TouchBlockService.start(this)
            updateStatusUi()
        } catch (e: Exception) {
            Toast.makeText(this, "Couldn't start: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openOverlayPermissionSettings() {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            Toast.makeText(
                this,
                "Touch Blocker needs 'Display over other apps' permission",
                Toast.LENGTH_LONG
            ).show()
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Please enable 'Display over other apps' for Touch Block in system Settings",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun registerStateReceiver() {
        if (isReceiverRegistered) return
        val filter = IntentFilter(TouchBlockService.ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(serviceStateReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(serviceStateReceiver, filter)
        }
        isReceiverRegistered = true
    }

    private fun updateStatusUi() {
        val statusView = tvStatus ?: return
        when {
            !TouchBlockService.isRunning -> {
                statusView.text = "Status: Stopped"
                statusView.setTextColor(Color.parseColor("#B0B0B0"))
            }
            TouchBlockService.isLocked -> {
                statusView.text = "Status: Running (Locked)"
                statusView.setTextColor(Color.parseColor("#FF5252"))
            }
            else -> {
                statusView.text = "Status: Running (Unlocked)"
                statusView.setTextColor(Color.parseColor("#69F0AE"))
            }
        }
    }

    private fun applySafeSystemInsets(root: View) {
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sys = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                view.setPadding(sys.left, sys.top, sys.right, sys.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(
                    insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom
                )
            }
            insets
        }
    }

    private fun applyTouchAnimation(view: View, onAnimationEnd: () -> Unit) {
        view.animate().scaleX(0.9f).scaleY(0.9f).setDuration(80).withEndAction {
            view.animate().scaleX(1f).scaleY(1f).setDuration(80).withEndAction { onAnimationEnd() }.start()
        }.start()
    }
}
