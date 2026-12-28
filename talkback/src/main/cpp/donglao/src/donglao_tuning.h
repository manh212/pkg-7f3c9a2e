#pragma once
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <vector>

namespace dtts {

struct Schedule {
    int mode = 0;
    int threads = 1;

    bool same(Schedule other) const {
        return mode == other.mode && threads == other.threads;
    }
};

struct Probe {
    Schedule config;
    std::array<int64_t, 3> times{};
    bool valid = true;
    double maxRelativeError = 0;

    int64_t median() const {
        auto sorted = times;
        std::sort(sorted.begin(), sorted.end());
        return sorted[1];
    }

    int64_t worst() const {
        return *std::max_element(times.begin(), times.end());
    }

    bool fasterMedian(const Probe& base) const {
        return valid && base.valid && median() > 0 &&
            median() * 100 <= base.median() * 90;
    }

    bool improves(const Probe& base) const {
        return fasterMedian(base) && worst() * 100 <= base.worst() * 110;
    }
};

inline bool comparable(const std::vector<float>& a, const std::vector<float>& b,
                       double* maximum = nullptr) {
    if (a.size() != b.size() || a.empty()) return false;
    double error = 0, energy = 0;
    for (size_t i = 0; i < a.size(); ++i) {
        if (!std::isfinite(a[i]) || !std::isfinite(b[i])) return false;
        double d = (double)a[i] - b[i];
        error += d * d;
        energy += (double)a[i] * a[i];
    }
    const double scale = std::max(energy, 1e-12);
    if (maximum) *maximum = std::max(*maximum, std::sqrt(error / scale));
    return error <= 1e-4 * scale;
}

inline std::vector<Probe> validationCandidates(const std::vector<Probe>& screening) {
    std::vector<Probe> result;
    if (screening.empty() || !screening.front().valid) return result;
    result.push_back({screening.front().config});
    std::vector<Probe> ranked(screening.begin() + 1, screening.end());
    std::stable_sort(ranked.begin(), ranked.end(), [](const Probe& a, const Probe& b) {
        return a.median() < b.median();
    });
    for (const auto& candidate : ranked) {
        if (candidate.valid) result.push_back({candidate.config});
    }
    return result;
}

inline size_t fastest(const std::vector<Probe>& choices) {
    size_t best = 0;
    for (size_t i = 1; i < choices.size(); ++i) {
        if (choices[i].improves(choices.front()) && choices[i].median() < choices[best].median())
            best = i;
    }
    return best;
}

inline size_t challenger(const std::vector<Probe>& choices, size_t winner) {
    size_t best = winner;
    for (size_t i = 1; i < choices.size(); ++i) {
        if (choices[i].fasterMedian(choices.front()) && choices[i].median() < choices[best].median())
            best = i;
    }
    return best;
}

constexpr int shortLimit = 24;
constexpr int shortTokens = 16;
constexpr int longTokens = 40;

struct LatencyWindow {
    int observations = 0, reviews = 0, changes = 0;
    int64_t elapsedUs = 0;
    int size = 0, slow = 0, cooldown = 0;
    int pending = 0;
    std::array<int, 7> lengths{};

    void observe(int tokens, int64_t elapsed, int referenceTokens, int64_t reference) {
        if (elapsed <= 0 || reference <= 0) return;
        ++observations;
        elapsedUs += elapsed;
        if (pending || reviews >= 2) return;
        if (cooldown > 0) {
            --cooldown;
            return;
        }
        const int scale = referenceTokens ? tokens + 4 : 1;
        const int base = referenceTokens ? referenceTokens + 4 : 1;
        if (elapsed * base * 100 > reference * scale * 140) ++slow;
        lengths[size++] = tokens;
        if (size == (int)lengths.size()) {
            if (slow >= 5) {
                auto sorted = lengths;
                std::sort(sorted.begin(), sorted.end());
                pending = std::clamp(sorted[3], 1, 64);
            }
            slow = size = 0;
        }
    }

    void complete(bool changed) {
        if (changed) ++changes;
        ++reviews;
        cooldown = 24;
        pending = 0;
    }
};

inline std::vector<Probe> shortlist(const std::vector<Probe>& tests, Schedule current) {
    auto ranked = validationCandidates(tests);
    if (ranked.empty()) return {};
    std::vector<Probe> choices{ranked.front()};
    std::array<int, 4> included{};
    for (size_t i = 1; i < ranked.size(); ++i) {
        const auto config = ranked[i].config;
        if (included[config.mode] < 2 || config.same(current)) {
            choices.push_back({config});
            ++included[config.mode];
        }
    }
    return choices;
}

inline size_t reviewWinner(const std::vector<Probe>& group, size_t current) {
    if (!group[current].valid) return fastest(group);
    size_t best = current;
    for (size_t i = 0; i < group.size(); ++i) {
        if (group[i].improves(group[current]) && group[i].worst() * 100 <= group[0].worst() * 110 &&
            group[i].median() < group[best].median()) best = i;
    }
    return best;
}

}
