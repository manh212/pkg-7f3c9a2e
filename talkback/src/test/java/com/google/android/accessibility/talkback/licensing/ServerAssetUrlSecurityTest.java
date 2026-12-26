package com.google.android.accessibility.talkback.licensing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.io.IOException;
import org.junit.Test;

public class ServerAssetUrlSecurityTest {
  private static final String ORIGIN = "https://example.com";

  @Test
  public void acceptsOnlyHttpsMeridianAssetUrlsAndResolvesInternalAlias() throws IOException {
    String path = "/api/v1/assets/blob/voice";
    assertEquals(ORIGIN + path, ServerAssetVault.validateAssetUrl(ORIGIN, ORIGIN + path));
    assertEquals(ORIGIN + path,
        ServerAssetVault.validateAssetUrl(ORIGIN, "https://vps.meridian.local" + path));
    for (String invalid : new String[] {
        "http://example.com" + path,
        "https://example.org" + path,
        "https://example.com.example.org" + path,
        "https://example.com:444" + path,
        "https://user@example.com" + path,
        "https://example.com/other",
        "https://vps.meridian.local.example.org" + path,
    }) {
      try {
        ServerAssetVault.validateAssetUrl(ORIGIN, invalid);
        fail("Accepted invalid protected asset URL");
      } catch (IOException expected) {
      }
    }
  }
}
