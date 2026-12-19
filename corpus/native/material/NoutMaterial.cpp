#include "SpectralHeadroom.h"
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
    const float gain = freezeGain(left, right);
    for (std::size_t i = 0; i < Plan::size; ++i) {
        output.push_back(quantize(gain * left[i].real));
        output.push_back(quantize(gain * right[i].real));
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

struct Sites {
    std::array<double, limit> x{}, y{};
    Sites(int slots, int rows) {
        for (int row = 0; row < rows; ++row) {
            const int first = row * slots / rows, width = (row + 1) * slots / rows - first;
            for (int col = 0; col < width; ++col) {
                x[first + col] = (col + .5 + .15 * std::sin(row * 1.9 + col * 1.3)) / width;
                y[first + col] = 1 - (row + .5 + .17 * std::cos(col * 1.7 + row)) / rows;
            }
        }
    }

    // Clip the two sites' bisector against the screen and every other Voronoi half-plane.
    double sharedEdge(int a, int b, int count) const {
        constexpr double aspect = 16. / 9;
        const double ax = x[a] * aspect, ay = y[a], bx = x[b] * aspect, by = y[b];
        const double mx = (ax + bx) * .5, my = (ay + by) * .5;
        const double dx = by - ay, dy = ax - bx;
        double lo = -1.e9, hi = 1.e9;
        auto clip = [&](double coefficient, double bound) {
            if (coefficient > 1.e-10) hi = std::min(hi, bound / coefficient);
            else if (coefficient < -1.e-10) lo = std::max(lo, bound / coefficient);
            else if (bound < -1.e-10) hi = lo;
        };
        clip(dx, aspect - mx); clip(-dx, mx);
        clip(dy, 1 - my); clip(-dy, my);
        for (int i = 0; i < count && hi > lo; ++i) {
            if (i == a || i == b) continue;
            double cx = x[i] * aspect - ax, cy = y[i] - ay;
            clip(cx * dx + cy * dy, .5 * (cx * cx + cy * cy) - cx * (mx - ax) - cy * (my - ay));
        }
        return std::max(0., hi - lo) * std::hypot(dx, dy);
    }
};

std::array<bool, limit> spreadRests(int slots, const Sites& sites, int rests) {
    std::array<bool, limit> silent{};
    std::array<double, limit> distances{};
    const auto& x = sites.x;
    const auto& y = sites.y;
    for (int cell = 0; cell < slots; ++cell) {
        const auto dx = x[cell] - .46, dy = y[cell] - .58;
        distances[cell] = -(dx * dx + dy * dy);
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

// Minimise timbral distance across shared playable edges, weighted by their length.
void arrangeSimilar(std::vector<int>& anchors, const Sites& sites, int cellCount,
                    const std::array<bool, limit>& silent, const std::vector<Fragment>& fragments,
                    const std::array<double, 15>& scale) {
    const int n = int(anchors.size());
    std::vector<int> cells;
    for (int i = 0; i < cellCount; ++i) if (!silent[i]) cells.push_back(i);
    std::vector<std::vector<std::pair<int,double>>> edges(n);
    std::vector<std::vector<double>> cost(fragments.size(), std::vector<double>(fragments.size()));
    for (int i = 0; i < n; ++i) for (int j = 0; j < i; ++j) {
        double edge = sites.sharedEdge(cells[i], cells[j], cellCount);
        if (edge > 1.e-6) {
            edges[i].push_back({j, edge});
            edges[j].push_back({i, edge});
        }
        int a = anchors[i], b = anchors[j];
        double distance = 0;
        for (int d = 0; d < 15; ++d) {
            double delta = fragments[a].slice.feature[d] - fragments[b].slice.feature[d];
            distance += scale[d] * delta * delta;
        }
        cost[a][b] = cost[b][a] = std::sqrt(distance);
    }
    auto change = [&](int i, int j) {
        double delta = 0;
        for (const auto& [k, weight] : edges[i]) if (k != j)
            delta += weight * (cost[anchors[j]][anchors[k]] - cost[anchors[i]][anchors[k]]);
        return delta;
    };
    for (int pass = 0; pass < 12; ++pass) {
        bool changed = false;
        for (int i = 0; i < n; ++i) for (int j = 0; j < i; ++j) {
            if (change(i,j) + change(j,i) >= -1.e-8) continue;
            std::swap(anchors[i], anchors[j]);
            changed = true;
        }
        if (!changed) break;
    }
}

jobjectArray expanded(JNIEnv* env, jobjectArray paths, int sort, int cells, int single, int perFile, int total, int rests, bool requireAll, bool regions) {
    const int files = env->GetArrayLength(paths);
    const float seconds = files == 1 ? single : std::min(float(perFile), float(total) / files);
    std::vector<std::string> names;
    std::vector<Fragment> available;
    s3g_thru_build::AnalysisOptions options;
    options.regions = regions;
    if (regions) options.minimumMs = 360;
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
        for (const auto& chunk : s3g_thru_build::analyse(*source, options, neverCancel, noProgress)) {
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
    // Share the existing 256-second stereo PCM budget. Short regions return their unused share.
    std::size_t cap = 2 * rate;
    if (regions) {
        std::vector<std::size_t> lengths;
        for (const auto& f : fragments) lengths.push_back(f.slice.end - f.slice.begin);
        std::sort(lengths.begin(), lengths.end());
        std::size_t remaining = std::size_t(limit) * 2 * rate;
        for (std::size_t i = 0; i < lengths.size(); ++i) {
            cap = remaining / (lengths.size() - i);
            if (lengths[i] >= cap) break;
            remaining -= lengths[i];
        }
    }
    std::size_t frames = 0;
    for (const auto& f : fragments) frames += std::min(cap, f.slice.end - f.slice.begin);
    pcm.reserve(2 * frames);
    int resident = -1;
    for (const auto& fragment : fragments) {
        if (fragment.file != resident) {
            resident = fragment.file;
            source.reset();
            source = s3g_thru_synth::loadSource(names[resident].c_str(), false, rate, neverCancel, "sgSo", seconds);
            if (!source) return nullptr;
        }
        const auto begin = fragment.slice.begin;
        const auto end = std::min(fragment.slice.end, begin + cap);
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
        if (regions) traits.back()[3] = float(index[3 + i * 2]);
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
    const Sites sites(regionCount, rows);
    const auto silent = spreadRests(regionCount, sites, restCount);
    std::vector<int> anchors;
    for (int i = 0; i < playable; ++i) anchors.push_back((2 * i + 1) * count / (2 * playable));
    const auto comparing = [&](int d, bool desc = false) {
        return [&, d, desc](int a, int b) {
            const auto x = relative[a * 5 + d], y = relative[b * 5 + d];
            return x == y ? a < b : desc ? x > y : x < y;
        };
    };
    if (sort == 0 || sort == 4) {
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

    if (sort == 4) arrangeSimilar(anchors, sites, regionCount, silent, fragments, scale);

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
                                         jint cells, jint single, jint perFile, jint total, jint rests, jboolean oldLayout, jboolean requireAll, jboolean regions) {
    const int count = env->GetArrayLength(paths);
    if (count < 1 || count > 32) return nullptr;
    try {
        if (oldLayout) return legacy(env, paths, sort);
        const int slots = std::clamp(int(cells), 1, limit);
        return expanded(env, paths, std::clamp(int(sort), 0, 4), slots,
                        std::clamp(int(single), 1, 120), std::clamp(int(perFile), 1, 120),
                        std::clamp(int(total), 32, 600), std::clamp(int(rests), -1, slots - 1), requireAll, regions);
    } catch (const std::exception& error) {
        const auto type = env->FindClass("java/io/IOException");
        if (type) env->ThrowNew(type, error.what());
        return nullptr;
    }
}

#include "PlateResynth.h"
#include "PlateConvolve.h"
#include "PlateGenerate.h"
#include "PlateSelfSim.h"

namespace {
Audio plateAudio(JNIEnv* env, jshortArray samples, int start, int length) {
    if (!samples || start < 0 || length < 1 || start > env->GetArrayLength(samples)/2 - length)
        throw std::runtime_error("Invalid plate boundaries");
    Audio audio;
    audio.rate = rate;
    audio.left.resize(length);
    audio.right.resize(length);
    std::array<jshort, 8192> block{};
    for (int i = 0; i < length;) {
        int take = std::min(length-i, int(block.size()/2));
        env->GetShortArrayRegion(samples, 2*(start+i), 2*take, block.data());
        for (int j=0; j<take; ++j) {
            audio.left[i+j] = block[2*j] / 32768.f;
            audio.right[i+j] = block[2*j+1] / 32768.f;
        }
        i += take;
    }
    return audio;
}
void plateError(JNIEnv* env, const char* error) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/io/IOException"), error);
}
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_s3g_midixy_NoutTransform_learn(JNIEnv* env, jobject self, jshortArray pcm, jintArray spans, jintArray marks) {
    try {
        const int count = env->GetArrayLength(spans)/2;
        if (count < 1 || count > slab_generate::maxExamples) throw std::runtime_error("Choose one to six source plates");
        std::array<jint,2*slab_generate::maxExamples> bounds{};
        env->GetIntArrayRegion(spans,0,2*count,bounds.data());
        const int marksPerPlate = env->GetArrayLength(marks)/count;
        if (marksPerPlate != 8 || env->GetArrayLength(marks) != marksPerPlate*count)
            throw std::runtime_error("Invalid learning landmarks");
        std::array<jint,8*slab_generate::maxExamples> landmarks{};
        env->GetIntArrayRegion(marks,0,marksPerPlate*count,landmarks.data());
        auto flag = env->GetFieldID(env->GetObjectClass(self), "cancelled", "Z");
        if (!flag || env->ExceptionCheck()) return nullptr;
        const auto cancelled = [&] { return bool(env->GetBooleanField(self, flag)); };
        slab_generate::Training training(count);
        for (int i=0;i<count;++i) {
            if (cancelled()) throw std::runtime_error("Render cancelled");
            if (bounds[2*i+1]>rate*32) throw std::runtime_error("A learning plate exceeds 32 seconds");
            training.add(plateAudio(env,pcm,bounds[2*i],bounds[2*i+1]),i,
                         landmarks.data()+i*marksPerPlate,marksPerPlate);
        }
        auto model=training.fit(cancelled);
        auto result=env->NewFloatArray(model.size());
        if (result) env->SetFloatArrayRegion(result,0,model.size(),model.data());
        return result;
    } catch (const std::exception& error) { plateError(env,error.what()); return nullptr; }
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_s3g_midixy_NoutTransform_render(JNIEnv* env, jobject self, jshortArray pcm,
        jint start, jint length, jint mode, jint frames, jfloat blur, jint partials,
        jshortArray impulse, jint irFrames, jboolean tail, jint motionStart, jint motionLength,
        jint seed, jfloatArray dictionary, jint contour) {
    try {
        if (frames < 1 || frames > rate*32 || length > rate*32 || mode < 0 || mode > 5)
            throw std::runtime_error("Plate exceeds the 32-second render limit");
        auto flag = env->GetFieldID(env->GetObjectClass(self), "cancelled", "Z");
        if (!flag) return nullptr;
        const auto cancelled = [&] { return bool(env->GetBooleanField(self, flag)); };
        Audio source = plateAudio(env, pcm, start, length), output;
        bool ok;
        if (mode == 5) {
            ok=slab_selfsim::render(source,output,blur,cancelled);
        } else if (mode == 3) {
            if (motionLength > rate*32) throw std::runtime_error("A motion plate exceeds 32 seconds");
            if (motionStart == start && motionLength == length) {
                ok = slab_generate::breed(source,source,output,seed,cancelled);
            } else {
                auto motion = plateAudio(env,pcm,motionStart,motionLength);
                ok = slab_generate::breed(source,motion,output,seed,cancelled);
            }
        } else if (mode == 4) {
            if (!dictionary) throw std::runtime_error("Select source plates to learn");
            std::vector<float> model(env->GetArrayLength(dictionary));
            env->GetFloatArrayRegion(dictionary,0,model.size(),model.data());
            if (env->ExceptionCheck()) return nullptr;
            ok = slab_generate::perform(model,output,frames,seed,contour,cancelled);
        } else if (mode == 2) {
            if (irFrames < 1 || irFrames > rate*2)
                throw std::runtime_error("Invalid impulse duration");
            auto ir = plateAudio(env, impulse, 0, irFrames);
            ok = s3g_thru_synth::convolvePlate(source, ir, output, tail, cancelled);
        } else {
            ok = s3g_thru_synth::renderPlate(source, output, frames, mode == 1,
                    std::clamp(int(partials),1,64), std::clamp(float(blur),0.f,1.f), cancelled);
        }
        if (!ok) throw std::runtime_error("Render cancelled");
        if (output.left.size() != std::size_t(frames)) throw std::runtime_error("Unexpected render length");
        auto result = env->NewFloatArray(2 * frames);
        if (!result) return nullptr;
        std::array<float, 8192> block{};
        for (int i=0; i<frames;) {
            int take = std::min(frames-i, int(block.size()/2));
            for (int j=0; j<take; ++j) {
                block[2*j] = output.left[i+j];
                block[2*j+1] = output.right[i+j];
            }
            env->SetFloatArrayRegion(result,2*i,2*take,block.data());
            i += take;
        }
        return result;
    } catch (const std::exception& error) { plateError(env, error.what()); return nullptr; }
}

extern "C" JNIEXPORT void JNICALL
Java_com_s3g_midixy_NoutTransform_measure(JNIEnv* env, jclass, jshortArray pcm, jint start,
        jint length, jfloatArray descriptors, jshortArray spectra, jint fragment) {
    try {
        Audio audio = plateAudio(env, pcm, start, length);
        audio.slices.count = 1;
        audio.slices.points[1] = 1;
        auto segments = s3g_thru_build::analyse(audio, {}, neverCancel, noProgress);
        Segment silent;
        silent.feature[14] = -180;
        const auto& features = segments.empty() ? silent.feature : segments.front().feature;
        env->SetFloatArrayRegion(descriptors, 15*fragment, 15, features.data());
        std::vector<jshort> frozen;
        freeze(audio,0,length,frozen);
        env->SetShortArrayRegion(spectra, int(frozen.size())*fragment, int(frozen.size()), frozen.data());
    } catch (const std::exception& error) { plateError(env, error.what()); }
}

extern "C" JNIEXPORT jshortArray JNICALL
Java_com_s3g_midixy_NoutTransform_loadImpulse(JNIEnv* env, jclass, jstring file) {
    try {
        const auto path = env->GetStringUTFChars(file,nullptr);
        if (!path) return nullptr;
        std::string filename(path);
        env->ReleaseStringUTFChars(file,path);
        auto audio = s3g_thru_synth::loadSource(filename.c_str(),false,rate,neverCancel,"sgSo",2);
        if (!audio) throw std::runtime_error("Choose a mono or stereo PCM or float WAV");
        std::vector<jshort> pcm;
        pcm.reserve(2*audio->left.size());
        for (std::size_t i=0; i<audio->left.size(); ++i) {
            pcm.push_back(quantize(audio->left[i]));
            pcm.push_back(quantize(audio->right[i]));
        }
        auto result = env->NewShortArray(pcm.size());
        if (result) env->SetShortArrayRegion(result,0,pcm.size(),pcm.data());
        return result;
    } catch (const std::exception& error) { plateError(env, error.what()); return nullptr; }
}
