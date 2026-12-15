package com.aistudio.mediatool

import android.content.Context
import com.aistudio.mediatool.core.spatial.SoundstageConfig
import com.aistudio.mediatool.core.spatial.SoundstageMode
import com.aistudio.mediatool.core.spatial.SoundstagePreferences

// MediaTool supports an old format that stored BRIR without a mode. Meridian imports
// an explicit mode. A remembered room must not silently turn Full mix back into BRIR.
internal fun loadSpatialSelection(context: Context): SoundstageConfig {
    val config = SoundstagePreferences.load(context)
    val saved = context.getSharedPreferences("soundstage_3d_prefs", Context.MODE_PRIVATE)
        .getString("mode", null)
    return if (saved == SoundstageMode.FULL_MIX.name && config.mode == SoundstageMode.BRIR_ROOM)
        config.copy(mode = SoundstageMode.FULL_MIX) else config
}
