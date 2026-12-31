from pathlib import Path
import unittest
import xml.etree.ElementTree as ET


ANDROID = "{http://schemas.android.com/apk/res/android}"
RESOURCES = Path(__file__).resolve().parents[2] / "talkback" / "src"
BUTTONS = {"Button", "ImageButton", "MaterialButton", "AppCompatButton", "AppCompatImageButton"}
COMPACT_NAMES = {
    "notify_screen": ("Màn hình", "Quay màn hình"),
    "notify_camera": ("Video", "Quay video"),
    "notify_combined": ("Video+MH", "Video và màn hình"),
    "notify_call": ("Cuộc gọi", "Ghi âm cuộc gọi"),
}
RECORDING_ACTIONS = [
    ("notify_audio", "Ghi âm"),
    ("notify_screen", "Quay màn hình"),
    ("notify_camera", "Quay video"),
    ("notify_combined", "Video và màn hình"),
    ("notify_call", "Ghi âm cuộc gọi"),
    ("notify_exit", "Thoát"),
]


VIETNAMESE_ACTIONS = {
    "action_activate": "Kích hoạt",
    "continue_button": "Tiếp tục",
    "first_run_tutorial_no": "Không",
    "first_run_tutorial_yes": "Có",
    "forum_back": "Quay lại",
    "forum_tab_notices": "Thông báo",
    "forum_tab_profile": "Cá nhân",
    "forum_tab_topics": "Chủ đề",
    "image_qna_ask_by_voice": "Hỏi bằng giọng nói",
    "image_qna_send_button_text": "Hỏi",
    "image_qna_speak_question_description": "Nói câu hỏi",
    "image_qna_type_question": "Nhập câu hỏi",
    "keyboard_store_btn_remove_short": "Gỡ cài đặt",
    "keyboard_store_check_updates": "Kiểm tra cập nhật",
    "keyboard_store_retry": "Thử lại",
    "keyboard_store_reviews_all": "Xem tất cả đánh giá",
    "keyboard_store_reviews_write_button": "Viết đánh giá",
    "keyboard_store_search": "Tìm kiếm",
    "keyboard_store_search_close": "Đóng tìm kiếm",
    "keyboard_tutorial_button": "Hướng dẫn dùng bàn phím",
    "keycombo_go_to_settings": "Vào phần Cài đặt",
    "label_import": "Nhập nhãn tùy chỉnh",
    "positive_button_gemini_result_dialog": "Đóng",
    "revert_imported_labels": "Khôi phục nhãn đã nhập",
    "title_cancel_screen_search": "Đóng tìm kiếm",
    "title_clear_keyword": "Xóa văn bản nhập",
    "title_next_screen": "Màn hình tiếp theo",
    "title_pref_export_custom_labels": "Xuất nhãn tùy chỉnh",
    "title_previous_screen": "Màn hình trước",
    "touch_tutorial_button": "Hướng dẫn dùng màn hình cảm ứng",
    "turn_off_talkback": "Tắt Meridian",
}
RUNTIME_LABELS = {
    "fragment_keyboard_store.xml": {"store_category_button", "store_sort_button"},
    "fragment_keyboard_store_detail.xml": {"detail_primary_button", "detail_secondary_button"},
    "notification_recording.xml": {"rec_a", "rec_b", "rec_c"},
    "notification_recording_compact.xml": {"rec_a", "rec_b", "rec_c"},
    "training_button.xml": {"training_button"},
}


def vietnamese_strings():
    strings = {}
    for folder in ("values", "values-vi"):
        for path in sorted((RESOURCES / "main" / "res" / folder).glob("*.xml")):
            for entry in ET.parse(path).findall("string"):
                strings[entry.attrib["name"]] = "".join(entry.itertext()).strip()
    return strings


def resolved(value, strings):
    seen = set()
    while value.startswith("@string/"):
        if value in seen:
            raise AssertionError(value)
        seen.add(value)
        value = strings[value.split("/")[1]]
    return value


def attributes(button):
    return {key[len(ANDROID):]: value.strip() for key, value in button.attrib.items()
            if key.startswith(ANDROID)}


def label_errors(layout, attrs):
    text = attrs.get("text", "")
    description = attrs.get("contentDescription", "")
    key = attrs.get("id", "").split("/")[-1]
    compact = layout == "notification_choices_compact.xml" and COMPACT_NAMES.get(key) == (text, description)
    if not (text or description) and key not in RUNTIME_LABELS.get(layout, set()):
        yield "missing name"
    if text and description and not compact:
        yield "text and a second description"
    for field in ("hint", "tooltipText"):
        if attrs.get(field) and (text or description):
            yield field
    name = (description or text).casefold()
    if any(marker in name for marker in ("\\n", "\n", ". ", "! ", "? ")):
        yield "additional sentences"
    if name.startswith(("nút ", "chạm để ", "nhấn để ")) or any(
        phrase in name for phrase in (", chạm để ", ", nhấn để ", "nhấn đúp để ", "chạm hai lần để ")
    ):
        yield "role or gesture instruction in the name"


def trailing_descriptions(root):
    for parent in root.iter():
        action = None
        for view in parent:
            kind = view.tag.split(".")[-1]
            if kind in BUTTONS:
                attrs = attributes(view)
                action = attrs.get("id") or attrs.get("text") or kind
                continue
            if not action or kind in {"Space", "View"}:
                continue
            candidate = view
            while len(candidate) and candidate.tag.split(".")[-1] in {
                    "LinearLayout", "FrameLayout", "ConstraintLayout"}:
                candidate = candidate[0]
            attrs = attributes(candidate)
            if candidate.tag.split(".")[-1] in {"TextView", "AppCompatTextView", "MaterialTextView"}:
                if (attrs.get("accessibilityHeading") != "true" and not attrs.get("labelFor")
                        and attrs.get("clickable") != "true"
                        and attrs.get("accessibilityLiveRegion") not in {"polite", "assertive"}):
                    yield (action, attrs.get("id") or attrs.get("text") or "text row")
                    continue
            action = None


class ButtonLabelTest(unittest.TestCase):
    def test_rejects_paragraphs_after_a_button_even_when_its_name_is_correct(self):
        root = ET.fromstring("""
            <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android">
                <Button android:text="Gửi tin nhắn"/>
                <TextView android:text="Nút này dùng để gửi tin nhắn tới người nhận."/>
                <Space/>
                <TextView android:text="Chạm hai lần để gửi tin nhắn."/>
                <Button android:text="Hủy"/>
                <LinearLayout>
                    <TextView android:text="Bấm vào đây nếu bạn muốn hủy thao tác."/>
                </LinearLayout>
            </LinearLayout>
        """)
        self.assertEqual(["Gửi tin nhắn", "Gửi tin nhắn", "Hủy"],
                         [action for action, _ in trailing_descriptions(root)])

    def test_accepts_neighboring_actions_and_a_new_section(self):
        root = ET.fromstring("""
            <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android">
                <Button android:text="Gửi tin nhắn"/>
                <Button android:text="Hủy"/>
                <TextView android:accessibilityHeading="true" android:text="Tin nhắn đã gửi"/>
                <TextView android:text="Hẹn gặp lại"/>
            </LinearLayout>
        """)
        self.assertEqual([], list(trailing_descriptions(root)))

    def test_action_rows_have_no_trailing_explanatory_text(self):
        layouts = sorted(RESOURCES.glob("*/res/layout*/*.xml"))
        self.assertTrue(layouts)
        for path in layouts:
            with self.subTest(layout=str(path)):
                self.assertEqual([], list(trailing_descriptions(ET.parse(path).getroot())))

    def test_rejects_extra_instructions_and_repeated_names(self):
        for attrs in (
            {},
            {"text": "Gửi tin nhắn. Tin nhắn sẽ được gửi đến người nhận."},
            {"text": "Gửi tin nhắn", "contentDescription": "Gửi tin nhắn"},
            {"text": "Gửi tin nhắn", "hint": "Chạm để gửi"},
            {"text": "Gửi tin nhắn", "tooltipText": "Gửi tin nhắn"},
            {"contentDescription": "Nút gửi tin nhắn, chạm để gửi tin nhắn"},
            {"text": "Gửi tin nhắn, nhấn để gửi"},
        ):
            with self.subTest(attrs=attrs):
                self.assertTrue(list(label_errors("example.xml", attrs)))

    def test_all_talkback_layouts_avoid_extra_button_descriptions(self):
        layouts = sorted(RESOURCES.glob("*/res/layout*/*.xml"))
        self.assertTrue(layouts)
        strings = vietnamese_strings()
        for path in layouts:
            for view in ET.parse(path).iter():
                if view.tag.split(".")[-1] not in BUTTONS:
                    continue
                attrs = attributes(view)
                with self.subTest(layout=str(path), control=attrs.get("id")):
                    value = attrs.get("contentDescription") or attrs.get("text", "")
                    if value and path.name not in ("notification_choices.xml", "notification_choices_compact.xml"):
                        self.assertTrue(value.startswith("@string/"), value)
                    if value.startswith("@string/") and value != "@string/searchview_clear_text_content_description":
                        key = value.split("/")[1]
                        self.assertIn(key, VIETNAMESE_ACTIONS, "Review the new button's functional name")
                        self.assertEqual(VIETNAMESE_ACTIONS[key], resolved(value, strings))
                    self.assertEqual([], list(label_errors(path.name, attrs)))

    def test_recording_actions_have_one_short_name_in_both_layouts(self):
        for name in ("notification_choices.xml", "notification_choices_compact.xml"):
            path = RESOURCES / "main" / "res" / "layout" / name
            buttons = [attributes(button) for button in ET.parse(path).iter("Button")]
            actions = [(b["id"].split("/")[-1], b.get("contentDescription") or b.get("text"))
                       for b in buttons]
            self.assertEqual(RECORDING_ACTIONS, actions, name)
