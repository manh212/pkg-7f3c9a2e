package com.google.android.accessibility.talkback.appstore;

import android.content.Context;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.SynthesisRequest;
import androidx.annotation.Keep;
import java.io.File;
import java.io.IOException;

@Keep
public interface VnspeakEngine {
  void initialize(Context context, File assets) throws IOException;

  boolean loadVoice(String id);

  void synthesize(String id, SynthesisRequest request, SynthesisCallback callback);

  void stop();
}
