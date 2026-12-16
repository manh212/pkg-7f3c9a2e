package com.google.android.accessibility.talkback;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class MainProcessBootstrapProviderTest {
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
