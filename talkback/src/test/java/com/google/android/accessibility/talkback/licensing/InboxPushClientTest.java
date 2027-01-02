package com.google.android.accessibility.talkback.licensing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public final class InboxPushClientTest {
  @Test
  public void channelUsesHighPriorityAlertId() {
    assertEquals("meridian_inbox_alerts", InboxPushClient.CHANNEL_ID);
  }

  @Test
  public void shouldNotifyFiltersOnlyRelevantNewEvents() {
    assertTrue(InboxPushClient.shouldNotify(10L, 5L, "owner_chat"));
    assertTrue(InboxPushClient.shouldNotify(10L, 5L, "support_new"));
    assertTrue(InboxPushClient.shouldNotify(10L, 5L, "support_ticket"));
    assertTrue(InboxPushClient.shouldNotify(10L, 5L, "support_reply"));
    assertTrue(InboxPushClient.shouldNotify(10L, 5L, "support_status"));
    assertTrue(InboxPushClient.shouldNotify(10L, 5L, "forum_notice"));
    assertTrue(InboxPushClient.shouldNotify(10L, 5L, "role_updated"));
    assertTrue(InboxPushClient.shouldNotify(10L, 5L, "account_updated"));
    assertTrue(InboxPushClient.shouldNotify(10L, 5L, "sync_relay"));

    assertFalse(InboxPushClient.shouldNotify(10L, 10L, "owner_chat"));
    assertFalse(InboxPushClient.shouldNotify(3L, 5L, "owner_chat"));
    assertFalse(InboxPushClient.shouldNotify(0L, 0L, "owner_chat"));
    assertFalse(InboxPushClient.shouldNotify(10L, 5L, "announcement"));
    assertFalse(InboxPushClient.shouldNotify(10L, 5L, "broadcast"));
    assertFalse(InboxPushClient.shouldNotify(10L, 5L, ""));
    assertFalse(InboxPushClient.shouldNotify(10L, 5L, null));
  }

  @Test
  public void wsUrlFromOriginConvertsSchemeAndTrimsSlash() {
    assertEquals(
        "wss://103.161.173.225/api/v1/remote/ws",
        InboxPushClient.wsUrlFromOrigin("https://103.161.173.225/"));
    assertEquals(
        "ws://127.0.0.1:8080/api/v1/remote/ws",
        InboxPushClient.wsUrlFromOrigin("http://127.0.0.1:8080"));
    assertEquals("", InboxPushClient.wsUrlFromOrigin(""));
  }

  @Test
  public void nextBackoffMsIsBounded() {
    assertEquals(15_000L, InboxPushClient.nextBackoffMs(0));
    assertEquals(30_000L, InboxPushClient.nextBackoffMs(1));
    assertEquals(300_000L, InboxPushClient.nextBackoffMs(10));
  }

  @Test
  public void unsupportedInboxUsesFallbackCadenceWithoutChangingNormalBackoff() {
    assertTrue(InboxPushClient.isUnsupportedHandshake("err", "invalid_code"));
    assertFalse(InboxPushClient.isUnsupportedHandshake("err", "bad_hello"));
    assertFalse(InboxPushClient.isUnsupportedHandshake("inbox_ready", "invalid_code"));
    assertEquals(900_000L, InboxPushClient.reconnectDelayMs(0, true));
    assertEquals(900_000L, InboxPushClient.reconnectDelayMs(10, true));
    assertEquals(15_000L, InboxPushClient.reconnectDelayMs(0, false));
    assertEquals(300_000L, InboxPushClient.reconnectDelayMs(10, false));
  }
}
