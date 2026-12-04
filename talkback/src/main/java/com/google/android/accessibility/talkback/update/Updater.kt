/*
 * Copyright 2026 Backtalk contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.update

import android.app.Activity
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.migration.AppIdMove
import com.google.android.accessibility.talkback.utils.NotificationUtils
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.PreferenceSettingsUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.material.A11yAlertDialogWrapper
import com.google.android.accessibility.talkback.shizuku.PlayInstaller
import com.google.android.accessibility.talkback.shizuku.ShizukuShell
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Checks for new stable releases, and optionally development builds, shows a notification when one
 * is available, and installs it.
 *
 * Automatic checks run when the service starts, and then about once a day while it runs, or once an
 * hour with development builds, which are tried as soon as they are pushed.
 *
 * SandFly installs Meridian next to itself. The accessibility settings for Meridian then
 * open, so the user can turn it on.
 */
object Updater {
  private const val TAG = "Updater"
  private const val NOTIFICATION_ID = 0x0BAC7A1C
  private const val PROGRESS_NOTIFICATION_ID = 0x0BAC7A1D
  private const val CONFIRM_NOTIFICATION_ID = 0x0BAC7A1E
  /** The install prompt's notification goes away after this, in case the update was installed. */
  private val CONFIRM_NOTIFICATION_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(10)
  internal const val PREF_LAST_CHECK_TIME = "update_last_check_time"
  internal const val PREF_LAST_NOTIFIED_BUILD = "update_last_notified_build"
  private const val APK_FILE_NAME = "meridian.apk"
  /** How long to wait for the shell install before falling back; Meridian usually restarts first. */
  private const val INSTALL_TIMEOUT_SECONDS = 150L
  private val CHECK_INTERVAL_MS = TimeUnit.DAYS.toMillis(1)
  private val DEV_CHECK_INTERVAL_MS = TimeUnit.HOURS.toMillis(1)
  private val POLL_INTERVAL_MS = TimeUnit.MINUTES.toMillis(15)
  // Gives the network time to come up when the service starts at boot.
  private val STARTUP_DELAY_MS = TimeUnit.SECONDS.toMillis(30)
  // Lets the screen that opens be announced before the toast.
  private const val TOAST_AFTER_SCREEN_DELAY_MS = 1500L
  // Settings.ACTION_ACCESSIBILITY_DETAILS_SETTINGS and its permission, which the SDK hides.
  private const val ACTION_ACCESSIBILITY_DETAILS_SETTINGS =
    "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"
  private const val PERMISSION_OPEN_DETAILS =
    "android.permission.OPEN_ACCESSIBILITY_DETAILS_SETTINGS"

  private val mainHandler = Handler(Looper.getMainLooper())
  private val executor = Executors.newSingleThreadExecutor()
  // Downloads have a thread of their own, so a check made meanwhile is answered.
  private val downloadExecutor = Executors.newSingleThreadExecutor()
  private val downloading = AtomicBoolean(false)
  private val installing = AtomicBoolean(false)
  @Volatile private var currentDownloadPercent = -1

  @JvmStatic
  val isBusy: Boolean
    get() = downloading.get() || installing.get()

  @JvmStatic
  val isDownloading: Boolean
    get() = downloading.get()

  @JvmStatic
  val isInstalling: Boolean
    get() = installing.get()

  @JvmStatic
  val downloadPercent: Int
    get() = currentDownloadPercent
  private var serviceContext: Context? = null

  private val startupCheck = Runnable { serviceContext?.let { checkAutomatically(it, true) } }

  private val periodicCheck =
    object : Runnable {
      override fun run() {
        val context = serviceContext ?: return
        checkAutomatically(context, false)
        mainHandler.postDelayed(this, POLL_INTERVAL_MS)
      }
    }

  /** Starts automatic checks. Called when the service starts. */
  @JvmStatic
  fun startAutomaticChecks(context: Context) {
    serviceContext = context.applicationContext
    mainHandler.removeCallbacks(startupCheck)
    mainHandler.removeCallbacks(periodicCheck)
    mainHandler.postDelayed(startupCheck, STARTUP_DELAY_MS)
    mainHandler.postDelayed(periodicCheck, POLL_INTERVAL_MS)
  }

  /** Stops automatic checks. Called when the service stops. */
  @JvmStatic
  fun stopAutomaticChecks() {
    mainHandler.removeCallbacks(startupCheck)
    mainHandler.removeCallbacks(periodicCheck)
    serviceContext = null
  }

  /** Sets up the "Check for updates" preference in the updates settings screen. */
  @JvmStatic
  fun setUpPreferences(fragment: PreferenceFragmentCompat) {
    val preference =
      fragment.findPreference<Preference>(fragment.getString(R.string.pref_check_for_updates_key))
        ?: return
    preference.summary =
      fragment.getString(
        R.string.summary_pref_check_for_updates_version,
        BuildConfig.MERIDIAN_VERSION,
        BuildConfig.COMMIT_COUNT,
      )
    preference.setOnPreferenceClickListener {
      fragment.activity?.let { checkManually(it) }
      true
    }
  }

  private fun isAutomaticCheckEnabled(context: Context): Boolean =
    SharedPreferencesUtils.getBooleanPref(
      SharedPreferencesUtils.getSharedPreferences(context),
      context.resources,
      R.string.pref_auto_update_check_key,
      R.bool.pref_auto_update_check_default,
    )

  /** Returns true if development builds are offered as well as stable releases. */
  @JvmStatic
  fun isDevBuildsEnabled(context: Context): Boolean =
    SharedPreferencesUtils.getBooleanPref(
      SharedPreferencesUtils.getSharedPreferences(context),
      context.resources,
      R.string.pref_dev_builds_key,
      R.bool.pref_dev_builds_default,
    )

  private fun checkAutomatically(context: Context, ignoreInterval: Boolean) {
    if (!isAutomaticCheckEnabled(context)) {
      return
    }
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val now = System.currentTimeMillis()
    val lastCheck = prefs.getLong(PREF_LAST_CHECK_TIME, 0)
    // A clock that moved back also makes a check due.
    val interval = if (isDevBuildsEnabled(context)) DEV_CHECK_INTERVAL_MS else CHECK_INTERVAL_MS
    if (!ignoreInterval && now >= lastCheck && now - lastCheck < interval) {
      return
    }
    executor.execute {
      val update =
        try {
          UpdateChecker.check(context)
        } catch (e: Exception) {
          LogUtils.w(TAG, "Automatic update check failed: %s", e)
          return@execute
        }
      prefs.edit().putLong(PREF_LAST_CHECK_TIME, System.currentTimeMillis()).apply()
      if (update != null && update.build > prefs.getInt(PREF_LAST_NOTIFIED_BUILD, 0)) {
        // A notification that Android won't show doesn't count, so the build is still announced
        // once notifications are allowed.
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
          LogUtils.w(TAG, "Build %d is available, but notifications are off", update.build)
          return@execute
        }
        prefs.edit().putInt(PREF_LAST_NOTIFIED_BUILD, update.build).apply()
        showNotification(context, update)
      }
    }
  }

  /** Checks now, and offers to install a newer build. */
  @JvmStatic
  fun checkManually(activity: Activity) {
    val context = activity.applicationContext
    toast(context, R.string.update_checking)
    executor.execute {
      val update =
        try {
          UpdateChecker.check(context)
        } catch (e: Exception) {
          LogUtils.w(TAG, "Update check failed: %s", e)
          mainHandler.post { toast(context, R.string.update_check_failed) }
          return@execute
        }
      SharedPreferencesUtils.getSharedPreferences(context)
        .edit()
        .putLong(PREF_LAST_CHECK_TIME, System.currentTimeMillis())
        .apply()
      mainHandler.post {
        when {
          update == null -> toast(context, R.string.update_up_to_date)
          activity.isFinishing || activity.isDestroyed -> showNotification(context, update)
          else -> showUpdateDialog(activity, update)
        }
      }
    }
  }

  private fun notificationText(context: Context, update: UpdateInfo): String =
    if (update.move) {
      context.getString(R.string.update_move_notification_text)
    } else {
      context.getString(R.string.update_notification_text, update.build)
    }

  private fun describe(context: Context, update: UpdateInfo): String =
    notificationText(context, update)

  private fun showUpdateDialog(activity: Activity, update: UpdateInfo) {
    val title: String
    val message: String
    if (update.move) {
      title = activity.getString(R.string.update_move_title)
      message = activity.getString(R.string.update_move_dialog_message)
    } else {
      title = activity.getString(R.string.update_dialog_title, update.build)
      message = activity.getString(R.string.update_dialog_summary, update.build)
    }
    val saveDownload = SwitchCompat(activity).apply {
      setText(R.string.update_save_downloads)
      isChecked = UpdateDownloads.isEnabled(activity)
      setOnCheckedChangeListener { _, checked -> UpdateDownloads.setEnabled(activity, checked) }
    }
    val padding = (24 * activity.resources.displayMetrics.density).toInt()
    val options = FrameLayout(activity).apply {
      setPadding(padding, 0, padding, 0)
      addView(saveDownload)
    }
    val builder =
      A11yAlertDialogWrapper.materialDialogBuilder(activity)
        .setTitle(title)
        .setMessage(message)
        .setView(options)
        .setPositiveButton(R.string.update_dialog_install) { _, _ ->
          install(activity, update.downloadUrl)
        }
        .setNegativeButton(R.string.update_dialog_cancel) { dialog, _ -> dialog.dismiss() }
        .setCancelable(true)
    if (!update.move) {
      builder.setNeutralButton(R.string.update_dialog_changelog) { _, _ ->
        mainHandler.post {
          if (!activity.isFinishing && !activity.isDestroyed) {
            showChangelogDialog(activity, update)
          }
        }
      }
    }
    builder.create().show()
  }

  private fun showChangelogDialog(activity: Activity, update: UpdateInfo) {
    val changes =
      update.changes.joinToString("\n").ifEmpty {
        activity.getString(R.string.update_changelog_empty)
      }
    A11yAlertDialogWrapper.materialDialogBuilder(activity)
      .setTitle(R.string.update_changelog_title)
      .setMessage(changes)
      .setPositiveButton(R.string.update_dialog_close, null)
      .setCancelable(true)
      .create()
      .show()
  }

  private fun showNotification(context: Context, update: UpdateInfo) {
    val intent =
      Intent(context, UpdateReceiver::class.java)
        .setAction(UpdateReceiver.ACTION_INSTALL)
        .putExtra(UpdateReceiver.EXTRA_DOWNLOAD_URL, update.downloadUrl)
    val pendingIntent =
      PendingIntent.getBroadcast(
        context,
        0,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val title =
      context.getString(
        if (update.move) R.string.update_move_title else R.string.update_notification_title
      )
    val text = notificationText(context, update)
    val notification =
      NotificationUtils.createDefaultNotificationBuilder(context)
        .setTicker(title)
        .setContentTitle(title)
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(describe(context, update)))
        .setContentIntent(pendingIntent)
        .setAutoCancel(true)
        .build()
    context.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification)
  }

  /**
   * Downloads the APK and opens the system install prompt. A build of this app updates it, and
   * SandFly installs as a new app. Anything else is refused.
   */
  @JvmStatic
  fun install(context: Context, downloadUrl: String) {
    val appContext = context.applicationContext
    val saveDownload = UpdateDownloads.isEnabled(appContext)
    if (saveDownload && UpdateDownloads.needsStoragePermission(appContext)) {
      appContext.startActivity(Intent(appContext, UpdateStoragePermissionActivity::class.java)
        .putExtra(UpdateReceiver.EXTRA_DOWNLOAD_URL, downloadUrl).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      return
    }
    // With the Play-installer setting on and Shizuku, the shell installs the update, so Meridian
    // doesn't need permission to install apps itself.
    val throughShizuku = PlayInstaller.isEnabled(appContext) && ShizukuShell.isAllowed()
    if (!throughShizuku && !appContext.packageManager.canRequestPackageInstalls()) {
      val intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:" + appContext.packageName),
          )
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      try {
        appContext.startActivity(intent)
      } catch (e: ActivityNotFoundException) {
        LogUtils.w(TAG, "Cannot open the install apps setting: %s", e)
      }
      mainHandler.postDelayed(
        { toast(appContext, R.string.update_allow_install, Toast.LENGTH_LONG) },
        TOAST_AFTER_SCREEN_DELAY_MS,
      )
      return
    }
    if (!downloading.compareAndSet(false, true)) {
      toast(appContext, R.string.update_already_downloading)
      return
    }
    currentDownloadPercent = -1
    toast(appContext, R.string.update_downloading)
    downloadExecutor.execute {
      try {
        val apk =
          try {
            download(appContext, downloadUrl)
          } finally {
            // Set before downloading ends, so that the update counts as busy throughout.
            installing.set(true)
            downloading.set(false)
            cancelProgress(appContext)
          }
        var keepApk = false
        try {
          keepApk = installApk(appContext, apk, saveDownload)
        } finally {
          if (!keepApk) {
            apk.delete()
          }
        }
      } catch (e: WrongPackageException) {
        LogUtils.e(TAG, "Refused the update: %s", e.message)
        mainHandler.post { toast(appContext, R.string.update_wrong_package, Toast.LENGTH_LONG) }
      } catch (e: Exception) {
        LogUtils.e(TAG, "Cannot install the update: %s", e)
        mainHandler.post { toast(appContext, R.string.update_install_failed) }
      } finally {
        downloading.set(false)
        cancelProgress(appContext)
        installing.set(false)
      }
    }
  }

  /**
   * Downloads the APK, showing its progress in a notification. A watch downloads over Wi-Fi or
   * another unmetered network when one comes up, not through the phone.
   */
  private fun download(context: Context, url: String): File {
    val directory = File(context.cacheDir, "update")
    directory.mkdirs()
    val file = File(directory, APK_FILE_NAME)
    val fast = if (FormFactorUtils.isAndroidWear()) FastNetwork.request(context) else null
    try {
      val connection = UpdateChecker.openConnection(context, url, fast?.network)
      try {
        val code = connection.responseCode
        if (code != HttpURLConnection.HTTP_OK) {
          throw IOException("Download returned HTTP $code")
        }
        val total = connection.contentLengthLong
        connection.inputStream.use { input ->
          file.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            var done = 0L
            var shownPercent = -1
            while (true) {
              val count = input.read(buffer)
              if (count < 0) break
              output.write(buffer, 0, count)
              done += count
              val percent = if (total > 0) (done * 100 / total).toInt() else -1
              if (percent != shownPercent && (percent < 0 || percent % 5 == 0)) {
                shownPercent = percent
                showProgress(context, percent)
              }
            }
            if (done == 0L || (total > 0L && done != total)) throw IOException("Incomplete update download")
          }
        }
      } finally {
        connection.disconnect()
      }
    } catch (e: Exception) {
      file.delete()
      throw e
    } finally {
      fast?.release()
    }
    return file
  }

  private fun showProgress(context: Context, percent: Int) {
    currentDownloadPercent = percent
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
    val progressIntent =
      Intent(context, UpdateProgressActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    val progressPendingIntent =
      PendingIntent.getActivity(
        context,
        PROGRESS_NOTIFICATION_ID,
        progressIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val notification =
      NotificationUtils.createDefaultNotificationBuilder(context)
        .setContentTitle(context.getString(R.string.update_downloading))
        .setContentText(context.getString(R.string.update_progress_notification_tap))
        .setContentIntent(progressPendingIntent)
        .setProgress(100, percent.coerceAtLeast(0), percent < 0)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .build()
    context.getSystemService(NotificationManager::class.java)
      ?.notify(PROGRESS_NOTIFICATION_ID, notification)
  }

  private fun cancelProgress(context: Context) {
    context.getSystemService(NotificationManager::class.java)?.cancel(PROGRESS_NOTIFICATION_ID)
  }

  /**
   * Shows the install prompt in a notification too, since Android doesn't open it from the
   * background on some devices, such as a watch whose screen went off during the download.
   */
  private fun showConfirmNotification(context: Context, confirmIntent: Intent) {
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
    val pendingIntent =
      PendingIntent.getActivity(
        context,
        0,
        Intent(confirmIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val title = context.getString(R.string.update_ready_title)
    val notification =
      NotificationUtils.createDefaultNotificationBuilder(context)
        .setTicker(title)
        .setContentTitle(title)
        .setContentText(context.getString(R.string.update_ready_text))
        .setContentIntent(pendingIntent)
        .setAutoCancel(true)
        .setTimeoutAfter(CONFIRM_NOTIFICATION_TIMEOUT_MS)
        .build()
    context.getSystemService(NotificationManager::class.java)
      ?.notify(CONFIRM_NOTIFICATION_ID, notification)
  }

  private class WrongPackageException(message: String) : Exception(message)

  private fun installApk(context: Context, apk: File, saveDownload: Boolean): Boolean {
    val info = readArchive(context, apk)
    val apkPackage = info?.packageName
    val kind =
      AppIdMove.installKind(
        apkPackage,
        context.packageName,
        isSameSigner(context, info),
        isSignedByMeridian(info),
      )
    when (kind) {
      AppIdMove.InstallKind.REFUSE ->
        throw WrongPackageException("The APK is $apkPackage, and this app is ${context.packageName}")
      AppIdMove.InstallKind.MOVE -> {
        LogUtils.i(TAG, "Installing Meridian")
        mainHandler.post { toast(context, R.string.update_move_installing, Toast.LENGTH_LONG) }
      }
      AppIdMove.InstallKind.UPDATE -> {}
    }
    if (UpdateDownloads.saveIfRequested(context, apk, saveDownload) != null) {
      mainHandler.post { toast(context, R.string.update_saved_downloads, Toast.LENGTH_LONG) }
    }
    // An update to this app, with the Play-installer setting on and Shizuku, is installed by the
    // shell so that it keeps recording Google Play as the installer. If that fails, fall back to
    // the normal install.
    if (kind == AppIdMove.InstallKind.UPDATE) {
      UpdateProcessManager.prepareForSelfUpdate(context)
    }
    if (kind == AppIdMove.InstallKind.UPDATE &&
      PlayInstaller.isEnabled(context) &&
      ShizukuShell.isAllowed()) {
      val installed = CountDownLatch(1)
      val worked = AtomicBoolean(false)
      PlayInstaller.installUpdateAsPlay(
        context,
        apk,
        { ok ->
          worked.set(ok)
          installed.countDown()
        },
      )
      // On success Meridian restarts before this returns, so the await just times out.
      installed.await(INSTALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
      if (worked.get()) {
        return false
      }
      LogUtils.w(TAG, "Installing the update through Shizuku failed; installing normally")
    }
    // For same-package self-updates, hand the APK directly to the system package installer via
    // ACTION_VIEW instead of committing a PackageInstaller session whose STATUS_SUCCESS
    // PendingIntent wakes Meridian's main process early between killDueToPackageUpdate and
    // ACTION_PACKAGE_REMOVED (pkg removed).
    if (kind == AppIdMove.InstallKind.UPDATE && launchSystemInstaller(context, apk)) {
      return true
    }
    val installer = context.packageManager.packageInstaller
    // The session names the APK's app ID: this app's for an update, and the new one for a move,
    // which installs as a new app next to this one.
    val params =
      PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
        setAppPackageName(apkPackage)
      }
    var sessionId: Int? = null
    try {
      val createdSession = installer.createSession(params)
      sessionId = createdSession
      installer.openSession(createdSession).use { session ->
        session.openWrite(APK_FILE_NAME, 0, apk.length()).use { output ->
          apk.inputStream().use { it.copyTo(output) }
          session.fsync(output)
        }
        val intent =
          Intent(context, UpdateReceiver::class.java)
            .setAction(UpdateReceiver.ACTION_INSTALL_STATUS)
            .putExtra(UpdateReceiver.EXTRA_INSTALLED_PACKAGE, apkPackage)
        // The installer fills in the status, so the intent must be mutable.
        val flags =
          PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val statusIntent = PendingIntent.getBroadcast(context, createdSession, intent, flags)
        session.commit(statusIntent.intentSender)
      }
    } catch (e: Exception) {
      sessionId?.let { runCatching { installer.abandonSession(it) } }
      throw e
    }
    return false
  }

  private fun launchSystemInstaller(context: Context, apk: File): Boolean {
    return try {
      val uri =
        FileProvider.getUriForFile(
          context,
          "${context.packageName}.providers.FileProvider",
          apk,
        )
      val installIntent =
        Intent(Intent.ACTION_VIEW)
          .setDataAndType(uri, "application/vnd.android.package-archive")
          .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
      showConfirmNotification(context, installIntent)
      context.startActivity(installIntent)
      true
    } catch (e: Exception) {
      LogUtils.w(TAG, "Cannot launch system package installer directly; falling back: %s", e)
      false
    }
  }

  /** Reads the app ID and, where Android can, the signing certificates of a downloaded APK. */
  private fun readArchive(context: Context, apk: File): PackageInfo? {
    val flags =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        PackageManager.GET_SIGNING_CERTIFICATES
      } else {
        0
      }
    return context.packageManager.getPackageArchiveInfo(apk.path, flags)
  }

  /**
   * Returns false only if the APK is known to be signed with a different key than this app. When
   * Android cannot read the APK's certificates, the system still checks the key of an update, and
   * the new app checks the old one's key before it takes any settings.
   */
  private fun isSameSigner(context: Context, info: PackageInfo?): Boolean {
    if (info == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
      return true
    }
    val signers = info.signingInfo?.apkContentsSigners
    if (signers.isNullOrEmpty()) {
      return true
    }
    return signers.all {
      context.packageManager.hasSigningCertificate(
        context.packageName,
        it.toByteArray(),
        PackageManager.CERT_INPUT_RAW_X509,
      )
    }
  }

  /**
   * Returns false only if the APK is known not to be signed with Meridian's key. When Android cannot
   * read the APK's certificates, each app checks the other's key before any settings are shared.
   */
  private fun isSignedByMeridian(info: PackageInfo?): Boolean {
    if (info == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
      return true
    }
    val signers = info.signingInfo?.apkContentsSigners
    if (signers.isNullOrEmpty()) {
      return true
    }
    return signers.all { AppIdMove.sha256Of(it) == AppIdMove.NEW_CERT_SHA256 }
  }

  /** Handles a status update from the install session. */
  fun onInstallStatus(context: Context, intent: Intent) {
    val appContext = context.applicationContext
    val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
    when (status) {
      PackageInstaller.STATUS_PENDING_USER_ACTION -> {
        val confirmIntent =
          IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
        if (confirmIntent == null) {
          toast(appContext, R.string.update_install_failed)
          return
        }
        showConfirmNotification(appContext, confirmIntent)
        try {
          appContext.startActivity(confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
          LogUtils.e(TAG, "Cannot open the install prompt: %s", e)
          toast(appContext, R.string.update_install_failed)
        }
      }
      // For an update, the system stops Meridian to replace it, and restarts the service if it
      // was on. A move installs a new app, and this one keeps running until that one is on.
      PackageInstaller.STATUS_SUCCESS -> {
        val installed = intent.getStringExtra(UpdateReceiver.EXTRA_INSTALLED_PACKAGE)
        if (installed != null && installed != appContext.packageName) {
          onMoved(appContext, installed)
        }
      }
      PackageInstaller.STATUS_FAILURE_ABORTED -> toast(appContext, R.string.update_install_canceled)
      else -> {
        LogUtils.e(
          TAG,
          "Install failed with status %d: %s",
          status,
          intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
        )
        toast(appContext, R.string.update_install_failed)
      }
    }
  }

  /** Opens the accessibility settings for the newly installed Meridian, so the user turns it on. */
  private fun onMoved(context: Context, packageName: String) {
    LogUtils.i(TAG, "Installed Meridian, %s", packageName)
    val component = ComponentName(packageName, AppIdMove.SERVICE_CLASS)
    val intents = buildList {
      // The screen for a single service is on Android 12 and later, but Android lets only the
      // system installer open it. Some phones may grant it, so try it when it is granted.
      if (
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
          context.checkSelfPermission(PERMISSION_OPEN_DETAILS) == PackageManager.PERMISSION_GRANTED
      ) {
        add(
          Intent(ACTION_ACCESSIBILITY_DETAILS_SETTINGS)
            .putExtra(Intent.EXTRA_COMPONENT_NAME, component.flattenToString())
        )
      }
      // Otherwise the accessibility settings open, and Pixel phones highlight the new app.
      add(
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).also {
          PreferenceSettingsUtils.attachSettingsHighlightBundle(it, component)
        }
      )
    }
    for (intent in intents) {
      try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        break
      } catch (e: ActivityNotFoundException) {
        LogUtils.w(TAG, "Cannot open %s: %s", intent.action, e)
      } catch (e: SecurityException) {
        LogUtils.w(TAG, "Cannot open %s: %s", intent.action, e)
      }
    }
    mainHandler.postDelayed(
      { toast(context, R.string.update_move_turn_on, Toast.LENGTH_LONG) },
      TOAST_AFTER_SCREEN_DELAY_MS,
    )
  }

  private fun toast(context: Context, @StringRes message: Int, duration: Int = Toast.LENGTH_SHORT) {
    Toast.makeText(context, message, duration).show()
  }
}
