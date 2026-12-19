// Finite stereo grains from the current plate's measured partials and recorded residual.
// Construction and playback use bounded storage. No transforms or allocations run here.
struct PlatePoints {
    using Peak=field_spectrum::Peak;
    using Read=field_spectrum::Read;
    static constexpr int bands=field_spectrum::bands, peaks=field_spectrum::peaks;
    static constexpr int stipple=12, etch=13;
    struct Grain {
        struct Tone {float phase, step, delta, left, right;};
        std::array<Tone,peaks> tones{};
        std::array<float,bands> mask{}, lpL{}, lpR{};
        int age=0, length=0, count=0, start=0, sourceLength=0, window=0;
        float windowGain=1;
        bool texture=false;
        float bendRatio=1, bend=1, amplitude=1, sourceStep=1, cursor=0;
        float envelope(const Plan& plan) const {
            if (age == 0 || age == length - 1) return 0;
            float phase = float(age) / (length - 1);
            switch (window) {
                case 1: return plan.sinCycle(.5f * phase);
                case 2: return 2.f * std::min(phase, 1.f - phase);
                case 3: { // Tukey: a flat middle half with raised-cosine ends.
                    float taper = std::min(phase, 1.f - phase);
                    if (taper >= .25f) return 1.f;
                    float s = plan.sinCycle(taper);
                    return s * s;
                }
                case 4: case 5: { // A raised-cosine attack and release with an asymmetric peak.
                    float peak = window == 4 ? .125f : .875f;
                    float u = phase < peak ? phase / peak : (1.f - phase) / (1.f - peak);
                    float s = plan.sinCycle(.25f * u);
                    return s * s;
                }
                default: {
                    float s = plan.sinCycle(.5f * phase);
                    return s * s;
                }
            }
        }
        void add(Peak peak,float ratio,float weight,int rate) {
            float hz=peak.hz*ratio;
            if(count>=peaks || hz<12 || hz>.47f*rate || (peak.left+peak.right)*weight<1.e-6f) return;
            tones[count++]={0,hz/rate,peak.delta,peak.left*weight,peak.right*weight};
        }
        void sample(const jshort* pcm,const std::array<float,bands>& coeff,float& l,float& r) {
            const auto& plan=Plan::get();
            float left=0,right=0;
            for(int i=0;i<count;i++) {
                auto& tone=tones[i];
                left+=tone.left*plan.sinCycle(tone.phase);
                right+=tone.right*plan.sinCycle(tone.phase+tone.delta);
                tone.phase=wrap(tone.phase+tone.step*bend);
            }
            bend*=bendRatio;
            if(texture && cursor<sourceLength-1) {
                int ix=int(cursor);
                float sub=cursor-ix;
                const jshort* s=pcm+2*(start+ix);
                float inL=lerp(s[0],s[2],sub)/32768.f, inR=lerp(s[1],s[3],sub)/32768.f;
                float endFade=std::min(1.f,(sourceLength-1-cursor)/(32.f*sourceStep));
                inL*=endFade;inR*=endFade;
                float prevL=0,prevR=0;
                for(int b=0;b<bands;b++) {
                    float lowL=inL,lowR=inR;
                    if(b+1<bands) {
                        lpL[b]+=coeff[b]*(inL-lpL[b]); lpR[b]+=coeff[b]*(inR-lpR[b]);
                        lowL=lpL[b];lowR=lpR[b];
                    }
                    left+=mask[b]*(lowL-prevL);right+=mask[b]*(lowR-prevR);
                    prevL=lowL;prevR=lowR;
                }
                cursor+=sourceStep;
            }
            float gain = amplitude * windowGain * envelope(plan);
            l += gain * left; r += gain * right;
            age++;
        }
    };
    static constexpr int freeSlots = 6;
    std::array<Grain, freeSlots * 4> grains{};
    int usedSlots = 0;
    std::array<float,bands> coeff{};
    unsigned seed=1, mapSeed=0, event=0;
    int clock=0, cachedRate=0, burstCount=0, hit=0, burstPeriod=0,burstSpacing=0;
    int selectedBand=0,firstSet=0;
    float scanPhase=0,burstPosition=0,burstLevel=1, coeffPitch=0;
    static unsigned hash(unsigned v) {
        v^=v>>16;v*=0x7feb352dU;v^=v>>15;v*=0x846ca68bU;return v^(v>>16);
    }
    float random() {seed=hash(seed+1);return float(seed>>8)/16777216.f;}
    void reset(unsigned pathSeed) {*this={};seed=hash(pathSeed);mapSeed=seed;}
    void contact() {clock=0;event=0;hit=0;figureIndex=0;scanPhase=0;}
    static int order(unsigned n,int total,int mode,unsigned randomKey) {
        if(total<=1) return 0;
        if(mode==1) return total-1-int(n%total);
        if(mode==2) return total-1-std::abs(total-1-int(n%(2*total-2)));
        if(mode==3) return int(hash(randomKey+n)%total);
        return int(n%total);
    }
    static float level(Peak x) {return x.left+x.right;}
    static float pct(float v) {return v*.01f;}

    void partition(Grain& g,const Read& frame,const float* c,float ratio,int rate) {
        int sets=int(c[0]), clump=int(c[1]), hold=int(c[3]);
        unsigned group=event/hold;
        if(event>0 && event%(sets*hold)==0 && random()<pct(c[4])) mapSeed=hash(mapSeed+1);
        if(event%(sets*hold)==0) {
            float loudest=0,hz=field_spectrum::centersHz[0];
            for(int i=0;i<peaks;i++) {
                auto x=frame.tone(i);
                if(level(x)>loudest) {loudest=level(x);hz=x.hz;}
            }
            if(loudest<.001f) for(int b=0;b<bands;b++) {
                if(frame.envelope(b)>loudest) {loudest=frame.envelope(b);hz=field_spectrum::centersHz[b];}
            }
            unsigned block=unsigned(hz*field_spectrum::FFT::size/sourceRate)/clump;
            firstSet=int(hash(block+mapSeed)%sets)-order(group,sets,int(c[2]),mapSeed);
        }
        int offset=(order(group,sets,int(c[2]),mapSeed)+firstSet)%sets;
        int chosen=(offset+sets)%sets;
        float floor=std::pow(10.f,c[6]/20), contrast=pct(c[7]), bleed=pct(c[5]);
        auto mask=[&](float hz,float energy,float maxEnergy) {
            unsigned block=unsigned(std::max(0.f,hz)*field_spectrum::FFT::size/sourceRate)/clump;
            int set=int(hash(block+mapSeed)%sets);
            float relative=energy/std::max(1.e-8f,maxEnergy);
            if(relative<floor) return 0.f;
            return (chosen==set ? 1.f : bleed)*lerp(1,relative,contrast);
        };
        float strongest=0,bandMax=0;
        for(int i=0;i<peaks;i++) strongest=std::max(strongest,level(frame.tone(i)));
        for(int b=0;b<bands;b++) bandMax=std::max(bandMax,frame.envelope(b));
        for(int i=0;i<peaks;i++) {
            Peak x=frame.tone(i);
            g.add(x,ratio,mask(x.hz,level(x),strongest),rate);
        }
        g.texture=true;
        for(int b=0;b<bands;b++)
            g.mask[b]=mask(field_spectrum::centersHz[b],frame.envelope(b),bandMax);
    }

    void ridge(Grain& g,const Read& frame,const float* c,float ratio,int rate,float gesture) {
        std::array<Peak,peaks> sorted{};
        int n=0;
        for(int i=0;i<peaks;i++) {
            Peak x=frame.tone(i);
            if(level(x)>1.e-5f && x.hz>12) sorted[n++]=x;
        }
        if(n==0) return;
        std::sort(sorted.begin(),sorted.begin()+n,[](Peak a,Peak b){return level(a)>level(b);});
        float root=sorted[0].hz/c[6];
        n=std::min(n,int(c[0]));
        std::sort(sorted.begin(),sorted.begin()+n,[](Peak a,Peak b){return a.hz<b.hz;});
        int first=order(event*int(c[2]),n,int(c[1]),mapSeed);
        if(gesture>=0) first=(first+n+int(std::round((gesture-.5f)*(n-1))))%n;
        std::array<bool,peaks> used{};
        for(int i=0;i<int(c[3]);i++) {
            int index=(first+i*int(c[4]))%n;
            if(used[index]) break;
            used[index]=true;
            auto x=sorted[index];
            float harmonic=root*std::max(1.f,std::round(x.hz/root));
            x.hz=lerp(x.hz,harmonic,pct(c[5]));
            float top=std::max(1.f,std::exp2(c[7]/12.f));
            if(x.hz*ratio*top<rate*.47f) g.add(x,ratio,1,rate);
        }
        g.bendRatio=std::exp2(c[7]/(12.f*g.length));
    }

    void changes(Grain& g,const field_spectrum::Plate& plate,const Read& frame,
                 const float* c,float t,float ratio,int rate) {
        if(hit==0) {
            float before=t-c[0]*sourceRate/(1000.f*std::max(1,plate.length));
            auto past=field_spectrum::read(plate,std::max(0.f,before));
            float best=-1,bestStrength=0;
            for(int b=0;b<bands;b++) {
                float a=before<0 ? 0.f : past.envelope(b),now=frame.envelope(b);
                float d=int(c[1])==1 ? a-now : int(c[1])==2 ? std::abs(now-a) : now-a;
                float score=std::max(0.f,d);
                float relative=score/std::max(1e-6f,std::max(a,now));
                if(relative<pct(c[2])) score=0;
                float body=pct(c[7])*now;
                if(score+body>best) {
                    best=score+body;selectedBand=b;
                    bestStrength=std::min(1.f,score/std::max(1e-6f,now)+pct(c[7]));
                }
            }
            burstLevel=bestStrength;
        }
        float width=std::max(.1f,pct(c[3]));
        for(int b=0;b<bands;b++) {
            float dist=(b-selectedBand)/width;
            g.mask[b]=std::exp(-.5f*dist*dist);
        }
        for(int i=0;i<peaks;i++) {
            auto x=frame.tone(i);
            g.add(x,ratio,g.mask[field_spectrum::bandAt(x.hz)],rate);
        }
        g.texture=true;
        g.amplitude=burstLevel*std::pow(1.f-pct(c[6]),float(hit));
    }

    #include "PlatePointFigures.h"

    void launch(const Frames& frames,const Frames& partner,const Parameters& p,int engine,int rate) {
        const auto& plate=frames.field;
        const float* c=p.data()+pointControls;
        int period=std::max(1,int(rate/std::clamp(p[pointDensity],1.f,40.f)));
        float travel=p[position]+scanPhase+(p[contactX]>=0 ? p[contactX]-.5f : 0.f);
        float position=1.f-std::abs(1.f-2.f*wrap(.5f*travel));
        if (engine == shear || engine == dendrite) {
            figure(plate, position, p, engine, rate, period);
            scanPhase=2.f*wrap(.5f*(scanPhase+float(clock)*sourceRate/(rate*std::max(2048.f,float(plate.length)))));
            return;
        }
        bool burst = engine == 14;
        if(burst && hit==0) {
            burstPosition=position;burstPeriod=period;burstCount=int(c[4]);
            burstSpacing=std::max(1,int(rate*c[5]*.001f));
        }
        if(burst) position=burstPosition;
        int nextHop = period;
        if (burst) nextHop = hit + 1 < burstCount ? burstSpacing
                : std::max(std::min(burstSpacing,burstPeriod), burstPeriod-(burstCount-1)*burstSpacing);
        if (Grain* slot = startGrain(plate, position, p, rate, nextHop)) {
            Grain& g = *slot;
            auto frame=field_spectrum::read(plate,position);
            if(engine==stipple) partition(g,frame,c,p[pitch],rate);
            else if(engine==etch) ridge(g,frame,c,p[pitch],rate,p[contactX]);
            else if(engine==seam) comparePlates(g,frame,field_spectrum::read(partner.field,position),c,p,rate);
            else changes(g,plate,frame,c,position,p[pitch],rate);
        }
        clock = nextHop;
        if (!burst || ++hit >= burstCount) { hit = 0; ++event; }
        scanPhase=2.f*wrap(.5f*(scanPhase+float(clock)*sourceRate/(rate*std::max(2048.f,float(plate.length)))));
    }

    std::array<float,2> tick(const Frames& f,const Frames& partner,const jshort* pcm,const std::array<float,controls>& p,int engine,int rate) {
        if(rate!=cachedRate || coeffPitch!=p[pitch]) {
            cachedRate=rate;coeffPitch=p[pitch];
            for(int b=0;b+1<bands;b++) {
                float hz=std::sqrt(field_spectrum::centersHz[b]*field_spectrum::centersHz[b+1])*coeffPitch;
                coeff[b]=-std::expm1(-Plan::tau*std::min(.46f,hz/rate));
            }
        }
        if(clock<=0 && p[gain]>0) launch(f,partner,p,engine,rate);
        if(clock>0) clock--;
        float l=0,r=0;
        for (int i = 0; i < usedSlots; ++i) {
            auto& g = grains[i];
            if (g.age < g.length) g.sample(pcm, coeff, l, r);
        }
        while (usedSlots && grains[usedSlots-1].age >= grains[usedSlots-1].length) --usedSlots;
        return {l,r};
    }
};
