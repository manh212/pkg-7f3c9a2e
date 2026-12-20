package com.google.android.accessibility.talkback.livescreencontrol

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.gesture.SyntheticTouches
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.DimScreenActor
import com.google.android.accessibility.talkback.actor.gemini.GeminiApiKey
import com.google.android.accessibility.talkback.recognition.LiveRecognition
import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import com.google.android.accessibility.utils.SharedPreferencesUtils

class LiveScreenControlActivity : ComponentActivity() {
    private val projectionPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (!readerAvailable()) return@registerForActivityResult
            val data = result.data
            if (!LiveScreenControlService.hasPendingStart()) {
                finish()
                return@registerForActivityResult
            }
            LiveControlTrace.event("projection granted=${result.resultCode == Activity.RESULT_OK && data != null}")
            if (result.resultCode == Activity.RESULT_OK && data != null) {
                try {
                    ContextCompat.startForegroundService(
                        this,
                        Intent(this, LiveScreenControlService::class.java).apply {
                            action = LiveScreenControlService.ACTION_START
                            putExtra(LiveScreenControlService.EXTRA_PROJECTION_CODE, result.resultCode)
                            putExtra(LiveScreenControlService.EXTRA_PROJECTION_DATA, data)
                        },
                    )
                } catch (e: RuntimeException) {
                    LiveScreenControlService.clearPendingStart()
                    Toast.makeText(this, "Không khởi động được trợ lý điều khiển điện thoại: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } else {
                LiveScreenControlService.clearPendingStart()
                Toast.makeText(this, "Chưa cấp quyền quay màn hình", Toast.LENGTH_LONG).show()
            }
            finish()
        }

    private val recordPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            LiveControlTrace.event("microphone granted=$granted")
            if (granted) requestProjection() else reject("Cần quyền micro để điều khiển.")
        }

    private fun reject(message: String) {
        LiveScreenControlService.clearPendingStart()
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!readerAvailable()) return
        if (savedInstanceState != null) return
        if (!LiveScreenControlService.hasPendingStart()) {
            finish()
            return
        }
        if (!TalkBackService.isServiceActive()) {
            LiveScreenControlService.clearPendingStart()
            Toast.makeText(this, R.string.live_screen_control_need_service, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val prefs = SharedPreferencesUtils.getSharedPreferences(this)
        if (DimScreenActor.isDimScreenEnabled(this, prefs)) {
            LiveControlTrace.event("start blocked=dim_screen_enabled")
            LiveRecognition.speak(DIM_SCREEN_BLOCKED_MESSAGE, false)
            reject(DIM_SCREEN_BLOCKED_MESSAGE)
            return
        }
        if (GeminiApiKey.effectiveKey(prefs, BuildConfig.GEMINI_API_KEY).isBlank()) {
            LiveScreenControlService.clearPendingStart()
            Toast.makeText(this, R.string.live_screen_control_need_shared_api_key, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        LiveControlTrace.event("permission mic=$hasMic")
        if (!hasMic) {
            recordPermission.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            requestProjection()
        }
    }

    private fun readerAvailable(): Boolean {
        if (!LiveScreenControlSettings.isSupported()) {
            reject(getString(R.string.live_screen_control_requires_android_13))
            return false
        }
        if (MeridianReaderGate.isEnabled(this) && TalkBackService.isServiceActive()) {
            if (SyntheticTouches.isAvailable()) return true
            LiveControlTrace.event("start blocked=direct_touch_unavailable")
            reject(getString(R.string.live_screen_control_no_direct_touch))
            return false
        }
        LiveScreenControlService.clearPendingStart()
        finish()
        return false
    }

    private fun requestProjection() {
        if (!readerAvailable()) return
        if (!LiveScreenControlService.hasPendingStart()) return finish()
        if (getSystemService(android.media.AudioManager::class.java)?.isMicrophoneMute != false) {
            LiveControlTrace.event("start blocked=microphone_muted")
            return reject("Micro đang tắt. Hãy bật micro và thử lại.")
        }
        val manager = getSystemService(MediaProjectionManager::class.java) ?: return reject("Không thể chia sẻ màn hình.")
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
        try { projectionPermission.launch(intent) }
        catch (_: RuntimeException) { reject("Không thể xin quyền chia sẻ màn hình.") }
    }

    companion object {
        internal const val DIM_SCREEN_BLOCKED_MESSAGE =
            "Đang bật chế độ làm tối màn hình. Hãy tắt làm tối màn hình trước khi bật trợ lý điều khiển điện thoại."

        @JvmStatic
        fun startSession(context: Context) {
            LiveControlTrace.event("start requested sdk=${Build.VERSION.SDK_INT}")
            if (!LiveScreenControlSettings.isSupported()) {
                Toast.makeText(context, R.string.live_screen_control_requires_android_13, Toast.LENGTH_LONG).show()
                return
            }
            val prefs = SharedPreferencesUtils.getSharedPreferences(context)
            if (DimScreenActor.isDimScreenEnabled(context, prefs)) {
                LiveControlTrace.event("start blocked=dim_screen_enabled")
                LiveRecognition.speak(DIM_SCREEN_BLOCKED_MESSAGE, false)
                Toast.makeText(context, DIM_SCREEN_BLOCKED_MESSAGE, Toast.LENGTH_LONG).show()
                return
            }
            if (LiveScreenControlService.isRunning() || LiveScreenControlService.hasPendingStart()) return
            LiveScreenControlService.markPendingStart()
            try {
                context.startActivity(Intent(context, LiveScreenControlActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: RuntimeException) {
                LiveScreenControlService.clearPendingStart()
                Toast.makeText(context, "Không thể bắt đầu phiên.", Toast.LENGTH_LONG).show()
            }
        }
    }
}
