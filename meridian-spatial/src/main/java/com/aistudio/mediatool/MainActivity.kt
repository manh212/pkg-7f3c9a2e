package com.aistudio.mediatool

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.aistudio.mediatool.core.MediaResourceManager
import com.aistudio.mediatool.core.diagnostics.DiagnosticLogger
import com.aistudio.mediatool.core.ml.StemService
import com.aistudio.mediatool.ui.screens.MusicListeningSettingsScreen
import com.aistudio.mediatool.ui.screens.MusicSettingsPanel
import com.aistudio.mediatool.ui.theme.MediaToolTheme
import com.ngocnhi.meridianmusic.MmOriginalSpatial

/**
 * Internal host destination only. The manifest alias MainActivity lets original
 * foreground-service notifications return here without installing another app.
 * The host subclass owns the same reader gate as the Music proxy.
 */
abstract class MainActivity : ComponentActivity() {
    protected abstract fun canOpenMusic(): Boolean
    protected abstract fun watchMusic(onDisabled: Runnable): Runnable
    private var detachReaderWatch: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!canOpenMusic()) {
            finish()
            return
        }
        val hasQueue = intent.getBooleanExtra("music.spatial.global", false) ||
            (!intent.hasExtra("music.spatial.source") &&
                getSharedPreferences("spatial_music_transport", MODE_PRIVATE).getInt("transport_version", 0) >= 3)
        if (!hasQueue) {
            android.widget.Toast.makeText(this, "Hãy cập nhật Nghe nhạc để dùng điều khiển không gian mới.",
                android.widget.Toast.LENGTH_LONG).show()
            finish()
            return
        }
        detachReaderWatch = watchMusic(Runnable { if (!isFinishing && !isDestroyed) finish() })
        enableEdgeToEdge()
        DiagnosticLogger.initialize(applicationContext)
        MmOriginalSpatial.initialize(applicationContext)
        StemService.restorePersistedState(applicationContext)
        val panel = MusicSettingsPanel.from(intent.getStringExtra("music.spatial.panel"))
        setContent {
            MediaToolTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    MusicListeningSettingsScreen(panel, ::finish)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isFinishing && !canOpenMusic()) finish()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level in 5..15 || level >= 40) MediaResourceManager.onMemoryPressure()
    }

    override fun onDestroy() {
        detachReaderWatch?.run()
        detachReaderWatch = null
        super.onDestroy()
    }
}
