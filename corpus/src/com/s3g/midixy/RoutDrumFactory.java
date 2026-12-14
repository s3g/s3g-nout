package com.s3g.midixy;

import java.util.List;

import static com.s3g.midixy.RoutDrumPatch.Engine.*;
import static com.s3g.midixy.RoutPercussion.Sound.*;

/** TRKR's factory sounds adapted to ROUT's closed/open hats and percussion nodes. */
final class RoutDrumFactory {
    private static final int ATTACK = 0, DECAY = 1, RELEASE = 3;
    private static final int GATE = RoutDrumPatch.GATE, TUNE = RoutDrumPatch.TUNE,
            CUTOFF = RoutDrumPatch.CUTOFF;
    private static final int FM_BEND = 0, FM_SWEEP = 1, FM_RATIO = 2, FM_INDEX = 3, FM_IMPACT = 5,
            FM_NOISE = 6, FM_NOISE_DECAY = 7;
    private static final int RESON_BODY = 0, RESON_RING = 1, RESON_DAMP = 2, RESON_BRIGHT = 3,
            RESON_STRIKE = 4, RESON_POSITION = 5, RESON_NOISE = 6, RESON_STRETCH = 7;
    private static final int WT_BANK = 0, WT_SHAPE = 1, WT_SCAN = 2, WT_SCAN_DECAY = 3, WT_BEND = 4,
            WT_SWEEP = 5, WT_IMPACT = 6, WT_NOISE = 7;
    private static final int NOISE_TYPE = 0, NOISE_COLOR = 1, NOISE_BANDWIDTH = 2, NOISE_RATE = 3,
            NOISE_EDGE = 4, NOISE_WIDTH = 5;

    private RoutDrumFactory() {}

    static void add(List<RoutDrumPresets.Preset> presets) {
        lite(presets, "Rubber Boot", "Rounded kick with a soft thud", KICK, FM,
                new int[] {TUNE, -4, DECAY, 205, CUTOFF, 1600}, FM_NOISE, 3, FM_IMPACT, 11);
        lite(presets, "Click Sub", "Hard click over a low note", KICK, FM,
                new int[] {TUNE, -10, ATTACK, 1, DECAY, 193}, FM_IMPACT, 83, FM_BEND, 46, FM_SWEEP, 29);
        lite(presets, "Deep Wire", "Low shell with a wire tail", SNARE, FM,
                new int[] {TUNE, -5, DECAY, 223, GATE, 315}, FM_NOISE_DECAY, 390, FM_NOISE, 94);
        lite(presets, "Bright Rim", "Metal rim with a short strike", SNARE, FM,
                new int[] {DECAY, 52}, FM_RATIO, 333, FM_INDEX, 274, FM_IMPACT, 72, FM_NOISE, 39);
        lite(presets, "Grain Tick", "High tick with a coarse front", CLOSED_HAT, FM,
                new int[] {TUNE, 8, DECAY, 45}, FM_INDEX, 357, FM_RATIO, 440, FM_IMPACT, 63);
        lite(presets, "Half Open", "Bright noise with a medium tail", CLOSED_HAT, FM,
                new int[] {DECAY, 116, GATE, 155, CUTOFF, 9500}, FM_NOISE, 91, FM_NOISE_DECAY, 210);
        lite(presets, "Half Open", "Bright noise with a medium tail", OPEN_HAT, FM,
                new int[] {DECAY, 125, GATE, 150, CUTOFF, 9500}, FM_NOISE, 91, FM_NOISE_DECAY, 210);
        lite(presets, "Brake Dust", "Low, noisy metal scrape", METAL, FM,
                new int[] {TUNE, -7, DECAY, 170, CUTOFF, 4100}, FM_INDEX, 510, FM_NOISE, 83,
                FM_NOISE_DECAY, 160);
        lite(presets, "Signal Bell", "Bright pitched ring", METAL, FM,
                new int[] {TUNE, 9, DECAY, 570, GATE, 590}, FM_RATIO, 205, FM_INDEX, 202, FM_NOISE, 3);
        lite(presets, "Worn Gong", "Low, dark metal with a long decay", METAL, FM,
                new int[] {TUNE, -8, DECAY, 795, GATE, 825, CUTOFF, 2100}, FM_RATIO, 172, FM_INDEX, 315);
        lite(presets, "Rim Knock", "Higher pitch and a tight decay", TOM, FM,
                new int[] {TUNE, 7, DECAY, 65, GATE, 90}, FM_BEND, 4, FM_INDEX, 192, FM_IMPACT, 62);
        lite(presets, "Club Tom", "Solid mid tom with a quick drop", TOM, FM,
                new int[] {DECAY, 140, GATE, 172}, FM_BEND, 32, FM_SWEEP, 43, FM_IMPACT, 36);
        lite(presets, "Deep Membrane", "Soft deep tom with a long sweep", TOM, FM,
                new int[] {TUNE, -11, DECAY, 485, GATE, 540, CUTOFF, 1700}, FM_SWEEP, 150);
        lite(presets, "Hand Stack", "Dense, bright air", CLAP, FM,
                new int[] {DECAY, 150, CUTOFF, 7000}, FM_NOISE, 96, FM_NOISE_DECAY, 295, FM_INDEX, 174);
        lite(presets, "Tape Hands", "Darker clap with a longer tail", CLAP, FM,
                new int[] {CUTOFF, 2380, RELEASE, 175, DECAY, 225}, FM_NOISE_DECAY, 340, FM_NOISE, 86);
        lite(presets, "Bright Stack", "Wide noise and a hard front", CLAP, FM,
                new int[] {CUTOFF, 10500, DECAY, 165}, FM_INDEX, 190, FM_IMPACT, 67, FM_NOISE, 98);
        lite(presets, "Wood Block", "Short hollow knock", TOM, FM,
                new int[] {DECAY, 66, GATE, 89, CUTOFF, 3100}, FM_RATIO, 242, FM_INDEX, 154);
        lite(presets, "Cowbell", "Steady metallic pitch", METAL, FM,
                new int[] {TUNE, 7, DECAY, 219, GATE, 247}, FM_RATIO, 140, FM_INDEX, 212);
        lite(presets, "Seed Shaker", "Grainy noise and a tight tail", METAL, FM,
                new int[] {DECAY, 104, CUTOFF, 7000}, FM_NOISE, 96, FM_NOISE_DECAY, 169);
        lite(presets, "Low Log", "Low pitched knock", TOM, FM,
                new int[] {TUNE, -11, DECAY, 116}, FM_BEND, 15, FM_SWEEP, 44, FM_IMPACT, 42);
        lite(presets, "Arc Snap", "Bright click with a falling tone", CLAP, FM,
                null, FM_BEND, 38, FM_SWEEP, 49, FM_IMPACT, 86, FM_NOISE, 48);
        lite(presets, "Broken Radio", "Midrange noise and sidebands", CLAP, FM,
                new int[] {CUTOFF, 2900}, FM_RATIO, 960, FM_INDEX, 523, FM_NOISE, 84);
        lite(presets, "Floor Cavity", "Low, ringing shell", KICK, RESON,
                new int[] {TUNE, -6, DECAY, 480, GATE, 490}, RESON_RING, 1050, RESON_DAMP, 26,
                RESON_BRIGHT, 26, RESON_STRIKE, 30, RESON_POSITION, 32);
        lite(presets, "Felt Beater", "Damped shell and soft impact", KICK, RESON,
                new int[] {DECAY, 165, GATE, 210, CUTOFF, 2600}, RESON_RING, 340, RESON_DAMP, 85,
                RESON_BRIGHT, 24, RESON_STRIKE, 18);
        lite(presets, "Short Port", "Close, sharp low-shell strike", KICK, RESON,
                new int[] {GATE, 130, DECAY, 102}, RESON_DAMP, 84, RESON_RING, 240, RESON_STRIKE, 75,
                RESON_POSITION, 38);
        lite(presets, "Room Wire", "Open shell and loose wire", SNARE, RESON,
                new int[] {DECAY, 235, GATE, 280, CUTOFF, 7500}, RESON_RING, 475, RESON_DAMP, 39,
                RESON_BRIGHT, 80, RESON_NOISE, 89);
        lite(presets, "Slack Snare", "Soft return with a deep tail", SNARE, RESON,
                new int[] {TUNE, -7, DECAY, 285, GATE, 330}, RESON_RING, 830, RESON_STRIKE, 35,
                RESON_NOISE, 83);
        lite(presets, "Rim Wire", "Bright, off-center wired strike", SNARE, RESON,
                null, RESON_RING, 251, RESON_DAMP, 71, RESON_BRIGHT, 95, RESON_POSITION, 88,
                RESON_STRIKE, 84);
        lite(presets, "Flat Cap", "Short, damped cymbal tick", CLOSED_HAT, RESON,
                new int[] {CUTOFF, 4900, DECAY, 45}, RESON_DAMP, 97, RESON_RING, 77, RESON_NOISE, 40);
        lite(presets, "Flat Cap", "Short, damped cymbal tick", OPEN_HAT, RESON,
                new int[] {CUTOFF, 4900, DECAY, 125, GATE, 150}, RESON_DAMP, 97, RESON_RING, 77,
                RESON_NOISE, 40);
        lite(presets, "Bright Air", "Long bright cymbal wash", OPEN_HAT, RESON,
                new int[] {DECAY, 192, GATE, 240}, RESON_DAMP, 35, RESON_RING, 480, RESON_BRIGHT, 100,
                RESON_NOISE, 94);
        lite(presets, "Bent Plate", "Darker, stretched metal", METAL, RESON,
                new int[] {DECAY, 300, GATE, 345, TUNE, -5}, RESON_RING, 610, RESON_BRIGHT, 46,
                RESON_STRETCH, 149, RESON_POSITION, 83);
        lite(presets, "Copper Pan", "Dark pitched plate", METAL, RESON,
                new int[] {TUNE, -7, DECAY, 385, GATE, 425}, RESON_BODY, 6, RESON_BRIGHT, 57,
                RESON_POSITION, 74, RESON_RING, 780);
        lite(presets, "High Chime", "Clear, long upper modes", METAL, RESON,
                new int[] {TUNE, 12, DECAY, 850, GATE, 950}, RESON_BODY, 4, RESON_BRIGHT, 96,
                RESON_NOISE, 3, RESON_RING, 1700);
        lite(presets, "Hollow Skin", "Deep shell with round decay", TOM, RESON,
                new int[] {TUNE, -7, DECAY, 485, GATE, 490}, RESON_RING, 980, RESON_DAMP, 28,
                RESON_STRIKE, 23, RESON_POSITION, 12);
        lite(presets, "Stick Rim", "Very short, off-center strike", TOM, RESON,
                new int[] {TUNE, 8, DECAY, 74, GATE, 110}, RESON_POSITION, 88, RESON_RING, 180,
                RESON_BRIGHT, 85, RESON_STRIKE, 88);
        lite(presets, "Frame Tom", "Soft attack with exposed modes", TOM, RESON,
                new int[] {DECAY, 275, GATE, 340}, RESON_RING, 670, RESON_DAMP, 37, RESON_STRIKE, 30,
                RESON_POSITION, 56);
        lite(presets, "Damped Head", "Tight, low and short", TOM, RESON,
                new int[] {TUNE, -5, DECAY, 120, GATE, 155}, RESON_RING, 205, RESON_DAMP, 91);
        lite(presets, "Room Hands", "Short shell with spreading noise", CLAP, RESON,
                new int[] {DECAY, 220, GATE, 260}, RESON_RING, 300, RESON_BRIGHT, 80, RESON_NOISE, 96,
                RESON_POSITION, 62);
        lite(presets, "Dry Palms", "High damping and a fast slap", CLAP, RESON,
                new int[] {DECAY, 82, GATE, 110, RELEASE, 48}, RESON_RING, 95, RESON_DAMP, 94,
                RESON_STRIKE, 78, RESON_NOISE, 63);
        lite(presets, "Slap Room", "Long, loose clap shell", CLAP, RESON,
                new int[] {DECAY, 300, GATE, 365}, RESON_RING, 475, RESON_DAMP, 44, RESON_STRIKE, 58,
                RESON_NOISE, 96);
        lite(presets, "Thin Hands", "Bright strike with little body", CLAP, RESON,
                null, RESON_BODY, 5, RESON_BRIGHT, 95, RESON_DAMP, 87, RESON_RING, 107, RESON_NOISE, 94);
        lite(presets, "Sine Thump", "Clean sub and a short attack", KICK, WT,
                new int[] {TUNE, -7, DECAY, 370, GATE, 400}, WT_BANK, 0, WT_SHAPE, 4, WT_SCAN, 8,
                WT_IMPACT, 16, WT_NOISE, 0);
        lite(presets, "Saw Punch", "Grainy attack and fast scan", KICK, WT,
                new int[] {DECAY, 105, GATE, 140, CUTOFF, 5400}, WT_BANK, 2, WT_SHAPE, 27, WT_SCAN, 85,
                WT_SCAN_DECAY, 52, WT_BEND, 36);
        lite(presets, "Clean Pulse", "Round bass with a quick drop", KICK, WT,
                new int[] {DECAY, 111}, WT_BANK, 1, WT_SHAPE, 15, WT_BEND, 23, WT_SWEEP, 34, WT_IMPACT, 6);
        lite(presets, "Odd Wire", "Hollow harmonics and strong noise", SNARE, WT,
                new int[] {CUTOFF, 6500}, WT_BANK, 3, WT_SHAPE, 47, WT_SCAN, 77, WT_SCAN_DECAY, 140,
                WT_NOISE, 93, WT_IMPACT, 59);
        lite(presets, "Dry Glass", "Thin, bright snap", SNARE, WT,
                new int[] {CUTOFF, 8300, DECAY, 86}, WT_BANK, 7, WT_SHAPE, 52, WT_SCAN, 39, WT_NOISE, 65);
        lite(presets, "Dust Snare", "Darker tail with coarse noise", SNARE, WT,
                new int[] {TUNE, -5, CUTOFF, 2750, DECAY, 231, GATE, 250}, WT_BANK, 1, WT_SHAPE, 36,
                WT_NOISE, 93);
        lite(presets, "Hollow Air", "Noisy hat with a receding scan", CLOSED_HAT, WT,
                new int[] {DECAY, 193, GATE, 230}, WT_BANK, 6, WT_SHAPE, 82, WT_SCAN, -71,
                WT_SCAN_DECAY, 230, WT_NOISE, 90);
        lite(presets, "Sharp Fleck", "Bright scan with a tight tail", CLOSED_HAT, WT,
                new int[] {GATE, 62, DECAY, 39}, WT_BANK, 2, WT_SHAPE, 68, WT_SCAN, 51, WT_SCAN_DECAY, 30);
        lite(presets, "Cloud Hat", "Soft onset with a long air tail", CLOSED_HAT, WT,
                new int[] {ATTACK, 7, DECAY, 261, GATE, 340, CUTOFF, 7200}, WT_BANK, 5, WT_NOISE, 97);
        lite(presets, "Fractured Glass", "Short, rough glass hit", METAL, WT,
                new int[] {DECAY, 151}, WT_BANK, 7, WT_SHAPE, 64, WT_SCAN, -60, WT_SCAN_DECAY, 124,
                WT_IMPACT, 61, WT_NOISE, 50);
        lite(presets, "Quiet Bell", "Soft glass-like tone", METAL, WT,
                new int[] {DECAY, 695, GATE, 730}, WT_BANK, 7, WT_SHAPE, 20, WT_NOISE, 0, WT_IMPACT, 4,
                WT_SCAN, -29);
        lite(presets, "Metal Reed", "Falling scrape with a hard front", METAL, WT,
                new int[] {TUNE, -4}, WT_BANK, 4, WT_SHAPE, 59, WT_SCAN, -87, WT_SCAN_DECAY, 208,
                WT_IMPACT, 75);
        lite(presets, "Hollow Tap", "Short, high knock", TOM, WT,
                new int[] {TUNE, 7, DECAY, 64, GATE, 95}, WT_BANK, 6, WT_SHAPE, 68, WT_SCAN, -33,
                WT_SCAN_DECAY, 53, WT_IMPACT, 65);
        lite(presets, "Soft Skin", "Round tom with a soft onset", TOM, WT,
                new int[] {ATTACK, 7, DECAY, 245, GATE, 270}, WT_BANK, 0, WT_SHAPE, 21, WT_BEND, 21,
                WT_IMPACT, 7);
        lite(presets, "Odd Rim", "Bright off-center knock", TOM, WT,
                new int[] {DECAY, 74, GATE, 103}, WT_BANK, 3, WT_SHAPE, 67, WT_SCAN, 61, WT_BEND, 5,
                WT_IMPACT, 82);
        lite(presets, "Odd Slap", "Short, coarse clap", CLAP, WT,
                new int[] {GATE, 112, DECAY, 88}, WT_BANK, 3, WT_SHAPE, 78, WT_SCAN, -64,
                WT_SCAN_DECAY, 63, WT_NOISE, 57, WT_IMPACT, 70);
        lite(presets, "Palm Grain", "Rough clap with a fast tail", CLAP, WT,
                new int[] {DECAY, 85, GATE, 120, RELEASE, 46}, WT_BANK, 2, WT_SHAPE, 58, WT_NOISE, 78);
        lite(presets, "Glass Hands", "Bright, spreading clap tail", CLAP, WT,
                new int[] {DECAY, 217, GATE, 250}, WT_BANK, 7, WT_SHAPE, 63, WT_SCAN, -89,
                WT_SCAN_DECAY, 202, WT_NOISE, 87);
        lite(presets, "Steel Breath", "Longer open hat", OPEN_HAT, NOISE,
                new int[] {DECAY, 270, GATE, 320}, NOISE_EDGE, 24, NOISE_WIDTH, 48);
        lite(presets, "Fine Dust", "Fine scattered high impulses", CLOSED_HAT, NOISE,
                null, NOISE_TYPE, 1, NOISE_RATE, 108, NOISE_EDGE, 27);
        lite(presets, "Fine Dust", "Fine scattered high impulses", OPEN_HAT, NOISE,
                new int[] {DECAY, 270, GATE, 295}, NOISE_TYPE, 1, NOISE_RATE, 108, NOISE_EDGE, 27);
        lite(presets, "Wire Tangle", "Open crackle with a bright attack", SNARE, NOISE,
                new int[] {DECAY, 161, GATE, 182}, NOISE_TYPE, 2, NOISE_RATE, 220, NOISE_WIDTH, 58);
        lite(presets, "Pin Snare", "Narrow tuned band", SNARE, NOISE,
                null, NOISE_COLOR, 4, NOISE_BANDWIDTH, 19, NOISE_WIDTH, 3);
        lite(presets, "Broken Coil", "Wide static with a short tail", SNARE, NOISE,
                new int[] {RELEASE, 23}, NOISE_TYPE, 3, NOISE_WIDTH, 77);
        lite(presets, "Paper Stack", "Muted crackling attack", CLAP, NOISE,
                null, NOISE_TYPE, 2, NOISE_COLOR, -22, NOISE_RATE, 83, NOISE_WIDTH, 44);
        lite(presets, "Bright Hands", "Sharp bright crackles", CLAP, NOISE,
                null, NOISE_TYPE, 2, NOISE_COLOR, 70, NOISE_RATE, 210, NOISE_EDGE, 85);
        lite(presets, "Relay Slap", "Compact spread clicking", CLAP, NOISE,
                new int[] {DECAY, 62}, NOISE_TYPE, 4, NOISE_RATE, 160, NOISE_WIDTH, 60);
        lite(presets, "Concrete Clap", "Dense static and a wide tail", CLAP, NOISE,
                new int[] {DECAY, 205, GATE, 235}, NOISE_TYPE, 3, NOISE_RATE, 105, NOISE_WIDTH, 74);
        lite(presets, "Relay Click", "A small mechanical tick", METAL, NOISE,
                null, NOISE_TYPE, 4, NOISE_RATE, 22, NOISE_EDGE, 87);
        lite(presets, "Dropout", "Sparse low digital pulses", METAL, NOISE,
                null, NOISE_TYPE, 5, NOISE_COLOR, -57, NOISE_RATE, 34);
        lite(presets, "Popcorn", "Wide irregular dust", METAL, NOISE,
                null, NOISE_TYPE, 1, NOISE_RATE, 62, NOISE_WIDTH, 72);
        lite(presets, "Cold Contact", "Held static and a fast gate", METAL, NOISE,
                new int[] {DECAY, 49, GATE, 65}, NOISE_TYPE, 3, NOISE_RATE, 56);
        full(presets, "FM Bass", "Low two-operator tone with feedback", FM_FULL,
                FullFmPatch.TUNE, -120, FullFmPatch.INDEX1, 300, FullFmPatch.FEEDBACK, 15,
                FullFmPatch.HARM, -25, FullFmPatch.CUTOFF, 6000, FullFmPatch.DECAY1, 350,
                FullFmPatch.END1, 35, FullFmPatch.END2, 0);
        full(presets, "FM Bell", "Serial operators with a long metal decay", FM_FULL,
                FullFmPatch.MODE, 1, FullFmPatch.ALGORITHM, 1, FullFmPatch.RATIO1, 20000,
                FullFmPatch.RATIO2, 35000, FullFmPatch.INDEX1, 400, FullFmPatch.INDEX2, 300,
                FullFmPatch.BEND, 0, FullFmPatch.DECAY, 3000, FullFmPatch.DECAY1, 2200,
                FullFmPatch.DECAY2, 1000, FullFmPatch.END1, 0, FullFmPatch.END2, 0, FullFmPatch.HARM, 15,
                FullFmPatch.IMPACT, 10);
        full(presets, "FM Keys", "Parallel modulation with an accent on the upper operator", FM_FULL,
                FullFmPatch.ALGORITHM, 2, FullFmPatch.RATIO2, 70000, FullFmPatch.INDEX1, 230,
                FullFmPatch.INDEX2, 120, FullFmPatch.DECAY1, 800, FullFmPatch.END1, 15,
                FullFmPatch.DECAY2, 120, FullFmPatch.END2, 0, FullFmPatch.HARM, -10);
        full(presets, "FM Pad", "Stereo detune with a slow rise in modulation", FM_FULL,
                FullFmPatch.ALGORITHM, 1, FullFmPatch.RATIO2, 5000, FullFmPatch.INDEX1, 200,
                FullFmPatch.INDEX2, 100, FullFmPatch.ATTACK1, 800, FullFmPatch.ATTACK2, 1500,
                FullFmPatch.DECAY1, 1200, FullFmPatch.DECAY2, 1800, FullFmPatch.END1, 80,
                FullFmPatch.END2, 50, FullFmPatch.DETUNE, 90, FullFmPatch.HARM, 20);
        full(presets, "Reson Open", "Open body with a long ring", RESON_FULL,
                FullResonPatch.HIT, 0, FullResonPatch.PUNCH, 0, FullResonPatch.DECAY, 1800,
                FullResonPatch.COUPLING, 15);
        full(presets, "Reson Kick", "Heavy body with a short pitch fall", RESON_FULL,
                FullResonPatch.MODE, 1, FullResonPatch.MODEL, 1, FullResonPatch.TUNE, -240,
                FullResonPatch.DECAY, 550, FullResonPatch.BRIGHTNESS, 25, FullResonPatch.DAMPING, 65,
                FullResonPatch.MASS, 85, FullResonPatch.BEND, 280, FullResonPatch.SWEEP, 22,
                FullResonPatch.HIT, 25, FullResonPatch.HARDNESS, 70, FullResonPatch.PUNCH, 75,
                FullResonPatch.DRIVE, 15);
        full(presets, "Reson Bell", "Bright ringing body and hard strike", RESON_FULL,
                FullResonPatch.MODE, 1, FullResonPatch.MODEL, 4, FullResonPatch.DECAY, 2000,
                FullResonPatch.BRIGHTNESS, 75, FullResonPatch.DAMPING, 15, FullResonPatch.MASS, 25,
                FullResonPatch.HIT, 35, FullResonPatch.HARDNESS, 80, FullResonPatch.HIT_DECAY, 20,
                FullResonPatch.PUNCH, 45, FullResonPatch.DRIVE, 8);
        full(presets, "Reson Crash", "Stereo metal body with a long noise decay", RESON_FULL,
                FullResonPatch.MODE, 1, FullResonPatch.MODEL, 6, FullResonPatch.TUNE, 120,
                FullResonPatch.DECAY, 1700, FullResonPatch.BRIGHTNESS, 85, FullResonPatch.DAMPING, 25,
                FullResonPatch.MASS, 15, FullResonPatch.NOISE, 35, FullResonPatch.NOISE_DECAY, 1200,
                FullResonPatch.COLOR, 85, FullResonPatch.HIT, 40, FullResonPatch.COUPLING, 35,
                FullResonPatch.DETUNE, 60, FullResonPatch.PUNCH, 45, FullResonPatch.DRIVE, 10);
        full(presets, "Table Sub Wave", "Triangle oscillator and sub", WT_FULL,
                FullTablePatch.SHAPE, 1, FullTablePatch.SUB, 20);
        full(presets, "Table Spline Drift", "Eight-point spline with stereo drift", WT_FULL,
                FullTablePatch.TYPE, 1, FullTablePatch.POINTS, 80, FullTablePatch.DRIFT, 65,
                FullTablePatch.DYNAMICS, 34);
        full(presets, "Metal Bank", "Twenty-four metallic bands", NOISE_FULL,
                FullNoisePatch.COUNT_BANDS, 240, FullNoisePatch.STYLE, 2);
        full(presets, "Air Dust", "Fine overlapping impulses", NOISE_FULL,
                FullNoisePatch.TYPE, 1, FullNoisePatch.RATE, 1350, FullNoisePatch.SIZE, 55);
        full(presets, "Noise Cuts", "Clusters of short noise bursts", NOISE_FULL,
                FullNoisePatch.TYPE, 5, FullNoisePatch.RATE, 720, FullNoisePatch.SIZE, 2000);
        full(presets, "Data Bursts", "Repeating digital grains", NOISE_FULL,
                FullNoisePatch.TYPE, 6, FullNoisePatch.SIZE, 180, FullNoisePatch.FAULT, 62);

        lite(presets, "Silver Wash", "Bright wavetable sweep over a long noise tail", OPEN_HAT, WT,
                new int[] {DECAY, 260, GATE, 300, CUTOFF, 14800}, WT_BANK, 7, WT_SCAN, 58, WT_SCAN_DECAY, 240,
                WT_SHAPE, 76, WT_NOISE, 69);
        lite(presets, "Loose Mesh", "Darker hat with a short metallic rattle", OPEN_HAT, WT,
                new int[] {DECAY, 150, GATE, 180, CUTOFF, 8900}, WT_BANK, 4, WT_SCAN, -64, WT_SCAN_DECAY, 91,
                WT_SHAPE, 31, WT_NOISE, 53);

        lite(presets, "Cabinet Thump", "Low, narrow noise body with a soft front", KICK, NOISE,
                new int[] {TUNE, -7, DECAY, 210, CUTOFF, 740}, NOISE_COLOR, -100, NOISE_BANDWIDTH, 10,
                NOISE_WIDTH, 3);
        lite(presets, "Floor Pulse", "Low band with a short burst", KICK, NOISE,
                new int[] {DECAY, 88, CUTOFF, 2200}, NOISE_COLOR, -76, NOISE_BANDWIDTH, 18,
                NOISE_EDGE, 75);
        lite(presets, "Fibre Tom", "Dark, pitched noise with a tight tail", TOM, NOISE,
                new int[] {TUNE, -4, DECAY, 185, CUTOFF, 2850}, NOISE_COLOR, -60,
                NOISE_BANDWIDTH, 22, NOISE_EDGE, 40);
        lite(presets, "Hollow Static", "A short static pulse through a low band", TOM, NOISE,
                new int[] {DECAY, 124, CUTOFF, 3150}, NOISE_TYPE, 3, NOISE_COLOR, -42,
                NOISE_BANDWIDTH, 28, NOISE_RATE, 31);

        tableDrum(presets, "Table WT Kick", "Two-bank low strike", KICK, 0);
        tableDrum(presets, "Table WT Snare", "Bright sweep with a noise tail", SNARE, 1);
        tableDrum(presets, "Table WT Hat", "Tight metallic strike", CLOSED_HAT, 3);
        tableDrum(presets, "Table WT Open", "Longer metallic wash", OPEN_HAT, 3,
                FullTablePatch.DECAY, 350, FullTablePatch.NOISE_DECAY, 2200);
        tableDrum(presets, "Table WT Tom", "Rounded falling wavetable body", TOM, 2);
        tableDrum(presets, "Table WT Clap", "Pitched front and filtered noise", CLAP, 4);
        tableDrum(presets, "Table WT Metal", "Slow sweep between two bright banks", METAL, 5);
    }

    private static void lite(List<RoutDrumPresets.Preset> items, String name, String detail,
                             RoutPercussion.Sound sound, RoutDrumPatch.Engine engine,
                             int[] shape, int... tone) {
        RoutDrumPatch patch = RoutDrumPatch.preset(sound.ordinal(), engine);
        if (shape != null) {
            for (int i = 0; i < shape.length; i += 2) {
                int field = shape[i];
                RoutDrumPatch.Parameter param = RoutDrumPatch.SHAPE[field];
                int value = Math.max(param.min, Math.min(param.max, shape[i + 1]));
                patch = patch.editShape(field, value);
            }
        }
        for (int i = 0; i < tone.length; i += 2) {
            RoutDrumPatch.Parameter param = engine.parameters[tone[i]];
            patch = patch.editTone(tone[i], Math.max(param.min, Math.min(param.max, tone[i + 1])));
        }
        items.add(new RoutDrumPresets.Preset(name, detail, patch));
    }

    private static void full(List<RoutDrumPresets.Preset> items, String name, String detail,
                             RoutDrumPatch.Engine engine, int... changes) {
        for (RoutPercussion.Sound sound : RoutPercussion.SOUNDS) {
            items.add(new RoutDrumPresets.Preset(name, detail, RoutDrumPatch.fullPreset(sound.ordinal(), engine, changes)));
        }
    }

    private static void tableDrum(List<RoutDrumPresets.Preset> items, String name, String detail,
                                  RoutPercussion.Sound sound, int model, int... changes) {
        int[] start = FullTablePatch.drumStart(model);
        int[] words = java.util.Arrays.copyOf(start, start.length + changes.length);
        System.arraycopy(changes, 0, words, start.length, changes.length);
        items.add(new RoutDrumPresets.Preset(name, detail, RoutDrumPatch.fullPreset(sound.ordinal(), WT_FULL, words)));
    }
}
