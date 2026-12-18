package com.google.android.accessibility.talkback.livescreencontrol;

final class PcmMix {
  private PcmMix() {}

  static boolean audible(short[] mic, int count) {
    if (count <= 0) return false;
    long energy = 0;
    for (int i = 0; i < count; i++) energy += Math.abs((int) mic[i]);
    return energy >= 110L * count;
  }

  static byte[] combine(short[] mic, int count, short[] playback, int samples, boolean speaking) {
    byte[] out = new byte[2 * count];
    for (int i = 0; i < count; i++) {
      int other = i < samples ? playback[i] : 0;
      int sample = Math.max(-32768, Math.min(32767, mic[i] + other / (speaking ? 8 : 2)));
      out[2 * i] = (byte) sample;
      out[2 * i + 1] = (byte) (sample >> 8);
    }
    return out;
  }
}
