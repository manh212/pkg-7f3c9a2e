package com.aistudio.mediatool

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.aistudio.mediatool.core.MediaResourceManager
import com.aistudio.mediatool.core.diagnostics.DiagnosticLogger
import com.aistudio.mediatool.core.ml.StemService
import com.aistudio.mediatool.navigation.Route
import com.aistudio.mediatool.ui.components.LocalRecentToolNavigator
import com.aistudio.mediatool.ui.screens.AudioAnalyzerScreen
import com.aistudio.mediatool.ui.screens.SpatialSoundstageScreen
import com.aistudio.mediatool.ui.screens.StemScreen
import com.aistudio.mediatool.ui.theme.MediaToolTheme
import com.ngocnhi.meridianmusic.MmOriginalSpatial
import java.io.File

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
        detachReaderWatch = watchMusic(Runnable { if (!isFinishing && !isDestroyed) finish() })
        enableEdgeToEdge()
        DiagnosticLogger.initialize(applicationContext)
        MmOriginalSpatial.initialize(applicationContext)
        StemService.restorePersistedState(applicationContext)
        // Never turn a private network URL, a search string, or a streaming
        // placeholder into a local media source accepted by MediaTool.
        val source = intent.getStringExtra("music.spatial.source")?.let { raw ->
            when {
                raw.startsWith("content://") -> Uri.parse(raw)
                raw.startsWith("/") && File(raw).isFile -> Uri.fromFile(File(raw))
                else -> null
            }
        }
        val label = intent.getStringExtra("music.spatial.label")
        val position = intent.getLongExtra("music.spatial.position", 0L).coerceAtLeast(0)
        val startInAudioControls = intent.getStringExtra("music.spatial.panel") == "audio"
        setContent {
            MediaToolTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    SpatialNavigation(source, label, position, startInAudioControls, ::finish) { output ->
                        setResult(RESULT_OK, android.content.Intent().putExtra("music.spatial.output", output))
                        finish()
                    }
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

@Composable
private fun SpatialNavigation(
    source: Uri?,
    label: String?,
    position: Long,
    startInAudioControls: Boolean,
    close: () -> Unit,
    playExport: (String) -> Unit,
) {
    val nav = rememberNavController()
    val back: () -> Unit = { if (!nav.popBackStack()) close() }
    val analyze: (Uri) -> Unit = { nav.navigate(Route.AudioAnalyzer.forSources(it)) }
    CompositionLocalProvider(LocalRecentToolNavigator provides { route ->
        nav.navigate(route) { launchSingleTop = true }
    }) {
        NavHost(navController = nav, startDestination = Route.SpatialSoundstage.path) {
            composable(Route.SpatialSoundstage.path) { page ->
                val initial = page.savedStateHandle.get<Boolean>("seeded") != true
                SpatialSoundstageScreen(
                    onNavigateBack = back,
                    onAnalyze = analyze,
                    initialSource = if (initial) source else null,
                    initialLabel = if (initial) label else null,
                    initialPosition = if (initial) position else 0L,
                    onPlayExport = playExport,
                    startInAudioControls = startInAudioControls,
                    onSourceSeeded = { page.savedStateHandle["seeded"] = true },
                    onOpenStem = { uri, name ->
                        page.savedStateHandle.set("stemUri", uri?.toString())
                        page.savedStateHandle.set("stemLabel", name)
                        nav.navigate(Route.Stem.path) { launchSingleTop = true }
                    },
                )
            }
            composable(Route.Stem.path) {
                val origin = nav.previousBackStackEntry?.savedStateHandle
                StemScreen(
                    onNavigateBack = back,
                    onAnalyze = analyze,
                    initialSource = origin?.get<String>("stemUri"),
                    initialLabel = origin?.get<String>("stemLabel"),
                )
            }
            composable(
                Route.AudioAnalyzer.path + "?source={source}&comparison={comparison}",
                arguments = listOf(
                    navArgument("source") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("comparison") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) { entry ->
                AudioAnalyzerScreen(
                    onNavigateBack = back,
                    initialSource = entry.arguments?.getString("source")?.let(Uri::parse),
                    initialComparison = entry.arguments?.getString("comparison")?.let(Uri::parse),
                )
            }
        }
    }
}
