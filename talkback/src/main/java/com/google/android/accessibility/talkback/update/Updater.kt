/*
 * Copyright 2026 Meridian contributors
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

import vn.nghetruyen.app.audio.localtts.VoiceModelUpdates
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
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import android.widget.TextView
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
import com.google.android.accessibility.talkback.appstore.KeyboardStore
import com.google.android.accessibility.talkback.appstore.PendingPluginUpdates
import com.google.android.accessibility.talkback.migration.AppIdMove
import com.google.android.accessibility.talkback.notifications.NotificationReader
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity
import com.google.android.accessibility.utils.preference.BasePreferencesActivity
import com.google.android.accessibility.talkback.utils.NotificationUtils
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.PreferenceSettingsUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.material.A11yAlertDialogWrapper
import com.google.android.accessibility.talkback.shizuku.ShizukuShell
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Checks for new stable releases, and optionally development builds, shows a notification when one
 * is available, and installs it.
 *
 * Automatic checks run when the service starts, and then about once a day while it runs, or once an
 * hour with development builds, which are tried as soon as they are pushed.
 *
 * Meridian installs Meridian next to itself. The accessibility settings for Meridian then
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
  internal const val PREF_LAST_NOTIFIED_SIGNATURE = "update_last_notified_signature"
  internal const val PREF_LAST_NOTIFIED_STABLE_BUILD = "update_last_notified_stable_build"
  private var pendingStableVersion = 0
  private var stableSignalTask: Runnable? = null

  internal data class AvailableUpdates(
    val appUpdate: UpdateInfo?,
    val storeUpdates: List<KeyboardStore.StoreUpdate>,
    val storeAccessDenied: Boolean = false,
    val betaChannel: Boolean = false,
    val denialReason: String? = null,
    val assetUpdates: List<AssetUpdates.Pack> = emptyList(),
    val voiceUpdates: List<VoiceModelUpdates.Selection> = emptyList(),
  ) {
    val componentCount: Int get() = assetUpdates.size + voiceUpdates.size

    val totalCount: Int
      get() = (if (appUpdate != null) 1 else 0) + storeUpdates.size + (if (componentCount > 0) 1 else 0)

    val isEmpty: Boolean
      get() = totalCount == 0

    fun signature(): String {
      val appPart = appUpdate?.let { update ->
        val hash = VpsDistribution.selectedHash(update.downloadUrl)
        if (hash == null) update.build.toString() else "${update.build}-$hash"
      } ?: "0"
      val storePart =
        storeUpdates
          .sortedBy { it.release.id }
          .joinToString(",") { "${it.release.id}:${it.release.revision}" }
      val assets = assetUpdates.sortedWith(compareBy({ it.category }, { it.file }))
        .joinToString(",") { "${it.category}/${it.file}:${it.sha256}" }
      val voices = voiceUpdates.sortedBy { it.id }.joinToString(",") { "${it.id}:${it.revision}" }
      return "app:$appPart|store:$storePart" +
        (if (assets.isNotEmpty()) "|assets:$assets" else "") +
        (if (voices.isNotEmpty()) "|voices:$voices" else "")
    }
  }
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
  // Only show the "Checking for updates" toast if the check takes longer than this,
  // avoiding Android Toast queue delays and throttling when the server answers quickly.
  private const val CHECKING_TOAST_DELAY_MS = 350L
  private var activeToast: Toast? = null
  private var pendingCheckingToast: Runnable? = null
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
  @Volatile private var currentStatusMessage: String? = null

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

  @JvmStatic
  val statusMessage: String?
    get() = currentStatusMessage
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
    val appContext = context.applicationContext
    parallelCheckExecutor.execute {
      runCatching { UpdateVerification.verify(appContext) }
        .onFailure { LogUtils.w(TAG, "Cannot verify installed APK: %s", it) }
    }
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
    stableSignalTask?.let(mainHandler::removeCallbacks)
    stableSignalTask = null
    pendingStableVersion = 0
    serviceContext = null
  }

  private const val PREF_VERIFIED_DEVELOPER = "meridian_verified_developer"
  private const val PREF_VERIFIED_DEVELOPER_USER = "meridian_verified_developer_user"

  @JvmStatic
  fun clearDeveloperAccess(context: Context) {
    lastCheckResult = null
    lastCheckResultAtMs = 0L
    SharedPreferencesUtils.getSharedPreferences(context)
      .edit()
      .remove(PREF_VERIFIED_DEVELOPER)
      .remove(PREF_VERIFIED_DEVELOPER_USER)
      .putBoolean(context.getString(R.string.pref_dev_builds_key), false)
      .apply()
  }

  internal fun installedVersionSummary(context: Context, versionName: String): String =
    context.getString(R.string.talkback_preferences_subtitle, versionName)

  /** Sets up the "Check for updates" preference in the updates settings screen. */
  @JvmStatic
  fun setUpPreferences(fragment: PreferenceFragmentCompat) {
    val preference =
      fragment.findPreference<Preference>(fragment.getString(R.string.pref_check_for_updates_key))
    if (preference != null) {
      preference.summary = installedVersionSummary(preference.context, BuildConfig.MERIDIAN_VERSION)
      val appContext = preference.context.applicationContext
      parallelCheckExecutor.execute {
        runCatching { UpdateVerification.verify(appContext) }
          .onFailure { LogUtils.w(TAG, "Cannot verify installed APK: %s", it) }
      }
      preference.setOnPreferenceClickListener {
        fragment.activity?.let { checkManually(it) }
        true
      }
    }
    val devPreference =
      fragment.findPreference<Preference>(fragment.getString(R.string.pref_dev_builds_key))
    val ctx = fragment.context?.applicationContext
    if (devPreference != null && ctx != null) {
      val cachedDev = isVerifiedDeveloper(ctx)
      devPreference.isVisible = cachedDev
      if (!cachedDev) {
        clearDeveloperAccess(ctx)
        if (devPreference is androidx.preference.TwoStatePreference) {
          devPreference.isChecked = false
        }
      }
      parallelCheckExecutor.execute {
        val isDev = refreshVerifiedDeveloper(ctx, force = false)
        mainHandler.post {
          if (fragment.isAdded) {
            if (!isDev && devPreference is androidx.preference.TwoStatePreference) {
              devPreference.isChecked = false
            }
            devPreference.isVisible = isDev
          }
        }
      }
    }
  }

  @JvmStatic
  fun isVerifiedDeveloper(context: Context): Boolean {
    val user =
      com.google.android.accessibility.talkback.licensing.AccountSession.currentUsername(context)
    if (user.isEmpty()) return false
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    return prefs.getBoolean(PREF_VERIFIED_DEVELOPER, false) &&
      user.equals(prefs.getString(PREF_VERIFIED_DEVELOPER_USER, ""), ignoreCase = true)
  }

  private fun isDevBuildsPrefRawEnabled(context: Context): Boolean =
    SharedPreferencesUtils.getBooleanPref(
      SharedPreferencesUtils.getSharedPreferences(context),
      context.resources,
      R.string.pref_dev_builds_key,
      R.bool.pref_dev_builds_default,
    )

  private val DEV_ROLE_CACHE_TTL_MS = TimeUnit.MINUTES.toMillis(10)
  @Volatile private var lastDevRoleVerifiedUser: String = ""
  @Volatile private var lastDevRoleVerifiedAtMs: Long = 0L

  private val parallelCheckExecutor =
    Executors.newCachedThreadPool { runnable ->
      Thread(runnable, "Updater-parallel").apply { isDaemon = true }
    }

  @JvmStatic
  fun refreshVerifiedDeveloper(context: Context, force: Boolean = true): Boolean {
    val user =
      com.google.android.accessibility.talkback.licensing.AccountSession.currentUsername(context)
    if (user.isEmpty()) {
      lastDevRoleVerifiedUser = ""
      lastDevRoleVerifiedAtMs = 0L
      clearDeveloperAccess(context)
      return false
    }
    val now = android.os.SystemClock.uptimeMillis()
    if (!force &&
      user.equals(lastDevRoleVerifiedUser, ignoreCase = true) &&
      now - lastDevRoleVerifiedAtMs < DEV_ROLE_CACHE_TTL_MS) {
      return isVerifiedDeveloper(context)
    }
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    return try {
      val me =
        com.google.android.accessibility.talkback.licensing.ResellerPanelActivity.fetchMyRole(context)
      val role = me?.optString("role", "") ?: ""
      val meUser = me?.optString("username", "") ?: ""
      val isDev =
        me != null &&
          "developer".equals(role, ignoreCase = true) &&
          (meUser.isEmpty() || user.equals(meUser, ignoreCase = true))
      if (isDev) {
        prefs.edit()
          .putBoolean(PREF_VERIFIED_DEVELOPER, true)
          .putString(PREF_VERIFIED_DEVELOPER_USER, user)
          .apply()
      } else {
        clearDeveloperAccess(context)
      }
      lastDevRoleVerifiedUser = user
      lastDevRoleVerifiedAtMs = android.os.SystemClock.uptimeMillis()
      isDev
    } catch (_: Throwable) {
      if (com.google.android.accessibility.talkback.licensing.AccountSession.currentUsername(context).isEmpty()) {
        clearDeveloperAccess(context)
        false
      } else {
        isVerifiedDeveloper(context)
      }
    }
  }

  private fun isAutomaticCheckEnabled(context: Context): Boolean =
    SharedPreferencesUtils.getBooleanPref(
      SharedPreferencesUtils.getSharedPreferences(context),
      context.resources,
      R.string.pref_auto_update_check_key,
      R.bool.pref_auto_update_check_default,
    )

  @JvmStatic
  fun isDevBuildsEnabled(context: Context): Boolean =
    isVerifiedDeveloper(context) && isDevBuildsPrefRawEnabled(context)

  private val RECENT_CHECK_CACHE_TTL_MS = TimeUnit.SECONDS.toMillis(15)
  private val checkStateLock = Any()
  private var inFlightBeta = false
  private var inFlightCheck: java.util.concurrent.Future<AvailableUpdates>? = null
  @Volatile private var lastCheckResult: AvailableUpdates? = null
  @Volatile private var lastCheckResultAtMs: Long = 0L

  private fun getOrRunCheckAll(context: Context, allowRecentCache: Boolean): AvailableUpdates {
    val now = android.os.SystemClock.elapsedRealtime()
    val beta = isDevBuildsEnabled(context)
    if (allowRecentCache && !beta) {
      val cached = lastCheckResult
      if (cached != null && !cached.betaChannel && now - lastCheckResultAtMs in 0..RECENT_CHECK_CACHE_TTL_MS) {
        LogUtils.i(TAG, "Reusing recent update check result (%dms old)", now - lastCheckResultAtMs)
        return cached
      }
    }
    val future: java.util.concurrent.Future<AvailableUpdates>
    val isOwner: Boolean
    synchronized(checkStateLock) {
      val existing = inFlightCheck
      if (existing != null && !existing.isDone && inFlightBeta == beta) {
        future = existing
        isOwner = false
      } else {
        val created =
          parallelCheckExecutor.submit<AvailableUpdates> {
            val result = checkAll(context)
            lastCheckResult = result
            lastCheckResultAtMs = android.os.SystemClock.elapsedRealtime()
            result
          }
        inFlightBeta = beta
        inFlightCheck = created
        future = created
        isOwner = true
      }
    }
    if (!isOwner) {
      LogUtils.i(TAG, "Joining in-flight update check")
    }
    return try {
      val result = future.get()
      if (result.betaChannel != isDevBuildsEnabled(context)) throw IOException("Kênh cập nhật đã thay đổi.")
      result
    } catch (e: java.util.concurrent.ExecutionException) {
      val cause = e.cause
      if (cause is Exception) throw cause else throw IOException("Update check failed", cause)
    } finally {
      if (isOwner) {
        synchronized(checkStateLock) {
          if (inFlightCheck === future) {
            inFlightCheck = null
          }
        }
      }
    }
  }

  private fun checkAll(context: Context): AvailableUpdates {
    val startedAt = android.os.SystemClock.elapsedRealtime()
    val needRoleCheck = isDevBuildsPrefRawEnabled(context) || isVerifiedDeveloper(context)
    val alreadyVerifiedDev = isVerifiedDeveloper(context)
    val roleFuture =
      if (needRoleCheck && alreadyVerifiedDev) {
        // Refresh cached developer role in parallel so it does not stall update checks.
        parallelCheckExecutor.submit {
          val roleStart = android.os.SystemClock.elapsedRealtime()
          refreshVerifiedDeveloper(context, force = false)
          LogUtils.i(TAG, "role refresh finished in %dms", android.os.SystemClock.elapsedRealtime() - roleStart)
        }
      } else {
        if (needRoleCheck) {
          val roleStart = android.os.SystemClock.elapsedRealtime()
          refreshVerifiedDeveloper(context, force = false)
          LogUtils.i(TAG, "role sync finished in %dms", android.os.SystemClock.elapsedRealtime() - roleStart)
        }
        null
      }
    val storeFuture = parallelCheckExecutor.submit<Pair<Result<List<KeyboardStore.StoreUpdate>>, Long>> {
      val s = android.os.SystemClock.elapsedRealtime()
      val r = runCatching { KeyboardStore.fetchAvailableUpdates(context) }
      r to (android.os.SystemClock.elapsedRealtime() - s)
    }
    val assetFuture = parallelCheckExecutor.submit<Result<List<AssetUpdates.Pack>>> {
      runCatching { AssetUpdates.fetch(context) }
    }
    val voiceFuture = parallelCheckExecutor.submit<Result<List<VoiceModelUpdates.Selection>>> {
      runCatching { VoiceModelUpdates.fetch(context) }
    }
    val appStart = android.os.SystemClock.elapsedRealtime()
    val betaChannel = isDevBuildsEnabled(context)
    val appResult = runCatching { UpdateChecker.check(context) }
    val appMs = android.os.SystemClock.elapsedRealtime() - appStart
    val (storeResult, storeMs) =
      try {
        storeFuture.get(10, TimeUnit.SECONDS)
      } catch (e: TimeoutException) {
        storeFuture.cancel(true)
        Result.failure<List<KeyboardStore.StoreUpdate>>(e) to 0L
      } catch (e: Exception) {
        Result.failure<List<KeyboardStore.StoreUpdate>>(e) to 0L
      }
    roleFuture?.let { /* let parallel role refresh complete without blocking UI result */ }
    val assetResult =
      try {
        assetFuture.get(10, TimeUnit.SECONDS)
      } catch (e: TimeoutException) {
        assetFuture.cancel(true)
        Result.failure(e)
      } catch (e: Exception) {
        Result.failure(e)
      }
    val assets = assetResult.getOrDefault(emptyList())
    val voiceResult =
      try {
        voiceFuture.get(10, TimeUnit.SECONDS)
      } catch (e: TimeoutException) {
        voiceFuture.cancel(true)
        Result.failure(e)
      } catch (e: Exception) {
        Result.failure(e)
      }
    val voices = voiceResult.getOrDefault(emptyList())
    val storeAccessDenied = storeResult.exceptionOrNull() is VpsDistribution.AccessDenied
    LogUtils.i(
      TAG,
      "checkAll done in %dms (app=%dms ok=%s, store=%dms ok=%s)",
      android.os.SystemClock.elapsedRealtime() - startedAt,
      appMs,
      appResult.isSuccess,
      storeMs,
      storeResult.isSuccess,
    )
    if (assets.isEmpty() && voices.isEmpty() && storeResult.getOrDefault(emptyList()).isEmpty() &&
      appResult.getOrNull() == null &&
      (appResult.isFailure || (storeResult.isFailure && !storeAccessDenied) || assetResult.isFailure || voiceResult.isFailure)) {
      throw (appResult.exceptionOrNull() ?: storeResult.exceptionOrNull() ?: assetResult.exceptionOrNull()
        ?: voiceResult.exceptionOrNull() ?: IOException("Update check failed"))
    }
    voiceResult.exceptionOrNull()?.let { LogUtils.w(TAG, "Voice update check failed: %s", it.javaClass.simpleName) }
    assetResult.exceptionOrNull()?.let { LogUtils.w(TAG, "Asset update check failed: %s", it.javaClass.simpleName) }
    appResult.exceptionOrNull()?.let { LogUtils.w(TAG, "Main app update check failed: %s", it) }
    storeResult.exceptionOrNull()?.let { LogUtils.w(TAG, "Store update check failed: %s", it) }
    return AvailableUpdates(
      appUpdate = appResult.getOrNull(),
      storeUpdates = storeResult.getOrDefault(emptyList()),
      storeAccessDenied = storeAccessDenied,
      denialReason = (storeResult.exceptionOrNull() as? VpsDistribution.AccessDenied)?.message,
      betaChannel = betaChannel,
      assetUpdates = assets,
      voiceUpdates = voices,
    )
  }

  private fun shouldCheckStableSignal(context: Context, version: Int): Boolean {
    if (!isAutomaticCheckEnabled(context) || isDevBuildsEnabled(context)) return false
    val installed = runCatching {
      context.packageManager.getPackageInfo(context.packageName, 0).versionCode
    }.getOrDefault(Int.MAX_VALUE)
    val build = UpdateChecker.signalBuild(version)
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    return build > 0 && version > installed &&
      !UpdateChecker.stableBuildAlreadyNotified(build, prefs.getInt(PREF_LAST_NOTIFIED_STABLE_BUILD, 0))
  }

  @JvmStatic
  fun onStableReleaseSignal(context: Context, version: Int) {
    val app = context.applicationContext
    mainHandler.post {
      if (serviceContext == null || !shouldCheckStableSignal(app, version)) return@post
      if (version <= pendingStableVersion && stableSignalTask != null) return@post
      pendingStableVersion = version
      stableSignalTask?.let(mainHandler::removeCallbacks)
      val task = Runnable {
        val expected = pendingStableVersion
        pendingStableVersion = 0
        stableSignalTask = null
        executor.execute {
          if (!shouldCheckStableSignal(app, expected)) return@execute
          val update = runCatching { UpdateChecker.checkStable(app) }.getOrNull() ?: return@execute
          if (update.build < UpdateChecker.signalBuild(expected) ||
            !isAutomaticCheckEnabled(app) || isDevBuildsEnabled(app)) return@execute
          val prefs = SharedPreferencesUtils.getSharedPreferences(app)
          if (UpdateChecker.stableBuildAlreadyNotified(update.build, prefs.getInt(PREF_LAST_NOTIFIED_STABLE_BUILD, 0))) return@execute
          if (UpdateChecker.stableSignatureAlreadyNotified(update, prefs.getString(PREF_LAST_NOTIFIED_SIGNATURE, null))) {
            prefs.edit().putInt(PREF_LAST_NOTIFIED_STABLE_BUILD, update.build).apply()
            return@execute
          }
          if (!NotificationManagerCompat.from(app).areNotificationsEnabled()) return@execute
          if (runCatching { showUnifiedNotification(app, AvailableUpdates(update, emptyList())) }.isSuccess) {
            prefs.edit().putInt(PREF_LAST_NOTIFIED_STABLE_BUILD, update.build).apply()
          }
        }
      }
      stableSignalTask = task
      mainHandler.postDelayed(task, (0L..5000L).random())
    }
  }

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
      val available =
        try {
          getOrRunCheckAll(context, allowRecentCache = false)
        } catch (e: Exception) {
          LogUtils.w(TAG, "Automatic update check failed: %s", e)
          return@execute
        }
      prefs.edit().putLong(PREF_LAST_CHECK_TIME, System.currentTimeMillis()).apply()
      if (available.isEmpty) {
        return@execute
      }
      val stableApp = if (available.betaChannel) null else available.appUpdate
      val stableAlreadyNotified = stableApp != null &&
        UpdateChecker.stableBuildAlreadyNotified(stableApp.build, prefs.getInt(PREF_LAST_NOTIFIED_STABLE_BUILD, 0))
      val toNotify = if (stableAlreadyNotified) available.copy(appUpdate = null) else available
      if (toNotify.isEmpty) return@execute
      val signature = available.signature()
      val lastSignature = prefs.getString(PREF_LAST_NOTIFIED_SIGNATURE, null)
      val appAlreadyNotifiedOnly =
        lastSignature == null &&
          available.storeUpdates.isEmpty() && available.componentCount == 0 &&
          available.appUpdate != null &&
          VpsDistribution.selectedHash(available.appUpdate.downloadUrl) == null &&
          available.appUpdate.build <= prefs.getInt(PREF_LAST_NOTIFIED_BUILD, 0)
      if (signature != lastSignature && !appAlreadyNotifiedOnly) {
        // A notification that Android won't show doesn't count, so the updates are still announced
        // once notifications are allowed.
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
          LogUtils.w(TAG, "%d updates available, but notifications are off", available.totalCount)
          return@execute
        }
        val editor = prefs.edit().putString(PREF_LAST_NOTIFIED_SIGNATURE, signature)
        available.appUpdate?.let { editor.putInt(PREF_LAST_NOTIFIED_BUILD, it.build) }
        stableApp?.let { editor.putInt(PREF_LAST_NOTIFIED_STABLE_BUILD, it.build) }
        showUnifiedNotification(context, toNotify)
        editor.apply()
      }
    }
  }

  /** Checks now for both Meridian and App Store updates, and offers to install them. */
  @JvmStatic
  @JvmOverloads
  fun checkManually(activity: Activity, allowRecentCache: Boolean = false) {
    val context = activity.applicationContext
    cancelPendingCheckingToast()
    val checkingToast = Runnable {
      pendingCheckingToast = null
      toast(context, R.string.update_checking)
    }
    pendingCheckingToast = checkingToast
    mainHandler.postDelayed(checkingToast, CHECKING_TOAST_DELAY_MS)
    parallelCheckExecutor.execute {
      val available =
        try {
          getOrRunCheckAll(context, allowRecentCache = allowRecentCache)
        } catch (e: Exception) {
          LogUtils.w(TAG, "Update check failed: %s", e)
          mainHandler.post {
            cancelPendingCheckingToast()
            toast(context, R.string.update_check_failed)
          }
          return@execute
        }
      SharedPreferencesUtils.getSharedPreferences(context)
        .edit()
        .putLong(PREF_LAST_CHECK_TIME, System.currentTimeMillis())
        .apply()
      mainHandler.post {
        cancelPendingCheckingToast()
        when {
          available.isEmpty && available.denialReason != null ->
            toastText(context, available.denialReason, Toast.LENGTH_LONG)
          available.isEmpty && available.storeAccessDenied ->
            toast(context, R.string.plugin_update_sign_in_required, Toast.LENGTH_LONG)
          available.isEmpty -> toast(context, R.string.update_up_to_date)
          activity.isFinishing || activity.isDestroyed -> showUnifiedNotification(context, available)
          available.totalCount == 1 && available.appUpdate != null -> {
            cancelActiveToast()
            showUpdateDialog(activity, available.appUpdate)
          }
          available.totalCount == 1 && available.storeUpdates.size == 1 -> {
            cancelActiveToast()
            showSingleStoreUpdateDialog(activity, available.storeUpdates[0])
          }
          else -> {
            cancelActiveToast()
            showMultiUpdateDialog(activity, available)
          }
        }
      }
    }
  }

  internal fun availableVersionSummary(context: Context, update: UpdateInfo): String? =
    update.versionName?.let { installedVersionSummary(context, it) }

  private fun notificationText(context: Context, update: UpdateInfo): String =
    if (update.move) {
      context.getString(R.string.update_move_notification_text)
    } else {
      availableVersionSummary(context, update)?.let { "Meridian, $it" }
        ?: context.getString(R.string.update_notification_title)
    }

  private fun describe(context: Context, update: UpdateInfo): String =
    notificationText(context, update)

  private fun addReleaseNotes(activity: Activity, container: LinearLayout, update: UpdateInfo) {
    val gap = (12 * activity.resources.displayMetrics.density).toInt()
    container.addView(TextView(activity).apply {
      text = "Nhật ký cập nhật"
      textSize = 18f
      androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
      setPadding(0, gap, 0, gap)
    })
    val changes = update.changes.ifEmpty { listOf("Chưa có nhật ký cập nhật.") }
    changes.forEach { change ->
      container.addView(TextView(activity).apply {
        text = change
        textSize = 16f
        setPadding(0, 0, 0, gap)
      })
    }
  }

  private fun showFixedActions(activity: Activity, dialog: A11yAlertDialogWrapper) {
    dialog.show()
    val density = activity.resources.displayMetrics.density
    listOf(android.content.DialogInterface.BUTTON_NEGATIVE, android.content.DialogInterface.BUTTON_POSITIVE).forEach { which ->
      dialog.getButton(which)?.apply {
        minHeight = (56 * density).toInt()
        minimumWidth = (112 * density).toInt()
        isAllCaps = false
      }
    }
  }

  private fun showUpdateDialog(activity: Activity, update: UpdateInfo) {
    val title = if (update.move) activity.getString(R.string.update_move_title)
      else update.versionName?.let { "Phiên bản $it" } ?: activity.getString(R.string.update_notification_title)
    val padding = (24 * activity.resources.displayMetrics.density).toInt()
    val container = LinearLayout(activity).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(padding, 0, padding, padding)
    }
    if (update.move) {
      container.addView(TextView(activity).apply { setText(R.string.update_move_dialog_message) })
    } else {
      addReleaseNotes(activity, container, update)
    }
    container.addView(SwitchCompat(activity).apply {
      setText(R.string.update_save_downloads)
      isChecked = UpdateDownloads.isEnabled(activity)
      setOnCheckedChangeListener { _, checked -> UpdateDownloads.setEnabled(activity, checked) }
    })
    val dialog = A11yAlertDialogWrapper.materialDialogBuilder(activity)
      .setTitle(title)
      .setView(ScrollView(activity).apply { addView(container) })
      .setPositiveButton("Cập nhật") { _, _ -> install(activity, update.downloadUrl) }
      .setNegativeButton("Hủy") { d, _ -> d.dismiss() }
      .setCancelable(true)
      .create()
    showFixedActions(activity, dialog)
  }

  private fun showSingleStoreUpdateDialog(activity: Activity, item: KeyboardStore.StoreUpdate) {
    val builder =
      A11yAlertDialogWrapper.materialDialogBuilder(activity)
        .setTitle(activity.getString(R.string.update_store_dialog_title, item.displayName))
        .setMessage(
          activity.getString(
            R.string.update_store_dialog_summary,
            item.release.versionName,
            item.installedRevision,
          ) + if (!item.release.isCompatible) "\n\n" + activity.getString(R.string.plugin_update_requires_host) else ""
        )
        .setPositiveButton(R.string.update_multi_dialog_update) { _, _ ->
          installBatch(activity, listOf(item), null)
        }
        .setNegativeButton(R.string.update_dialog_cancel) { dialog, _ -> dialog.dismiss() }
        .setCancelable(true)
    if (!item.release.isCompatible) {
      builder.setPositiveButton(R.string.update_dialog_close, null)
    }
    val changelog = item.release.changelog
    if (!changelog.isNullOrBlank()) {
      builder.setNeutralButton(R.string.update_dialog_changelog) { _, _ ->
        mainHandler.post {
          if (!activity.isFinishing && !activity.isDestroyed) {
            A11yAlertDialogWrapper.materialDialogBuilder(activity)
              .setTitle(R.string.update_changelog_title)
              .setMessage(changelog)
              .setPositiveButton(R.string.update_dialog_close, null)
              .setCancelable(true)
              .create()
              .show()
          }
        }
      }
    }
    builder.create().show()
  }

  private fun showMultiUpdateDialog(activity: Activity, available: AvailableUpdates) {
    val storeItems = available.storeUpdates
    val appUpdate = available.appUpdate
    val total = available.totalCount
    val assetIndex = storeItems.size + (if (appUpdate != null) 1 else 0)
    val checked =
      BooleanArray(total) { index ->
        if (index < storeItems.size) {
          appUpdate != null || storeItems[index].release.isCompatible
        } else {
          true
        }
      }
    val density = activity.resources.displayMetrics.density
    val padding = (20 * density).toInt()
    val minRowHeight = (48 * density).toInt()

    val container =
      LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(padding, (8 * density).toInt(), padding, (8 * density).toInt())
      }

    if (appUpdate != null && !appUpdate.move) addReleaseNotes(activity, container, appUpdate)

    // Store updates are listed first and installed before the main app update.
    storeItems.forEachIndexed { index, item ->
      val selectable = appUpdate != null || item.release.isCompatible
      val cb =
        CheckBox(activity).apply {
          text =
            activity.getString(
              R.string.update_item_store_app,
              item.displayName,
              item.release.versionName,
            ) + if (!item.release.isCompatible) " — " + activity.getString(R.string.plugin_update_requires_host) else ""
          isChecked = checked[index]
          isEnabled = selectable
          minHeight = minRowHeight
          setOnCheckedChangeListener { _, isChecked -> checked[index] = isChecked }
        }
      container.addView(
        cb,
        LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
      )
    }

    if (appUpdate != null) {
      val mainIndex = storeItems.size
      val mainCb =
        CheckBox(activity).apply {
          text = availableVersionSummary(activity, appUpdate)?.let { "Meridian, $it" } ?: "Meridian"
          isChecked = true
          minHeight = minRowHeight
          setOnCheckedChangeListener { _, isChecked -> checked[mainIndex] = isChecked }
        }
      container.addView(
        mainCb,
        LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.WRAP_CONTENT,
        ),
      )
      val saveDownload =
        SwitchCompat(activity).apply {
          setText(R.string.update_save_downloads)
          isChecked = UpdateDownloads.isEnabled(activity)
          setOnCheckedChangeListener { _, isChecked -> UpdateDownloads.setEnabled(activity, isChecked) }
        }
      container.addView(
        saveDownload,
        LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
          topMargin = (12 * density).toInt()
        },
      )
    }

    if (available.componentCount > 0) {
      container.addView(CheckBox(activity).apply {
        text = "Dữ liệu tính năng (${available.componentCount})"
        isChecked = true
        minHeight = minRowHeight
        setOnCheckedChangeListener { _, selected -> checked[assetIndex] = selected }
      }, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
      ))
    }
    if (storeItems.any { !it.release.isCompatible }) {
      container.addView(TextView(activity).apply {
        setText(R.string.plugin_update_select_host)
        setPadding(0, (12 * density).toInt(), 0, 0)
      })
    }
    val scroll = ScrollView(activity).apply { addView(container) }
    val dialog = A11yAlertDialogWrapper.materialDialogBuilder(activity)
      .setTitle(appUpdate?.versionName?.let { "Phiên bản $it" }
        ?: activity.getString(R.string.update_multi_dialog_title, total))
      .setView(scroll)
      .setPositiveButton(R.string.update_multi_dialog_update) { _, _ ->
        val selectedStore = storeItems.filterIndexed { i, _ -> checked[i] }
        val selectedApp = if (appUpdate != null && checked[storeItems.size]) appUpdate else null
        val selectedComponents = available.componentCount > 0 && checked[assetIndex]
        val selectedAssets = if (selectedComponents) available.assetUpdates else emptyList()
        val selectedVoices = if (selectedComponents) available.voiceUpdates else emptyList()
        if (selectedStore.isEmpty() && selectedApp == null && selectedAssets.isEmpty() && selectedVoices.isEmpty()) {
          toast(activity, R.string.update_multi_select_at_least_one)
          return@setPositiveButton
        }
        installBatch(activity, selectedStore, selectedApp, selectedAssets, selectedVoices)
      }
      .setNegativeButton(R.string.update_dialog_cancel) { dialog, _ -> dialog.dismiss() }
      .setCancelable(true)
      .create()
    showFixedActions(activity, dialog)
  }

  private fun showUnifiedNotification(context: Context, available: AvailableUpdates) {
    val openUpdatesIntent =
      Intent(context, TalkBackPreferencesActivity::class.java)
        .putExtra(BasePreferencesActivity.FRAGMENT_NAME, UpdatesFragment::class.java.name)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    val pendingIntent =
      PendingIntent.getActivity(
        context,
        NOTIFICATION_ID,
        openUpdatesIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val title = context.getString(R.string.update_notification_count_title, available.totalCount)
    val text =
      when {
        available.totalCount == 1 && available.appUpdate != null ->
          notificationText(context, available.appUpdate)
        available.totalCount == 1 && available.storeUpdates.size == 1 -> {
          val item = available.storeUpdates[0]
          context.getString(
            R.string.update_notification_single_store_text,
            item.displayName,
            item.release.versionName,
          )
        }
        else -> {
          val names = buildList {
            available.storeUpdates.forEach { add(it.displayName) }
            if (available.appUpdate != null) add("Meridian")
            if (available.componentCount > 0) add("Dữ liệu tính năng")
          }
          context.getString(R.string.update_notification_multi_text, names.joinToString(", "))
        }
      }
    val notification =
      NotificationUtils.createDefaultNotificationBuilder(context)
        .setTicker(title)
        .setContentTitle(title)
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setContentIntent(pendingIntent)
        .setAutoCancel(true)
        .build()
    context.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification)
  }

  /**
   * Sequentially downloads and installs all selected App Store updates first, then installs the
   * main Meridian app update last if selected.
   */
  internal fun installBatch(
    context: Context,
    storeUpdates: List<KeyboardStore.StoreUpdate>,
    appUpdate: UpdateInfo?,
    assetUpdates: List<AssetUpdates.Pack> = emptyList(),
    voiceUpdates: List<VoiceModelUpdates.Selection> = emptyList(),
  ) {
    val deferred = storeUpdates.filter { !it.release.isCompatible }
    if (deferred.isNotEmpty() && appUpdate == null) {
      toast(context, R.string.plugin_update_select_host, Toast.LENGTH_LONG)
      return
    }
    val immediate = storeUpdates.filter { it.release.isCompatible }
    if (storeUpdates.isEmpty() && assetUpdates.isEmpty() && voiceUpdates.isEmpty() && appUpdate != null) {
      install(context, appUpdate.downloadUrl)
      return
    }
    if (storeUpdates.isEmpty() && assetUpdates.isEmpty() && voiceUpdates.isEmpty()) return

    val appContext = context.applicationContext
    val saveDownload = UpdateDownloads.isEnabled(appContext)
    if (appUpdate != null && saveDownload && UpdateDownloads.needsStoragePermission(appContext)) {
      appContext.startActivity(
        Intent(appContext, UpdateStoragePermissionActivity::class.java)
          .putExtra(UpdateReceiver.EXTRA_DOWNLOAD_URL, appUpdate.downloadUrl)
          .putExtra(UpdateStoragePermissionActivity.EXTRA_STORE_UPDATES,
            PendingPluginUpdates.encode(storeUpdates.map { it.release }))
          .putExtra(UpdateStoragePermissionActivity.EXTRA_APP_BUILD, appUpdate.build)
          .putExtra(UpdateStoragePermissionActivity.EXTRA_ASSET_UPDATES, AssetUpdates.encode(assetUpdates))
          .putExtra(UpdateStoragePermissionActivity.EXTRA_VOICE_UPDATES, VoiceModelUpdates.encode(voiceUpdates))
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      )
      return
    }
    if (!downloading.compareAndSet(false, true)) {
      toast(appContext, R.string.update_already_downloading)
      return
    }
    currentDownloadPercent = -1
    currentStatusMessage = null
    toast(appContext, R.string.update_downloading)
    val totalSteps = immediate.size + assetUpdates.size + voiceUpdates.size + (if (appUpdate != null) 1 else 0)
    downloadExecutor.execute {
      var succeeded = 0
      var failed = 0
      try {
        immediate.forEachIndexed { idx, item ->
          val step = idx + 1
          val dlTitle =
            appContext.getString(R.string.update_batch_downloading, step, totalSteps, item.displayName)
          val instTitle =
            appContext.getString(R.string.update_batch_installing, step, totalSteps, item.displayName)
          currentStatusMessage = dlTitle
          showProgress(appContext, -1, dlTitle)
          try {
            KeyboardStore.installPluginBlocking(appContext, item.release) { stage, pct ->
              if (stage == KeyboardStore.Stage.INSTALLING) {
                currentStatusMessage = instTitle
                showProgress(appContext, 100, instTitle)
              } else {
                currentStatusMessage = dlTitle
                showProgress(appContext, pct ?: -1, dlTitle)
              }
            }
            succeeded++
          } catch (e: Exception) {
            failed++
            LogUtils.e(TAG, "Cannot update store plugin %s: %s", item.release.id, e)
          }
        }

        assetUpdates.forEachIndexed { index, pack ->
          val label = appContext.getString(R.string.update_batch_downloading,
            immediate.size + index + 1, totalSteps, "Dữ liệu tính năng")
          currentStatusMessage = label
          showProgress(appContext, -1, label)
          try {
            AssetUpdates.install(appContext, pack)
            succeeded++
          } catch (e: Exception) {
            failed++
            LogUtils.w(TAG, "Cannot update feature data: %s", e.javaClass.simpleName)
          }
        }

        voiceUpdates.forEachIndexed { index, voice ->
          val label = appContext.getString(R.string.update_batch_downloading,
            immediate.size + assetUpdates.size + index + 1, totalSteps, "Dữ liệu giọng nói")
          currentStatusMessage = label
          showProgress(appContext, -1, label)
          try {
            VoiceModelUpdates.install(appContext, voice)
            succeeded++
          } catch (e: Exception) {
            failed++
            LogUtils.w(TAG, "Cannot update voice model: %s", e.javaClass.simpleName)
          }
        }

        if (appUpdate != null) {
          if (failed != 0) {
            mainHandler.post {
              toastText(appContext, "Một số thành phần chưa cập nhật được. Hãy kiểm tra lại.", Toast.LENGTH_LONG)
            }
            return@execute
          }
          val throughShizuku = false
          if (!throughShizuku && !appContext.packageManager.canRequestPackageInstalls()) {
            mainHandler.post {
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
            }
            return@execute
          }
          val dlTitle =
            appContext.getString(R.string.update_batch_downloading, totalSteps, totalSteps, "Meridian")
          val instTitle =
            appContext.getString(R.string.update_batch_installing, totalSteps, totalSteps, "Meridian")
          currentStatusMessage = dlTitle
          val apk =
            try {
              download(appContext, appUpdate.downloadUrl, dlTitle)
            } finally {
              currentStatusMessage = instTitle
              installing.set(true)
              downloading.set(false)
              cancelProgress(appContext)
            }
          var keepApk = false
          try {
            keepApk = installApk(appContext, apk, saveDownload, appUpdate.downloadUrl) {
              PendingPluginUpdates.remember(appContext, deferred.map { it.release })
            }
            succeeded++
          } finally {
            if (!keepApk) {
              apk.delete()
            }
          }
        } else {
          mainHandler.post {
            when {
              failed == 0 ->
                toastText(
                  appContext,
                  appContext.getString(R.string.update_batch_done, succeeded),
                  Toast.LENGTH_SHORT,
                )
              succeeded == 0 -> toast(appContext, R.string.update_batch_all_failed, Toast.LENGTH_LONG)
              else ->
                toastText(
                  appContext,
                  appContext.getString(R.string.update_batch_done_partial, succeeded, totalSteps, failed),
                  Toast.LENGTH_LONG,
                )
            }
          }
        }
      } catch (e: ChangedUpdateException) {
        mainHandler.post {
          toastText(appContext, "Bản cập nhật đã thay đổi. Hãy kiểm tra lại.", Toast.LENGTH_LONG)
        }
      } catch (e: WrongPackageException) {
        LogUtils.e(TAG, "Refused the update: %s", e.message)
        mainHandler.post { toast(appContext, R.string.update_wrong_package, Toast.LENGTH_LONG) }
      } catch (e: Exception) {
        LogUtils.e(TAG, "Cannot install the update batch: %s", e)
        mainHandler.post { toast(appContext, R.string.update_install_failed) }
      } finally {
        currentStatusMessage = null
        currentDownloadPercent = -1
        downloading.set(false)
        cancelProgress(appContext)
        installing.set(false)
      }
    }
  }

  /**
   * Downloads the APK and opens the system install prompt. A build of this app updates it, and
   * Meridian installs as a new app. Anything else is refused.
   */
  @JvmStatic
  fun install(context: Context, downloadUrl: String) {
    if (!UpdateChecker.isDataAsset(downloadUrl)) return
    val appContext = context.applicationContext
    val saveDownload = UpdateDownloads.isEnabled(appContext)
    if (saveDownload && UpdateDownloads.needsStoragePermission(appContext)) {
      appContext.startActivity(Intent(appContext, UpdateStoragePermissionActivity::class.java)
        .putExtra(UpdateReceiver.EXTRA_DOWNLOAD_URL, downloadUrl).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      return
    }
    // With the Play-installer setting on and Shizuku, the shell installs the update, so Meridian
    // doesn't need permission to install apps itself.
    val throughShizuku = false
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
          keepApk = installApk(appContext, apk, saveDownload, downloadUrl)
        } finally {
          if (!keepApk) {
            apk.delete()
          }
        }
      } catch (e: ChangedUpdateException) {
        mainHandler.post {
          toastText(appContext, "Bản cập nhật đã thay đổi. Hãy kiểm tra lại.", Toast.LENGTH_LONG)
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
  private fun download(context: Context, url: String, titleOverride: String? = null): File {
    if (!UpdateChecker.isDataAsset(url)) throw java.io.IOException("Nguồn cập nhật không hợp lệ.")
    val directory = File(context.cacheDir, "update")
    directory.mkdirs()
    val isBeta = VpsDistribution.isBetaApkUrl(url)
    val version = VpsDistribution.selectedVersion(url) ?: throw IOException("Phiên bản cập nhật không hợp lệ.")
    val hash = VpsDistribution.selectedHash(url) ?: throw ChangedUpdateException()
    if (isBeta != isDevBuildsEnabled(context)) throw ChangedUpdateException()
    val file = File(directory, UpdateDownloads.apkName(isBeta, version, hash))
    val fast = if (FormFactorUtils.isAndroidWear()) FastNetwork.request(context) else null
    try {
      val manifest = if (isBeta) VpsDistribution.betaUpdate(context, fast?.network) else VpsDistribution.update(fast?.network)
      if (manifest.getInt("version") != version) throw ChangedUpdateException()
      val expected = VpsDistribution.artifact(manifest, if (isBeta) "meridian-beta.apk" else "meridian.apk")
      if (expected.sha256 != hash) throw ChangedUpdateException()
      val connection = if (isBeta) {
        VpsDistribution.authorizedFileConnection(context, VpsDistribution.fileUrl(expected.name), fast?.network)
      } else {
        VpsDistribution.connection(VpsDistribution.fileUrl(expected.name), fast?.network)
      }
      try {
        val code = com.google.android.accessibility.talkback.licensing.ProtectedHttpResponse.protectedResponseCode(connection)
        if (code != HttpURLConnection.HTTP_OK) {
          throw IOException("Download returned HTTP $code")
        }
        val total = expected.size
        if (connection.contentLengthLong != total) throw IOException("Kích thước bản cập nhật không khớp.")
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        connection.inputStream.use { input ->
          file.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            var done = 0L
            var shownPercent = -1
            while (true) {
              val count = input.read(buffer)
              if (count < 0) break
              if (done + count > total) throw IOException("Kích thước bản cập nhật không khớp.")
              digest.update(buffer, 0, count)
              output.write(buffer, 0, count)
              done += count
              val percent = if (total > 0) (done * 100 / total).toInt() else -1
              if (percent != shownPercent && (percent < 0 || percent % 5 == 0)) {
                shownPercent = percent
                showProgress(context, percent, titleOverride)
              }
            }
            if (done != total || digest.digest().joinToString("") { "%02x".format(it) } != expected.sha256) {
              throw IOException("Bản cập nhật không khớp chữ ký và mã kiểm tra.")
            }
          }
        }
      } finally {
        connection.disconnect()
      }
      val archive = readArchive(context, file) ?: throw IOException("APK không hợp lệ.")
      if (archive.versionCode != version) throw IOException("Phiên bản APK không khớp.")
      if (!isSignedByMeridian(archive)) throw WrongPackageException(String(byteArrayOf(126, 38, -66, -53, 46, -78, -56, 119, 120, -10, -90, -88, 66, 58, 64, 84, -114, -22, 1, -25, -79, -54, 82, 127, 118, -106, -41, 100, -8, -111, -68, 98).also { a -> for (i in a.indices) a[i] = (a[i].toInt() xor ((0x3D + i * 17) and 0xFF)).toByte() }, Charsets.UTF_8))
      directory.listFiles()?.filter { it != file && it.name.startsWith("meridian") && it.extension == "apk" }
        ?.forEach { it.delete() }
    } catch (e: Exception) {
      file.delete()
      throw e
    } finally {
      fast?.release()
    }
    return file
  }

  private fun showProgress(context: Context, percent: Int, titleOverride: String? = null) {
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
    val title = titleOverride ?: context.getString(R.string.update_downloading)
    val notification =
      NotificationUtils.createDefaultNotificationBuilder(context)
        .setContentTitle(title)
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

  private class ChangedUpdateException : IOException()

  private fun installApk(
    context: Context, apk: File, saveDownload: Boolean, selection: String, beforeInstall: () -> Unit = {},
  ): Boolean {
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
    if (VpsDistribution.isBetaApkUrl(selection) != isDevBuildsEnabled(context)) throw ChangedUpdateException()
    beforeInstall()
    if (UpdateDownloads.saveIfRequested(context, apk, saveDownload) != null) {
      mainHandler.post { toast(context, R.string.update_saved_downloads, Toast.LENGTH_LONG) }
    }
    // An update to this app, with the Play-installer setting on and Shizuku, is installed by the
    // shell so that it keeps recording Google Play as the installer. If that fails, fall back to
    // the normal install.
    if (kind == AppIdMove.InstallKind.UPDATE) {
      UpdateVerification.remember(context, requireNotNull(info).versionCode, requireNotNull(VpsDistribution.selectedHash(selection)))
      UpdateProcessManager.prepareForSelfUpdate(context)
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
        PackageManager.GET_SIGNATURES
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

  private fun isSignedByMeridian(info: PackageInfo?): Boolean {
    if (info == null) return false
    val signers =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.signingInfo?.apkContentsSigners
      else info.signatures
    return !signers.isNullOrEmpty() && signers.all { AppIdMove.sha256Of(it) == AppIdMove.NEW_CERT_SHA256 }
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

  private fun cancelPendingCheckingToast() {
    pendingCheckingToast?.let { mainHandler.removeCallbacks(it) }
    pendingCheckingToast = null
  }

  private fun cancelActiveToast() {
    activeToast?.cancel()
    activeToast = null
  }

  private fun toast(context: Context, @StringRes message: Int, duration: Int = Toast.LENGTH_SHORT) {
    toastText(context, context.getString(message), duration)
  }

  private fun toastText(
    context: Context,
    message: CharSequence,
    duration: Int = Toast.LENGTH_SHORT,
  ) {
    cancelActiveToast()
    NotificationReader.announceOwnToast(context, message)
    activeToast = Toast.makeText(context, message, duration).also { it.show() }
  }
}
