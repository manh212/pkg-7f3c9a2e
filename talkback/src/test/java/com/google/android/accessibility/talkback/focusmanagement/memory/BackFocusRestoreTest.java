package com.google.android.accessibility.talkback.focusmanagement.memory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import com.google.android.accessibility.test.FlaggedNodeShadow;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
public class BackFocusRestoreTest {

  private static AccessibilityNodeInfoCompat makeNode(
      AccessibilityNodeInfoCompat parent, String cls, String text, Rect bounds) {
    AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain();
    info.setPackageName("com.example.app");
    info.setClassName(cls);
    info.setVisibleToUser(true);
    info.setEnabled(true);
    info.setFocusable(true);
    info.setClickable(true);
    info.setText(text);
    info.setBoundsInScreen(bounds);
    if (parent != null) {
      shadowOf(parent.unwrap()).addChild(info);
    }
    return AccessibilityNodeInfoCompat.wrap(info);
  }

  @Test
  @Config(sdk = 34, shadows = FlaggedNodeShadow.class)
  public void findBestMatch_rejectsAmbiguousPrimaryTokenTie() {
    AccessibilityNodeInfoCompat root =
        makeNode(null, "android.widget.FrameLayout", "", new Rect(0, 0, 1080, 2400));
    root.setFocusable(false);
    root.setClickable(false);

    AccessibilityNodeInfoCompat original =
        makeNode(root, "android.widget.Button", "Nhóm. Cuộc trò chuyện cũ", new Rect(0, 200, 1080, 350));
    FocusTargetFingerprint fp = FocusTargetFingerprint.capture(original, 1000L);
    assertNotNull(fp);

    // Rebuild tree without the exact original item, leaving two unrelated items sharing the same
    // primaryToken ("nhóm"): findBestMatch must return null rather than jumping to the wrong one.
    AccessibilityNodeInfoCompat newRoot =
        makeNode(null, "android.widget.FrameLayout", "", new Rect(0, 0, 1080, 2400));
    newRoot.setFocusable(false);
    newRoot.setClickable(false);
    makeNode(newRoot, "android.widget.Button", "Nhóm. Tin mới 1", new Rect(0, 200, 1080, 350));
    makeNode(newRoot, "android.widget.Button", "Nhóm. Tin mới 2", new Rect(0, 360, 1080, 510));

    assertNull(fp.findBestMatch(newRoot));
  }

  @Test
  @Config(sdk = 34, shadows = FlaggedNodeShadow.class)
  public void recordPreCaptured_andArmPendingRestore_preserveFastTapTarget() {
    ScreenFocusMemoryStore store = new ScreenFocusMemoryStore();
    FocusRestoreCoordinator coordinator = new FocusRestoreCoordinator(store);

    AccessibilityNodeInfoCompat root =
        makeNode(null, "android.widget.FrameLayout", "", new Rect(0, 0, 1080, 2400));
    root.setFocusable(false);
    root.setClickable(false);
    AccessibilityNodeInfoCompat header =
        makeNode(root, "android.widget.TextView", "Hộp thư đến", new Rect(0, 0, 1080, 150));
    header.setHeading(true);
    AccessibilityNodeInfoCompat item =
        makeNode(root, "android.widget.Button", "Hóa đơn tháng 11", new Rect(0, 300, 1080, 450));

    FocusTargetFingerprint preCaptured = FocusTargetFingerprint.capture(item, 5000L);
    store.recordPreCaptured(root, preCaptured, /* screenState= */ null, /* windowId= */ 7, 5000L);

    SemanticScreenKey key = SemanticScreenKey.create(root, /* screenState= */ null, /* windowId= */ 7);
    assertNotNull(key);
    assertTrue(coordinator.armPendingRestore(key, 5100L));
    assertTrue(coordinator.hasPendingRestore(5150L));

    AccessibilityNodeInfoCompat restored = store.findRestoreNode(root, /* screenState= */ null, /* windowId= */ 7);
    assertNotNull(restored);
    assertEquals("Hóa đơn tháng 11", restored.getText().toString());

    coordinator.cancelOnUserInteraction();
    assertFalse(coordinator.hasPendingRestore(5200L));
  }

  @Test
  @Config(sdk = 34, shadows = FlaggedNodeShadow.class)
  public void olderBackgroundRecordCannotReplaceNewerFocusMemory() {
    ScreenFocusMemoryStore store = new ScreenFocusMemoryStore();
    AccessibilityNodeInfoCompat root =
        makeNode(null, "android.widget.FrameLayout", "", new Rect(0, 0, 1080, 2400));
    AccessibilityNodeInfoCompat item =
        makeNode(root, "android.widget.Button", "Hóa đơn", new Rect(0, 300, 1080, 450));
    FocusTargetFingerprint fingerprint = FocusTargetFingerprint.capture(item, 5000L);
    assertNotNull(fingerprint);
    SemanticScreenKey key = store.recordPreCaptured(root, fingerprint, null, 7, 5000L);
    assertNotNull(key);
    assertNull(store.recordPreCaptured(root, fingerprint, null, 7, 4000L));
    assertEquals(5000L, store.lookupExact(key).updatedAtUptimeMs);
  }

  @Test
  @Config(sdk = 34, shadows = FlaggedNodeShadow.class)
  public void pendingRestoreCannotMigrateToAnUnrelatedScreen() {
    ScreenFocusMemoryStore store = new ScreenFocusMemoryStore();
    FocusRestoreCoordinator coordinator = new FocusRestoreCoordinator(store, 900L);
    AccessibilityNodeInfoCompat root =
        makeNode(null, "android.widget.FrameLayout", "", new Rect(0, 0, 1080, 2400));
    AccessibilityNodeInfoCompat item =
        makeNode(root, "android.widget.Button", "Hóa đơn", new Rect(0, 300, 1080, 450));
    SemanticScreenKey current = store.recordUnconditionally(root, item, null, 7, 5000L);
    assertNotNull(current);
    SemanticScreenKey previous = new SemanticScreenKey("other.app", "old", "", "", -1);
    assertTrue(coordinator.armPendingRestore(previous, 5100L, true));
    assertNull(coordinator.tryResolvePreparedScreen(root, item, current, 7, 5200L));
    assertFalse(coordinator.hasPendingRestore());
  }

  @Test
  @Config(sdk = 34, shadows = FlaggedNodeShadow.class)
  public void preparedMatchIsDiscardedWhenMemoryChanges() {
    ScreenFocusMemoryStore store = new ScreenFocusMemoryStore();
    FocusRestoreCoordinator coordinator = new FocusRestoreCoordinator(store);
    AccessibilityNodeInfoCompat root =
        makeNode(null, "android.widget.FrameLayout", "", new Rect(0, 0, 1080, 2400));
    AccessibilityNodeInfoCompat old =
        makeNode(root, "android.widget.Button", "Cũ", new Rect(0, 300, 1080, 450));
    AccessibilityNodeInfoCompat newer =
        makeNode(root, "android.widget.Button", "Mới", new Rect(0, 450, 1080, 600));
    AccessibilityNodeInfoCompat landing =
        makeNode(root, "android.widget.Button", "Khác", new Rect(0, 600, 1080, 750));
    SemanticScreenKey key = store.recordUnconditionally(root, old, null, 7, 5000L);
    assertNotNull(key);
    FocusRestoreCoordinator.PreparedMatch match =
        coordinator.prepareVisibleMatch(root, landing, key, false);
    assertNotNull(match.entry());
    assertNotNull(store.recordUnconditionally(root, newer, null, 7, 5100L));
    assertNull(coordinator.tryResolvePreparedScreen(root, landing, key, 7, 5200L, match));
  }

  @Test
  @Config(sdk = 34, shadows = FlaggedNodeShadow.class)
  public void ensureRestoreTargetVisible_performsShowOnScreenWhenHidden() {
    AccessibilityNodeInfo visibleInfo = AccessibilityNodeInfo.obtain();
    visibleInfo.setVisibleToUser(true);
    assertTrue(
        ScreenFocusMemoryStore.ensureRestoreTargetVisible(
            AccessibilityNodeInfoCompat.wrap(visibleInfo)));

    final boolean[] showCalled = {false};
    final boolean[] visibleState = {false};
    AccessibilityNodeInfoCompat hiddenNode =
        new AccessibilityNodeInfoCompat(AccessibilityNodeInfo.obtain()) {
          @Override
          public boolean isVisibleToUser() {
            return visibleState[0];
          }

          @Override
          public boolean performAction(int action) {
            if (action == AccessibilityActionCompat.ACTION_SHOW_ON_SCREEN.getId()) {
              showCalled[0] = true;
              visibleState[0] = true;
              return true;
            }
            return false;
          }

          @Override
          public boolean refresh() {
            return true;
          }
        };

    assertTrue(ScreenFocusMemoryStore.ensureRestoreTargetVisible(hiddenNode));
    assertTrue(showCalled[0]);

    AccessibilityNodeInfoCompat stuckHidden =
        new AccessibilityNodeInfoCompat(AccessibilityNodeInfo.obtain()) {
          @Override
          public boolean isVisibleToUser() {
            return false;
          }

          @Override
          public boolean performAction(int action) {
            return false;
          }
        };

    assertFalse(ScreenFocusMemoryStore.ensureRestoreTargetVisible(stuckHidden));
  }

  @Test
  @Config(sdk = 34, shadows = FlaggedNodeShadow.class)
  public void recordForKey_storesPreCapturedTargetForFastTransitionFallback() {
    ScreenFocusMemoryStore store = new ScreenFocusMemoryStore();
    SemanticScreenKey key =
        new SemanticScreenKey("com.example.app", "danh sách", "", "hdr:tin nhắn", -1);
    AccessibilityNodeInfoCompat root =
        makeNode(null, "android.widget.FrameLayout", "", new Rect(0, 0, 1080, 2400));
    root.setFocusable(false);
    root.setClickable(false);
    AccessibilityNodeInfoCompat item =
        makeNode(root, "android.widget.Button", "Cuộc trò chuyện A", new Rect(0, 300, 1080, 450));
    FocusTargetFingerprint fp = FocusTargetFingerprint.capture(item, 6000L);
    assertNotNull(fp);

    assertEquals(key, store.recordForKey(key, fp, 6000L));
    ScreenFocusMemoryStore.MemoryEntry entry = store.lookupExact(key);
    assertNotNull(entry);
    assertEquals("cuộc trò chuyện a", entry.fingerprint.getNormalizedLabel());
  }

  @Test
  @Config(sdk = 34, shadows = FlaggedNodeShadow.class)
  public void semanticScreenKey_capturesTrailingSelectedTabBeyondFirst160Nodes() {
    AccessibilityNodeInfoCompat root =
        makeNode(null, "android.widget.FrameLayout", "", new Rect(0, 0, 1080, 2400));
    root.setFocusable(false);
    root.setClickable(false);
    AccessibilityNodeInfoCompat content =
        makeNode(root, "android.widget.LinearLayout", "", new Rect(0, 0, 1080, 2200));
    content.setFocusable(false);
    content.setClickable(false);
    for (int i = 0; i < 180; i++) {
      AccessibilityNodeInfoCompat filler =
          makeNode(content, "android.view.View", "", new Rect(0, i * 10, 100, i * 10 + 10));
      filler.setFocusable(false);
      filler.setClickable(false);
    }
    AccessibilityNodeInfoCompat bottomNav =
        makeNode(root, "android.widget.FrameLayout", "", new Rect(0, 2200, 1080, 2400));
    bottomNav.setFocusable(false);
    bottomNav.setClickable(false);
    AccessibilityNodeInfoCompat tab =
        makeNode(bottomNav, "android.widget.Button", "Trang chủ", new Rect(0, 2200, 300, 2400));
    tab.setSelected(true);

    SemanticScreenKey key = SemanticScreenKey.create(root, null, 11);
    assertNotNull(key);
    assertTrue(key.getStructureSignature().contains("sel:trang chủ"));
  }

  @Test
  @Config(sdk = 34, shadows = FlaggedNodeShadow.class)
  public void findBestMatch_locatesTargetBeyondOld350NodeCap() {
    AccessibilityNodeInfoCompat root =
        makeNode(null, "android.widget.FrameLayout", "", new Rect(0, 0, 1080, 2400));
    root.setFocusable(false);
    root.setClickable(false);
    for (int i = 0; i < 400; i++) {
      AccessibilityNodeInfoCompat filler =
          makeNode(root, "android.view.View", "", new Rect(0, 0, 10, 10));
      filler.setFocusable(false);
      filler.setClickable(false);
    }
    AccessibilityNodeInfoCompat target =
        makeNode(root, "android.widget.Button", "Mục nằm sâu 401", new Rect(0, 1500, 1080, 1650));
    FocusTargetFingerprint fp = FocusTargetFingerprint.capture(target, 1000L);
    assertNotNull(fp);

    AccessibilityNodeInfoCompat found = fp.findBestMatch(root);
    assertNotNull(found);
    assertEquals("Mục nằm sâu 401", found.getText().toString());
  }
}
