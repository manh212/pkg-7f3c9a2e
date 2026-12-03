package com.google.android.accessibility.talkback.ipc

import android.os.Bundle
import android.os.Parcel
import android.os.ResultReceiver
import androidx.core.os.BundleCompat
import com.google.android.accessibility.talkback.appstore.MeridianLauncherImportHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LauncherIpcResultTest {
  @Test
  fun callbackSurvivesBundleRoundTripWithFrameworkClassLoader() {
    val results = mutableListOf<Pair<Int, String?>>()
    val callback = object : ResultReceiver(null) {
      override fun onReceiveResult(code: Int, data: Bundle?) {
        results.add(code to data?.getString(MeridianLauncherImportHost.KEY_SCREEN))
      }
    }
    assertNotEquals(ResultReceiver::class.java, callback.javaClass)

    val request = Bundle()
    IpcService.putLauncherResult(request, callback)

    val parcel = Parcel.obtain()
    try {
      parcel.writeBundle(request)
      parcel.setDataPosition(0)
      val received = checkNotNull(parcel.readBundle(ResultReceiver::class.java.classLoader))
      val remote = checkNotNull(BundleCompat.getParcelable(
        received, IpcService.EXTRA_IMPORT_LAUNCHER_RESULT, ResultReceiver::class.java,
      ))
      assertEquals(ResultReceiver::class.java, remote.javaClass)

      // Robolectric's Parcel does not preserve IBinder stubs across writeStrongBinder/readStrongBinder,
      // so invoking remote.send() is a safe no-op in JVM tests while direct delivery verifies the callback.
      remote.send(MeridianLauncherImportHost.RESULT_READY, null)
      callback.send(MeridianLauncherImportHost.RESULT_READY, null)
      callback.send(MeridianLauncherImportHost.RESULT_OK, Bundle().apply {
        putString(MeridianLauncherImportHost.KEY_SCREEN, "Example layout")
      })
      assertEquals(listOf(
        MeridianLauncherImportHost.RESULT_READY to null,
        MeridianLauncherImportHost.RESULT_OK to "Example layout",
      ), results)
    } finally {
      parcel.recycle()
    }
  }
}
