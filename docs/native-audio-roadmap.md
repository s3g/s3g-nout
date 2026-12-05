# NOUT native audio roadmap

The AYN Thor build uses C++ for the main playback readers, FX Zones, the
stereo effects bus, and output limiting. AudioTrack is the playback backend.
The native Oboe/AAudio path remains available for internal comparisons. Java
supplies transport and gesture state and keeps the reference and fallback
paths. The experimental tablet build uses the Java engine.

## Non-negotiable compatibility

- Keep both package identities and their existing project/sample storage.
- Preserve project JSON, preferences, parameter meanings, motion takes, source
  matching, and audible engine transitions.
- Keep Java UI, dual-display behavior, file handling, capture, and controller
  mapping independent of the audio backend.
- Never allocate, lock, perform file I/O, or call into the JVM from the Oboe
  data callback.
- Retain a scalar C++ implementation beside NEON kernels for testing and future
  non-ARM targets.

## Current scope

- The bounded command queue and immutable samples support the native Loop and
  Grains renderer. Wavesets, Formant, and Pulsar also read audio in C++.
- The Thor bus handles FX Zones, Delay Field, Room, Plate, sends, gain,
  metering, and limiting in C++.
- The native normal Loop reader now handles Pitch Lock and Fit Rings, including
  the time alignment search, overlap, and loop seam.
- The live tape reader and its crossfade back to normal playback run in C++.
  Java supplies the gesture and motion clocks, along with reference and fallback
  blocks.
- The eight Control LFOs use the audio worker's rendered-sample clock. The
  renderers apply the mixer, rate and FX send smoothing as audio is read.

## Reference and acceptance tests

- `NoutDspStress` runs the same four-head Grains, Formant, and Pulsar scenes on
  desktop Java and Android `app_process`. It includes Layers, Delay Field, and
  Plate and emits deterministic checksums.
- Add fixed input/output WAV fixtures before each native engine port. Exact
  equality is expected for control/state results; audio uses bounded error and
  spectral-difference thresholds where floating-point order changes.
- On Thor, p99 callback work must stay below 25% of its deadline for the stress
  scene, with zero callback allocations, zero deadline misses, and no thermal
  escalation after a sustained test.
- Route changes, USB disconnect/reconnect, screen recording, background/return,
  and project reload must not leave the stream or engine in a partial state.

## Initial measured baseline

On the connected Snapdragon 8 Gen 2 Thor, the 256-frame Java reference at 48
kHz measured 0.551 ms p99 for four grain heads (166 launches/s per head after
the shared budget) with Layers, Delay Field, and Plate. That is 10.3% of the
5.33 ms block deadline. Four Formant heads measured 0.157 ms p99 and four Pulsar
heads 0.266 ms. Android thermal status remained `0` (cool).

## Native milestone 0.7

- Android NDK `30.0.16248370` is installed as a versioned SDK component. Oboe
  1.11.0 is vendored at commit `b115f47593969fd67a21e9f63640ffef749b5067`.
- The Thor APK contains one stripped, 16 KB-page-aligned `arm64-v8a` library.
  Legacy packages no native library.
- The callback performs no allocation, locking, I/O, or JNI work. A bounded
  256-entry SPSC command queue crosses into the callback, and scalar/NEON
  limiter kernels produce identical fixture output.
- Oboe opens AAudio at 48 kHz. The Thor vendor HAL rejects MMAP streams with
  `INVALID_OPERATION`, so Android supplies a shared 960-frame mixer transport.
  Oboe consistently adapts it to 256-frame callbacks. OpenSL ES also reports a
  960-frame burst and is not a lower-latency alternative on this firmware.
- On-device reference comparison over 12,288 frames measured Loop at maximum
  PCM difference `1`, RMS difference `0.13`; the 32-voice Grains fixture measured
  maximum difference `1`, RMS difference `0.03`.

Java remains the live renderer. The next gate is a persistent native engine
with immutable sample lifetime/retirement and complete control/state commands;
only then can Loop and Grains shadow-render inside the production lifecycle.

## Persistent engine foundation 0.8

The native library now owns a persistent, allocation-free render object rather
than only one-shot parity functions. Immutable PCM objects are constructed on
the control thread and ownership crosses the bounded command queue. Every
pending replacement reserves space in the reverse SPSC retirement queue, so
the render consumer only swaps pointers; deletion stays on the control thread.

Plain commands now cover transport, output gain, head mixer/position/rate/mode,
scrub state, and sample installation. The first persistent renderer implements
the scalar Loop clock and tape-velocity path without becoming the audible app
backend yet. The startup probe performs two render callbacks, replaces one
active sample, reclaims it off the render path, and reports dropped/retired/
overflow counts in the `NOUT-native` log. Acceptance is `Life q0/r1/o0`, a
nonzero render checksum, and unchanged Java DSP fixtures.

The next gate is to expose this object as a production-lifetime JNI session,
mirror Java control changes into it, and shadow-render Loop blocks before Oboe
is permitted to own audible output.

## Production shadow session 0.8.1

Thor now creates one persistent native session with `NoutAudio` and destroys it
only after the Java audio consumer has stopped. Initial PCM and later sample
replacements enter as immutable native objects prepared off the audio thread;
the audio thread transfers their ownership through the SPSC command queue.
Retired sample deletion occurs from the 125 ms UI status tick, never from the
render path.

The Java control boundary mirrors transport, output rate/gain, source matching,
Loop seam controls, mixer/solo, head position/rate/mode, and live scrub state.
Every Thor production block is now shadow-rendered by the persistent C++ Loop
engine while Java remains the only audible output. The shadow output stays in
a fixed native buffer and contributes a running checksum; it never crosses
back into or replaces the Java mix.

The compact live status token is `S<callbacks> a<signal-seen> q<drops>
r<retired> o<overflow> x<invalid>`. The native log records frames and the
running checksum on first
activity and whenever those safety counters change. Acceptance requires the
callback and frame counts to advance with transport/audition, `q0`, `o0`, `x0`,
and retirement to increment after a live sample replacement. The next gate is bounded per-block
Loop comparison for eligible scenes, including accepted tape scrub behavior,
before any native samples reach the audible device stream.

## Production Loop telemetry 0.8.2

Supported dry Loop scenes now compare every audible Java block with the native
shadow block. The JNI boundary copies at most one fixed 256-frame stereo block
into stack storage; the renderer and metric accumulators remain allocation-free.
Eligibility is deliberately strict: effects and tails, Layers processing,
motion, pitch-lock/fit options, radial-only gestures, engine transitions, and
non-Loop audible heads exclude a block instead of contaminating the result.

Steady transport and active tape scrub have independent cumulative metrics.
The status suffixes are `p<blocks>/<maximum>/<RMS>` for steady playback and
`t<blocks>/<maximum>/<RMS>` for scrub. `q`, `o`, and `x` remain the hard safety
gates; parity numbers are diagnostic until the production Loop state machine,
seam blend, gain slews, and accepted scrub filter/servo have been ported. Java
continues to be the only audible renderer.

## Native production tape shadow 0.8.3

The persistent Loop renderer now carries the production gain, pan, rate, and
radius slews; smooth seam overlap and ducking; and the shared output limiter.
The accepted Thor tape behavior is mirrored with double-precision phase,
velocity attack/brake, touch entry/release crossfade, position-servo versus
joystick-velocity intent, four-point Hermite sampling, and the
speed-dependent anti-alias filter. Steady and scrub telemetry are logged again
after each 1,024 and 64 eligible blocks respectively, allowing sustained tests
without per-block logging on the audio thread.

Java remains audible and native remains shadow-only in 0.8.3. Moving the Loop
engine to Oboe output still requires sustained hands-on touch/joystick runs,
route-change tests, and comparison coverage for pitch-lock, fit-rings, and
motion scenes that are intentionally excluded from this gate.

## Paused joystick and audio routing 0.8.4

The shadow renderer receives Java's transport state and audition mask with
each block. Opening the stream for a paused stick gesture keeps the current
tape phase and re-accelerates from rest using the held stick velocity. The
shadow takes its initial ring positions, scrub phase, radius, and speed from
Java when the stream opens, then advances the tape independently. The
startup fixture compares every output sample through a paused cold start,
a 48 to 44.1 kHz reopen while holding the stick, neutral, reversal, release,
and transport resume. The Thor run measured a maximum difference of one PCM
step over 288 blocks. A physical stick sweep on the analog Line output
measured the same maximum across 161 eligible blocks.

Thor logs AudioTrack's active device when the route changes. A disconnected
track receives one immediate reopen attempt while playback or audition is
still requested. The retry becomes available again after 25 successful
blocks. The simulated sample-rate reopen measures DSP parity. An actual
Audiohub attach and detach is still needed to verify Android's USB routing.

## Optional Oboe output 0.8.5

With playback paused, open Mixer and scroll to Output. The AudioTrack button
switches the next playback or audition stream to Oboe (test). Tap the same
button while paused to return to AudioTrack. A fresh app launch selects
AudioTrack. If opening, starting, or feeding Oboe fails, the audio worker
reopens AudioTrack with the current transport and playheads.

Oboe uses a shared stereo AAudio stream. The audio worker feeds a bounded
queue of PCM blocks and its callback consumes those blocks without locks,
allocation, or JNI calls. Dry Loop blocks can come from the native renderer
when every PCM sample differs from Java by at most one step. Other blocks
use the Java render, including Grains and scenes that use Layers or sends.
Capture receives the same PCM handed to the output stream.

On the Thor speaker route, the adjusted buffer delivered both Grains and
Loop at 48 kHz with zero queue underruns. The dry Loop run compared more
than 1,000 blocks within one PCM step and selected native output. Android
detected the Audiohub and NOUT logged the return to the built-in audio on
unplug in the AudioTrack test.

The Audiohub 2x4 opened at 48 kHz, but Android's AAudio stream stayed in
`Starting` after receiving 1,920 frames. NOUT resumed on the same USB
device through AudioTrack. In 0.8.6 the worker can grow the buffer once
while AAudio is still starting. If the callback remains stalled, NOUT
continues through AudioTrack. The 0.8.6 Audiohub retest showed the same
1,920-frame stall and recovered again on AudioTrack at 48 kHz.

## Native Loop and Grains on both outputs 0.8.8

The same PCM comparison now governs both AudioTrack and Oboe. Dry Loop and
Grains blocks can play from the C++ renderer when each sample differs from
Java by at most one PCM step. Projects with effects, other playback engines,
pitch-lock, or fit-rings continue through the Java render. Both renderers
run for comparison and Java continues to publish the interface state.

Recorded motion keeps Java's existing timing and group clocks. Java passes
the per-sample radius and angle targets for active heads in a preallocated
block. C++ applies the targets to the tape servo or independent grain reader.
Each Grains head has 32 persistent voices with the same onset jitter,
pitch, spread, reverse, freeze, and overlap budget as the Java engine.

The Android regression compares paused tape startup, grouped Loop motion,
and four dense Grains heads with live controls and a 44.1 kHz reopen.
`./scripts/test-dsp-stress-android.sh com.s3g.nout.thor --output` adds a
short low-volume Loop and Grains check through both output backends using
temporary demo data. The output check follows the route Android currently
provides. It does not load or modify the user's project.

## Native head taps before effects 0.8.9

AudioTrack and Oboe now use the same pre-effect head path. A supported Loop
or Grains head supplies a stereo float tap in PCM units. Java receives each
tap before routing that head through Layers, Delay, and Reverb. Java owns the
final mix and limiter. Other engines, pitch-lock, and fit-rings use the Java
head renderer in the same block.

The audio worker compares the dry native and Java taps before choosing native
PCM. After eight audible matches, a steady eligible head can skip duplicate
Java waveform reads. Reference blocks recur every 16 blocks and are staggered
across heads. The worker requires fresh matches after control, sample, or
route changes. Java keeps the clocks and cursor state current and continues
running the full reference for tape scrub so the scrub filters are ready
through release. A missing, non-finite, or mismatched tap uses Java audio.

The Thor comparison of Loop, Grains, Pulsar, Layers, Delay Field, and Plate
matched the Java wet mix within one PCM step across 448 blocks. The fixture
also swaps in deliberately incorrect native ring PCM and checks per-head
fallback. With four wet Grains heads, p99 measured 0.517 ms with read skipping,
0.825 ms with both renderers reading waveforms, and 0.524 ms for Java alone.
Both outputs played the wet speaker fixture with zero underruns. The Audiohub
was disconnected during this test.

## Native output bus 0.9.1

The Thor build mixes head audio, smooths the sends, runs Delay Field and
Room/Plate reverb, and applies master gain, stereo limiting, and meters in
C++ for both AudioTrack and Oboe. The app still hands completed PCM blocks to
the selected output backend. The −1 dBFS ceiling and 60 ms release match the
Java reference.

Steady verified Loop and Grains heads publish their native playheads and
reader state. With Layers inactive, those head buffers go directly into the
C++ output bus. While Layers is active, its Java processor runs before that
bus. Java also renders reference blocks, unsupported head modes and options,
and gesture and transition states that need fallback.

`bash scripts/test-native-host.sh` exercises the production JNI mixer,
including Layers changes, delay and reverb automation, effect tails, a
44.1 kHz reopen, output meters, and linked limiting. The same tests run from
the installed APK with `scripts/test-dsp-stress-android.sh`.

## Native Layers, playback readers, and transport fades 0.9.2–0.9.3

All Layers corners now process stereo audio in C++, before the shared delay,
reverb, and master stages. Java supplies the corner settings and XY envelopes
and displays the motion cursor. Wavesets, Formant, and Pulsar also use native
readers in the Thor renderer. The file worker supplies the prepared Wavesets
and Formant analyses when it installs a sample.

A 5 ms stereo fade smooths both transport edges. Playback drains the queued
fade and a short silent buffer before closing either output backend. The
deterministic tests cover all Layers effects, source replacement, new reader
controls and markers, and fades at 44.1, 48, and 96 kHz.

The Legacy APK keeps its Java DSP. Thor still uses its Java Loop and Grains
reference for comparisons and playback cases outside the verified native
head renderer, including Pitch Lock and Fit Rings.

## Tape scrub 0.7.1

Thor High no longer retriggers audition grains while Loop is scrubbed. Its live
Java reference now has a continuous position/velocity tape reader, Hermite
interpolation, velocity-dependent filtering, and click-free entry/release.
Touch positions are timestamped; controller velocity reaches the audio thread
without display-frame integration. Recorded angular motion uses the same path.
When transport is paused, controller input is pure platter velocity: UI target
position is not used as a servo correction, route startup preserves the pending
velocity, and the normal playback motor remains disengaged when movement stops.
The deterministic fixture covers stopping, forward/reverse joystick motion,
seam crossing, release, paused route startup, motor-off behavior, and motion
playback. Legacy deliberately retains the prior audition-voice implementation.
Port this accepted behavior—not the older granular scrub—to the persistent
native Loop engine after hands-on tuning.

### Paused cursor follow-up 0.7.2

Paused audition gestures now keep the ring deck repainting at display cadence.
Previously the DSP reader moved continuously, but the visible playhead only
updated on the 125 ms status refresh while transport was stopped.

### Joystick recording gate 0.7.3

The joystick gesture waits for 220 ms of stable neutral before releasing its
audio grab, so crossing the stick center to reverse direction does not split
the movement. Entering neutral sends zero platter velocity immediately. Take
lifetime is decoupled from that gesture in 0.7.4.

### Immediate motion recording 0.7.4

Thor's Rec button now begins a take immediately and writes the selected head's
current radius and angle as its first point. The first performance input owns
completion: a joystick take continues until Stop rec is tapped, while a touch
take closes when its finger lifts. Finishing either path enables and publishes
the captured loop immediately. The Legacy tablet build keeps its arm-then-touch
workflow, and L2 retains its shorter hold-to-record shortcut.

## Native Pitch Lock and Fit Rings 0.9.23

The Thor audio worker batches position, gain, and rate data for Loop heads
with Pitch Lock or Fit Rings enabled. C++ performs the two-read alignment
search and overlap, including reverse playback, blended rings, and cue
crossfades. The reader reuses the native loop seam interpolator and keeps
independent state for each head and ring.

The 480-block fixture matched Java sample for sample on the Thor. The
four-head wet scene measured 0.288 ms p99 at the tested sample rates.
The live checks reached AudioTrack and Oboe without reported underruns or
missed render deadlines.


## Native tape and audio-clock modulation 0.9.26

The production tape reader uses native Hermite interpolation, seam blending
and the velocity-dependent filter for touch, joystick and recorded motion.
The same C++ block mixes the tape and normal Loop reads during handoff.
The Java fallback retains the filter state and remains available if the
native samples are out of sync. On the Thor, the 480-block Loop fixture
matched the Java reference sample for sample, including paused reversal,
release, cue jumps and a sample-rate reopen.

LFO phase follows output frames at the active sample rate. Level, pan and
playback rate use fractional targets and their existing per-sample slews.
Engine controls and send targets update at block boundaries. The controls
page reads the applied values separately from the saved faders.

A CPU sample on the Thor put 34% of the test workload in Loop PCM reads and
33% in the surrounding Grains render. The stereo interpolation fast path now
uses NEON for adjacent frames. Mono and seam reads retain the scalar path.
The awake Thor's 900-block run with four dense Grains heads, FX Zones,
Delay Field, Plate and all eight LFOs measured 0.781 ms p99 via AudioTrack
and 0.801 ms via Oboe at 48 kHz. Both runs recorded zero underruns and zero
missed render deadlines. The shell benchmark with the display asleep
exceeded the deadline, so run the on-device profile with the display awake
when measuring normal foreground performance.

Use `scripts/test-dsp-stress-android.sh com.s3g.nout.thor --profile` for the
isolated timing run. It reports the dry-read and effects stages and captures
a baseline with modulation off.


## Audiohub output and joystick response 0.9.28

The Thor can request a 96 kHz fast AudioTrack for the Audiohub 2x4. The stereo
mix goes to the first two channels of the quad USB stream. When the Audiohub
route is unavailable, the selected 96 kHz setting falls back to stereo at
48 kHz. WAV and video audio stay at 48 kHz with low-pass filtering before
96 kHz audio is downsampled.

The left stick sends changes in scrub velocity on input dispatch. The display
frame still integrates ring and FX Zone movement between events. The audio
engine retains the existing tape acceleration, braking, and release.

The paired test alternated both controller paths on the same 96 kHz Audiohub
stream. Sixteen synthetic stick events per path measured a median of 85.5 ms
before the change and 56.3 ms after it at the line outputs. The new path
rendered its first detectable change in 8.0 ms. Four underruns occurred during
the preceding cue test, and the count stayed steady through the stick trials.
The separate 10-minute workload had zero sustained underruns. Four dense
Grains heads can still exceed the 2.67 ms render deadline at 96 kHz.
