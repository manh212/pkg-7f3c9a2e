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

package com.google.android.accessibility.talkback.actor.gemini

import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import androidx.core.content.edit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * Manages multiple API keys per [AiProvider] with persistence, backward-compatible migration from
 * single-key preferences, and runtime rotation (failover with cooldown or round-robin).
 *
 * All SharedPreferences keys contain "api_key" so [SettingsBackup] automatically excludes them
 * from exported backups.
 */
object AiApiKeyPool {
  const val DEFAULT_COOLDOWN_MS = 60_000L
  private const val BUILT_IN_ID = "__built_in__"

  data class ApiKeyEntry(
    val id: String,
    val key: String,
    val label: String = "",
    val enabled: Boolean = true,
  ) {
    fun maskedSuffix(): String =
      if (key.length <= 4) key else "…${key.takeLast(4)}"

    fun displayName(index: Int, defaultPrefix: String): String {
      val base = label.trim().ifEmpty { "$defaultPrefix ${index + 1}" }
      return "$base (${maskedSuffix()})"
    }
  }

  enum class RotationMode(val id: String) {
    /** Keeps using the active key until it hits quota (429) or auth error (401/403). */
    ON_ERROR("on_error"),
    /** Advances to the next healthy key on every new request. */
    ROUND_ROBIN("round_robin");

    companion object {
      fun of(id: String?): RotationMode = entries.firstOrNull { it.id == id } ?: ON_ERROR
    }
  }

  sealed class KeyHealth {
    object Ready : KeyHealth()
    data class Cooldown(val remainingMs: Long) : KeyHealth()
    object Invalid : KeyHealth()
    object Disabled : KeyHealth()
  }

  interface KeyRotationListener {
    fun onKeySuccess(apiKey: String)
    fun onKeyFailure(apiKey: String, failure: GeminiFailure)
  }

  private data class RuntimeState(
    val cooldownUntilMs: Long = 0L,
    val invalid: Boolean = false,
  )

  private val runtimeStates = ConcurrentHashMap<String, RuntimeState>()
  private val lock = Any()

  @VisibleForTesting
  @Volatile
  var nowMs: () -> Long = { System.currentTimeMillis() }

  private fun runtimeKey(provider: AiProvider, id: String): String = "${provider.id}:$id"

  fun keysPref(provider: AiProvider): String = "pref_ai_${provider.id}_api_keys"

  fun activeIdPref(provider: AiProvider): String = "pref_ai_${provider.id}_active_api_key_id"

  fun rotationModePref(provider: AiProvider): String = "pref_ai_${provider.id}_api_key_rotation"

  private fun legacyKeyPref(provider: AiProvider): String =
    if (provider == AiProvider.GEMINI) GeminiApiKey.PREF_KEY else provider.keyPref

  @JvmStatic
  fun list(prefs: SharedPreferences, provider: AiProvider): List<ApiKeyEntry> {
    if (provider == AiProvider.NONE) return emptyList()
    synchronized(lock) {
      migrateIfNeededLocked(prefs, provider)
      return parseEntries(prefs.getString(keysPref(provider), null))
    }
  }

  @JvmStatic
  fun rotationMode(prefs: SharedPreferences, provider: AiProvider): RotationMode =
    RotationMode.of(prefs.getString(rotationModePref(provider), null))

  @JvmStatic
  fun setRotationMode(prefs: SharedPreferences, provider: AiProvider, mode: RotationMode) {
    prefs.edit { putString(rotationModePref(provider), mode.id) }
  }

  @JvmStatic
  fun activeId(prefs: SharedPreferences, provider: AiProvider): String? {
    val entries = list(prefs, provider)
    if (entries.isEmpty()) return null
    val saved = prefs.getString(activeIdPref(provider), null)
    return entries.firstOrNull { it.id == saved && it.enabled }?.id
      ?: entries.firstOrNull { it.enabled }?.id
      ?: entries.first().id
  }

  @JvmStatic
  fun setActiveId(prefs: SharedPreferences, provider: AiProvider, id: String) {
    synchronized(lock) {
      val entries = list(prefs, provider)
      val target = entries.firstOrNull { it.id == id } ?: return
      runtimeStates.remove(runtimeKey(provider, id))
      saveLocked(prefs, provider, entries, target.id)
    }
  }

  /**
   * Adds a new key. Returns the created [ApiKeyEntry], or null if [rawKey] is blank or already
   * exists for [provider].
   */
  @JvmStatic
  @JvmOverloads
  fun add(
    prefs: SharedPreferences,
    provider: AiProvider,
    rawKey: String,
    label: String = "",
  ): ApiKeyEntry? {
    if (provider == AiProvider.NONE) return null
    val cleaned = GeminiApiKey.clean(rawKey)
    if (cleaned.isEmpty()) return null
    synchronized(lock) {
      val entries = list(prefs, provider).toMutableList()
      if (entries.any { it.key == cleaned }) return null
      val entry = ApiKeyEntry(
        id = UUID.randomUUID().toString().substring(0, 8),
        key = cleaned,
        label = label.trim(),
        enabled = true,
      )
      entries.add(entry)
      val nextActive = prefs.getString(activeIdPref(provider), null)
        ?.takeIf { id -> entries.any { it.id == id && it.enabled } }
        ?: entry.id
      saveLocked(prefs, provider, entries, nextActive)
      return entry
    }
  }

  /**
   * Updates an existing key entry. Returns false if the key is blank, not found, or duplicates
   * another key in the same provider.
   */
  @JvmStatic
  fun update(
    prefs: SharedPreferences,
    provider: AiProvider,
    id: String,
    rawKey: String,
    label: String,
    enabled: Boolean,
  ): Boolean {
    if (provider == AiProvider.NONE) return false
    val cleaned = GeminiApiKey.clean(rawKey)
    if (cleaned.isEmpty()) return false
    synchronized(lock) {
      val entries = list(prefs, provider).toMutableList()
      val index = entries.indexOfFirst { it.id == id }
      if (index < 0) return false
      if (entries.any { it.id != id && it.key == cleaned }) return false
      entries[index] = ApiKeyEntry(id = id, key = cleaned, label = label.trim(), enabled = enabled)
      runtimeStates.remove(runtimeKey(provider, id))
      val currentActive = prefs.getString(activeIdPref(provider), null)
      val nextActive =
        if (currentActive == id && !enabled) {
          entries.firstOrNull { it.enabled }?.id
        } else {
          currentActive?.takeIf { aid -> entries.any { it.id == aid && it.enabled } }
            ?: entries.firstOrNull { it.enabled }?.id
        }
      saveLocked(prefs, provider, entries, nextActive)
      return true
    }
  }

  @JvmStatic
  fun delete(prefs: SharedPreferences, provider: AiProvider, id: String): Boolean {
    if (provider == AiProvider.NONE) return false
    synchronized(lock) {
      val entries = list(prefs, provider).toMutableList()
      val removed = entries.removeAll { it.id == id }
      if (!removed) return false
      runtimeStates.remove(runtimeKey(provider, id))
      val currentActive = prefs.getString(activeIdPref(provider), null)
      val nextActive =
        currentActive?.takeIf { aid -> entries.any { it.id == aid && it.enabled } }
          ?: entries.firstOrNull { it.enabled }?.id
      saveLocked(prefs, provider, entries, nextActive)
      return true
    }
  }

  /**
   * Backward-compatible setter used by legacy single-key callers/tests (`GeminiApiKey.setUserKey`,
   * `AiProvider.setApiKey`).
   */
  @JvmStatic
  fun setSingleKey(prefs: SharedPreferences, provider: AiProvider, rawKey: String) {
    if (provider == AiProvider.NONE) return
    val cleaned = GeminiApiKey.clean(rawKey)
    synchronized(lock) {
      if (cleaned.isEmpty()) {
        val entries = list(prefs, provider)
        entries.forEach { runtimeStates.remove(runtimeKey(provider, it.id)) }
        saveLocked(prefs, provider, emptyList(), null)
        return
      }
      val entries = list(prefs, provider).toMutableList()
      val existing = entries.firstOrNull { it.key == cleaned }
      if (existing != null) {
        val idx = entries.indexOf(existing)
        entries[idx] = existing.copy(enabled = true)
        runtimeStates.remove(runtimeKey(provider, existing.id))
        saveLocked(prefs, provider, entries, existing.id)
      } else {
        val entry = ApiKeyEntry(
          id = UUID.randomUUID().toString().substring(0, 8),
          key = cleaned,
          label = "",
          enabled = true,
        )
        if (entries.size <= 1) {
          entries.forEach { runtimeStates.remove(runtimeKey(provider, it.id)) }
          entries.clear()
        }
        entries.add(0, entry)
        saveLocked(prefs, provider, entries, entry.id)
      }
    }
  }

  @JvmStatic
  fun healthOf(provider: AiProvider, entry: ApiKeyEntry): KeyHealth {
    if (!entry.enabled) return KeyHealth.Disabled
    val state = runtimeStates[runtimeKey(provider, entry.id)] ?: return KeyHealth.Ready
    if (state.invalid) return KeyHealth.Invalid
    val remaining = state.cooldownUntilMs - nowMs()
    return if (remaining > 0L) KeyHealth.Cooldown(remaining) else KeyHealth.Ready
  }

  /**
   * Returns ordered candidate keys to try for a request.
   * Healthy keys come first (starting at the active key, or advancing by 1 in [RotationMode.ROUND_ROBIN]),
   * followed by keys in cooldown (ordered by earliest expiry). Keys marked invalid are skipped
   * unless no other enabled key exists.
   */
  @JvmStatic
  @JvmOverloads
  fun candidateKeys(
    prefs: SharedPreferences,
    provider: AiProvider,
    builtInGeminiKey: String = "",
    advanceRoundRobin: Boolean = true,
  ): List<String> {
    if (provider == AiProvider.NONE) return emptyList()
    synchronized(lock) {
      val allEntries = list(prefs, provider)
      val enabledEntries = allEntries.filter { it.enabled }
      if (enabledEntries.isEmpty()) {
        if (provider == AiProvider.GEMINI) {
          val builtIn = GeminiApiKey.clean(builtInGeminiKey)
          if (builtIn.isNotEmpty()) return listOf(builtIn)
        }
        return emptyList()
      }
      val savedActive = prefs.getString(activeIdPref(provider), null)
      var startIndex = enabledEntries.indexOfFirst { it.id == savedActive }.coerceAtLeast(0)
      if (advanceRoundRobin && rotationMode(prefs, provider) == RotationMode.ROUND_ROBIN && enabledEntries.size > 1) {
        startIndex = (startIndex + 1) % enabledEntries.size
        prefs.edit { putString(activeIdPref(provider), enabledEntries[startIndex].id) }
      }
      val rotated =
        (0 until enabledEntries.size).map { offset ->
          enabledEntries[(startIndex + offset) % enabledEntries.size]
        }
      val ready = mutableListOf<ApiKeyEntry>()
      val cooldown = mutableListOf<Pair<ApiKeyEntry, Long>>()
      val invalid = mutableListOf<ApiKeyEntry>()
      for (entry in rotated) {
        when (val health = healthOf(provider, entry)) {
          KeyHealth.Ready -> ready.add(entry)
          is KeyHealth.Cooldown -> cooldown.add(entry to health.remainingMs)
          KeyHealth.Invalid -> invalid.add(entry)
          KeyHealth.Disabled -> {}
        }
      }
      val ordered = buildList {
        addAll(ready)
        addAll(cooldown.sortedBy { it.second }.map { it.first })
        if (ready.isEmpty() && cooldown.isEmpty()) {
          addAll(invalid)
        }
      }
      return ordered.map { it.key }
    }
  }

  @JvmStatic
  fun healthOfCandidate(prefs: SharedPreferences, provider: AiProvider, apiKey: String): KeyHealth =
    synchronized(lock) {
      val entries = list(prefs, provider)
      val matched = entries.firstOrNull { it.key == apiKey }
        ?: if (provider == AiProvider.GEMINI && entries.none { it.enabled } && apiKey.isNotBlank()) {
          ApiKeyEntry(BUILT_IN_ID, apiKey)
        } else return@synchronized KeyHealth.Disabled
      healthOf(provider, matched)
    }

  /** Returns the single best key currently available without advancing round-robin cursor. */
  @JvmStatic
  @JvmOverloads
  fun currentKey(
    prefs: SharedPreferences,
    provider: AiProvider,
    builtInGeminiKey: String = "",
  ): String = candidateKeys(prefs, provider, builtInGeminiKey, advanceRoundRobin = false).firstOrNull().orEmpty()

  @JvmStatic
  fun reportSuccess(prefs: SharedPreferences, provider: AiProvider, apiKey: String) {
    if (provider == AiProvider.NONE || apiKey.isEmpty()) return
    synchronized(lock) {
      val entries = list(prefs, provider)
      val matched = entries.firstOrNull { it.key == apiKey }
      if (matched == null) {
        if (provider == AiProvider.GEMINI && entries.none { it.enabled }) {
          runtimeStates.remove(runtimeKey(provider, BUILT_IN_ID))
        }
        return
      }
      runtimeStates.remove(runtimeKey(provider, matched.id))
      if (rotationMode(prefs, provider) == RotationMode.ON_ERROR) {
        saveLocked(prefs, provider, entries, matched.id)
      }
    }
  }

  @JvmStatic
  @JvmOverloads
  fun reportFailure(
    prefs: SharedPreferences,
    provider: AiProvider,
    apiKey: String,
    kind: GeminiFailure.Kind,
    retryAfterMs: Long? = null,
  ) {
    if (provider == AiProvider.NONE || apiKey.isEmpty()) return
    if (kind != GeminiFailure.Kind.QUOTA && kind != GeminiFailure.Kind.API_KEY) return
    synchronized(lock) {
      val entries = list(prefs, provider)
      val matched = entries.firstOrNull { it.key == apiKey }
        ?: if (provider == AiProvider.GEMINI && entries.none { it.enabled }) {
          ApiKeyEntry(BUILT_IN_ID, apiKey)
        } else return
      val rKey = runtimeKey(provider, matched.id)
      if (kind == GeminiFailure.Kind.QUOTA) {
        val delay = (retryAfterMs ?: DEFAULT_COOLDOWN_MS).coerceAtLeast(1_000L)
        runtimeStates[rKey] = RuntimeState(cooldownUntilMs = nowMs() + delay, invalid = false)
      } else {
        runtimeStates[rKey] = RuntimeState(cooldownUntilMs = 0L, invalid = true)
      }
      // Advance active key to the next healthy enabled key if available.
      val enabled = entries.filter { it.enabled }
      if (enabled.size > 1) {
        val currentIdx = enabled.indexOfFirst { it.id == matched.id }.coerceAtLeast(0)
        val next =
          (1 until enabled.size)
            .map { enabled[(currentIdx + it) % enabled.size] }
            .firstOrNull { healthOf(provider, it) == KeyHealth.Ready }
        if (next != null) {
          saveLocked(prefs, provider, entries, next.id)
        }
      }
    }
  }

  @JvmStatic
  fun listener(prefs: SharedPreferences, provider: AiProvider): KeyRotationListener =
    object : KeyRotationListener {
      override fun onKeySuccess(apiKey: String) {
        reportSuccess(prefs, provider, apiKey)
      }

      override fun onKeyFailure(apiKey: String, failure: GeminiFailure) {
        reportFailure(prefs, provider, apiKey, failure.kind)
      }
    }

  @JvmStatic
  @VisibleForTesting
  fun clearRuntimeState() {
    runtimeStates.clear()
  }

  private fun migrateIfNeededLocked(prefs: SharedPreferences, provider: AiProvider) {
    val poolPref = keysPref(provider)
    if (prefs.contains(poolPref)) return
    val legacy = GeminiApiKey.clean(prefs.getString(legacyKeyPref(provider), null))
    if (legacy.isEmpty()) return
    val entry = ApiKeyEntry(
      id = UUID.randomUUID().toString().substring(0, 8),
      key = legacy,
      label = "",
      enabled = true,
    )
    saveLocked(prefs, provider, listOf(entry), entry.id)
  }

  private fun saveLocked(
    prefs: SharedPreferences,
    provider: AiProvider,
    entries: List<ApiKeyEntry>,
    activeId: String?,
  ) {
    val array = JSONArray()
    for (entry in entries) {
      array.put(
        JSONObject()
          .put("id", entry.id)
          .put("key", entry.key)
          .put("label", entry.label)
          .put("enabled", entry.enabled)
      )
    }
    val activeEntry = entries.firstOrNull { it.id == activeId && it.enabled }
      ?: entries.firstOrNull { it.enabled }
    val legacyPref = legacyKeyPref(provider)
    prefs.edit {
      putString(keysPref(provider), array.toString())
      if (activeEntry != null) {
        putString(activeIdPref(provider), activeEntry.id)
        putString(legacyPref, activeEntry.key)
      } else {
        remove(activeIdPref(provider))
        remove(legacyPref)
      }
    }
  }

  private fun parseEntries(raw: String?): List<ApiKeyEntry> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
      val arr = JSONArray(raw)
      buildList {
        for (i in 0 until arr.length()) {
          val obj = arr.optJSONObject(i) ?: continue
          val key = GeminiApiKey.clean(obj.optString("key"))
          if (key.isEmpty()) continue
          val id = obj.optString("id").ifBlank { UUID.randomUUID().toString().substring(0, 8) }
          val label = obj.optString("label").trim()
          val enabled = obj.optBoolean("enabled", true)
          add(ApiKeyEntry(id = id, key = key, label = label, enabled = enabled))
        }
      }
    }.getOrDefault(emptyList())
  }
}
