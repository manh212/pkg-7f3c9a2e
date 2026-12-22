package com.google.android.accessibility.talkback.licensing;

import static org.junit.Assert.*;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.view.ViewGroup;
import android.text.InputType;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class AccountAccessTest {
  @Test public void shortCredentialsAndLegacyLogin() {
    assertTrue(ActivationActivity.validUsername("abc", true));
    assertTrue(ActivationActivity.validUsername("x".repeat(30), true));
    assertFalse(ActivationActivity.validUsername("ab", true));
    assertFalse(ActivationActivity.validUsername("x".repeat(31), true));
    assertTrue(ActivationActivity.validUsername("x".repeat(32), false));
    assertTrue(ActivationActivity.validPassword("12345678", true));
    assertTrue(ActivationActivity.validPassword("x".repeat(64), true));
    assertFalse(ActivationActivity.validPassword("1234567", true));
    assertFalse(ActivationActivity.validPassword("x".repeat(65), true));
    assertTrue(ActivationActivity.validPassword("abc", false));
    assertTrue(ActivationActivity.validPassword("x".repeat(128), false));
    assertFalse(ActivationActivity.validPassword("   ", true));
  }

  @Test public void fieldsAndActionsHaveStableOrderAndNoPasswordState() {
    ActivationActivity screen = Robolectric.buildActivity(ActivationActivity.class).setup().get();
    ViewGroup content = screen.findViewById(android.R.id.content);
    LinearLayout form = (LinearLayout) ((ScrollView) content.getChildAt(0)).getChildAt(0);
    assertEquals(7, form.getChildCount());
    EditText name = (EditText) form.getChildAt(1);
    EditText password = (EditText) form.getChildAt(2);
    assertEquals("Tên đăng nhập", name.getHint().toString());
    assertEquals("Mật khẩu", password.getHint().toString());
    assertFalse(password.isSaveEnabled());
    assertTrue((password.getInputType() & InputType.TYPE_TEXT_VARIATION_PASSWORD) != 0);
    String[] labels = {"Đăng nhập", "Tạo tài khoản", "Kiểm tra kích hoạt", "Hỗ trợ"};
    for (int i = 0; i < labels.length; i++) {
      Button button = (Button) form.getChildAt(i + 3);
      assertEquals(labels[i], button.createAccessibilityNodeInfo().getText().toString());
      assertNull(button.getContentDescription());
    }
    form.getChildAt(4).performClick();
    assertNotNull(name.getError());
    name.setText("test.user");
    form.getChildAt(3).performClick();
    assertNotNull(password.getError());
    assertFalse(AccountSession.active());
  }
}
