package com.screenlingua.app.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.screenlingua.app.service.FloatingTranslatorService

/**
 * Translucent trampoline activity that prompts the user for MediaProjection consent
 * when enabling or invoking OCR fallback, then forwards the granted token to
 * [FloatingTranslatorService] and finishes immediately.
 */
class ScreenCapturePermissionActivity : ComponentActivity() {

    private var triggerImmediateScan: Boolean = false

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val serviceIntent = FloatingTranslatorService.createMediaProjectionIntent(
                context = this,
                resultCode = result.resultCode,
                projectionData = data,
                scanImmediately = triggerImmediateScan
            )
            ContextCompat.startForegroundService(this, serviceIntent)
        } else {
            val cancelIntent = Intent(this, FloatingTranslatorService::class.java).apply {
                action = FloatingTranslatorService.ACTION_MEDIA_PROJECTION_DENIED
            }
            startService(cancelIntent)
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        triggerImmediateScan = intent.getBooleanExtra(EXTRA_SCAN_IMMEDIATELY, false)

        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    companion object {
        private const val EXTRA_SCAN_IMMEDIATELY = "extra_scan_immediately"

        fun createIntent(context: Context, scanImmediately: Boolean = false): Intent {
            return Intent(context, ScreenCapturePermissionActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(EXTRA_SCAN_IMMEDIATELY, scanImmediately)
            }
        }
    }
}
