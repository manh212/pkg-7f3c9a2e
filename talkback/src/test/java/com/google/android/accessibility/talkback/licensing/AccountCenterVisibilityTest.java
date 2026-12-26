package com.google.android.accessibility.talkback.licensing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

import android.view.View;
import android.widget.TextView;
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
      for (String role : new String[] {"member", "admin", "developer"}) {
        JSONObject me = new JSONObject().put("username", "sample").put("role", role)
            .put("capabilities", new JSONObject().put("developer_console", "developer".equals(role)));
        ReflectionHelpers.callInstanceMethod(activity, "renderCenter",
            from(JSONObject.class, me), from(JSONObject.class, null));
        assertEquals(View.GONE, status.getVisibility());
        assertTrue(status.getText().toString().isEmpty());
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
    } finally {
      controller.destroy();
    }
  }
}
