package com.google.android.accessibility.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.style.SuggestionSpan;
import android.view.textservice.SpellCheckerInfo;
import android.view.textservice.SpellCheckerSession;
import android.view.textservice.SpellCheckerSession.SpellCheckerSessionListener;
import android.view.textservice.TextInfo;
import android.view.textservice.TextServicesManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowLog;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, shadows = {
    SpellCheckerAvailabilityTest.UnavailableTextServices.class,
    SpellCheckerAvailabilityTest.SessionShadow.class})
public class SpellCheckerAvailabilityTest {
  private final List<SpellChecker> checks = new ArrayList<>();

  @Before
  public void setUp() {
    SpellChecker.setEnabled(true);
    SpellChecker.resetSessionAvailability();
    SpellChecker.updateCachedResult(null);
    UnavailableTextServices.requests = 0;
    UnavailableTextServices.enabled = true;
    UnavailableTextServices.available = false;
    UnavailableTextServices.creationHook = null;
    SessionShadow.requests = 0;
    SessionShadow.closes = 0;
    SessionShadow.failRequests = false;
    SessionShadow.failClose = false;
    SessionShadow.requestHook = null;
  }

  @After
  public void tearDown() {
    checks.forEach(check -> ReflectionHelpers.callInstanceMethod(check, "close"));
    UnavailableTextServices.creationHook = null;
    SessionShadow.requestHook = null;
    SpellChecker.setEnabled(true);
    SpellChecker.resetSessionAvailability();
    SpellChecker.updateCachedResult(null);
  }

  @Test
  public void unavailableSessionDoesNotRetryForEachWord() {
    assertFalse(check("first").perform());
    assertFalse(check("second").perform());
    assertFalse(check("third").perform());

    assertEquals(1, UnavailableTextServices.requests);
  }

  @Test
  public void sessionCanRecoverAfterTheRetryDelay() {
    assertFalse(check("first").perform());
    ShadowSystemClock.advanceBy(Duration.ofSeconds(31));
    UnavailableTextServices.available = true;
    assertTrue(check("second").perform());
    assertTrue(check("third").perform());

    assertEquals(3, UnavailableTextServices.requests);
    assertEquals(2, SessionShadow.requests);
  }

  @Test
  public void changedSpellCheckerSettingsAllowAnImmediateRetry() {
    UnavailableTextServices.enabled = false;
    assertFalse(check("first").perform());
    UnavailableTextServices.enabled = true;
    UnavailableTextServices.available = true;
    assertTrue(check("second").perform());

    assertEquals(2, UnavailableTextServices.requests);
  }

  @Test
  public void unavailableSessionPreservesExistingSuggestionsWithoutReportingATimeout() {
    Context context = RuntimeEnvironment.getApplication();
    SpannableString text = new SpannableString("helllo");
    SuggestionSpan suggestion =
        new SuggestionSpan(context, new String[] {"hello"}, SuggestionSpan.FLAG_MISSPELLED);
    text.setSpan(suggestion, 0, text.length(), SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE);

    assertSame(text, SpellChecker.getTextWithSuggestionSpans(context, text));
    assertSame(suggestion, text.getSpans(0, text.length(), SuggestionSpan.class)[0]);
    assertFalse(
        ShadowLog.getLogsForTag("SpellChecker").stream()
            .anyMatch(entry -> entry.msg.contains("timeout")));
  }

  @Test
  public void requestAndCloseFailuresAreContainedAndTheSessionIsDetached() {
    UnavailableTextServices.available = true;
    SessionShadow.failRequests = true;
    SessionShadow.failClose = true;
    SpellChecker failed = check("first");
    assertFalse(failed.perform());
    assertNull(ReflectionHelpers.getField(failed, "session"));
    assertEquals(1, SessionShadow.closes);
    ReflectionHelpers.callInstanceMethod(failed, "close");
    assertEquals(1, SessionShadow.closes);
    assertFalse(check("second").perform());
    assertEquals(1, UnavailableTextServices.requests);

    SpellChecker.resetSessionAvailability();
    SessionShadow.failRequests = false;
    SessionShadow.failClose = false;
    assertTrue(check("third").perform());
  }

  @Test
  public void resettingAvailabilityDoesNotWaitForSessionCreationOrKeepItsLateFailure()
      throws Exception {
    resetWhileProviderBlocked(true);
  }

  @Test
  public void resettingAvailabilityDoesNotWaitForSuggestionRequestOrKeepItsLateFailure()
      throws Exception {
    resetWhileProviderBlocked(false);
  }

  private void resetWhileProviderBlocked(boolean duringCreation) throws Exception {
    ExecutorService worker = Executors.newFixedThreadPool(2);
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    Runnable block = () -> awaitProviderRelease(entered, release);
    UnavailableTextServices.available = !duringCreation;
    UnavailableTextServices.creationHook = duringCreation ? block : null;
    SessionShadow.requestHook = duringCreation ? null : block;
    SessionShadow.failRequests = !duringCreation;
    SpellChecker pending = check("first");
    try {
      Future<Boolean> request = worker.submit(pending::perform);
      assertTrue(entered.await(2, TimeUnit.SECONDS));
      worker.submit(() -> {
        SpellChecker.setEnabled(false);
        SpellChecker.setEnabled(true);
      }).get(2, TimeUnit.SECONDS);
      UnavailableTextServices.creationHook = null;
      SessionShadow.requestHook = null;
      UnavailableTextServices.available = true;
      SessionShadow.failRequests = false;
      release.countDown();
      assertFalse(request.get(2, TimeUnit.SECONDS));
      assertTrue(check("second").perform());
    } finally {
      release.countDown();
      worker.shutdownNow();
      worker.awaitTermination(2, TimeUnit.SECONDS);
    }
  }

  @Test
  public void aLateFailureCannotReplaceAvailabilityForChangedSettings() throws Exception {
    ExecutorService worker = Executors.newSingleThreadExecutor();
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    UnavailableTextServices.enabled = false;
    UnavailableTextServices.creationHook = () -> awaitProviderRelease(entered, release);
    SpellChecker pending = check("first");
    try {
      Future<Boolean> request = worker.submit(pending::perform);
      assertTrue(entered.await(2, TimeUnit.SECONDS));
      UnavailableTextServices.enabled = true;
      UnavailableTextServices.available = true;
      UnavailableTextServices.creationHook = null;
      assertTrue(check("second").perform());
      release.countDown();
      assertFalse(request.get(2, TimeUnit.SECONDS));
      assertTrue(check("third").perform());
    } finally {
      release.countDown();
      worker.shutdownNow();
      worker.awaitTermination(2, TimeUnit.SECONDS);
    }
  }

  private static void awaitProviderRelease(CountDownLatch entered, CountDownLatch release) {
    entered.countDown();
    try {
      if (!release.await(5, TimeUnit.SECONDS)) {
        throw new IllegalStateException("Provider was not released");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  @Test
  public void anotherTextCanBeCheckedWhileARequestForTheSameConfigurationIsPending()
      throws Exception {
    ExecutorService worker = Executors.newSingleThreadExecutor();
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    UnavailableTextServices.available = true;
    SessionShadow.requestHook = () -> awaitProviderRelease(entered, release);
    SpellChecker pending = check("first");
    try {
      Future<Boolean> request = worker.submit(pending::perform);
      assertTrue(entered.await(2, TimeUnit.SECONDS));
      SessionShadow.requestHook = null;
      assertTrue(check("second").perform());
      release.countDown();
      assertTrue(request.get(2, TimeUnit.SECONDS));
      assertEquals(2, SessionShadow.requests);
    } finally {
      release.countDown();
      worker.shutdownNow();
      worker.awaitTermination(2, TimeUnit.SECONDS);
    }
  }

  private SpellChecker check(String text) {
    SpellChecker check = new SpellChecker(
        RuntimeEnvironment.getApplication(), text, new SpellChecker.SpellCheckingListener());
    checks.add(check);
    return check;
  }

  @Implements(TextServicesManager.class)
  public static class UnavailableTextServices {
    static volatile int requests;
    static volatile boolean enabled;
    static volatile boolean available;
    static volatile Runnable creationHook;

    @Implementation
    protected SpellCheckerSession newSpellCheckerSession(
        Bundle bundle, Locale locale, SpellCheckerSessionListener listener, boolean referToSettings) {
      requests++;
      boolean returnSession = available;
      Runnable hook = creationHook;
      if (hook != null) {
        hook.run();
      }
      return returnSession ? Shadow.newInstanceOf(SpellCheckerSession.class) : null;
    }

    @Implementation
    protected boolean isSpellCheckerEnabled() {
      return enabled;
    }

    @Implementation
    protected SpellCheckerInfo getCurrentSpellCheckerInfo() {
      return null;
    }
  }

  @Implements(SpellCheckerSession.class)
  public static class SessionShadow {
    static volatile int requests;
    static volatile int closes;
    static volatile boolean failRequests;
    static volatile boolean failClose;
    static volatile Runnable requestHook;

    @Implementation
    protected void getSentenceSuggestions(TextInfo[] textInfos, int suggestionsLimit) {
      requests++;
      boolean fail = failRequests;
      Runnable hook = requestHook;
      if (hook != null) {
        hook.run();
      }
      if (fail) {
        throw new IllegalStateException("Suggestion service disconnected");
      }
    }

    @Implementation
    protected void close() {
      closes++;
      if (failClose) {
        throw new IllegalStateException("Session service disconnected");
      }
    }
  }
}
