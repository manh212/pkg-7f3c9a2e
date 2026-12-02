package com.google.android.accessibility.talkback.recognition

import android.graphics.Bitmap
import java.io.File

interface GuidedPhotoPlugin : AutoCloseable {
  fun detectFaces(bitmap: Bitmap): List<PhotoSubject>

  fun detectObjects(bitmap: Bitmap, models: Array<File>): List<PhotoSubject>
}
