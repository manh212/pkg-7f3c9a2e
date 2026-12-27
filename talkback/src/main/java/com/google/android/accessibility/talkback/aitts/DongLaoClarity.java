package com.google.android.accessibility.talkback.aitts;

final class DongLaoClarity {
  private static final class Biquad {
    private final double b0, b1, b2, a1, a2;
    private double first, second;

    Biquad(double b0, double b1, double b2, double a1, double a2) {
      this.b0 = b0;
      this.b1 = b1;
      this.b2 = b2;
      this.a1 = a1;
      this.a2 = a2;
    }

    double step(double input) {
      double output = input * b0 + first;
      first = input * b1 - output * a1 + second;
      second = input * b2 - output * a2;
      return output;
    }
  }

  private final Biquad shelf2500 =
      new Biquad(1.21213601, -1.40202645, 0.50774833, -1.05975332, 0.37761122);
  private final Biquad presence3800 =
      new Biquad(1.00772054, -0.80127596, 0.46348498, -0.80127596, 0.47120552);
  private final Biquad shelf6700 =
      new Biquad(1.12255199, 0.15692223, 0.19647966, 0.28952385, 0.18643004);
  private final Biquad highPass5000 =
      new Biquad(0.37397788, -0.74795576, 0.37397788, -0.30756636, 0.18834516);
  private double highPower;
  private double totalPower;
  private double amount = 1;

  float apply(float input) {
    double high = highPass5000.step(input);
    highPower += 0.025 * (high * high - highPower);
    totalPower += 0.025 * (input * input - totalPower);
    double ratio = highPower / (totalPower + 0.000035);
    double target = 1 - 0.66 * Math.max(0, Math.min(1, (ratio - 0.30) * 1.7));
    amount += (target < amount ? 0.044 : 0.0018) * (target - amount);
    double bright = shelf6700.step(presence3800.step(shelf2500.step(input)));
    return (float) (input + amount * (bright - input));
  }
}
