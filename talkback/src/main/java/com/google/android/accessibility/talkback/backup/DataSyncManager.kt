package com.google.android.accessibility.talkback.backup

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.clipboard.ClipboardHistory
import com.google.android.accessibility.talkback.clipboard.FavoriteTexts
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

object DataSyncManager {
  private const val TAG = "DataSyncManager"
  const val PREFS_NAME = "meridian_data_sync"
  const val KEY_MASTER_ENABLED = "sync_master_enabled"
  private const val KEY_ITEM_PREFIX = "sync_item_"
  private const val DEBOUNCE_MS = 45_000L
  private const val MIN_POLL_INTERVAL_MS = 20_000L
  const val TARGET_CLIPBOARD = "clipboard"
  const val TARGET_FAVORITES = "favorites"

  private val excludedItems = setOf(BackupItem.PLUGIN_PHONE, BackupItem.PLUGIN_SMS)

  private val mainHandler = Handler(Looper.getMainLooper())
  private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "meridian-sync-worker").apply { isDaemon = true }
  }
  private val pendingRunnables = ConcurrentHashMap<BackupItem, Runnable>()
  private val suppressPush = AtomicBoolean(false)
  private val started = AtomicBoolean(false)
  private val lastPollMs = AtomicLong(0L)

  @Volatile private var appContextRef: Context? = null
  @Volatile private var mainPrefsRef: SharedPreferences? = null

  private val clipboardListener = Runnable {
    appContextRef?.let { onSlotChanged(it, BackupItem.CLIPBOARD_HISTORY) }
  }

  private val favoritesListener = Runnable {
    appContextRef?.let { onSlotChanged(it, BackupItem.FAVORITE_TEXTS) }
  }

  private val prefChangeListener =
    SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
      val ctx = appContextRef ?: return@OnSharedPreferenceChangeListener
      if (key.isNullOrEmpty() || suppressPush.get()) return@OnSharedPreferenceChangeListener
      if (!isMasterEnabled(ctx)) return@OnSharedPreferenceChangeListener
      val matched = findSyncablePrefItem(ctx, key)
      if (matched != null) {
        onSlotChanged(ctx, matched)
      } else if (isItemEnabled(ctx, BackupItem.SETTINGS)) {
        onSlotChanged(ctx, BackupItem.SETTINGS)
      }
    }

  @JvmStatic
  fun syncableItems(context: Context): List<BackupItem> {
    val app = context.applicationContext ?: context
    return BackupItem.entries.filter { it !in excludedItems && it.isAvailable(app) }
  }

  @JvmStatic
  fun isSyncable(item: BackupItem): Boolean = item !in excludedItems

  @JvmStatic
  fun prefKeyFor(item: BackupItem): String = KEY_ITEM_PREFIX + CloudBackupClient.slotNameFor(item)

  private fun prefs(context: Context): SharedPreferences =
    (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  @JvmStatic
  fun isMasterEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_MASTER_ENABLED, false)

  @JvmStatic
  fun setMasterEnabled(context: Context, enabled: Boolean) {
    prefs(context).edit().putBoolean(KEY_MASTER_ENABLED, enabled).apply()
    if (!enabled) {
      cancelAllPending()
    } else {
      pollIncomingNow(context, force = true, onApplied = null)
    }
  }

  @JvmStatic
  fun isItemEnabled(context: Context, item: BackupItem): Boolean {
    if (!isSyncable(item)) return false
    val defaultOn = item == BackupItem.CLIPBOARD_HISTORY || item == BackupItem.FAVORITE_TEXTS
    return prefs(context).getBoolean(prefKeyFor(item), defaultOn)
  }

  @JvmStatic
  fun setItemEnabled(context: Context, item: BackupItem, enabled: Boolean) {
    if (!isSyncable(item)) return
    prefs(context).edit().putBoolean(prefKeyFor(item), enabled).apply()
    if (!enabled) {
      pendingRunnables.remove(item)?.let { mainHandler.removeCallbacks(it) }
    }
  }

  @JvmStatic
  fun start(context: Context) {
    val app = context.applicationContext ?: context
    appContextRef = app
    if (!started.compareAndSet(false, true)) return
    ClipboardHistory.addListener(clipboardListener)
    FavoriteTexts.addListener(favoritesListener)
    try {
      val mainPrefs = SharedPreferencesUtils.getSharedPreferences(app)
      mainPrefsRef = mainPrefs
      mainPrefs.registerOnSharedPreferenceChangeListener(prefChangeListener)
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Could not register preference listener for data sync: %s", e)
    }
    pollIncomingNow(app, force = false, onApplied = null)
  }

  @JvmStatic
  fun stop() {
    if (!started.compareAndSet(true, false)) return
    ClipboardHistory.removeListener(clipboardListener)
    FavoriteTexts.removeListener(favoritesListener)
    try {
      mainPrefsRef?.unregisterOnSharedPreferenceChangeListener(prefChangeListener)
    } catch (_: RuntimeException) {}
    mainPrefsRef = null
    cancelAllPending()
  }

  @JvmStatic
  fun onSlotChanged(context: Context, item: BackupItem) {
    if (suppressPush.get() || !isSyncable(item)) return
    val app = context.applicationContext ?: context
    if (!isMasterEnabled(app) || !isItemEnabled(app, item)) return
    val task = Runnable {
      pendingRunnables.remove(item)
      pushSlotNow(app, item)
    }
    pendingRunnables.put(item, task)?.let { mainHandler.removeCallbacks(it) }
    mainHandler.postDelayed(task, DEBOUNCE_MS)
  }

  @JvmStatic
  fun pollIncomingNow(context: Context, force: Boolean, onApplied: Runnable?) {
    val app = context.applicationContext ?: context
    val now = System.currentTimeMillis()
    val prev = lastPollMs.get()
    if (!force && now - prev < MIN_POLL_INTERVAL_MS) return
    lastPollMs.set(now)
    ioExecutor.execute {
      try {
        val relays = CloudBackupClient.pollSyncRelays(app)
        if (relays.isEmpty()) return@execute
        var maxId = 0L
        var anyApplied = false
        val masterOn = isMasterEnabled(app)
        suppressPush.set(true)
        try {
          for (relay in relays) {
            if (relay.id > maxId) maxId = relay.id
            when (relay.kind) {
              "text_clipboard" -> {
                val txt = relay.text
                if (!txt.isNullOrBlank()) {
                  ClipboardHistory.record(txt)
                  anyApplied = true
                }
              }
              "text_favorites" -> {
                val txt = relay.text
                if (!txt.isNullOrBlank()) {
                  FavoriteTexts.add(txt)
                  anyApplied = true
                }
              }
              "sync_slot" -> {
                val item = itemForSlot(relay.slot)
                val gz = relay.payloadBytes
                if (masterOn && item != null && isItemEnabled(app, item) && gz != null && gz.isNotEmpty()) {
                  val plain = CloudBackupClient.decompressGzip(gz, 24 * 1024 * 1024)
                  val json = plain.toString(Charsets.UTF_8)
                  if (SettingsBackup.importItem(app, json, item, merge = item.supportsMerge)) {
                    anyApplied = true
                  }
                }
              }
            }
          }
        } finally {
          suppressPush.set(false)
        }
        if (maxId > 0L) {
          runCatching { CloudBackupClient.ackSyncRelays(app, maxId) }
        }
        if (anyApplied && onApplied != null) {
          mainHandler.post(onApplied)
        }
      } catch (e: Throwable) {
        LogUtils.d(TAG, "Silent sync poll skipped: %s", e.message)
      }
    }
  }

  @JvmStatic
  fun sendTextToOtherDevice(
    uiContext: Context,
    text: String,
    target: String,
    announce: (String) -> Unit,
    showDialog: (AlertDialog) -> Unit,
  ) {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return
    val app = uiContext.applicationContext ?: uiContext
    ioExecutor.execute {
      try {
        val devices = CloudBackupClient.listDevices(app)
        val others = devices.filter { !it.isCurrent }
        mainHandler.post {
          when {
            others.isEmpty() -> {
              announce(uiContext.getString(R.string.sync_send_text_no_other_device))
            }
            others.size == 1 -> {
              val dest = others[0]
              val destName =
                dest.label.ifBlank { uiContext.getString(R.string.backup_online_device_unknown) }
              dispatchSendText(app, uiContext, dest.id, destName, target, text, announce)
            }
            else -> {
              val labels =
                others
                  .map {
                    it.label.ifBlank { uiContext.getString(R.string.backup_online_device_unknown) }
                  }
                  .toTypedArray()
              val dialog =
                AlertDialog.Builder(uiContext)
                  .setTitle(R.string.sync_send_text_choose_device_title)
                  .setItems(labels) { _, which ->
                    val dest = others[which]
                    val destName = labels[which]
                    dispatchSendText(app, uiContext, dest.id, destName, target, text, announce)
                  }
                  .setNegativeButton(android.R.string.cancel, null)
                  .create()
              showDialog(dialog)
            }
          }
        }
      } catch (e: Throwable) {
        val msg =
          e.message?.takeIf { it.isNotBlank() }
            ?: uiContext.getString(R.string.sync_send_text_failed)
        mainHandler.post { announce(msg) }
      }
    }
  }

  private fun dispatchSendText(
    app: Context,
    uiContext: Context,
    toDeviceId: String,
    deviceName: String,
    target: String,
    text: String,
    announce: (String) -> Unit,
  ) {
    ioExecutor.execute {
      try {
        val ok = CloudBackupClient.sendTextToDevice(app, toDeviceId, target, text)
        mainHandler.post {
          if (ok) {
            announce(uiContext.getString(R.string.sync_send_text_done, deviceName))
          } else {
            announce(uiContext.getString(R.string.sync_send_text_failed))
          }
        }
      } catch (e: Throwable) {
        val msg =
          e.message?.takeIf { it.isNotBlank() }
            ?: uiContext.getString(R.string.sync_send_text_failed)
        mainHandler.post { announce(msg) }
      }
    }
  }

  private fun pushSlotNow(app: Context, item: BackupItem) {
    if (!isMasterEnabled(app) || !isItemEnabled(app, item)) return
    ioExecutor.execute {
      try {
        val json = SettingsBackup.exportItem(app, item)
        val slot = CloudBackupClient.slotNameFor(item)
        CloudBackupClient.pushSyncSlot(app, slot, json)
      } catch (e: Throwable) {
        LogUtils.d(TAG, "Silent sync push skipped for %s: %s", item.name, e.message)
      }
    }
  }

  private fun cancelAllPending() {
    for ((_, r) in pendingRunnables) {
      mainHandler.removeCallbacks(r)
    }
    pendingRunnables.clear()
  }

  private fun itemForSlot(slot: String): BackupItem? =
    BackupItem.entries.firstOrNull { CloudBackupClient.slotNameFor(it) == slot && isSyncable(it) }

  private fun findSyncablePrefItem(context: Context, key: String): BackupItem? {
    for (item in BackupItem.entries) {
      if (!item.isPrefSubset || !isSyncable(item)) continue
      if (SettingsBackup.matchesPrefSubset(item, "default", key)) {
        return if (isItemEnabled(context, item)) item else null
      }
    }
    return null
  }
}
