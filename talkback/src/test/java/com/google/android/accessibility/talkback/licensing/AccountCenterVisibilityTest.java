package com.google.android.accessibility.talkback.licensing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class AccountCenterVisibilityTest {
  @Test
  public void successfulAccountsAndValidOfflineLicenseDoNotShowStatusRow() throws Exception {
    ActivityController<AccountCenterActivity> controller =
        Robolectric.buildActivity(AccountCenterActivity.class).create();
    AccountCenterActivity activity = controller.get();
    try {
      TextView status = ReflectionHelpers.getField(activity, "status");
      ViewGroup content = ReflectionHelpers.getField(activity, "body");
      for (String role : new String[] {"member", "admin", "developer"}) {
        JSONObject me = new JSONObject()
            .put("username", "sample")
            .put("role", role)
            .put("device_count", 1)
            .put("device_limit", 2)
            .put("capabilities", new JSONObject()
                .put("developer_console", "developer".equals(role))
                .put("admin_announce", "developer".equals(role))
                .put("admin_manage_accounts", "admin".equals(role) || "developer".equals(role))
                .put("reseller_activate", "admin".equals(role) || "developer".equals(role)));
        ReflectionHelpers.callInstanceMethod(activity, "renderCenter",
            from(JSONObject.class, me), from(JSONObject.class, null));
        assertEquals(View.GONE, status.getVisibility());
        assertTrue(status.getText().toString().isEmpty());
        List<String> buttons = collectButtons(content);
        assertTrue(buttons.contains("Hộp thư thông báo"));
        assertTrue(buttons.contains("Đổi mật khẩu"));
        assertTrue(buttons.contains("Gia hạn và thanh toán"));
        if ("member".equals(role)) {
          assertFalse(buttons.contains("Quản lý tài khoản"));
          assertFalse(buttons.contains("Đối soát và tài chính"));
        } else if ("admin".equals(role)) {
          assertFalse(buttons.contains("Kích hoạt tài khoản"));
          assertTrue(buttons.contains("Quản lý tài khoản"));
          assertFalse(buttons.contains("Thông báo hệ thống"));
          assertFalse(buttons.contains("Đối soát và tài chính"));
        } else {
          assertFalse(buttons.contains("Kích hoạt tài khoản"));
          assertTrue(buttons.contains("Đối soát và tài chính"));
          assertTrue(buttons.contains("Nhật ký và chẩn đoán"));
          assertTrue(buttons.contains("Thông báo hệ thống"));
        }
      }
      ReflectionHelpers.callInstanceMethod(activity, "renderConnectionFailure",
          from(String.class, "Không kết nối được"), from(boolean.class, true));
      assertEquals(View.GONE, status.getVisibility());
      ReflectionHelpers.callInstanceMethod(activity, "renderConnectionFailure",
          from(String.class, "Không kết nối được"), from(boolean.class, false));
      assertEquals(View.VISIBLE, status.getVisibility());
      assertEquals("Không kết nối được", status.getText().toString());
      ReflectionHelpers.callInstanceMethod(activity, "renderInactiveCenter");
      assertEquals(View.GONE, status.getVisibility());
      List<String> inactiveButtons = collectButtons(content);
      assertTrue(inactiveButtons.contains("Hộp thư thông báo"));
      assertTrue(inactiveButtons.contains("Gia hạn và thanh toán"));
    } finally {
      controller.destroy();
    }
  }

  @Test
  public void ordinaryAdministratorsNeverShareCachedDeveloperStatus() {
    assertFalse(AccountSession.cachedDeveloper("admin:0", true, true));
    assertFalse(AccountSession.cachedDeveloper("admin:1", true, true));
    assertFalse(AccountSession.cachedDeveloper("member:0", true, true));
    assertFalse(AccountSession.cachedDeveloper("developer:1", true, true));
    assertFalse(AccountSession.cachedDeveloper("developer:0", true, false));
    assertTrue(AccountSession.cachedDeveloper("developer:0", true, true));
    assertTrue(AccountSession.cachedDeveloper("developer:0", false, false));
  }

  @Test
  public void adminAccountListHasMorePagesAndProtectedAccountsAreReadOnly() throws Exception {
    ActivityController<AdminAccountsActivity> controller =
        Robolectric.buildActivity(AdminAccountsActivity.class).create();
    AdminAccountsActivity activity = controller.get();
    try {
      ViewGroup content = ReflectionHelpers.getField(activity, "body");
      JSONObject member = new JSONObject().put("id", "member").put("username", "sample-member")
          .put("role_label", "Thành viên").put("can_manage", true).put("mode", "paid");
      JSONObject protectedAccount = new JSONObject().put("id", "developer").put("username", "sample-dev")
          .put("role_label", "Nhà phát triển").put("can_manage", false);
      JSONArray accounts = new JSONArray().put(member).put(protectedAccount);
      ReflectionHelpers.callInstanceMethod(activity, "renderList",
          from(JSONArray.class, accounts), from(String.class, ""), from(int.class, 30),
          from(int.class, 60));
      List<String> buttons = collectButtons(content);
      assertTrue(buttons.contains("Trang trước"));
      assertTrue(buttons.contains("Trang sau"));
      assertTrue(buttons.contains("sample-dev · Nhà phát triển · Chỉ xem"));
      ReflectionHelpers.callInstanceMethod(activity, "renderDetail",
          from(JSONObject.class, protectedAccount));
      assertEquals(java.util.Collections.singletonList("Quay lại danh sách"), collectButtons(content));
      ReflectionHelpers.callInstanceMethod(activity, "renderDetail", from(JSONObject.class, member));
      buttons = collectButtons(content);
      assertTrue(buttons.contains("Kích hoạt gói"));
      assertTrue(buttons.contains("Đặt lại mật khẩu"));
      assertTrue(buttons.contains("Khóa tài khoản"));
      assertFalse(buttons.contains("Phân quyền vai trò"));
    } finally {
      controller.destroy();
    }
  }

  private static List<String> collectButtons(View root) {
    List<String> labels = new ArrayList<>();
    if (root instanceof Button) {
      labels.add(((Button) root).getText().toString());
    }
    if (root instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) root;
      for (int i = 0; i < group.getChildCount(); i++) {
        labels.addAll(collectButtons(group.getChildAt(i)));
      }
    }
    return labels;
  }
}
