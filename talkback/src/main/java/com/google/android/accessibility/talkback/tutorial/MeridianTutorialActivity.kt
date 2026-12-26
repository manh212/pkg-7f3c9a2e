package com.google.android.accessibility.talkback.tutorial

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import com.google.android.accessibility.talkback.appstore.KeyboardStoreFragment
import com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED
import com.google.android.accessibility.utils.output.SpeechController
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping
import com.google.android.accessibility.utils.SharedPreferencesUtils

class MeridianTutorialActivity : AppCompatActivity() {
  private val handler = Handler(Looper.getMainLooper())
  private lateinit var mapping: GestureShortcutMapping
  private lateinit var panel: FrameLayout
  private lateinit var page: ScrollView
  private lateinit var body: LinearLayout
  private lateinit var bar: LinearLayout
  private lateinit var header: TextView
  private val prefs by lazy { SharedPreferencesUtils.getSharedPreferences(this) }
  private var fromHelp = false
  private var selected: String? = null
  private var basic: BasicPractice? = null
  private var topic: TopicPractice? = null
  private var revision = 0
  private var resumed = false
  private var graduated = false
  private var focusChanged = false
  private var pendingFocus: View? = null
  private var currentFocusTarget: View? = null
  private val listener = object : TutorialHooks.Listener {
    override fun onGesture(gestureId: Int, action: String): Boolean {
      if (!hasWindowFocus() || panel.visibility == View.VISIBLE) return false
      return basic?.gesture(gestureId, action) ?: topic?.gesture(gestureId, action) ?: false
    }
    override fun onKeys(keys: String?, command: String) = onGesture(-1, command)
    override fun onSystemKeys(keyCode: Int) = false
    override fun onBrowseMode(enabled: Boolean) {}
    override fun onContinuousReading(active: Boolean) {
      basic?.reading(active)
    }
    override fun takesAllGestures() = hasWindowFocus() && basic?.usingSample == true
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    mapping = GestureShortcutMapping(this)
    TutorialVoice.warmUp(this)
    val root = column()
    page = ScrollView(this).apply {
      importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
      isFocusable = false
    }
    body = column().apply { setPadding(dp(16), dp(12), dp(16), dp(12)) }
    page.addView(body)
    root.addView(page, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    bar = LinearLayout(this)
    root.addView(bar)
    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
      val area = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
        WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
      view.setPadding(area.left, area.top, area.right, area.bottom)
      WindowInsetsCompat.CONSUMED
    }
    panel = FrameLayout(this).apply { id = android.R.id.custom }
    root.addView(panel, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    setContentView(root)
    supportFragmentManager.addOnBackStackChangedListener { updatePanel() }
    updatePanel()
    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
      override fun handleOnBackPressed() {
        if (supportFragmentManager.backStackEntryCount > 0) {
          supportFragmentManager.popBackStack()
          return
        }
        if (basic?.back() != true) close()
      }
    })
    if (savedInstanceState == null) route(intent) else {
      fromHelp = savedInstanceState.getBoolean("help")
      val id = savedInstanceState.getString("screen")
      if (id == null) directory(savedInstanceState.getString("anchor")) else open(id)
    }
  }

  internal fun showStore() {
    if (supportFragmentManager.isStateSaved) return
    supportFragmentManager.beginTransaction()
      .replace(panel.id, KeyboardStoreFragment())
      .addToBackStack("store").commit()
  }

  private fun updatePanel() {
    val show = supportFragmentManager.backStackEntryCount > 0
    panel.visibility = if (show) View.VISIBLE else View.GONE
    page.visibility = if (show) View.GONE else View.VISIBLE
    bar.visibility = page.visibility
  }

  internal fun speakSample(text: String) {
    val service = TalkBackService.getInstance()
    if (service == null) {
      header.announceForAccessibility(text)
      return
    }
    service.speechController.speak(text, EVENT_ID_UNTRACKED,
      SpeechController.SpeakOptions.create().setQueueMode(SpeechController.QUEUE_MODE_QUEUE))
  }

  override fun onSaveInstanceState(outState: Bundle) {
    outState.putBoolean("help", fromHelp)
    outState.putString("screen", selected)
    outState.putString("anchor", currentFocusTarget?.tag as? String)
    super.onSaveInstanceState(outState)
  }

  private fun route(request: Intent) {
    val id = request.getStringExtra(EXTRA_CHAPTER_ID)
    fromHelp = request.getBooleanExtra(EXTRA_OPEN_MAP, false) || id != null
    when {
      id != null -> open(id)
      fromHelp -> directory(null)
      else -> open(BASIC)
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    route(intent)
  }

  override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode == 382) topic?.permissionResult()
  }

  override fun onResume() {
    super.onResume()
    resumed = true
    activeInstance = true
    TutorialHooks.listener = listener
    topic?.resume()
    basic?.resume()
    restoreFocus()
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) {
      topic?.windowReturned()
      restoreFocus()
    }
  }

  override fun onPause() {
    resumed = false
    if (TutorialHooks.listener === listener) {
      TutorialHooks.listener = null
      activeInstance = false
    }
    basic?.pause()
    topic?.pause()
    if (!graduated) TutorialVoice.stop(this)
    super.onPause()
  }

  override fun onDestroy() {
    handler.removeCallbacksAndMessages(null)
    mapping.onUnbind()
    topic?.dispose()
    if (isFinishing && !fromHelp) TalkBackService.getInstance()?.onTutorialClosed()
    super.onDestroy()
  }

  private fun leaveScreen() {
    basic?.pause()
    basic = null
    topic?.dispose()
    topic = null
    TutorialVoice.stop(this)
    handler.removeCallbacksAndMessages(null)
  }

  private fun directory(anchor: String?) {
    leaveScreen()
    selected = null
    screen("Hướng dẫn Meridian")
    fun entry(id: String, name: String) {
      val item = button(name) { open(id) }
      item.tag = id
      if (id == (anchor ?: BASIC)) focus(item)
    }
    entry(BASIC, "Hướng dẫn cơ bản")
    Topic.values().forEach { entry(it.id, it.title) }
  }

  private fun open(id: String) {
    leaveScreen()
    val target = Topic.values().firstOrNull { it.id == id }
    selected = target?.id ?: BASIC
    if (target == null) {
      basic = BasicPractice(this, mapping, LessonProgress(prefs.getString(PROGRESS, null)))
      basic?.render()
    } else {
      topic = TopicPractice(this, target, mapping)
      topic?.render()
      if (resumed) topic?.resume()
    }
  }

  internal fun save(progress: LessonProgress) {
    prefs.edit().putString(PROGRESS, progress.checkpoint).apply()
  }

  internal fun close(graduated: Boolean = false) {
    this.graduated = graduated && !fromHelp
    val anchor = selected
    leaveScreen()
    if (anchor == BASIC) prefs.edit().putBoolean(TalkBackService.PREF_HAS_TRAINING_FINISHED, true).apply()
    if (fromHelp && anchor != null) directory(anchor) else finish()
    if (graduated) TutorialVoice.speak(this, "Bạn đã học xong sáu bài cơ bản.", interrupt = false)
  }

  internal fun screen(title: String) {
    TutorialVoice.stop(this)
    revision++
    focusChanged = false
    pendingFocus = null
    currentFocusTarget = null
    body.removeAllViews()
    bar.removeAllViews()
    page.scrollTo(0, 0)
    header = label(title).apply {
      textSize = 20f
      ViewCompat.setAccessibilityHeading(this, true)
    }
  }

  internal fun instruction(text: String, speak: Boolean = true) {
    header.text = text
    if (speak) TutorialVoice.speakAfterFocus(this, text, 300)
  }

  internal fun later(delay: Long = 0, block: () -> Unit) {
    val token = revision
    handler.postDelayed({
      if (token == revision && !isFinishing && !isDestroyed) block()
    }, delay)
  }

  internal fun focus(view: View) {
    pendingFocus = view
    restoreFocus()
  }

  private fun restoreFocus() {
    if (!resumed || !hasWindowFocus()) return
    val target = pendingFocus ?: return
    later {
      if (pendingFocus !== target || !resumed || !hasWindowFocus()) return@later
      pendingFocus = null
      if (!focusChanged && target.isAttachedToWindow) {
        target.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
      }
    }
  }

  internal fun watch(view: View, onFocus: () -> Unit = {}) {
    view.accessibilityDelegate = object : View.AccessibilityDelegate() {
      override fun sendAccessibilityEvent(host: View, eventType: Int) {
        super.sendAccessibilityEvent(host, eventType)
        if (eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
          currentFocusTarget = host
          if (host !== header) focusChanged = true
          onFocus()
        }
        if (eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED &&
          currentFocusTarget === host) currentFocusTarget = null
      }
    }
  }

  internal fun focused(view: View) = currentFocusTarget === view
  internal fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()
  private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
  internal fun add(view: View) = body.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

  internal fun label(value: String) = TextView(this).also {
    it.text = value
    it.textSize = 17f
    it.setPadding(0, dp(10), 0, dp(10))
    watch(it)
    add(it)
  }

  private fun action(name: String, run: () -> Unit) = Button(this).apply {
    text = name
    isAllCaps = false
    minHeight = dp(48)
    setOnClickListener { run() }
    watch(this)
  }

  internal fun button(name: String, run: () -> Unit) = action(name, run).also { add(it) }

  internal fun navigation(progress: LessonProgress? = null, change: (Int) -> Unit = {}) {
    bar.removeAllViews()
    fun nav(name: String, enabled: Boolean, run: () -> Unit) {
      val item = action(name, run)
      item.isEnabled = enabled
      bar.addView(item, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }
    if (progress != null) {
      nav("Trước", progress.index > 0) { change(-1) }
      nav("Tiếp theo", progress.done && !progress.last) { change(1) }
    }
    nav("Đóng", true) { close() }
  }

  companion object {
    const val EXTRA_CHAPTER_ID = "meridian_chapter_id"
    const val EXTRA_OPEN_MAP = "meridian_open_map"
    private const val BASIC = "basic"
    private const val PROGRESS = "meridian.basic.step.v2"
    @Volatile private var activeInstance = false
    @JvmStatic fun isActive(): Boolean = activeInstance
    @JvmStatic
    @JvmOverloads
    fun intent(context: Context, chapterId: String? = null, openMap: Boolean = false): Intent =
      Intent(context, MeridianTutorialActivity::class.java).apply {
        if (!chapterId.isNullOrBlank()) putExtra(EXTRA_CHAPTER_ID, chapterId)
        putExtra(EXTRA_OPEN_MAP, openMap)
      }
  }
}
