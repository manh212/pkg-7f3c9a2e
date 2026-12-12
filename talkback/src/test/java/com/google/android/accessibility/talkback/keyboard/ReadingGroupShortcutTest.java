package com.google.android.accessibility.talkback.keyboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.utils.FormFactorUtils;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ReadingGroupShortcutTest {
  @Before
  public void setUp() {
    FormFactorUtils.initialize(RuntimeEnvironment.getApplication());
  }

  @Test
  public void groupShortcutsCanBeAssignedButHaveNoDefaultKeys() {
    Context context = RuntimeEnvironment.getApplication();
    NewKeyComboModel model = new NewKeyComboModel(context, Keymap.SANDFLY);
    String previous = context.getString(R.string.keycombo_shortcut_reading_group_previous);
    String next = context.getString(R.string.keycombo_shortcut_reading_group_next);
    assertTrue(model.getKeyComboMap().containsKey(previous));
    assertTrue(model.getKeyComboMap().containsKey(next));
    assertEquals(KeyComboModel.KEY_COMBO_CODE_UNASSIGNED, model.getDefaultKeyCombo(previous).getKeyComboCode());
    assertEquals(KeyComboModel.KEY_COMBO_CODE_UNASSIGNED, model.getDefaultKeyCombo(next).getKeyComboCode());
    assertEquals("keycombo_shortcut_reading_group_previous", previous);
    assertEquals("keycombo_shortcut_reading_group_next", next);
  }

  @Test
  public void legacyLocalizedReadingGroupKeysAreMigratedToCanonicalAsciiKeys() {
    Context context = RuntimeEnvironment.getApplication();
    KeyComboPersister persister = new KeyComboPersister(context, Keymap.SANDFLY.persisterPrefix(Keymap.SANDFLY.sandFlyKey(context)));
    String legacyPrev = "Chuyển đến nhóm điều khiển đọc trước";
    String canonicalPrev = context.getString(R.string.keycombo_shortcut_reading_group_previous);
    persister.remove(canonicalPrev);
    KeyCombo assigned = new KeyCombo(android.view.KeyEvent.META_ALT_ON, KeyComboModel.NO_PREFIX_KEY_CODE, android.view.KeyEvent.KEYCODE_G, false);
    persister.saveKeyCombo(legacyPrev, assigned);

    NewKeyComboModel model = new NewKeyComboModel(context, Keymap.SANDFLY);
    assertEquals(assigned, model.getKeyComboMap().get(canonicalPrev));
    org.junit.Assert.assertFalse(persister.contains(legacyPrev));
  }
}
