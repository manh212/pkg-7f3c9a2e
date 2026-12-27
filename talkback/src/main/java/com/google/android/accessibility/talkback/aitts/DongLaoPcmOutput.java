package com.google.android.accessibility.talkback.aitts;

final class DongLaoPcmOutput {
  static final int SOURCE_RATE = 24000;
  static final int DOUBLE_RATE = 48000;
  private static final int HALF = 16;
  private static final float[] MIDPOINT = midpointFilter();
  private static final int RAMP = SOURCE_RATE / 200;
  private static final float KNEE = 30800f;
  private static final float ROOM = 1600f;
  private final boolean upsample;
  private final DongLaoClarity clarity;
  private final float[] ring = new float[2 * HALF];
  private int position;
  private int rampIndex;
  private int pending;
  private boolean ended;
  long inputAtRail;
  long peaksLimited;
  long outputFrames;

  static DongLaoPcmOutput forSpeech(int outputRate) {
    return new DongLaoPcmOutput(outputRate, new DongLaoClarity());
  }

  DongLaoPcmOutput(int outputRate) {
    this(outputRate, null);
  }

  private DongLaoPcmOutput(int outputRate, DongLaoClarity clarity) {
    this.clarity = clarity;
    if (outputRate != SOURCE_RATE && outputRate != DOUBLE_RATE) throw new IllegalArgumentException();
    upsample = outputRate == DOUBLE_RATE;
  }

  private static float[] midpointFilter() {
    float[] coefficients = new float[HALF];
    double sum = 0;
    for (int i = 0; i < HALF; i++) {
      double x = Math.PI * (i + 0.5);
      double window = 0.42 + 0.5 * Math.cos(x / HALF) + 0.08 * Math.cos(2 * x / HALF);
      coefficients[i] = (float) (window * Math.sin(x) / x);
      sum += 2 * coefficients[i];
    }
    for (int i = 0; i < HALF; i++) coefficients[i] /= (float) sum;
    return coefficients;
  }

  private short quantize(float sample) {
    float magnitude = Math.abs(sample);
    if (magnitude > KNEE) {
      peaksLimited++;
      float excess = magnitude - KNEE;
      sample = Math.copySign(KNEE + ROOM * excess / (ROOM + excess), sample);
    }
    return (short) Math.round(sample);
  }

  short[] process(short[] samples, boolean last) {
    if (ended) throw new IllegalStateException();
    ended = last;
    int retained = upsample && !last ? Math.min(HALF, pending + samples.length) : 0;
    int count = pending + samples.length - retained;
    short[] out = new short[count * (upsample ? 2 : 1)];
    int dst = 0;
    int padding = last && upsample && pending + samples.length > 0 ? HALF : 0;
    for (int i = 0; i < samples.length + padding; i++) {
      float value = i < samples.length ? samples[i] : 0;
      if (Math.abs(value) >= 32767f) inputAtRail++;
      if (clarity != null && i < samples.length) value = clarity.apply(value / 32768f) * 32768f;
      if (rampIndex < RAMP) {
        float t = rampIndex++ / (float) RAMP;
        value *= t * t * (3f - 2f * t);
      }
      if (!upsample) {
        out[dst++] = quantize(value);
        continue;
      }
      ring[position] = value;
      position = (position + 1) & 31;
      if (pending < HALF) {
        pending++;
        continue;
      }
      int center = position + HALF - 1;
      float interpolated = 0;
      for (int k = 0; k < HALF; k++) {
        interpolated += MIDPOINT[k] * (ring[(center - k) & 31] + ring[(center + k + 1) & 31]);
      }
      out[dst++] = quantize(ring[center & 31]);
      out[dst++] = quantize(interpolated);
    }
    pending = retained;
    outputFrames += dst;
    return out;
  }
}
