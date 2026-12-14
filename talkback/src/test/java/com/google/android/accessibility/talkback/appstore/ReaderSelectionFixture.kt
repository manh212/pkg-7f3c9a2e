package com.google.android.accessibility.talkback.appstore

import android.content.ComponentName
import android.provider.Settings
import org.robolectric.RuntimeEnvironment

internal fun selectMeridianReader(selected: Boolean) {
  val app = RuntimeEnvironment.getApplication()
  val key = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
  val reader = ComponentName(app.packageName, "com.google.android.marvin.talkback.TalkBackService")
  val other = "other.reader/.ReaderService"
  Settings.Secure.putString(app.contentResolver, key, if (selected) other + ":" + reader.flattenToString() else other)
  app.contentResolver.notifyChange(Settings.Secure.getUriFor(key), null)
}
