#pragma once
#include "PlateFft.h"

namespace slab_selfsim {
using Plan = s3g_thru_synth::ResynthPlan;
using Audio = s3g_thru_synth::SourceAudio;
constexpr int bands = 16;
struct Spectrum {
    std::array<float,Plan::bins> magnitude{};
    std::array<float,bands> shape{};
    float energy=0;
};
inline Spectrum analyse(const Audio& input, int center, Plan::Block& bins) {
    const auto& fft=Plan::get();
    for(int i=0;i<Plan::size;i++) {
        int p=center+i-Plan::size/2;
        bins[i]=p<0 || p>=int(input.left.size()) ? Plan::Complex{} :
            Plan::Complex(input.left[p],input.right[p])*fft.window[i];
    }
    fft.fft(bins);
    Spectrum out;
    static const auto band=[] {
        std::array<int,Plan::bins> result{};
        for(int k=1;k<Plan::bins;k++)
            result[k]=std::min(bands-1,int(1.55f*std::log2(1.f+k)));
        return result;
    }();
    for(int k=0;k<Plan::bins;k++) {
        float power=std::norm(bins[k])+std::norm(bins[(Plan::size-k)%Plan::size]);
        out.magnitude[k]=std::sqrt(power);
        out.shape[band[k]]+=power;
        out.energy+=power;
    }
    for(float& x:out.shape) x=std::sqrt(x/std::max(1.e-12f,out.energy));
    return out;
}

// Revoice quieter frames from the same plate. Both channels share the gain of each
// frequency bin, so borrowing spectral detail preserves the local stereo phase.
template<class Cancel>
bool render(const Audio& in,Audio& out,float match,Cancel cancelled) {
    const int length=int(in.left.size());
    out=in;
    if(length<Plan::size) return true;
    const int hop=Plan::hop;
    const int count=std::min(64,1+(length-Plan::size)/hop);
    struct Donor {int center; Spectrum spectrum;};
    std::vector<Donor> donors;
    Plan::Block bins{};
    for(int i=0;i<count;i++) {
        if(cancelled()) return false;
        int center=Plan::size/2+int(int64_t(i)*(length-Plan::size)/std::max(1,count-1));
        donors.push_back({center,analyse(in,center,bins)});
    }
    const auto& fft=Plan::get();
    const float threshold=.60f+.39f*std::clamp(match,0.f,1.f);
    // Add only the wet-minus-dry difference. Regions with no suitable match,
    // including quiet boundaries, survive sample-exact without a normalization pass.
    for(int center=0;center<length+Plan::size/2;center+=hop) {
        if(cancelled()) return false;
        Spectrum here=analyse(in,center,bins);
        if(here.energy<1.e-6f) continue;
        const Donor* best=nullptr;
        float score=threshold;
        for(const auto& d:donors) {
            if(d.spectrum.energy<2*here.energy || std::abs(d.center-center)<Plan::size/2) continue;
            float similarity=0;
            for(int b=0;b<bands;b++) similarity+=here.shape[b]*d.spectrum.shape[b];
            if(similarity>score) {score=similarity;best=&d;}
        }
        if(!best) continue;
        float gain=std::sqrt(here.energy/best->spectrum.energy);
        float floor=.001f*std::sqrt(here.energy);
        for(int k=0;k<Plan::bins;k++) {
            float adjust=std::clamp((gain*best->spectrum.magnitude[k]+floor)/(here.magnitude[k]+floor),.08f,5.f)-1;
            bins[k]*=adjust;
            if(k>0 && k<Plan::size/2) bins[Plan::size-k]*=adjust;
        }
        fft.fft(bins,true);
        for(int i=0;i<Plan::size;i++) {
            int p=center+i-Plan::size/2;
            if(p<0 || p>=length) continue;
            float w=fft.window[i]*(2.f/3); // Four overlapping squared Hann windows sum to 1.5.
            out.left[p]+=w*bins[i].real(); out.right[p]+=w*bins[i].imag();
        }
    }
    return true;
}
}
