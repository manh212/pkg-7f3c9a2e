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
  @Test public void attestationRetriesOnlyOnServerRequestAfterFirstSend() {
    assertTrue(AccountSession.shouldSendAttestation(false, true, false));
    assertTrue(AccountSession.shouldSendAttestation(true, false, false));
    assertFalse(AccountSession.shouldSendAttestation(true, true, false));
    assertTrue(AccountSession.shouldSendAttestation(true, true, true));
  }

  @Test public void renewalKeepsSessionProofAndRespectsBodyLimit() throws Exception {
    org.json.JSONObject data = new org.json.JSONObject().put("signature", "proof");
    assertFalse(AccountSession.attachRenewal(data, null));
    assertFalse(AccountSession.attachRenewal(data, new org.json.JSONObject().put("chain", "á".repeat(5000))));
    assertFalse(data.has("renewal"));
    assertEquals("proof", data.getString("signature"));
    assertTrue(AccountSession.attachRenewal(data, new org.json.JSONObject().put("link", "link")));
    assertFalse(data.has("attestation_chain"));
    assertEquals("link", data.getJSONObject("renewal").getString("link"));
    assertTrue(AccountSession.denialMessage("certificate_expired", 403).contains("Chứng chỉ"));
    assertTrue(AccountSession.denialMessage("boot_unverified", 403).contains("khởi động"));
    assertTrue(AccountSession.denialMessage("package_mismatch", 403).contains("gói"));
    assertTrue(AccountSession.denialMessage("signer_mismatch", 403).contains("chữ ký"));
  }

  @Test public void registrationUsesOnlyFreshRenewalWhenRequested() throws Exception {
    org.json.JSONObject data = new org.json.JSONObject().put("signature", "account-proof");
    org.json.JSONObject renewal = new org.json.JSONObject().put("chain", "new-chain");
    assertTrue(AccountSession.attachRequestedRenewal(data, renewal, "register"));
    assertEquals("account-proof", data.getString("signature"));
    assertEquals("new-chain", data.getJSONObject("renewal").getString("chain"));
    assertFalse(data.has("attestation_chain"));
    assertFalse(data.has("renewal_unavailable"));
  }

  @Test public void registrationDoesNotSubmitWithoutRequestedFreshProof() throws Exception {
    org.json.JSONObject data = new org.json.JSONObject().put("signature", "account-proof");
    for (org.json.JSONObject renewal : new org.json.JSONObject[] {
        null, new org.json.JSONObject().put("chain", "á".repeat(5000))}) {
      try {
        AccountSession.attachRequestedRenewal(data, renewal, "register");
        fail("Missing or oversized renewal must not submit registration");
      } catch (java.io.IOException retry) {
        assertTrue(AccountSession.connectionFailure(retry).contains("phần cứng"));
      }
      assertFalse(data.has("renewal"));
      assertEquals("account-proof", data.getString("signature"));
    }
    assertFalse(AccountSession.attachRequestedRenewal(data, null, "login"));
    assertFalse(data.has("renewal_unavailable"));
    assertFalse(AccountSession.attachRequestedRenewal(data, null, "session"));
    assertTrue(data.getBoolean("renewal_unavailable"));
  }

  @Test public void modelCleanupPreservesPersonalData() throws Exception {
    java.io.File root = java.nio.file.Files.createTempDirectory("models").toFile();
    for (String path : new String[] {"local-tts/manual-runtime-profiles.json", "models/personal.onnx",
        "assistant_voice/personal.wav", "assistant_voice/kokoro_vi.onnx.part", "recognition-models-v1/objects.tflite"}) {
      java.io.File file = new java.io.File(root, path);
      file.getParentFile().mkdirs();
      assertTrue(file.createNewFile());
    }
    PluginLicenseVault.purgeManagedFiles(root);
    assertTrue(new java.io.File(root, "local-tts/manual-runtime-profiles.json").isFile());
    assertTrue(new java.io.File(root, "models/personal.onnx").isFile());
    assertTrue(new java.io.File(root, "assistant_voice/personal.wav").isFile());
    assertFalse(new java.io.File(root, "assistant_voice/kokoro_vi.onnx.part").exists());
    assertFalse(new java.io.File(root, "recognition-models-v1/objects.tflite").exists());
    assertTrue(AccountSession.denialMessage("expired", 403).contains("ngày giờ"));
    assertFalse(AccountSession.denialMessage("untrusted", 403).contains("untrusted"));
  }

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
