package com.google.android.accessibility.talkback.selector;

import static com.google.android.accessibility.talkback.selector.SelectorController.Setting.ACTIONS;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor;
import com.google.android.accessibility.talkback.menurules.NodeMenuRuleCreator;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ActionsSettingTest {

  private Context context;
  private SharedPreferences prefs;
  private AccessibilityNodeInfoCompat keyboardEditingNode;
  private ActionsSetting setting;

  @Before
  public void setUp() {
    context = RuntimeEnvironment.getApplication();
    FormFactorUtils.initialize(context);
    prefs = SharedPreferencesUtils.getSharedPreferences(context);
    prefs.edit().clear().commit();
    AccessibilityFocusMonitor focusMonitor =
        new AccessibilityFocusMonitor(null, null, null) {
          @Override
          public @Nullable AccessibilityNodeInfoCompat getEditingNodeFromFocusedKeyboard(
              AccessibilityNodeInfoCompat accessibilityFocusNode) {
            return keyboardEditingNode;
          }
        };
    NodeMenuRuleCreator nodeMenuRuleCreator =
        new NodeMenuRuleCreator(null, feedback -> false, null, focusMonitor, null) {
          @Override
          public boolean hasActionMenuItem(Context context, AccessibilityNodeInfoCompat node) {
            return true;
          }
        };
    setting = new ActionsSetting(nodeMenuRuleCreator, focusMonitor);
  }

  @Test
  public void editTextActivatesWhenActionsAreEnabled() {
    setActionsEnabled(true);

    assertTrue(setting.shouldActivateSetting(context, editTextNode()));
  }

  @Test
  public void editTextDoesNotActivateWhenActionsAreDisabled() {
    setActionsEnabled(false);

    assertFalse(setting.shouldActivateSetting(context, editTextNode()));
  }

  @Test
  public void keyboardFocusDoesNotActivateActionsForEditingNode() {
    setActionsEnabled(true);
    keyboardEditingNode = editTextNode();

    assertFalse(setting.shouldActivateSetting(context, editTextNode()));
  }

  private void setActionsEnabled(boolean enabled) {
    prefs.edit().putBoolean(context.getString(ACTIONS.prefKeyResId), enabled).commit();
  }

  private static AccessibilityNodeInfoCompat editTextNode() {
    AccessibilityNodeInfo node = AccessibilityNodeInfo.obtain();
    node.setClassName("android.widget.EditText");
    node.setEditable(true);
    return AccessibilityNodeInfoCompat.wrap(node);
  }
}

