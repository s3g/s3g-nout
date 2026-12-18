#pragma once
#include "PlateResynth.h"
#include <Eigen/Core>
#include <random>

namespace slab_generate {
using namespace s3g_thru_synth;
using FFT = ResynthPlan;
constexpr int bins = FFT::bins;
constexpr int components = 4, snapshots = 24, maxExamples = 6;
using BandLevels = std::array<float, 8>;

struct Random {
    std::mt19937 generator;
    float unit() { return float(generator() >> 8) / 16777216.f; }
};

inline int bandForBin(int bin) {
    constexpr int edges[] = {5, 11, 22, 44, 87, 174, 348};
    return int(std::upper_bound(std::begin(edges), std::end(edges), bin) - std::begin(edges));
}

// Fixed-size training set. A stereo column contains both spectra, so the fit learns
// one set of activations while retaining the left/right balance of each component.
struct Training {
    Eigen::MatrixXf x;
    std::array<std::complex<float>, bins> cross{};
    explicit Training(int examples) : x(2*bins, snapshots*examples) {}
    void add(const SourceAudio &source, int example, const int *landmarks, int count) {
        ResynthAnalysis analysis{source, 0, source.left.size(), {}};
        int last = int((source.left.size()-1) / FFT::hop);
        // Include both attacks and sustained bodies, even if an event would fall
        // between uniform snapshots in a long field recording.
        std::array<int,snapshots> centers{};
        int used=0;
        for (int i=0;i<count && used<snapshots/2;++i) {
            if (landmarks[i] < 0) continue;
            centers[used++]=std::clamp((landmarks[i]+FFT::hop/2)/FFT::hop,0,last);
        }
        const int uniform=snapshots-used;
        for (int i=0;i<uniform;++i) centers[used++]=(i*last+(uniform-1)/2)/(uniform-1);
        std::sort(centers.begin(),centers.end());
        for (int t=0; t<snapshots; ++t) {
            const auto &f = analysis.frame(centers[t]);
            const int column = example*snapshots+t;
            for (int k=0; k<bins; ++k) {
                x(k,column) = f.left[k];
                x(bins+k,column) = f.right[k];
                cross[k] += std::polar(f.left[k]*f.right[k], f.phaseRight[k]-f.phaseLeft[k]);
            }
        }
    }
    // Euclidean NMF multiplicative updates. Lock initialization so VARIATION changes
    // the performance of the dictionary, never the meaning of its components.
    template<class Cancel> std::vector<float> fit(Cancel cancel) const {
        constexpr float eps = 1e-9f;
        Random random{std::mt19937(12077)};
        Eigen::MatrixXf w(x.rows(),components), h(components,x.cols());
        for (int j=0;j<components;++j) {
            w.col(j) = x.col(j*(x.cols()-1)/(components-1)).array()+.0001f;
            for (int i=0;i<w.rows();++i) w(i,j) *= .55f + random.unit();
            w.col(j).normalize();
        }
        for (int i=0;i<h.size();++i) h.data()[i]=.25f+random.unit();
        for (int iteration=0; iteration<20; ++iteration) {
            if (cancel()) throw std::runtime_error("Render cancelled");
            Eigen::MatrixXf num = w.transpose()*x;
            Eigen::MatrixXf denom = (w.transpose()*w)*h;
            h.array() *= num.array()/(denom.array()+eps);
            num = x*h.transpose();
            denom = w*(h*h.transpose());
            w.array() *= num.array()/(denom.array()+eps);
            for(int c=0;c<components;++c) {
                float norm=std::max(eps,w.col(c).norm());
                w.col(c)/=norm;
                h.row(c)*=norm;
            }
        }
        if (!w.allFinite() || !h.allFinite() || h.maxCoeff()<1e-6f)
            throw std::runtime_error("Choose audible plates to learn");
        std::vector<float> model(w.data(), w.data()+w.size());
        for (const auto &v:cross) model.push_back(std::arg(v));
        model.insert(model.end(),h.data(),h.data()+h.size());
        return model;
    }
};

constexpr int activationOffset=(2*components+1)*bins;

template<class Fill, class Cancel>
bool overlapAdd(SourceAudio &out, int length, Fill fill, Cancel cancel) {
    const auto &plan = FFT::get();
    out.left.assign(length,0);
    out.right.assign(length,0);
    std::vector<float> weights(length);
    for(int center=0;center<length+FFT::size/2;center+=FFT::hop) {
        if(cancel()) return false;
        FFT::Block l{},r{};
        fill(center,l,r);
        for(int k=1;k<bins-1;++k) { l[FFT::size-k]=std::conj(l[k]); r[FFT::size-k]=std::conj(r[k]); }
        plan.fft(l,true); plan.fft(r,true);
        int start=center-FFT::size/2;
        for(int j=std::max(0,-start);j<std::min(FFT::size,length-start);++j) {
            float w=plan.window[j];
            out.left[start+j]+=l[j].real()*w;
            out.right[start+j]+=r[j].real()*w;
            weights[start+j]+=w*w;
        }
    }
    for(int i=0;i<length;++i) {
        // A short taper keeps new stereo samples clean when used as one-shots.
        float gain=std::min({1.f,(i+1)/48.f,(length-i)/48.f})/std::max(weights[i],1e-6f);
        out.left[i]*=gain; out.right[i]*=gain;
    }
    return true;
}

inline BandLevels levels(const AnalysisWindow &f) {
    BandLevels bands{};
    for(int k=1;k<bins-1;++k) {
        int band=bandForBin(k);
        bands[band]+=f.left[k]*f.left[k]+f.right[k]*f.right[k];
    }
    for(auto &v:bands) v=std::sqrt(v);
    return bands;
}

template<class Cancel>
bool breed(const SourceAudio &body,const SourceAudio &motion,SourceAudio &out,
           unsigned seed,Cancel cancel) {
    const int length=int(body.left.size());
    SourceAudio tones;
    if(!renderPlate(body,tones,length,true,24,0,cancel)) return false;
    ResynthAnalysis dry{body,0,body.left.size(),{}}, tonal{tones,0,tones.left.size(),{}};
    ResynthAnalysis donor{motion,0,motion.left.size(),{}};
    const int hops=1+int((motion.left.size()-1)/FFT::hop);
    std::vector<BandLevels> movement(hops);
    BandLevels peak{};
    for(int i=0;i<hops;++i) {
        if(cancel()) return false;
        movement[i]=levels(donor.frame(i));
        for(int b=0;b<8;++b) peak[b]=std::max(peak[b],movement[i][b]);
    }
    // Anchor the body's resonances at its strongest sampled frame. They can
    // still ring on a donor attack that falls after the body itself has decayed.
    int last=(length-1)/FFT::hop, anchor=0;
    float best=-1;
    for(int j=0;j<=std::min(last,48);++j) {
        int i=last*j/std::max(1,std::min(last,48));
        auto energy=levels(dry.frame(i));
        float sum=std::inner_product(energy.begin(),energy.end(),energy.begin(),0.f);
        if(sum>best) { best=sum;anchor=i; }
    }
    auto reference=dry.frame(anchor);
    auto prior=dry.frame(anchor>0?anchor-1:anchor+1);
    Random random{std::mt19937(seed)};
    BandLevels color{}, residual{};
    for(int b=0;b<8;++b) {
        color[b]=.65f+.70f*random.unit();
        residual[b]=.45f+.85f*random.unit();
    }
    const float broadPeak=*std::max_element(peak.begin(),peak.end());
    return overlapAdd(out,length,[&](int center,FFT::Block &l,FFT::Block &r) {
        int i=center/FFT::hop;
        const auto &f=dry.frame(i), &tone=tonal.frame(i);
        float pos=std::min(1.f,center/float(std::max(1,length-1)))*(hops-1);
        int first=int(pos),second=std::min(hops-1,first+1);
        BandLevels env{};
        float broad=0;
        for(int b=0;b<8;++b) {
            env[b]=movement[first][b]+(movement[second][b]-movement[first][b])*(pos-first);
            broad=std::max(broad,env[b]);
        }
        for(int b=0;b<8;++b)
            env[b]=color[b]*(.65f*broad/std::max(1e-7f,broadPeak)
                    +.35f*env[b]/std::max({1e-7f,peak[b],broadPeak*.04f}));
        for(int k=1;k<bins-1;++k) {
            int b=bandForBin(k);
            float advance=plateTau*float((k*FFT::hop)%FFT::size)/FFT::size;
            bool refRight=reference.right[k]>reference.left[k];
            float delta=refRight ? reference.phaseRight[k]-prior.phaseRight[k] : reference.phaseLeft[k]-prior.phaseLeft[k];
            advance+=wrapPhase((anchor>0?delta:-delta)-advance);
            float phase=wrapPhase(advance*(i-anchor));
            float noise=plateTau*random.unit();
            auto channel=[&](float orig,float tracked,float sinePhase,float held,float heldPhase,float noisePhase) {
                return env[b]*(std::polar(.65f*tracked,sinePhase)+std::polar(.50f*held,phase+heldPhase)
                     +std::polar(residual[b]*std::max(0.f,orig-tracked),noisePhase));
            };
            l[k]=channel(f.left[k],tone.left[k],tone.phaseLeft[k],reference.left[k],reference.phaseLeft[k],noise);
            r[k]=channel(f.right[k],tone.right[k],tone.phaseRight[k],reference.right[k],reference.phaseRight[k],noise+f.phaseRight[k]-f.phaseLeft[k]);
        }
    },cancel);
}

// Play the learned stereo bases with newly shaped activations. Preserve stereo
// phase relationships; share random phases across channels for noise components.
template<class Cancel>
bool perform(const std::vector<float> &model,SourceAudio &out,int length,
             unsigned seed,int contour,Cancel cancel) {
    int examples=(int(model.size())-activationOffset)/(snapshots*components);
    if(examples<1 || examples>maxExamples || int(model.size())!=activationOffset+examples*snapshots*components)
        throw std::runtime_error("Invalid learned plate model");
    Random random{std::mt19937(seed)};
    std::array<float,components> speed{},offset{},level{},pulse{},decay{},excitation{};
    std::array<int,components> take{};
    for(int c=0;c<components;++c) {
        // Sample envelopes that actually excited this basis. With dissimilar
        // plates, a uniform donor choice can mute a learned component entirely.
        std::array<float,maxExamples> activity{};
        for (int e=0;e<examples;++e) for (int t=0;t<snapshots;++t)
            activity[e]+=model[activationOffset+(e*snapshots+t)*components+c];
        float draw=random.unit()*std::accumulate(activity.begin(),activity.end(),0.f);
        int e=0;
        while (e+1<examples && draw>=activity[e]) draw-=activity[e++];
        take[c]=e;
        for(int t=0;t<snapshots;++t)
            excitation[c]=std::max(excitation[c],model[activationOffset+(e*snapshots+t)*components+c]);
        speed[c]=.55f+1.1f*random.unit(); offset[c]=.28f*random.unit();
        level[c]=.55f+.9f*random.unit(); pulse[c]=2+std::floor(6*random.unit());
        decay[c]=2.5f+5*random.unit();
    }
    std::array<float,bins> phase{},coherence{};
    for(int k=1;k<bins-1;++k) {
        phase[k]=plateTau*random.unit();
        float crest=0,mean=0;
        for(int c=0;c<components;++c) for(int ch=0;ch<2;++ch) {
            const float *w=&model[(2*c+ch)*bins];
            crest+=w[k];
            for(int d=-4;d<=4;++d) mean+=w[std::clamp(k+d,0,bins-1)]/9.f;
        }
        coherence[k]=std::clamp((crest/(mean+1e-8f)-.9f)*.8f,0.f,1.f);
    }
    return overlapAdd(out,length,[&](int center,FFT::Block &l,FFT::Block &r) {
        float t=std::min(1.f,center/float(std::max(1,length-1)));
        std::array<float,components> activation{};
        for(int c=0;c<components;++c) {
            float u=(t*speed[c]+offset[c])*(snapshots-1);
            int j=int(u)%(2*(snapshots-1));
            int a=snapshots-1-std::abs(j-(snapshots-1));
            int b=snapshots-1-std::abs((j+1)%(2*(snapshots-1))-(snapshots-1));
            const float *h=&model[activationOffset+take[c]*snapshots*components+c];
            float amplitude=h[a*components]+(h[b*components]-h[a*components])*(u-std::floor(u));
            float shape;
            if(contour==0) shape=std::exp(-t*decay[c]);
            else if(contour==1) shape=.28f+.72f*std::sin(3.14159265f*t);
            else shape=.08f+.92f*std::exp(-std::fmod(t*pulse[c]+offset[c],1.f)*decay[c]);
            // A short recorded impulse can now excite a sustained synthetic voice.
            activation[c]=(.80f*amplitude+.20f*excitation[c])*shape*level[c];
        }
        for(int k=1;k<bins-1;++k) {
            float left=0,right=0;
            for(int c=0;c<components;++c) {
                left+=model[(2*c)*bins+k]*activation[c];
                right+=model[(2*c+1)*bins+k]*activation[c];
            }
            float coherent=coherence[k];
            auto carrier=std::polar(coherent,phase[k])+std::polar(1-coherent,plateTau*random.unit());
            l[k]=left*carrier;
            r[k]=right*carrier*std::polar(1.f,model[2*components*bins+k]);
            phase[k]=wrapPhase(phase[k]+plateTau*float((k*FFT::hop)%FFT::size)/FFT::size);
        }
    },cancel);
}
}
