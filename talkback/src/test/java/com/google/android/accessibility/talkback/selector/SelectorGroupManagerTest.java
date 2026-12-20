/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations
 * under the License.
 */

package com.google.android.accessibility.talkback.selector;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SelectorGroupManagerTest {
  private Context context;
  private SharedPreferences prefs;

  @Before
  public void setUp() {
    context = RuntimeEnvironment.getApplication();
    FormFactorUtils.initialize(context);
    prefs = SharedPreferencesUtils.getSharedPreferences(context);
    prefs.edit().clear().commit();
  }

  @Test
  public void saveGroupsAllowsAnItemAssignedToMoreThanOneGroup() {
    assertTrue(
        SelectorGroupManager.saveGroups(
            context,
            List.of(
                new SelectorGroupManager.Group(
                    "first", "First", true, List.of("one", "shared")),
                new SelectorGroupManager.Group(
                    "second", "Second", true, List.of("shared", "two")))));
    assertTrue(SelectorGroupManager.getGroups(context).get(0).items.contains("shared"));
    assertTrue(SelectorGroupManager.getGroups(context).get(1).items.contains("shared"));
  }

  @Test
  public void addingExistingItemToAnotherGroupPreservesOriginalGroup() {
    assertTrue(SelectorGroupManager.saveGroups(
        context,
        List.of(
            new SelectorGroupManager.Group("first", "First", true, List.of("shared")),
            new SelectorGroupManager.Group("second", "Second", true, List.of("other")))));
    assertTrue(SelectorGroupManager.addItem(context, "second", "shared"));
    assertTrue(SelectorGroupManager.getGroups(context).get(0).items.contains("shared"));
    assertTrue(SelectorGroupManager.getGroups(context).get(1).items.contains("shared"));
    assertFalse(SelectorGroupManager.addItem(context, "second", "shared"));
  }

  @Test
  public void creatingGroupCopiesItemsInsteadOfMovingThem() {
    assertTrue(SelectorGroupManager.saveGroups(
        context, List.of(
            new SelectorGroupManager.Group("first", "First", true, List.of("shared")))));
    assertTrue(SelectorGroupManager.addGroup(context, "Another", List.of("shared")));
    List<SelectorGroupManager.Group> groups = SelectorGroupManager.getGroups(context);
    assertEquals(2, groups.size());
    assertTrue(groups.get(0).items.contains("shared"));
    assertTrue(groups.get(1).items.contains("shared"));
  }

  @Test
  public void removingItemFromOneGroupPreservesOtherGroup() {
    assertTrue(SelectorGroupManager.saveGroups(
        context,
        List.of(
            new SelectorGroupManager.Group("first", "First", true, List.of("shared", "one")),
            new SelectorGroupManager.Group("second", "Second", true, List.of("shared", "two")))));
    assertTrue(SelectorGroupManager.removeItem(context, "second", "shared"));
    assertTrue(SelectorGroupManager.getGroups(context).get(0).items.contains("shared"));
    assertFalse(SelectorGroupManager.getGroups(context).get(1).items.contains("shared"));
  }

  @Test
  public void defaultGroupsUseThreeBeginnerFriendlyGroupsWithReadingDefault() {
    SelectorGroupManager.ensureInitialized(context);
    List<SelectorGroupManager.Group> groups = SelectorGroupManager.getGroups(context);
    assertEquals(3, groups.size());
    assertEquals("reading", groups.get(0).id);
    assertEquals("special", groups.get(1).id);
    assertEquals("web", groups.get(2).id);
    assertEquals("reading", SelectorGroupManager.currentGroupId(context));
    assertEquals(
        SelectorGroupManager.itemId(context, SelectorController.Setting.GRANULARITY_CHARACTERS),
        groups.get(0).items.get(0));
    assertEquals(
        SelectorGroupManager.itemId(context, SelectorController.Setting.ACTIONS),
        groups.get(0).items.get(groups.get(0).items.size() - 1));
    assertEquals(7, groups.get(0).items.size());
    assertEquals(6, groups.get(1).items.size());
    assertEquals(5, groups.get(2).items.size());
  }

  @Test
  public void speechChannelCanBeAddedToReadingGroupWithItsSpokenName() {
    SelectorGroupManager.ensureInitialized(context);
    String speechChannel =
        SelectorGroupManager.itemId(context, SelectorController.Setting.SPEECH_STREAM);
    assertEquals(
        context.getString(R.string.title_pref_speech_stream),
        SelectorGroupManager.availableItems(context).stream()
            .filter(item -> item.id.equals(speechChannel))
            .findFirst()
            .orElseThrow()
            .title.toString());

    assertTrue(SelectorGroupManager.addItem(context, "special", speechChannel));
    List<SelectorGroupManager.Group> groups = SelectorGroupManager.getGroups(context);
    assertTrue(groups.stream()
        .anyMatch(group -> group.id.equals("special")
            && group.items.contains(speechChannel)));
  }

  @Test
  public void speechVolumeAndChannelAreSeparateControlsInTheSameGroup() {
    SelectorGroupManager.ensureInitialized(context);
    String speechVolume =
        SelectorGroupManager.itemId(context, SelectorController.Setting.SPEECH_VOLUME);
    String speechChannel =
        SelectorGroupManager.itemId(context, SelectorController.Setting.SPEECH_STREAM);
    assertFalse(speechVolume.equals(speechChannel));
    assertEquals(
        context.getString(R.string.title_pref_speech_volume),
        SelectorGroupManager.availableItems(context).stream()
            .filter(item -> item.id.equals(speechVolume))
            .findFirst()
            .orElseThrow()
            .title.toString());
    assertTrue(SelectorGroupManager.addItem(context, "special", speechChannel));
    assertTrue(SelectorGroupManager.getGroups(context).stream()
        .anyMatch(group -> group.id.equals("special")
            && group.items.containsAll(List.of(speechVolume, speechChannel))));
  }

  @Test
  public void modeTwoKeepsSelectedGroupWhenStartingFromDefaultNavigation() {
    assertTrue(SelectorGroupManager.isSupported());
    SelectorGroupManager.ensureInitialized(context);
    String defaultNavigation = context.getString(
        SelectorController.Setting.GRANULARITY_DEFAULT.prefKeyResId);
    String readingGroup = SelectorGroupManager.getGroups(context).stream()
        .filter(group -> group.enabled && !group.items.contains(defaultNavigation))
        .findFirst().orElseThrow().id;
    prefs.edit()
        .putString(context.getString(SelectorGroupManager.CURRENT_GROUP_KEY_RES), readingGroup)
        .putString(context.getString(R.string.pref_current_selector_setting_key),
            context.getString(SelectorController.Setting.GRANULARITY_DEFAULT.prefValueResId))
        .putString(NavigationMode.PREF_KEY, "2")
        .commit();

    assertFalse(SelectorGroupManager.currentGroupItems(context).contains(defaultNavigation));
    SelectorGroupManager.ensureInitialized(context);
    assertEquals(readingGroup, SelectorGroupManager.currentGroupId(context));
  }

  @Test
  public void initializationPreservesSharedItemsInEveryGroup() {
    assertTrue(SelectorGroupManager.isSupported());
    String item = context.getString(R.string.pref_selector_granularity_characters_key);
    String initializedKey = context.getString(R.string.pref_selector_navigation_groups_initialized_key);
    String groupsKey = context.getString(R.string.pref_selector_navigation_groups_key);
    prefs.edit()
        .putBoolean(initializedKey, true)
        .putString(
            groupsKey,
            "[{\"id\":\"reading\",\"name\":\"Reading\",\"enabled\":true,\"items\":[\""
                + item
                + "\",\"reading_only\"]},{\"id\":\"user\",\"name\":\"Mine\",\"enabled\":true,\"items\":[\""
                + item
                + "\",\"user_only\"]}]")
        .commit();

    SelectorGroupManager.ensureInitialized(context);

    List<SelectorGroupManager.Group> groups = SelectorGroupManager.getGroups(context);
    assertTrue(
        groups.stream()
            .filter(group -> group.id.equals(SelectorGroupManager.USER_GROUP_ID))
            .findFirst()
            .orElseThrow()
            .items.contains(item));
    assertTrue(
        groups.stream()
            .filter(group -> group.id.equals("reading"))
            .findFirst()
            .orElseThrow()
            .items.contains(item));
    assertEquals(
        2L,
        groups.stream().flatMap(group -> group.items.stream()).filter(item::equals).count());
  }
  @Test
  public void removingLastItemAutomaticallyDeletesGroupButPreservesSharedItem() {
    assertTrue(SelectorGroupManager.saveGroups(
        context, List.of(
            new SelectorGroupManager.Group("first", "First", true, List.of("shared")),
            new SelectorGroupManager.Group("second", "Second", true, List.of("shared", "other")))));

    assertTrue(SelectorGroupManager.removeItem(context, "first", "shared"));

    List<SelectorGroupManager.Group> groups = SelectorGroupManager.getGroups(context);
    assertEquals(1, groups.size());
    assertEquals("second", groups.get(0).id);
    assertTrue(groups.get(0).items.contains("shared"));
  }

  @Test
  public void removingOnlyItemFromOnlyGroupIsRejected() {
    assertTrue(SelectorGroupManager.saveGroups(context, List.of(
        new SelectorGroupManager.Group("only", "Only", true, List.of("one")))));

    assertFalse(SelectorGroupManager.removeItem(context, "only", "one"));
    assertEquals(1, SelectorGroupManager.getGroups(context).size());
  }

  @Test
  public void deletingLastEnabledGroupByRemovingItemIsRejected() {
    assertTrue(SelectorGroupManager.saveGroups(context, List.of(
        new SelectorGroupManager.Group("enabled", "Enabled", true, List.of("one")),
        new SelectorGroupManager.Group("disabled", "Disabled", false, List.of("other")))));

    assertFalse(SelectorGroupManager.removeItem(context, "enabled", "one"));
    assertEquals(2, SelectorGroupManager.getGroups(context).size());
  }

  @Test
  public void removingLastItemFromDisabledGroupAutomaticallyDeletesIt() {
    assertTrue(SelectorGroupManager.saveGroups(context, List.of(
        new SelectorGroupManager.Group("enabled", "Enabled", true, List.of("one")),
        new SelectorGroupManager.Group("disabled", "Disabled", false, List.of("other")))));

    assertTrue(SelectorGroupManager.removeItem(context, "disabled", "other"));
    assertEquals(1, SelectorGroupManager.getGroups(context).size());
  }

  @Test
  public void creatingGroupRejectsDuplicateNameIgnoringCaseAndSurroundingSpaces() {
    assertTrue(SelectorGroupManager.saveGroups(context, List.of(
        new SelectorGroupManager.Group("first", "Văn bản", true, List.of("one")))));

    assertTrue(SelectorGroupManager.isNameTaken(context, "  VĂN BẢN  ", ""));
    assertFalse(SelectorGroupManager.addGroup(context, "văn bản", List.of("one")));
    assertEquals(1, SelectorGroupManager.getGroups(context).size());
  }

  @Test
  public void nameCheckExcludesGroupBeingRenamed() {
    assertTrue(SelectorGroupManager.saveGroups(context, List.of(
        new SelectorGroupManager.Group("first", "First", true, List.of("one")),
        new SelectorGroupManager.Group("second", "Second", true, List.of("two")))));

    assertFalse(SelectorGroupManager.isNameTaken(context, " first ", "first"));
    assertTrue(SelectorGroupManager.isNameTaken(context, "SECOND", "first"));
  }

}
