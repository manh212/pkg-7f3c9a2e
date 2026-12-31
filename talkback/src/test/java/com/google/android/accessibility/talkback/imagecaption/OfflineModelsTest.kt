package com.google.android.accessibility.talkback.imagecaption

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.android.accessibility.talkback.licensing.PluginLicenseVault
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineModelsTest {
  @Test fun encryptedModelReadinessDoesNotMaterializeOrDecryptIt() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val model = OfflineModels.guidedObjects
    val plain = File(context.noBackupFilesDir, model.path)
    val encrypted = File(PluginLicenseVault.encryptedName(plain.path))
    encrypted.parentFile?.mkdirs()
    RandomAccessFile(encrypted, "rw").use { it.setLength(model.size + 32L) }
    try {
      assertTrue(OfflineModels.isReady(context, OfflineModels.Group.GUIDED_PHOTO))
      assertFalse(plain.exists())
      assertFalse(File(context.cacheDir, "meridian-asset-vault/recognition/${model.sha256}").exists())
      RandomAccessFile(encrypted, "rw").use { it.setLength(1) }
      assertFalse(OfflineModels.isReady(context, OfflineModels.Group.GUIDED_PHOTO))
    } finally {
      encrypted.delete()
    }
  }
}
