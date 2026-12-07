package com.google.android.accessibility.talkback.dictation

import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ZipformerModelsTest {
  @get:Rule val temporary = TemporaryFolder()

  private fun complete(directory: File) {
    ZipformerModels.Part.entries.forEach { part ->
      RandomAccessFile(File(directory, part.fileName), "rw").use { it.setLength(part.sizeBytes) }
    }
  }

  @Test fun installedPackageModelTakesPriorityOverLegacyDownloads() {
    val bundled = temporary.newFolder("bundled")
    val legacy = temporary.newFolder("legacy")
    complete(bundled)
    assertEquals(bundled, ZipformerModels.selectDirectory(bundled, legacy))
    complete(legacy)
    assertEquals(bundled, ZipformerModels.selectDirectory(bundled, legacy))
  }

  @Test fun incompleteOrWrongSizePackageUsesTheExistingLegacyModel() {
    val bundled = temporary.newFolder("bundled")
    val legacy = temporary.newFolder("legacy")
    complete(legacy)
    assertEquals(legacy, ZipformerModels.selectDirectory(null, legacy))
    assertEquals(legacy, ZipformerModels.selectDirectory(bundled, legacy))
    complete(bundled)
    File(bundled, ZipformerModels.Part.TOKENS.fileName).writeText("incomplete")
    assertEquals(legacy, ZipformerModels.selectDirectory(bundled, legacy))
  }
}
