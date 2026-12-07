package com.google.android.accessibility.talkback.taskassistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class OfflineTaskTest {
  @Test fun repeatedSearchMayKeepResultsButAChangedSearchMustSettle() {
    val query = node("query", "nhạc Trịnh").copy(text = "nhạc Trịnh")
    val video = node("video", "Bài A 50 lượt xem", "click")
    val repeated = OfflineScreenStep.VerifySearch("nhạc Trịnh", setOf(video.label), allowUnchanged = true)
    assertEquals(OfflineTaskScreen.Decision.Ready, screen(query, video).decide(repeated))
    assertEquals(OfflineTaskScreen.Decision.Wait, screen(query, video).decide(repeated.copy(allowUnchanged = false)))
  }

  @Test fun multipleUnfocusedSearchFieldsRequireDisambiguation() {
    val first = node("one", "Tìm kiếm", "set_text")
    val second = first.copy(id = "two")
    assertEquals(OfflineTaskScreen.Decision.Ambiguous, screen(first, second).decide(OfflineScreenStep.SearchCurrent))
    assertEquals(OfflineTaskScreen.Decision.Ambiguous, screen(first, second).decide(OfflineScreenStep.EnterCurrentQuery("Lan")))
  }

  @Test fun mediaTitlesCannotMatchOnlyAGenericPrefix() {
    assertTrue(TaskScreenReader.mediaTitleMatches("Bài A - 3 phút - 100 lượt xem", "Bài A"))
    assertTrue(TaskScreenReader.mediaTitleMatches("Bài A 50 lượt xem", "Bài A"))
    assertFalse(TaskScreenReader.mediaTitleMatches("Nhạc - phiên bản một", "Nhạc - phiên bản hai"))
  }

  @Test fun dragMovesANamedItemInADirection() {
    assertEquals(OfflineTaskCommand.Drag("Wi-Fi", "len"), OfflineTaskCommand.parse("Kéo Wi-Fi lên"))
    assertEquals(OfflineTaskCommand.Drag("Lan", "phai"), OfflineTaskCommand.parse("Kéo Lan sang phải"))
    assertEquals(OfflineTaskCommand.Drag("Lan", "trai"), OfflineTaskCommand.parse("Kéo Lan qua trái"))
    assertEquals(OfflineTaskCommand.Sequence(listOf(OfflineTaskCommand.Drag("Wi-Fi", "len"),
      OfflineTaskCommand.Click("Lưu"))),
      OfflineTaskCommand.parse("Kéo Wi-Fi lên rồi nhấn Lưu"))
  }

  @Test fun dragTargetsTheVisibleItemByLabel() {
    val decision = screen(node("wifi", "Wi-Fi", "click"))
      .decide(OfflineScreenStep.Drag("Wi-Fi", "len")) as OfflineTaskScreen.Decision.Act
    assertEquals("wifi", decision.step.node)
    assertEquals(TaskOperation.DRAG, decision.step.operation)
    assertEquals("len", decision.step.text)
    assertEquals(OfflineTaskScreen.Decision.Wait,
      screen(node("other", "Bluetooth", "click")).decide(OfflineScreenStep.Drag("Wi-Fi", "len")))
  }

  @Test fun openingAnAppFallsBackToTheLauncherCatalog() {
    val zalo = TaskApp("com.zalo", "Zalo")
    val request = OfflineScreenStep.OpenLabel("Zalo")
    val decision = screenWithApps(listOf(zalo)).decide(request) as OfflineTaskScreen.Decision.Act
    assertEquals(TaskOperation.OPEN_APP, decision.step.operation)
    assertEquals("com.zalo", decision.step.packageName)
    assertEquals("com.zalo", decision.expectedPackage)
    assertEquals("", decision.step.node)
    assertEquals(OfflineTaskScreen.Decision.Wait, screenWithApps(emptyList()).decide(request))
    assertEquals(OfflineTaskScreen.Decision.Ambiguous,
      screenWithApps(listOf(zalo, TaskApp("com.zalo2", "Zalo"))).decide(request))
    val visible = screenWithApps(listOf(zalo), node("icon", "Zalo", "click"))
      .decide(request) as OfflineTaskScreen.Decision.Act
    assertEquals(TaskOperation.CLICK, visible.step.operation)
    assertEquals("icon", visible.step.node)
    assertEquals("com.zalo", visible.expectedPackage)
  }

  @Test fun appLaunchRequiresTheExpectedForegroundPackage() {
    val verification = OfflineScreenStep.VerifyApp("com.zalo")
    assertEquals(OfflineTaskScreen.Decision.Wait,
      screen(node("send", "Gửi", "click")).decide(verification))
    assertEquals(OfflineTaskScreen.Decision.Ready,
      OfflineTaskScreen(TaskScreen(2, "com.zalo", "Zalo", "opened", emptyList())).decide(verification))
  }

  @Test fun jammedCommandsSplitAtVerbBoundaries() {
    assertEquals(OfflineTaskCommand.Sequence(listOf(OfflineTaskCommand.Open("Cài đặt"),
      OfflineTaskCommand.Open("Wi-Fi"), OfflineTaskCommand.Toggle("Wi-Fi", false))),
      OfflineTaskCommand.parse("Vào Cài đặt rồi vào Wi-Fi tắt Wi-Fi"))
    assertEquals(OfflineTaskCommand.Sequence(listOf(OfflineTaskCommand.Click("Gửi"),
      OfflineTaskCommand.Input("Xin chào"))),
      OfflineTaskCommand.parse("Nhấn Gửi nhập Xin chào"))
  }

  @Test fun bareFillerWordsAreNotCommands() {
    assertNull(OfflineTaskCommand.parse("Nhấn vào"))
    assertNull(OfflineTaskCommand.parse("Nhấn vào nút"))
    assertNull(OfflineTaskCommand.parse("Bật nút"))
  }

  @Test fun aContainerBorrowingItsChildrensNamesNeverBeatsTheChildItself() {
    val root = node("root", "Gửi; Trang chủ", "click")
    val send = node("send", "Gửi", "click").copy(text = "Gửi")
    val home = node("home", "Trang chủ", "click").copy(text = "Trang chủ")
    assertEquals("send", (screen(root, send, home)
      .decide(OfflineScreenStep.ClickLabel("Gửi")) as OfflineTaskScreen.Decision.Act).step.node)
    assertEquals("home", (screen(root, send, home)
      .decide(OfflineScreenStep.ClickLabel("Trang chủ")) as OfflineTaskScreen.Decision.Act).step.node)
  }

  @Test fun verbsInsideLabelsAndContentDoNotSplit() {
    assertEquals(OfflineTaskCommand.Input("Mình tắt đèn"),
      OfflineTaskCommand.parse("Nhập Mình tắt đèn"))
    assertEquals(OfflineTaskCommand.Click("Bật đèn"),
      OfflineTaskCommand.parse("Nhấn vào nút Bật đèn"))
    assertEquals(OfflineTaskCommand.Click("lựa chọn"),
      OfflineTaskCommand.parse("Nhấn lựa chọn"))
  }

  @Test fun slightlyMisspokenLabelsStillFindTheirTarget() {
    val settings = screen(node("settings", "Cài đặt", "click"))
    assertEquals("settings", (settings.decide(OfflineScreenStep.ClickLabel("Cài"))
      as OfflineTaskScreen.Decision.Act).step.node)
    val zalo = screen(node("zalo", "Zalo", "click"))
    assertEquals("zalo", (zalo.decide(OfflineScreenStep.ClickLabel("Sa lô"))
      as OfflineTaskScreen.Decision.Act).step.node)
    val messaging = screen(node("one", "Nhắn tin", "click"), node("two", "Nhắn tin nhanh", "click"))
    assertEquals(OfflineTaskScreen.Decision.Ambiguous, messaging.decide(OfflineScreenStep.ClickLabel("Nhắn")))
    val bestShort = messaging.decide(OfflineScreenStep.ClickLabel("Nhắn tin")) as OfflineTaskScreen.Decision.Act
    assertEquals("one", bestShort.step.node)
    val exact = screen(node("one", "Gửi", "click"), node("two", "Gửi tin nhắn", "click"))
      .decide(OfflineScreenStep.ClickLabel("Gửi")) as OfflineTaskScreen.Decision.Act
    assertEquals("one", exact.step.node)
  }

  @Test fun misspokenSwitchNamesStillToggle() {
    val wifi = node("wifi", "Wi-Fi", "click").copy(checked = false)
    assertEquals(TaskOperation.CLICK, (screen(wifi)
      .decide(OfflineScreenStep.Toggle("WiFi", true)) as OfflineTaskScreen.Decision.Act).step.operation)
  }

  @Test fun equallyNamedSwitchesRequireAnExplicitTarget() {
    val first = node("one", "Âm thanh", "click").copy(checked = false)
    val second = node("two", "Âm thanh", "click").copy(checked = false)
    assertEquals(OfflineTaskScreen.Decision.Ambiguous,
      screen(first, second).decide(OfflineScreenStep.Toggle("Âm thanh", true)))
    val label = node("label", "Âm thanh", "").copy(parent = "one", text = "Âm thanh")
    val selected = screen(first, label).decide(OfflineScreenStep.Toggle("Âm thanh", true)) as OfflineTaskScreen.Decision.Act
    assertEquals("one", selected.step.node)
  }

  @Test fun misspokenAppNamesStillOpenFromTheCatalog() {
    val decision = screenWithApps(listOf(TaskApp("com.zalo", "Zalo")))
      .decide(OfflineScreenStep.OpenLabel("Sa lô")) as OfflineTaskScreen.Decision.Act
    assertEquals(TaskOperation.OPEN_APP, decision.step.operation)
    assertEquals("com.zalo", decision.step.packageName)
  }

  @Test fun textThenSendThenHomeIsASequenceOfScreenActions() {
    assertEquals(OfflineTaskCommand.Sequence(listOf(
      OfflineTaskCommand.Input("Mình đến muộn 15 phút"),
      OfflineTaskCommand.Click("Gửi"),
      OfflineTaskCommand.Click("Trang chủ"),
    )), OfflineTaskCommand.parse("Nhập Mình đến muộn 15 phút rồi nhấn vào nút Gửi sau đó nhấn Trang chủ"))
    assertEquals(OfflineTaskCommand.Sequence(listOf(OfflineTaskCommand.Click("Điện thoại"),
      OfflineTaskCommand.Click("Tin nhắn"))),
      OfflineTaskCommand.parse("Nhấn vào Điện thoại rồi nhấn vào Tin nhắn"))
  }

  @Test fun contentKeepsItsAccentsPunctuationAndQuotedCommandWords() {
    assertEquals(OfflineTaskCommand.Input("Mình xong rồi về!"),
      OfflineTaskCommand.parse("Nhập Mình xong rồi về!"))
    assertEquals(OfflineTaskCommand.Sequence(listOf(OfflineTaskCommand.Input("Xin chào, Lan!"),
      OfflineTaskCommand.Click("Gửi"))),
      OfflineTaskCommand.parse("Nhập Xin chào, Lan! rồi nhấn nút Gửi"))
    assertEquals(OfflineTaskCommand.Sequence(listOf(OfflineTaskCommand.Input("Mình xong rồi nhấn nút Gửi"),
      OfflineTaskCommand.Click("Gửi"))),
      OfflineTaskCommand.parse("Nhập \"Mình xong rồi nhấn nút Gửi\" rồi nhấn Gửi"))
  }

  @Test fun phoneCommandsStayOutsideTheScreenInterpreter() {
    assertNull(OfflineTaskCommand.parse("Gọi cho mẹ"))
    assertNull(OfflineTaskCommand.parse("Gọi đến số 0901234567"))
    assertNull(OfflineTaskCommand.parse("Đặt báo thức lúc 6 giờ 30 sáng"))
    assertNull(OfflineTaskCommand.parse("Tăng âm lượng 20 phần trăm"))
    assertEquals(OfflineTaskCommand.Home, OfflineTaskCommand.parse("Về màn hình chính"))
    assertNull(OfflineTaskCommand.parse("Sao chép"))
    assertNull(OfflineTaskCommand.parse("Dán"))
    assertNull(OfflineTaskCommand.parse("Nhấn Gửi rồi làm chuyện chưa biết"))
  }

  @Test fun openingAnAppMeansClickingItsVisibleIcon() {
    assertEquals(OfflineTaskCommand.Open("Zalo"), OfflineTaskCommand.parse("Mở Zalo"))
    assertEquals(OfflineTaskCommand.Sequence(listOf(OfflineTaskCommand.Open("YouTube"),
      OfflineTaskCommand.Search("nhạc Trịnh"), OfflineTaskCommand.Item(1, true))),
      OfflineTaskCommand.parse("Mở YouTube, tìm nhạc Trịnh rồi mở video đầu tiên"))
  }

  @Test fun controlsCarryTheirScreenTargets() {
    assertEquals(OfflineTaskCommand.LongClick("Lan"), OfflineTaskCommand.parse("Nhấn giữ Lan"))
    assertEquals(OfflineTaskCommand.Input("Lan", "Tìm kiếm"),
      OfflineTaskCommand.parse("Nhập vào ô Tìm kiếm nội dung Lan"))
    assertEquals(OfflineTaskCommand.Input("mình đến muộn", append = true),
      OfflineTaskCommand.parse("Thêm mình đến muộn"))
    assertEquals(OfflineTaskCommand.Item(2, true), OfflineTaskCommand.parse("Mở video thứ hai"))
    assertEquals(OfflineTaskCommand.ScreenItem(3), OfflineTaskCommand.parse("Chọn mục thứ ba"))
    assertEquals(OfflineTaskCommand.Toggle("Phụ đề", true), OfflineTaskCommand.parse("Bật Phụ đề"))
  }

  @Test fun typingSelectsTheNamedOrFocusedFieldAndChecksTheFullText() {
    val first = node("one", "Tên", "set_text").copy(text = "Lan", focused = true)
    val second = node("two", "Tin nhắn", "set_text").copy(text = "Xin chào")
    val current = screen(first, second)
    val decision = current.decide(OfflineScreenStep.Input("Lan!", "Tin nhắn", true)) as OfflineTaskScreen.Decision.Act
    assertEquals("two", decision.step.node)
    assertEquals("Xin chào Lan!", decision.step.text)
    assertEquals("one", (current.decide(OfflineScreenStep.Input("Mai", "", false)) as OfflineTaskScreen.Decision.Act).step.node)
    assertEquals(OfflineTaskScreen.Decision.Ready, screen(second.copy(text = "Xin chào Lan!"))
      .decide(OfflineScreenStep.VerifyInput("Xin chào Lan!", "Tin nhắn")))
    assertEquals(OfflineTaskScreen.Decision.Wait, screen(second)
      .decide(OfflineScreenStep.VerifyInput("Xin chào Lan!", "Tin nhắn")))
    assertEquals(OfflineTaskScreen.Decision.Ambiguous, screen(first.copy(focused = false), second)
      .decide(OfflineScreenStep.Input("Mai", "", false)))
  }

  @Test fun switchesAreCheckedBeforeAndAfterClicking() {
    val switch = node("switch", "Phụ đề", "click").copy(checked = false)
    assertEquals(TaskOperation.CLICK, (screen(switch).decide(OfflineScreenStep.Toggle("Phụ đề", true))
      as OfflineTaskScreen.Decision.Act).step.operation)
    assertEquals(OfflineTaskScreen.Decision.Wait, screen(switch)
      .decide(OfflineScreenStep.VerifyToggle("Phụ đề", true)))
    assertEquals(OfflineTaskScreen.Decision.Ready, screen(switch.copy(checked = true))
      .decide(OfflineScreenStep.Toggle("Phụ đề", true)))
  }

  @Test fun ordinalVideoSelectionUsesTheCurrentResultsTree() {
    val list = node("list", "").copy(collection = true)
    val filter = node("filter", "Bộ lọc", "click")
    val second = node("second", "Bài B 20 lượt xem", "click").copy(parent = "list", row = 2)
    val first = node("first", "Bài A 50 lượt xem", "click").copy(parent = "list", row = 1)
    val ad = node("ad", "Quảng cáo 1:20", "click").copy(parent = "list", row = 0)
    val step = OfflineScreenStep.Item(1, true)
    assertEquals(OfflineTaskScreen.Decision.Wait, screen(list, second, first).decide(step))
    val decision = screen(list, second, first, ad, filter).decide(step) as OfflineTaskScreen.Decision.Act
    assertEquals("first", decision.step.node)
    assertEquals("second", (screen(list, second, first, filter)
      .decide(OfflineScreenStep.Item(2, true)) as OfflineTaskScreen.Decision.Act).step.node)
  }

  @Test fun sendRequiresAUniqueVisibleTargetAndCanBeRequestedExplicitly() {
    val request = OfflineScreenStep.ClickLabel("Gửi")
    assertEquals(OfflineTaskScreen.Decision.Ambiguous,
      screen(node("one", "Gửi", "click"), node("two", "Gửi", "click")).decide(request))
    assertEquals(OfflineTaskScreen.Decision.Wait, screen(node("message", "Tin nhắn", "set_text")).decide(request))
    val decision = screen(node("send", "Gửi", "click")).decide(request) as OfflineTaskScreen.Decision.Act
    assertEquals("send", decision.step.node)
    assertEquals(TaskOperation.CLICK, decision.step.operation)
  }

  @Test fun longYouTubeRequestsKeepSearchTextSeparateFromPlayback() {
    for (verb in listOf("mở", "phát")) {
      assertEquals(OfflineTaskCommand.Sequence(listOf(OfflineTaskCommand.Open("YouTube"),
        OfflineTaskCommand.Search("nhạc Trịnh Công Sơn"), OfflineTaskCommand.Item(1, true))),
        OfflineTaskCommand.parse("Mở YouTube vào tìm kiếm nhạc Trịnh Công Sơn bấm tìm kiếm $verb video đầu tiên"))
    }
    assertEquals(OfflineTaskCommand.Sequence(listOf(OfflineTaskCommand.Open("YouTube"),
      OfflineTaskCommand.Search("con cò bé bé"), OfflineTaskCommand.Item(1, true))),
      OfflineTaskCommand.parse("Mở bài hát con cò bé bé trên YouTube"))
    assertEquals(OfflineTaskCommand.Sequence(listOf(OfflineTaskCommand.Media(false), OfflineTaskCommand.Home)),
      OfflineTaskCommand.parse("tạm dừng phát video và trở về trang chủ điện thoại"))
    assertEquals(OfflineTaskCommand.Sequence(listOf(OfflineTaskCommand.Open("Messenger"),
      OfflineTaskCommand.Search("Nguyễn Quốc Thắng"))),
      OfflineTaskCommand.parse("Mở Messenger Tìm kiếm tài khoản Nguyễn Quốc Thắng"))
  }

  @Test fun explicitYouTubeQueriesUseTheVerifiedScreenSearchBeforeSelectingAVideo() {
    for (command in listOf("Tìm trên YouTube mèo", "Tìm kiếm trên YouTube mèo", "Mở YouTube tìm mèo")) {
      assertEquals(OfflineTaskCommand.Sequence(listOf(OfflineTaskCommand.Open("YouTube"),
        OfflineTaskCommand.Search("mèo"), OfflineTaskCommand.Item(1, true))),
        OfflineTaskCommand.parse("$command rồi chọn video đầu tiên"))
    }
    assertEquals(OfflineTaskCommand.Sequence(listOf(OfflineTaskCommand.Open("YouTube"),
      OfflineTaskCommand.Search("mèo rồi chọn video đầu tiên"))),
      OfflineTaskCommand.parse("Tìm trên YouTube \"mèo rồi chọn video đầu tiên\""))
  }

  @Test fun completeHomeCommandsDoNotTurnPhoneIntoTextInput() {
    for (home in listOf("trở về trang chủ điện thoại", "về màn hình chính của điện thoại",
        "mở trang chủ điện thoại")) {
      assertEquals(OfflineTaskCommand.Home, OfflineTaskCommand.parse(home))
      assertEquals(OfflineTaskCommand.Sequence(listOf(OfflineTaskCommand.Media(false), OfflineTaskCommand.Home)),
        OfflineTaskCommand.parse("tạm dừng phát video và $home"))
    }
    assertEquals(OfflineTaskCommand.Input("điện thoại"), OfflineTaskCommand.parse("nhập điện thoại"))
  }

  @Test fun playerStateAndTitleMustBothMatchBeforeContinuing() {
    val pause = node("pause", "Tạm dừng video", "click")
    val title = node("title", "Bài A").copy(text = "Bài A", viewId = "com.google.android.youtube:id/player_video_title")
    val step = OfflineScreenStep.VerifyMediaState(true, "Bài A - 3 phút - 100 lượt xem")
    assertEquals(OfflineTaskScreen.Decision.Ready, screen(pause, title).decide(step))
    assertEquals(OfflineTaskScreen.Decision.Wait, screen(pause, title.copy(text = "Bài B", label = "Bài B")).decide(step))
    assertEquals(OfflineTaskScreen.Decision.Wait, screen(title).decide(step))
    assertEquals(OfflineTaskScreen.Decision.Wait, screen(pause).decide(OfflineScreenStep.VerifyMediaState(false)))
  }

  @Test fun youtubeOrdinalsDoNotNeedAFilterChipAndSkipMenus() {
    val list = node("list", "").copy(collection = true)
    val first = node("first", "Bài A 50 lượt xem", "click").copy(parent = "list", row = 1)
    val menu = node("menu", "Menu tác vụ Bài A 50 lượt xem", "click").copy(parent = "list", row = 0)
    val state = OfflineTaskScreen(TaskScreen(1, "com.google.android.youtube", "", "", listOf(list, menu, first)))
    assertEquals("first", (state.decide(OfflineScreenStep.Item(1, true)) as OfflineTaskScreen.Decision.Act).step.node)
  }

  @Test fun oldSearchResultsCannotSatisfyANewSearch() {
    val query = node("query", "nhạc Trịnh").copy(text = "nhạc Trịnh")
    val oldVideo = node("old", "Bài cũ 50 lượt xem", "click")
    val step = OfflineScreenStep.VerifySearch("nhạc Trịnh", setOf(oldVideo.label))
    assertEquals(OfflineTaskScreen.Decision.Wait, screen(query, oldVideo).decide(step))
    assertEquals(OfflineTaskScreen.Decision.Wait,
      screen(query, oldVideo).decide(step.copy(previousResults = setOf(oldVideo.label, "Bài cũ khác 100 lượt xem"))))
    assertEquals(OfflineTaskScreen.Decision.Ready, screen(query, node("new", "Bài mới 100 lượt xem", "click")).decide(step))
    assertEquals(OfflineTaskScreen.Decision.Wait, screen(node("new", "Bài mới 100 lượt xem", "click")).decide(step))
  }

  private fun screen(vararg nodes: TaskNode) =
    OfflineTaskScreen(TaskScreen(1, "example.app", "", "", nodes.toList()))

  private fun screenWithApps(apps: List<TaskApp>, vararg nodes: TaskNode) =
    OfflineTaskScreen(TaskScreen(1, "example.app", "", "", nodes.toList()), apps)

  private fun node(id: String, label: String, action: String = "") =
    TaskNode(id, label, "", "", setOf(action).filter { it.isNotBlank() }.toSet())

  @Test
  fun parse_clickSearchThenGoText() {
    assertEquals(
      OfflineTaskCommand.Sequence(
        listOf(
          OfflineTaskCommand.Click("tìm kiếm"),
          OfflineTaskCommand.Input("xin chào."),
        )
      ),
      OfflineTaskCommand.parse("Bấm vào tìm kiếm rồi gõ xin chào."),
    )
  }
}

