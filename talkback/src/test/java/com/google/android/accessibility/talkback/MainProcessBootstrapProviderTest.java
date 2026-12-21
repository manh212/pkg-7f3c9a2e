package com.google.android.accessibility.talkback;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner.class)
@org.robolectric.annotation.Config(application = android.app.Application.class, sdk = 34)
public final class MainProcessBootstrapProviderTest {
  @Test
  public void optionalStartupFailuresDoNotBlockTheNextStep() {
    boolean[] completed = {false};
    TalkBackApplication.runOptionalStep("settings", () -> { throw new ClassCastException(); });
    TalkBackApplication.runOptionalStep("plugin", () -> { throw new NoClassDefFoundError(); });
    TalkBackApplication.runOptionalStep("next", () -> completed[0] = true);
    assertTrue(completed[0]);
  }

  @Test
  public void androidEightUsesFrameworkProcessMarkerWithoutGuessingFromPackageName() {
    assertTrue(MainProcessBootstrapProvider.isMainProcess(26, "test.package", null, true));
    assertFalse(MainProcessBootstrapProvider.isMainProcess(26, "test.package", null, false));
    assertTrue(MainProcessBootstrapProvider.isMainProcess(27, "test.package", null, true));
    assertFalse(MainProcessBootstrapProvider.isMainProcess(27, "test.package", null, false));
  }

  @Test
  public void knownModernProcessNameTakesPriorityAndUnknownUsesOnlyMarker() {
    assertTrue(MainProcessBootstrapProvider.isMainProcess(35, "test.package", "test.package", false));
    assertFalse(MainProcessBootstrapProvider.isMainProcess(
        35, "test.package", "test.package:meridian_casio", true));
    assertFalse(MainProcessBootstrapProvider.isMainProcess(35, "test.package", null, false));
    assertTrue(MainProcessBootstrapProvider.isMainProcess(35, "test.package", null, true));
  }
}
