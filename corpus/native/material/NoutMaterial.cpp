#include "thru_sample_analysis.h"
#include "thru_spectral.h"
#include <numeric>
#include <stdexcept>
#include <jni.h>
#include <string>

namespace {
constexpr int rate = 48000;
constexpr int legacyZones = s3g_thru_material::cellCount;
constexpr int limit = s3g_thru_material::corpusCapacity;
const auto neverCancel = [] { return false; };
const auto noProgress = [](unsigned) {};

using Audio = s3g_thru_synth::SourceAudio;
using Segment = s3g_thru_build::Segment;
using Plan = s3g_daisy::ThruSpectralPlan;

jshort quantize(float value) {
    if (!std::isfinite(value)) return 0;
    return jshort(std::lround(std::clamp(value, -1.f, 1.f) * 32767.f));
}

// A stationary stereo spectrum per fragment. Both channels reuse the same phase
// for each bin while retaining the original stereo phase difference.
void freeze(const Audio& audio, std::size_t begin, std::size_t end, std::vector<jshort>& output) {
    const auto& plan = Plan::get();
    std::array<Plan::Complex, Plan::size> left{}, right{};
    std::size_t start = begin;
    if (end - begin > Plan::size) {
        double strongest = -1;
        for (const auto window : {begin, begin + (end - begin - Plan::size) / 2, end - Plan::size}) {
            double energy = 0;
            for (std::size_t i = 0; i < Plan::size; ++i) {
                const auto j = window + i;
                energy += audio.left[j] * audio.left[j] + audio.right[j] * audio.right[j];
            }
            if (energy > strongest) {
                strongest = energy;
                start = window;
            }
        }
    }
    for (std::size_t i = 0; i < Plan::size && start + i < end; ++i) {
        left[i].real = audio.left[start + i] * plan.window[i];
        right[i].real = audio.right[start + i] * plan.window[i];
    }
    plan.fft(left);
    plan.fft(right);
    left[0] = right[0] = {};
    std::uint32_t phase = 1640531527u;
    for (std::size_t k = 1; k < Plan::size / 2; ++k) {
        phase = phase * 1664525u + 1013904223u;
        const auto turns = (phase >> 8) / 16777216.f;
        const auto angle = Plan::tau * turns;
        const auto c = std::cos(angle), s = std::sin(angle);
        for (auto* bins : {&left, &right}) {
            const auto bin = (*bins)[k];
            const auto real = bin.real * c - bin.imag * s;
            const auto imag = bin.real * s + bin.imag * c;
            (*bins)[k] = {real, imag};
            (*bins)[Plan::size - k] = {real, -imag};
        }
    }
    plan.fft(left, true);
    plan.fft(right, true);
    for (std::size_t i = 0; i < Plan::size; ++i) {
        output.push_back(quantize(1.45f * left[i].real));
        output.push_back(quantize(1.45f * right[i].real));
    }
}

jobjectArray pack(JNIEnv* env, const std::vector<jshort>& pcm, const std::vector<jint>& index,
                  const std::vector<jfloat>& relative, const std::vector<jshort>& spectra) {
    const auto output = env->NewObjectArray(4, env->FindClass("java/lang/Object"), nullptr);
    if (!output) return nullptr;
    const auto samples = env->NewShortArray(pcm.size());
    if (!samples) return nullptr;
    const auto indices = env->NewIntArray(index.size());
    if (!indices) return nullptr;
    const auto values = env->NewFloatArray(relative.size());
    if (!values) return nullptr;
    const auto spectral = env->NewShortArray(spectra.size());
    if (!spectral) return nullptr;
    env->SetShortArrayRegion(samples, 0, pcm.size(), pcm.data());
    env->SetIntArrayRegion(indices, 0, index.size(), index.data());
    env->SetFloatArrayRegion(values, 0, relative.size(), relative.data());
    env->SetShortArrayRegion(spectral, 0, spectra.size(), spectra.data());
    env->SetObjectArrayElement(output, 0, samples);
    env->SetObjectArrayElement(output, 1, indices);
    env->SetObjectArrayElement(output, 2, values);
    env->SetObjectArrayElement(output, 3, spectral);
    return output;
}

using Traits = std::array<float, 5>;
Traits describe(const Segment& slice, int order) {
    return {std::log1p(std::max(0.f, slice.feature[12])), slice.feature[13], slice.feature[14],
            float(std::min<std::size_t>(slice.end - slice.begin, 2 * rate)), float(order)};
}

std::vector<jfloat> normalize(const std::vector<Traits>& values) {
    Traits minimum{}, maximum{};
    minimum.fill(INFINITY);
    maximum.fill(-INFINITY);
    for (const auto& row : values) {
        for (int d = 0; d < 5; ++d) {
            minimum[d] = std::min(minimum[d], row[d]);
            maximum[d] = std::max(maximum[d], row[d]);
        }
    }
    std::vector<jfloat> relative;
    for (const auto& row : values) {
        for (int d = 0; d < 5; ++d)
            relative.push_back(maximum[d] == minimum[d] ? .5f : (row[d] - minimum[d]) / (maximum[d] - minimum[d]));
    }
    return relative;
}

jobjectArray legacy(JNIEnv* env, jobjectArray paths, jint sort) {
    s3g_thru_synth::SourceAudio audio;
    audio.rate = rate;
    std::vector<s3g_thru_build::Segment> segments;
    const int files = env->GetArrayLength(paths);
    const float seconds = files == 1 ? 60.f : std::min(12.f, 120.f / files);
    for (int i = 0; i < files; ++i) {
        const auto name = static_cast<jstring>(env->GetObjectArrayElement(paths, i));
        if (env->ExceptionCheck() || !name) return nullptr;
        const char* path = env->GetStringUTFChars(name, nullptr);
        if (!path) return nullptr;
        const std::string filename(path);
        env->ReleaseStringUTFChars(name, path);
        env->DeleteLocalRef(name);
        const auto source = s3g_thru_synth::loadSource(filename.c_str(), false, rate, neverCancel, "sgSo", seconds);
        if (!source) continue;
        auto parts = s3g_thru_build::analyse(*source, {}, neverCancel, noProgress);
        if (parts.empty()) continue;
        const auto offset = audio.left.size();
        for (auto& segment : parts) {
            segment.begin += offset;
            segment.end += offset;
            segments.push_back(segment);
        }
        audio.left.insert(audio.left.end(), source->left.begin(), source->left.end());
        audio.right.insert(audio.right.end(), source->right.begin(), source->right.end());
    }
    const s3g_thru_material::Layout layout {
        static_cast<s3g_thru_material::Order>(std::clamp(int(sort), 0, 3)),
        s3g_thru_material::Fill::empty
    };
    segments.erase(std::remove_if(segments.begin(), segments.end(), [](const auto& slice) {
        return slice.end - slice.begin < 2;
    }), segments.end());
    const auto map = s3g_thru_build::arrangeSegments(audio, segments, neverCancel, layout);
    if (map.count == 0) return nullptr;

    // Pack only retained fragments. Reuse the corpus's fragment indices in the neighbor lists.
    std::vector<jshort> pcm;
    std::vector<jint> index{map.count, legacyZones};
    std::vector<jshort> spectra;
    std::vector<Traits> traits;
    traits.reserve(map.count * 5);
    for (unsigned i = 0; i < map.count; ++i) {
        const auto segment = map.slices[i];
        const auto frame = [&](float position) {
            return std::min(audio.left.size(), std::size_t(std::llround(position * audio.left.size())));
        };
        const auto begin = frame(segment.start), end = frame(segment.end);
        index.push_back(pcm.size() / 2);
        index.push_back(end - begin);
        traits.push_back(describe(segments[(2 * i + 1) * segments.size() / (2 * map.count)], i));
        freeze(audio, begin, end, spectra);
        for (auto n = begin; n < end; ++n) {
            pcm.push_back(quantize(audio.left[n]));
            pcm.push_back(quantize(audio.right[n]));
        }
    }
    for (int zone = 0; zone < legacyZones; ++zone) {
        for (unsigned j = 0; j < map.count; ++j)
            index.push_back(map.grid[zone].occupied() ? map.neighbors[zone][j] : -1);
    }
    return pack(env, pcm, index, normalize(traits), spectra);
}

struct Fragment {
    int file;
    Segment slice;
};

std::array<bool, limit> spreadRests(int slots, int rows, int rests) {
    std::array<bool, limit> silent{};
    std::array<double, limit> x{}, y{}, distances{};
    for (int row = 0; row < rows; ++row) {
        const int first = row * slots / rows;
        const int width = (row + 1) * slots / rows - first;
        for (int col = 0; col < width; ++col) {
            const int cell = first + col;
            x[cell] = (col + .5 + .15 * std::sin(row * 1.9 + col * 1.3)) / width;
            y[cell] = 1 - (row + .5 + .17 * std::cos(col * 1.7 + row)) / rows;
            const auto dx = x[cell] - .46, dy = y[cell] - .58;
            distances[cell] = -(dx * dx + dy * dy);
        }
    }
    for (int i = 0; i < rests; ++i) {
        const int site = std::max_element(distances.begin(), distances.begin() + slots) - distances.begin();
        silent[site] = true;
        distances[site] = -INFINITY;
        for (int j = 0; j < slots; ++j) {
            const auto dx = x[j] - x[site], dy = y[j] - y[site];
            const auto squared = dx * dx * (16. / 9) * (16. / 9) + dy * dy;
            distances[j] = i == 0 && j != site ? squared : std::min(distances[j], squared);
        }
    }
    return silent;
}

jobjectArray expanded(JNIEnv* env, jobjectArray paths, int sort, int cells, int single, int perFile, int total, int rests, bool requireAll) {
    const int files = env->GetArrayLength(paths);
    const float seconds = files == 1 ? single : std::min(float(perFile), float(total) / files);
    std::vector<std::string> names;
    std::vector<Fragment> available;
    for (int file = 0; file < files; ++file) {
        const auto name = static_cast<jstring>(env->GetObjectArrayElement(paths, file));
        if (env->ExceptionCheck() || !name) return nullptr;
        const char* path = env->GetStringUTFChars(name, nullptr);
        if (!path) return nullptr;
        names.emplace_back(path);
        env->ReleaseStringUTFChars(name, path);
        env->DeleteLocalRef(name);
        const auto source = s3g_thru_synth::loadSource(names.back().c_str(), false, rate, neverCancel, "sgSo", seconds);
        if (!source) {
            if (requireAll) throw std::runtime_error("Could not decode WAV " + std::to_string(file + 1)
                    + " of " + std::to_string(files) + " in filename order");
            continue;
        }
        for (const auto& chunk : s3g_thru_build::analyse(*source, {}, neverCancel, noProgress)) {
            if (chunk.end - chunk.begin >= 2) available.push_back({file, chunk});
        }
    }
    if (available.empty()) return nullptr;
    const int count = std::min<int>(available.size(), limit);
    const int restCount = std::max(0, rests);
    const int playable = std::min(count, cells - restCount);
    const int regionCount = playable + restCount;
    std::vector<Fragment> fragments;
    for (int i = 0; i < count; ++i)
        fragments.push_back(available[(2 * i + 1) * available.size() / (2 * count)]);
    std::vector<jshort> pcm, spectra;
    std::vector<jint> index{count, regionCount};
    std::shared_ptr<Audio> source;
    int resident = -1;
    for (const auto& fragment : fragments) {
        if (fragment.file != resident) {
            resident = fragment.file;
            source.reset();
            source = s3g_thru_synth::loadSource(names[resident].c_str(), false, rate, neverCancel, "sgSo", seconds);
            if (!source) return nullptr;
        }
        const auto begin = fragment.slice.begin;
        // The working set holds only retained fragments, capped at two seconds per slice.
        const auto end = std::min(fragment.slice.end, begin + 2 * rate);
        index.push_back(pcm.size() / 2);
        index.push_back(end - begin);
        for (auto n = begin; n < end; ++n) {
            pcm.push_back(quantize(source->left[n]));
            pcm.push_back(quantize(source->right[n]));
        }
        freeze(*source, begin, end, spectra);
    }

    std::array<double, 15> mean{}, scale{};
    std::vector<Traits> traits;
    for (int i = 0; i < count; ++i) {
        traits.push_back(describe(fragments[i].slice, i));
        for (int d = 0; d < 15; ++d) mean[d] += fragments[i].slice.feature[d] / double(count);
    }
    for (const auto& fragment : fragments) {
        for (int d = 0; d < 15; ++d) {
            const auto delta = fragment.slice.feature[d] - mean[d];
            scale[d] += delta * delta;
        }
    }
    for (int d = 0; d < 15; ++d) {
        double weight = d < 12 ? .55 : d == 14 ? .25 : 1.;
        scale[d] = weight / std::max(1.e-8, scale[d] / count);
    }

    const auto relative = normalize(traits);
    const int rows = std::max(1, int(std::lround(std::sqrt(regionCount * .55))));
    const auto silent = spreadRests(regionCount, rows, restCount);
    std::vector<int> anchors;
    for (int i = 0; i < playable; ++i) anchors.push_back((2 * i + 1) * count / (2 * playable));
    const auto comparing = [&](int d, bool desc = false) {
        return [&, d, desc](int a, int b) {
            const auto x = relative[a * 5 + d], y = relative[b * 5 + d];
            return x == y ? a < b : desc ? x > y : x < y;
        };
    };
    if (sort == 0) {
        std::sort(anchors.begin(), anchors.end(), comparing(0, true));
        int first = 0;
        for (int row = 0; row < rows; ++row) {
            int last = first;
            for (int cell = row * regionCount / rows; cell < (row + 1) * regionCount / rows; ++cell)
                if (!silent[cell]) ++last;
            std::sort(anchors.begin() + first, anchors.begin() + last, comparing(1));
            first = last;
        }
    } else std::sort(anchors.begin(), anchors.end(), comparing(sort + 1));

    std::vector<int> neighbors(count);
    int next = 0;
    for (int cell = 0; cell < regionCount; ++cell) {
        if (silent[cell]) {
            index.insert(index.end(), count, -1);
            continue;
        }
        const auto anchor = anchors[next++];
        std::iota(neighbors.begin(), neighbors.end(), 0);
        std::array<double, limit> distance{};
        for (int j = 0; j < count; ++j) {
            for (int d = 0; d < 15; ++d) {
                const auto delta = double(fragments[j].slice.feature[d]) - fragments[anchor].slice.feature[d];
                distance[j] += scale[d] * delta * delta;
            }
        }
        distance[anchor] = -1;
        std::sort(neighbors.begin(), neighbors.end(), [&](int a, int b) {
            return distance[a] == distance[b] ? a < b : distance[a] < distance[b];
        });
        index.insert(index.end(), neighbors.begin(), neighbors.end());
    }
    return pack(env, pcm, index, relative, spectra);
}
} // namespace

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_s3g_midixy_NoutCorpus_analyse(JNIEnv* env, jclass, jobjectArray paths, jint sort,
                                         jint cells, jint single, jint perFile, jint total, jint rests, jboolean oldLayout, jboolean requireAll) {
    const int count = env->GetArrayLength(paths);
    if (count < 1 || count > 32) return nullptr;
    try {
        if (oldLayout) return legacy(env, paths, sort);
        const int slots = std::clamp(int(cells), 1, limit);
        return expanded(env, paths, std::clamp(int(sort), 0, 3), slots,
                        std::clamp(int(single), 1, 120), std::clamp(int(perFile), 1, 120),
                        std::clamp(int(total), 32, 600), std::clamp(int(rests), -1, slots - 1), requireAll);
    } catch (const std::exception& error) {
        const auto type = env->FindClass("java/io/IOException");
        if (type) env->ThrowNew(type, error.what());
        return nullptr;
    }
}
