from pathlib import Path
import unittest
import xml.etree.ElementTree as ET


ANDROID = "{http://schemas.android.com/apk/res/android}"
RESOURCES = Path(__file__).resolve().parents[2] / "talkback" / "src"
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


def attributes(button):
    return {key[len(ANDROID):]: value.strip() for key, value in button.attrib.items()
            if key.startswith(ANDROID)}


def label_errors(layout, attrs):
    text = attrs.get("text", "")
    description = attrs.get("contentDescription", "")
    key = attrs.get("id", "").split("/")[-1]
    compact = layout == "notification_choices_compact.xml" and COMPACT_NAMES.get(key) == (text, description)
    if text and description and not compact:
        yield "text and a second description"
    for field in ("hint", "tooltipText"):
        if attrs.get(field) and (text or description):
            yield field
    name = (description or text).casefold()
    if name.startswith(("nút ", "chạm để ", "nhấn để ")) or any(
        phrase in name for phrase in (", chạm để ", ", nhấn để ", "nhấn đúp để ", "chạm hai lần để ")
    ):
        yield "role or gesture instruction in the name"


class ButtonLabelTest(unittest.TestCase):
    def test_rejects_extra_instructions_and_repeated_names(self):
        for attrs in (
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
        for path in layouts:
            for view in ET.parse(path).iter():
                if view.tag.split(".")[-1] not in {"Button", "ImageButton", "MaterialButton", "AppCompatButton"}:
                    continue
                attrs = attributes(view)
                with self.subTest(layout=str(path), control=attrs.get("id")):
                    self.assertEqual([], list(label_errors(path.name, attrs)))

    def test_recording_actions_have_one_short_name_in_both_layouts(self):
        for name in ("notification_choices.xml", "notification_choices_compact.xml"):
            path = RESOURCES / "main" / "res" / "layout" / name
            buttons = [attributes(button) for button in ET.parse(path).iter("Button")]
            actions = [(b["id"].split("/")[-1], b.get("contentDescription") or b.get("text"))
                       for b in buttons]
            self.assertEqual(RECORDING_ACTIONS, actions, name)
