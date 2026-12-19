// Members of PlatePoints. Each scheduled grain owns its frequencies, source and envelope.
static constexpr int seam = 15, shear = 16, dendrite = 17;
using Parameters = std::array<float, controls>;
using Plate = field_spectrum::Plate;

struct Ranked {
    std::array<Peak, peaks> tones{};
    int count = 0;
    explicit Ranked(const Read& frame) {
        for (int i = 0; i < peaks; ++i) {
            Peak peak = frame.tone(i);
            if (peak.hz > 12 && level(peak) > 1.e-5f) tones[count++] = peak;
        }
        std::sort(tones.begin(), tones.begin() + count, [](Peak a, Peak b) { return level(a) > level(b); });
    }
};

Grain* startGrain(const Plate& plate, float pos, const Parameters& p, int rate, int nextHop) {
    static constexpr float factors[] = {0, .5f, 1, 1.5f, 2, 3, 4};
    float factor = factors[std::clamp(int(p[pointOverlap]), 0, 6)];
    int capacity = factor > 0 ? int(grains.size()) : freeSlots;
    for (int slot = 0; slot < capacity; ++slot) {
        auto& g = grains[slot];
        if (g.age < g.length) continue;
        g = {};
        usedSlots = std::max(usedSlots, slot + 1);
        g.window = std::clamp(int(p[pointWindow]), 0, 5);
        g.length = factor > 0 ? std::max(4, int(std::round(nextHop * factor)))
                : std::max(4, int(rate * .001f * std::clamp(p[pointLength], 8.f, 240.f)));
        if (factor > 1) g.windowGain = 1.f / std::sqrt(factor);
        g.start = plate.start;
        g.sourceLength = plate.length;
        g.sourceStep = p[pitch] * sourceRate / rate;
        // Long windows may outlast the plate. Keep the selected analysis position
        // for its residual and let the existing source-end fade finish that layer.
        float margin = (factor > 0 ? std::min(g.length, 32) : g.length) * g.sourceStep;
        g.cursor = pos * std::max(0.f, plate.length - 1 - margin);
        return &g;
    }
    return nullptr;
}

void comparePlates(Grain& g, const Read& home, const Read& other, const float* c, const Parameters& p, int rate) {
    Ranked local(home), partner(other);
    float depth = pct(c[3]) * std::clamp(p[edgeWeight], 0.f, 1.f);
    float bias = pct(c[5]) * depth;
    float pull = pct(c[6]) * depth;
    float tolerance = std::exp2(c[2] / 1200.f) - 1;
    bool invert = int(c[1]) == 1 || (int(c[1]) == 2 && (event & 1));
    auto weight = [&](float similarity) {
        float selected = invert ? 1 - similarity : similarity;
        return lerp(1.f, lerp(pct(c[7]), 1.f, selected), depth);
    };
    struct Pair { Peak peak; float weight, score; };
    std::array<Pair, peaks> pairs{};
    for (int i = 0; i < local.count; ++i) {
        Peak tone = local.tones[i], best{};
        float distance = tolerance;
        for (int j = 0; j < partner.count; ++j) {
            const Peak& candidate = partner.tones[j];
            float gap = std::abs(tone.hz - candidate.hz) / std::min(tone.hz, candidate.hz);
            if (gap < distance) { distance = gap; best = candidate; }
        }
        float similarity = 1 - distance / tolerance;
        float gain = weight(similarity);
        if (similarity > 0) {
            float ratio = level(best) / level(tone);
            gain *= lerp(1.f, std::min(2.f, ratio), bias * similarity);
            tone.hz = lerp(tone.hz, best.hz, pull * similarity);
        }
        pairs[i] = {tone, gain, level(tone) * gain};
    }
    std::sort(pairs.begin(), pairs.begin() + local.count, [](const Pair& a, const Pair& b) { return a.score > b.score; });
    for (int i = 0; i < std::min(local.count, int(c[4])); ++i)
        g.add(pairs[i].peak, p[pitch], pairs[i].weight, rate);
    // On unpitched plates, compare the measured distribution of their residual too.
    g.texture = true;
    for (int b = 0; b < bands; ++b) {
        float a = home.envelope(b), z = other.envelope(b);
        g.mask[b] = weight(std::min(a, z) / std::max(1.e-6f, std::max(a, z)));
    }
}

int figureIndex = 0, figureCount = 0, figureAge = 0, figurePeriod = 0, fanSpan = 0;
float figurePos = 0, fanExponent = 1;
int fanOrder = 0;
float fanPivot = 0, fanTravel = 0;

void startFan(const Plate& plate, const float* c, const Parameters& p, int rate) {
    figureCount = std::clamp(int(c[0]), 2, 6);
    fanPivot = std::log2(c[1] / field_spectrum::centersHz.front());
    fanTravel = .001f * sourceRate * c[2] * pct(c[3]) / std::max(1, plate.length - 1);
    fanOrder = int(c[4]);
    fanSpan = int(.001f * rate * c[5] * std::clamp(p[pressure], 0.f, 1.f));
    fanExponent = std::exp2(.02f * c[6]);
}
int fanTime(int index) const {
    return int(std::round(fanSpan * std::pow(float(index) / (figureCount - 1), fanExponent)));
}
void fanMember(const Plate& plate, const float* c, const Parameters& p, int rate, int nextHop) {
    int region = figureIndex;
    if (fanOrder == 1) region = figureCount - 1 - figureIndex;
    if (fanOrder == 2) region = figureIndex % 2 ? figureCount - 1 - figureIndex / 2 : figureIndex / 2;
    int lo = region * bands / figureCount, hi = (region + 1) * bands / figureCount;
    float center = std::sqrt(field_spectrum::centersHz[lo] * field_spectrum::centersHz[hi-1]);
    float offset = (std::log2(center / field_spectrum::centersHz.front()) - fanPivot) / 8.f;
    float t = std::clamp(figurePos + fanTravel * offset, 0.f, 1.f);
    Grain* g = startGrain(plate, t, p, rate, nextHop);
    if (!g) return;
    auto frame = field_spectrum::read(plate, t);
    for (int i = 0; i < peaks; ++i) {
        auto x = frame.tone(i);
        int b = field_spectrum::bandAt(x.hz);
        if (b >= lo && b < hi) g->add(x, p[pitch], 1, rate);
    }
    g->texture = c[7] > 0;
    for (int b = lo; b < hi; ++b) g->mask[b] = pct(c[7]);
}

Peak treeSeed{};
std::array<float, 6> parents{};
int parentCount = 0, branches = 0, treeDir = 0, treeSpacing = 0;
float treeInterval = 0, treeDecay = 0;
void startTree(const Plate& plate, const float* c, int rate) {
    Ranked ranked(field_spectrum::read(plate, figurePos));
    treeSeed = {};
    treeInterval = 0;
    if (ranked.count > 0) {
        treeSeed = ranked.tones[std::min(ranked.count, int(c[0])) - 1];
        auto partner = ranked.tones[std::min(ranked.count, int(c[1])) - 1];
        treeInterval = std::min(4.f, std::abs(std::log2(partner.hz / treeSeed.hz)) * pct(c[2]));
    }
    parents[0] = 0;
    parentCount = 1;
    treeDir = int(c[3]);
    branches = std::clamp(int(c[4]), 1, 3);
    figureCount = 1 + std::clamp(int(c[5]), 0, 5);
    treeSpacing = std::max(1, int(rate * .001f * c[6]));
    treeDecay = 1 - pct(c[7]);
}
void treeGeneration(const Plate& plate, const Parameters& p, int rate, int nextHop) {
    // Thin a full generation evenly before spawning. Budget both voices and total energy.
    if (figureIndex) {
        std::array<float, 6> children{};
        int possible = parentCount * branches, retained = std::min(6, possible);
        for (int i = 0; i < retained; ++i) {
            int k = retained == 1 ? 0 : i * (possible - 1) / (retained - 1);
            float fraction = branches == 1 ? 1.f : .5f + float(k % branches) / (branches - 1);
            float sign = treeDir == 1 || (treeDir == 2 && ((figureIndex + k % branches) % 2 == 0)) ? -1.f : 1.f;
            children[i] = parents[k / branches] + sign * treeInterval * fraction;
        }
        parents = children;
        parentCount = retained;
    }
    float gain = std::pow(treeDecay, figureIndex) / parentCount;
    if (level(treeSeed) <= 0 || gain <= 0) return;
    for (int i = 0; i < parentCount; ++i) {
        float ratio = p[pitch] * std::exp2(std::clamp(parents[i], -12.f, 12.f));
        if (treeSeed.hz * ratio < 12 || treeSeed.hz * ratio > .47f * rate) continue;
        Grain* g = startGrain(plate, figurePos, p, rate, nextHop);
        if (!g) break;
        g->add(treeSeed, ratio, gain, rate);
    }
}

void figure(const Plate& plate, float pos, const Parameters& p, int engine, int rate, int period) {
    const float* c = p.data() + pointControls;
    if (figureIndex == 0) {
        figurePos = pos;
        figureAge = 0;
        figurePeriod = period;
        if (engine == shear) startFan(plate, c, p, rate);
        else startTree(plate, c, rate);
    }
    // Co-timed members use the same hop, including a fan closed by light pressure.
    int end = figureIndex + 1;
    for (; end < figureCount; ++end) {
        int next = engine == shear ? fanTime(end) : end * treeSpacing;
        if (next > figureAge) {
            clock = next - figureAge;
            break;
        }
    }
    if (end == figureCount) {
        int rest = engine == dendrite ? treeSpacing : fanSpan / (figureCount - 1);
        clock = std::max(std::max(1, std::min(rest, figurePeriod)), figurePeriod - figureAge);
    }
    for (; figureIndex < end; ++figureIndex) {
        if (engine == shear) fanMember(plate, c, p, rate, clock);
        else treeGeneration(plate, p, rate, clock);
    }
    figureAge += clock;
    if (end == figureCount) { figureIndex = 0; ++event; }
}
