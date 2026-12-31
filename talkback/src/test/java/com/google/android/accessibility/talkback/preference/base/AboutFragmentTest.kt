package com.google.android.accessibility.talkback.preference.base

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.preference.PreferenceGroupAdapter
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.FormFactorUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "vi")
@LooperMode(LooperMode.Mode.PAUSED)
@SuppressLint("RestrictedApi")
class AboutFragmentTest {
  private lateinit var controller: ActivityController<AboutFragmentTestActivity>
  private lateinit var activity: AboutFragmentTestActivity
  private lateinit var fragment: AboutFragment

  @Before
  fun setUp() {
    controller = Robolectric.buildActivity(AboutFragmentTestActivity::class.java)
    activity = controller.get()
    activity.setTheme(R.style.TalkBackSettings)
    FormFactorUtils.initialize(activity)
    controller.setup()
    fragment = AboutFragment()
    activity.supportFragmentManager.beginTransaction()
      .replace(android.R.id.content, fragment).commitNow()
    shadowOf(Looper.getMainLooper()).idle()
  }

  @After
  fun tearDown() {
    controller.pause().stop().destroy()
  }

  @Test
  fun showsApprovedSectionsInOrderAndOnlyTheTelegramLinkIsActionable() {
    val adapter = adapter()
    val rows = (0 until adapter.itemCount).map { requireNotNull(adapter.getItem(it)) }
    assertEquals(
      listOf(
        "Giới thiệu về Meridian",
        "Thông tin ứng dụng",
        "Cộng đồng Meridian",
        "Tham gia nhóm Telegram Meridian",
        "Ghi nhận và lời cảm ơn",
        "Giấy phép bên thứ ba",
      ),
      rows.map { it.title.toString() },
    )
    assertEquals(listOf("pref_about_telegram"), rows.filter { it.isSelectable }.map { it.key })
    val version = BuildConfig.MERIDIAN_VERSION.removeSuffix("-dev")
    assertEquals(
      "Tác giả: Mạnh Mạnh.\nPhiên bản: $version.\nAndroid tối thiểu: 8.0.\n" +
        "Android khuyến nghị: 14 trở lên.\nKiến trúc hỗ trợ: ARM 64 bit.",
      rows[1].summary.toString(),
    )
    assertFalse(rows[1].summary.toString().contains("Bản dựng", ignoreCase = true))
    val credits = rows[4].summary.toString()
    assertTrue(credits.contains("VieNeu-TTS và SEA-G2P — Phạm Nguyễn Ngọc Bảo"))
    assertTrue(credits.contains("Mạnh Mạnh tự nghiên cứu và thực hiện nhân bản"))
    assertFalse(credits.contains("Vbee", ignoreCase = true))
    assertEquals(
      "Các thành phần bên thứ ba giữ nguyên bản quyền và giấy phép tương ứng.",
      rows[5].summary.toString(),
    )
    for (index in listOf(0, 1, 4, 5)) {
      assertFalse(bindRow(index).createAccessibilityNodeInfo().isClickable)
    }
  }

  @Test
  fun telegramRowHasOneFunctionalNameAndOpensTheCommunityLink() {
    val row = bindRow(3)
    val title = row.findViewById<TextView>(android.R.id.title)
    assertEquals("Tham gia nhóm Telegram Meridian", title.createAccessibilityNodeInfo().text.toString())
    val node = row.createAccessibilityNodeInfo()
    assertTrue(node.isClickable)
    assertNull(node.contentDescription)
    assertNull(node.hintText)
    assertNull(node.tooltipText)
    assertTrue(row.findViewById<View>(android.R.id.summary)?.visibility != View.VISIBLE)
    assertTrue(row.performClick())

    val intent = requireNotNull(shadowOf(activity).nextStartedActivity)
    assertEquals(Intent.ACTION_VIEW, intent.action)
    assertEquals("https://t.me/Meridian123vn", intent.dataString)
    assertNull(shadowOf(activity).nextStartedActivity)

    val state = Bundle()
    fragment.onSaveInstanceState(state)
    assertEquals("pref_about_telegram", state.getString("meridian.settings.return_focus"))
  }

  @Test
  fun telegramUnavailableLeavesScreenUsableAndReportsTheFailure() {
    activity.rejectLinks = true
    assertTrue(bindRow(3).performClick())
    assertEquals("Không mở được liên kết Telegram.", ShadowToast.getTextOfLatestToast())
    assertNull(shadowOf(activity).nextStartedActivity)
    assertTrue(requireNotNull(fragment.findPreference<androidx.preference.Preference>("pref_about_telegram")).isVisible)
  }

  private fun adapter(): PreferenceGroupAdapter =
    fragment.listView.adapter as PreferenceGroupAdapter

  private fun bindRow(position: Int): View {
    val listView = fragment.listView
    listView.measure(
      View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(10000, View.MeasureSpec.EXACTLY),
    )
    listView.layout(0, 0, 1080, 10000)
    shadowOf(Looper.getMainLooper()).idle()
    return requireNotNull(listView.findViewHolderForAdapterPosition(position)).itemView
  }
}

class AboutFragmentTestActivity : FragmentActivity() {
  var rejectLinks = false

  override fun startActivity(intent: Intent) {
    if (rejectLinks && intent.action == Intent.ACTION_VIEW) throw ActivityNotFoundException()
    super.startActivity(intent)
  }
}
