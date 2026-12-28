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

  private final Biquad highPass85 =
      new Biquad(0.98438779, -1.96877558, 0.98438779, -1.96853182, 0.96901933);
  private final Biquad shelf2500 =
      new Biquad(1.23801757, -1.41625343, 0.49421976, -1.03619530, 0.35217919);
  private final Biquad presence3800 =
      new Biquad(1.03329573, -0.84447606, 0.51722858, -0.84447606, 0.55052430);
  private final Biquad shelf6700 =
      new Biquad(1.19116356, 0.11920411, 0.19140099, 0.32381609, 0.17795258);
  private final Biquad highPass5400 =
      new Biquad(0.34044664, -0.68089328, 0.34044664, -0.18421308, 0.17757348);
  private double highPower;
  private double totalPower;
  private double amount = 1;

  float apply(float input) {
    double clean = highPass85.step(input);
    double high = highPass5400.step(clean);
    highPower += 0.025 * (high * high - highPower);
    totalPower += 0.025 * (clean * clean - totalPower);
    double ratio = highPower / (totalPower + 0.000035);
    double target = 1 - 0.62 * Math.max(0, Math.min(1, (ratio - 0.32) * 1.9));
    amount += (target < amount ? 0.048 : 0.0020) * (target - amount);
    double bright = shelf6700.step(presence3800.step(shelf2500.step(clean)));
    return (float) (clean + amount * (bright - clean));
  }
}
