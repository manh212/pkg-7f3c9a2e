package com.google.android.accessibility.talkback.livescreencontrol

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.DimScreenActor
import com.google.android.accessibility.talkback.actor.gemini.GeminiApiKey
import com.google.android.accessibility.talkback.recognition.LiveRecognition
import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import com.google.android.accessibility.utils.SharedPreferencesUtils

class LiveScreenControlActivity : ComponentActivity() {
    private val microphonePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val session = LiveScreenControlService.currentSession()
            if (session != null && session.sessionId == intent.getLongExtra(MIC_SESSION, -1L)) {
                if (granted && readerAvailable()) {
                    LiveScreenControlService.configure(LiveScreenControlService.uiState.value.control, true)
                } else if (!granted) {
                    Toast.makeText(this, "Chưa cấp quyền micro", Toast.LENGTH_SHORT).show()
                }
            }
            finish()
        }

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
                            putExtra("control", this@LiveScreenControlActivity.intent.getBooleanExtra("control", false))
                            putExtra("microphone", this@LiveScreenControlActivity.intent.getBooleanExtra("microphone", false))
                            putExtra(LiveScreenControlService.EXTRA_PROJECTION_CODE, result.resultCode)
                            putExtra(LiveScreenControlService.EXTRA_PROJECTION_DATA, data)
                        },
                    )
                } catch (e: RuntimeException) {
                    LiveScreenControlService.clearPendingStart()
                    Toast.makeText(this, "Không khởi động được trợ lý màn hình: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } else {
                LiveScreenControlService.clearPendingStart()
                Toast.makeText(this, "Chưa cấp quyền quay màn hình", Toast.LENGTH_LONG).show()
            }
            finish()
        }

    private fun reject(message: String) {
        LiveScreenControlService.clearPendingStart()
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.hasExtra(MIC_SESSION)) {
            val session = LiveScreenControlService.currentSession()
            if (session == null || session.sessionId != intent.getLongExtra(MIC_SESSION, -1L)) {
                finish()
            } else if (savedInstanceState == null) {
                microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
            }
            return
        }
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
        requestProjection()
    }

    private fun readerAvailable(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            reject("Mô tả màn hình cần Android 11 trở lên.")
            return false
        }
        if (!com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.isLicensed(this)) {
            reject("Điều khiển màn hình trực tiếp yêu cầu bản quyền Meridian đang hoạt động.")
            return false
        }
        if (MeridianReaderGate.isEnabled(this) && TalkBackService.isServiceActive()) return true
        LiveScreenControlService.clearPendingStart()
        finish()
        return false
    }

    private fun requestProjection() {
        if (!readerAvailable()) return
        if (!LiveScreenControlService.hasPendingStart()) return finish()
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
        private const val MIC_SESSION = "microphone_session"

        internal fun requestMicrophone(context: Context) {
            val session = LiveScreenControlService.currentSession() ?: return
            try {
                context.startActivity(Intent(context, LiveScreenControlActivity::class.java)
                    .putExtra(MIC_SESSION, session.sessionId)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: RuntimeException) {
                Toast.makeText(context, "Không thể mở micro.", Toast.LENGTH_SHORT).show()
            }
        }

        internal const val DIM_SCREEN_BLOCKED_MESSAGE =
            "Đang bật chế độ làm tối màn hình. Hãy tắt làm tối màn hình trước khi bật trợ lý màn hình."

        @JvmStatic
        fun startSession(context: Context, control: Boolean = false, microphone: Boolean = false) {
            LiveControlTrace.event("start requested sdk=${Build.VERSION.SDK_INT}")
            if (control && !LiveScreenControlSettings.isSupported()) {
                Toast.makeText(context, R.string.live_screen_control_requires_android_14, Toast.LENGTH_LONG).show()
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
                    .putExtra("control", control)
                    .putExtra("microphone", microphone)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: RuntimeException) {
                LiveScreenControlService.clearPendingStart()
                Toast.makeText(context, "Không thể bắt đầu phiên.", Toast.LENGTH_LONG).show()
            }
        }
    }
}
