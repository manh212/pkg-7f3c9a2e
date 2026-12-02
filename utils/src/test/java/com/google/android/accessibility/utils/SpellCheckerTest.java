package com.google.android.accessibility.utils;

import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.ContextWrapper;
import android.text.SpannableString;
import android.text.style.SuggestionSpan;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SpellCheckerTest {
  @After
  public void clearCachedResult() {
    SpellChecker.updateCachedResult(null);
  }

  @Test
  public void cacheMissReturnsOriginalSpansAndQueriesServiceOnWorker() throws InterruptedException {
    CountDownLatch queried = new CountDownLatch(1);
    AtomicReference<Thread> queryThread = new AtomicReference<>();
    Context context =
        new ContextWrapper(RuntimeEnvironment.getApplication()) {
          @Override
          public Context getApplicationContext() {
            return this;
          }

          @Override
          public Object getSystemService(String name) {
            if (Context.TEXT_SERVICES_MANAGER_SERVICE.equals(name)) {
              queryThread.set(Thread.currentThread());
              queried.countDown();
              return null;
            }
            return super.getSystemService(name);
          }
        };
    SpannableString text = textWithSuggestion(context);

    assertSame(
        text,
        SpellChecker.withoutWaiting(() -> SpellChecker.getTextWithSuggestionSpans(context, text)));
    assertTrue(queried.await(5, TimeUnit.SECONDS));
    assertNotSame(Thread.currentThread(), queryThread.get());
  }

  @Test
  public void cacheHitReturnsSuggestionsImmediately() {
    Context context = RuntimeEnvironment.getApplication();
    SpannableString cached = textWithSuggestion(context);
    SpellChecker.updateCachedResult(cached);

    assertSame(
        cached, SpellChecker.getTextWithSuggestionSpansWithoutWaiting(context, cached.toString()));
  }

  private static SpannableString textWithSuggestion(Context context) {
    SpannableString text = new SpannableString("helllo");
    text.setSpan(
        new SuggestionSpan(context, new String[] {"hello"}, SuggestionSpan.FLAG_MISSPELLED),
        0,
        text.length(),
        SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE);
    return text;
  }
}
