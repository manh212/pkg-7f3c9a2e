package com.google.android.accessibility.talkback.selector;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import com.google.android.accessibility.talkback.keyboard.BrowseModeApps;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import java.util.Arrays;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ReadingControlMemoryTest {
  private SharedPreferences prefs;
  private ReadingControlMemory memory;

  @Before
  public void setUp() {
    Context context = RuntimeEnvironment.getApplication();
    prefs = SharedPreferencesUtils.getSharedPreferences(context);
    prefs.edit().clear().commit();
    memory = new ReadingControlMemory(prefs);
  }

  @Test
  public void saveWithModePersistsBeforeEnterForAlwaysAndPerAppButNotNone() {
    memory.save(BrowseModeApps.ALWAYS, "com.example.one", "basic", "words");
    assertTrue(memory.isSharedScope());
    assertTrue(memory.hasSavedGroup());
    assertEquals("basic", memory.group(""));
    assertEquals("words", memory.preferred("basic", ""));
    assertEquals("basic", prefs.getString("selector.shared/group", ""));
    assertEquals("words", prefs.getString("selector.shared/item/basic", ""));

    memory.invalidate();
    memory.save(BrowseModeApps.PER_APP, "com.example.two", "web", "headings");
    assertFalse(memory.isSharedScope());
    assertTrue(memory.hasSavedGroup());
    assertEquals("web", memory.group(""));
    assertEquals("headings", memory.preferred("web", ""));
    assertEquals("web", prefs.getString("selector.app.com.example.two/group", ""));
    assertEquals("headings", prefs.getString("selector.app.com.example.two/item/web", ""));

    memory.invalidate();
    memory.save(BrowseModeApps.NONE, "com.example.three", "basic", "lines");
    assertFalse(memory.isSharedScope());
    assertFalse(memory.hasSavedGroup());
    assertEquals("", memory.group(""));
    assertEquals("", prefs.getString("selector.app.com.example.three/group", ""));
  }

  @Test
  public void scopeAndSavedGroupReflectModeTransitions() {
    assertFalse(memory.isSharedScope());
    assertFalse(memory.hasSavedGroup());

    assertTrue(memory.enter("com.example.a", BrowseModeApps.PER_APP));
    assertFalse(memory.isSharedScope());
    assertFalse(memory.hasSavedGroup());

    memory.save("basic", "chars");
    assertTrue(memory.hasSavedGroup());

    assertTrue(memory.enter("com.example.b", BrowseModeApps.PER_APP));
    assertFalse(memory.isSharedScope());
    assertFalse(memory.hasSavedGroup());

    assertTrue(memory.enter("com.example.b", BrowseModeApps.ALWAYS));
    assertTrue(memory.isSharedScope());
    assertFalse(memory.hasSavedGroup());

    memory.save("nav", "links");
    assertTrue(memory.hasSavedGroup());

    assertTrue(memory.enter("com.example.b", BrowseModeApps.NONE));
    assertFalse(memory.isSharedScope());
    assertFalse(memory.hasSavedGroup());
  }

  @Test
  public void itemOrDefaultPrefersSavedThenPreferredDefaultThenFirst() {
    List<String> available = Arrays.asList("chars", "default", "words");
    assertTrue(memory.enter("com.example.app", BrowseModeApps.PER_APP));

    assertEquals("default", memory.itemOrDefault("basic", available, "default"));
    assertEquals("chars", memory.itemOrDefault("basic", available, "missing"));

    memory.save("basic", "words");
    assertEquals("words", memory.itemOrDefault("basic", available, "default"));

    memory.save("basic", "removed");
    assertEquals("default", memory.itemOrDefault("basic", available, "default"));
    assertEquals("chars", memory.itemOrDefault("basic", available, "also_missing"));
  }
}
