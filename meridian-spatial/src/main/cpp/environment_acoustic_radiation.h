#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>

namespace mediatool_env {

struct AcousticBands {
    float low = 1.0f;
    float mid = 1.0f;
    float high = 1.0f;

    bool unity() const {
        return std::fabs(low - 1.0f) < 1e-5f &&
            std::fabs(mid - 1.0f) < 1e-5f && std::fabs(high - 1.0f) < 1e-5f;
    }
};

struct AcousticBandCoefficients {
    float low;
    float high;
    float smooth;
};

struct AcousticBandFilter {
    AcousticBands gains{};
    float lowState = 0.0f;
    float highState = 0.0f;
    bool started = false;

    void reset() { *this = AcousticBandFilter{}; }

    bool pending() const {
        return std::fabs(lowState * (gains.low - gains.mid)) > 1e-8f ||
            std::fabs(highState * (gains.mid - gains.high)) > 1e-8f;
    }

    void process(float* samples, int count, const AcousticBands& target,
                 const AcousticBandCoefficients& coeff) {
        if (!started) {
            gains = target;
            started = true;
        }
        if (target.unity() && gains.unity() && !pending()) {
            lowState = highState = 0.0f;
            return;
        }
        float l = lowState, h = highState;
        float gl = gains.low, gm = gains.mid, gh = gains.high;
        for (int i = 0; i < count; ++i) {
            const float sample = samples[i];
            gl += (target.low - gl) * coeff.smooth;
            gm += (target.mid - gm) * coeff.smooth;
            gh += (target.high - gh) * coeff.smooth;
            l += (sample - l) * coeff.low;
            h += (sample - h) * coeff.high;
            samples[i] = sample * gh + h * (gm - gh) + l * (gl - gm);
        }
        gains = {gl, gm, gh};
        lowState = std::fabs(l) < 1e-15f ? 0.0f : l;
        highState = std::fabs(h) < 1e-15f ? 0.0f : h;
    }
};

struct RadiationProfile {
    std::array<float, 3> weightScale;
    std::array<float, 3> horizontalBeam;
    std::array<float, 3> verticalBeam;
    bool dipolePhase;
};

inline const RadiationProfile& radiationProfile(int type) {
    static const std::array<RadiationProfile, 14> profiles{{
        {{1,1,1}, {0,0,0}, {0,0,0}, false},
        {{.30f,.82f,1.0f}, {.05f,.45f,1.4f}, {.05f,.70f,2.0f}, false},
        {{.25f,.80f,1.0f}, {.04f,.32f,1.05f}, {.06f,.85f,2.5f}, false},
        {{.20f,.75f,1.0f}, {.03f,.40f,1.35f}, {.04f,.65f,2.0f}, false},
        {{.22f,.85f,1.0f}, {.08f,.50f,1.65f}, {.15f,1.40f,3.3f}, false},
        {{1,1,1}, {.12f,.90f,2.0f}, {.20f,2.2f,5.0f}, true},
        {{.10f,.40f,.65f}, {.02f,.05f,.20f}, {.02f,.22f,.55f}, false},
        {{.45f,.95f,1.05f}, {.15f,1.1f,2.0f}, {.18f,1.5f,2.9f}, false},
        {{.38f,.75f,.85f}, {.08f,.55f,1.15f}, {.50f,3.2f,7.0f}, false},
        {{.30f,.92f,1.0f}, {.05f,.95f,2.5f}, {.05f,.55f,1.3f}, false},
        {{.25f,.70f,.90f}, {.04f,.4f,1.25f}, {.04f,.4f,1.25f}, false},
        {{.08f,.18f,.35f}, {.02f,.06f,.12f}, {.02f,.06f,.12f}, false},
        {{.55f,.85f,1.0f}, {.05f,.5f,2.9f}, {.05f,.6f,3.2f}, false},
        {{.30f,.72f,.90f}, {.06f,.35f,1.7f}, {.08f,.50f,1.9f}, false},
    }};
    return profiles[static_cast<std::size_t>(std::max(0, std::min(13, type)))];
}

inline AcousticBands speakerRadiation(int type, float weight, float power,
                                      float forward, float horizontal, float vertical) {
    if (type <= 0 || type > 13 || weight <= 1e-4f) return {};
    const auto& profile = radiationProfile(type);
    forward = std::max(-1.0f, std::min(1.0f, forward));
    std::array<float, 3> out{};
    for (int b = 0; b < 3; ++b) {
        const float w = std::min(1.0f, weight * profile.weightScale[b]);
        const float polar = 1.0f - w + w * forward;
        const float x = horizontal * profile.horizontalBeam[b] * weight;
        const float y = vertical * profile.verticalBeam[b] * weight;
        const float beam = 1.0f / std::sqrt(1.0f + x*x + y*y);
        const float sign = profile.dipolePhase && polar < 0.0f ? -1.0f : 1.0f;
        out[b] = sign * std::pow(std::fabs(polar), power) * beam;
    }
    return {out[0], out[1], out[2]};
}

inline AcousticBands diffuseRadiation(int type, float weight, float power) {
    if (type <= 0 || type > 13 || weight <= 1e-4f) return {};
    constexpr int samples = 24;
    float reference = 0.0f;
    AcousticBands sum{0.0f, 0.0f, 0.0f};
    for (int i = 0; i < samples; ++i) {
        const float front = 1.0f - (2.0f * i + 1.0f) / samples;
        const float radial = std::sqrt(std::max(0.0f, 1.0f - front * front));
        const float azimuth = i * 2.39996323f;
        const float original = std::pow(std::fabs(1.0f - weight + weight * front), power);
        const auto bands = speakerRadiation(type, weight, power, front,
            radial * std::cos(azimuth), radial * std::sin(azimuth));
        reference += original * original;
        sum.low += bands.low * bands.low;
        sum.mid += bands.mid * bands.mid;
        sum.high += bands.high * bands.high;
    }
    const auto correction = [reference](float band) {
        return std::max(.35f, std::min(2.5f, std::sqrt(band / std::max(1e-6f, reference))));
    };
    return {correction(sum.low), correction(sum.mid), correction(sum.high)};
}

inline float rigidSphereStaticPressure(float radiusOverDistance, float cosine, int terms) {
    float p0 = 1.0f;
    float p1 = cosine;
    float ratio = radiusOverDistance;
    float pressure = 1.0f;
    for (int n = 1; n <= terms; ++n) {
        pressure += (2.0f * n + 1.0f) / (n + 1.0f) * ratio * p1;
        const float p2 = ((2.0f * n + 1.0f) * cosine * p1 - n * p0) / (n + 1.0f);
        p0 = p1;
        p1 = p2;
        ratio *= radiusOverDistance;
    }
    return std::max(.10f, pressure);
}

inline AcousticBands nearFieldPressure(float distance, float earCosine, bool detailed) {
    if (!std::isfinite(distance) || distance >= 1.0f) return {};
    constexpr float radius = .0875f;
    const float d = std::max(.18f, distance);
    const float mu = std::isfinite(earCosine) ? std::max(-1.0f, std::min(1.0f, earCosine)) : 0.0f;
    const float t = (1.0f - d) / .82f;
    const float blend = t * t * (3.0f - 2.0f * t);
    const int terms = detailed ? 12 : 6;
    const float low = rigidSphereStaticPressure(radius / d, mu, terms) /
                      rigidSphereStaticPressure(radius, mu, terms);
    const float nearEar = std::sqrt(d*d + radius*radius - 2.0f*d*radius*mu);
    const float refEar = std::sqrt(1.0f + radius*radius - 2.0f*radius*mu);
    const float high = d / nearEar * refEar;
    const float mid = std::sqrt(low * high);
    const float center = std::min(3.0f, 1.0f / d);
    const auto corrected = [center, blend](float ratio) {
        return std::max(.25f, std::min(4.0f, center * (1.0f + blend * (ratio - 1.0f))));
    };
    return {corrected(low), corrected(mid), corrected(high)};
}

}
