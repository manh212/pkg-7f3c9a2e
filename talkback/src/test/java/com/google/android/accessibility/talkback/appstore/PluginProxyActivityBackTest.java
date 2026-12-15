package com.google.android.accessibility.talkback.appstore;

import static org.junit.Assert.assertEquals;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public final class PluginProxyActivityBackTest {
  @Test
  public void delegateConsumesOneBackWithoutLeavingTheActivity() {
    AtomicInteger handled = new AtomicInteger();
    AtomicInteger platform = new AtomicInteger();
    AtomicInteger other = new AtomicInteger();
    PluginProxyActivity.dispatchPluginBack(
        delegate(handled, true), hostedApp(other, true), platform::incrementAndGet);

    assertEquals(1, handled.get());
    assertEquals(0, platform.get());
    assertEquals(0, other.get());
  }

  @Test
  public void unhandledDelegateFallsBackExactlyOnce() {
    AtomicInteger handled = new AtomicInteger();
    AtomicInteger platform = new AtomicInteger();
    PluginProxyActivity.dispatchPluginBack(
        delegate(handled, false), null, platform::incrementAndGet);

    assertEquals(1, handled.get());
    assertEquals(1, platform.get());
  }

  @Test
  public void hostedAppCanConsumeBackAndOnlyRootFallsThrough() {
    AtomicInteger hosted = new AtomicInteger();
    AtomicInteger platform = new AtomicInteger();
    PluginProxyActivity.dispatchPluginBack(
        null, hostedApp(hosted, true), platform::incrementAndGet);
    PluginProxyActivity.dispatchPluginBack(
        null, hostedApp(hosted, false), platform::incrementAndGet);
    PluginProxyActivity.dispatchPluginBack(null, null, platform::incrementAndGet);

    assertEquals(2, hosted.get());
    assertEquals(2, platform.get());
  }

  private static PluginActivityDelegate delegate(AtomicInteger calls, boolean consumed) {
    return new PluginActivityDelegate() {
      @Override
      public void onCreate(Activity host, Bundle savedInstanceState) {}

      @Override
      public boolean onBackPressed() {
        calls.incrementAndGet();
        return consumed;
      }
    };
  }

  private static PluginAppHost hostedApp(AtomicInteger calls, boolean consumed) {
    return new PluginAppHost() {
      @Override
      public View onCreateView(Activity host, Bundle savedInstanceState) {
        throw new UnsupportedOperationException();
      }

      @Override
      public boolean onBackPressed() {
        calls.incrementAndGet();
        return consumed;
      }
    };
  }
}
