# s3g-nout

NOUT is a standalone landscape sampler for Android 8.0 or later. Current
instrument development targets the dual-screen AYN Thor and its high-performance
DSP profile. The original tablet build remains available as the Legacy profile
for the Samsung SM-T700 and other older devices. NOUT opens
with four demo sources and four independently clocked stereo read heads.
The ring deck takes about 60% of the landscape width on tablets.
Transport and controls share the right-hand column. The footer places the
project name to the left of the NOUT title.

## Install

Download [NOUT 0.31](dist/s3g-nout-0.31.apk) and open it on the Android
device, or install it over USB with ADB. The distributed APK is signed
with the certificate used by the earlier `com.s3g.nout` builds.

```sh
adb install --no-streaming -r dist/s3g-nout-0.31.apk
```

## NOUT THOR

The Thor build installs beside standard NOUT as `com.s3g.nout.thor`, with
its own projects, samples, preferences, label, and version sequence. The lower
presentation display holds the transport and tabbed control panel. The upper
display is a title-free performance surface with the ring deck and persistent
FX Zones field side by side. The field is connected to the same
effect position and motion state as the FX page.

In **FX → FX Zones**, tap **Edit Field** and drag an effect point on the upper
screen to move its zone. The lower **Influence** slider enlarges or shrinks the
selected zone. Both changes reshape the equal-power mix while any recorded
motion keeps playing. The palette and layout are saved with the project.
**Edit FX** uses the field's color-coded **A–D** points to choose a zone,
even when its point has moved.
Each head has its own cursor and zone motion take. Select **H1–H4** to
control that head's blend. Its FX Zones send sets the amount of wet signal.

The lower panel keeps the engine inspector visible while **Edit Engine** opens
the selected head's settings. In **Grains**, the inspector previews the
selected window. The picker below it sets the window for newly launched grains.
**Mixer** has **Heads** and **Output** pages, and
**FX → Sends** places the four heads' FX Zones, Delay, and Reverb sends together.

Download [NOUT THOR 0.9.18](dist/s3g-nout-thor-0.9.18-performance-takes.apk), or build and install it with:

```sh
./scripts/build-thor.sh
adb install --no-streaming -r build/s3g-nout-thor.apk
```

The normal `./scripts/build.sh` command continues to build the tablet APK as
`com.s3g.nout`; Thor-only behavior is not enabled in that package.

### Thor High DSP

The `com.s3g.nout.thor` package selects Thor High at startup. It provides 32
grain voices per head, up to 240 grain launches per second, a 96,000 global
grain budget, eight formant and Pulsar voices, full-quality FX Zones pitch for
multiple zones, 512-point ring waveforms, 60 fps motion displays, and a
20–40 ms target buffer for demanding scenes. Legacy retains the previous 16
voices, 120/s ceiling, 28,800 budget, adaptive 83–200 ms heavy-scene buffers,
and 31 fps display updates.

While audio is active, the lower status line reports average/peak DSP deadline
use, AudioTrack underruns (`u`), render deadline misses (`m`), and Android's
thermal status (`T`). Run the deterministic four-head reference benchmark with:

```sh
./scripts/test-dsp-stress.sh
./scripts/test-dsp-stress-android.sh
```

### Thor tape scrub

Thor High uses a continuous tape-head reader for Loop scrubbing. Touch supplies
timestamped absolute positions; the left joystick supplies angular velocity
directly to the audio thread. A position servo smooths acceleration, braking,
direction changes, and seam crossings, while a short crossfade enters and
leaves scrub mode. Four-point Hermite interpolation improves slow movement and
a velocity-dependent low-pass limits aliasing during fast throws. While Play is
running, releasing the head continues playback from the scrubbed position at
the selected Rate. While Play is paused, joystick velocity alone turns the
virtual platter: there is no absolute-position catch-up and no motor advance
after the stick stops. The ring cursor also redraws at display cadence during
a paused scrub instead of stepping on the slower status refresh.

Recorded angular motion uses the same reader, so a captured gesture matches its
live performance. The Legacy profile retains its original audition-voice scrub
for compatibility with the Samsung build.

The native C++/NEON and Oboe/AAudio migration contract is documented in
[`docs/native-audio-roadmap.md`](docs/native-audio-roadmap.md).

### Native audio development

Thor development builds now include the pinned Oboe 1.11.0 core, compiled with
Android NDK r30 as a 16 KB-page-compatible arm64 library. The live instrument
still uses the Java engine as its reference output while engines are migrated
one at a time. On startup, the Thor build silently probes the native stream and
runs Java/C++ Loop and Grains fixtures; the result is shown in the idle status
line and written to `NOUT-native` in logcat.

On the current Thor firmware, AAudio's MMAP-exclusive request is downgraded by
the vendor HAL to a 960-frame shared mixer burst. Oboe's fixed-block adapter
still presents 256-frame DSP callbacks. OpenSL ES reports the same 960-frame
transport, so it provides no lower-latency fallback on this firmware.

Build the native library independently with:

```sh
./scripts/build-native.sh
```

The Thor APK build invokes that script automatically. Standard NOUT does not
package or load the native library and continues to use the Legacy Java path.

The persistent C++ engine now lives for the same duration as Thor's Java audio
engine and shadow-renders every active production block. Live samples and core
controls are mirrored through its bounded queue, but only Java reaches the
speakers. Supported dry Loop scenes also compare the fixed native shadow block
against Java's audible block without allocating. The status line reports
shadow safety counters plus separate steady (`p`) and tape-scrub (`t`)
block/maximum/RMS differences. The native Loop shadow includes the production
seam, limiter, and Thor tape-head servo/filter path; Java remains audible while
hands-on parity coverage is accumulated.

### THOR controls

- **A**, **B**, **X**, and **Y** select heads H1 through H4.
- The left stick moves the selected head: horizontal motion scrubs around the
  rings and vertical motion blends between rings. The right stick moves the
  FX Zones cursor. Both sticks use relative, accelerated movement.
- **Rec** starts head-motion recording immediately, anchored at the head's
  current position. If the left stick takes control, recording continues across
  neutral and repeated gestures until **Stop rec** is tapped. If a ring touch
  takes control, lifting that finger closes the take. Either ending enables the
  new loop immediately. Use **Rec** in FX Zones for the right-stick or touch
  take. Use each panel's **Loop** button to toggle its motion loop.
- The **D-pad** selects tabs, heads, engines, sources, and FX zones as you
  move onto them. The **Stop** button (**Select**) confirms the highlighted
  action. On a slider, it toggles adjustment mode so left/right can change
  the value.
- The **Play** button (**Start**) toggles Play/Pause from any panel.
- **L3** restarts the selected head at 0° with its current ring blend and
  playback rate. **R3** centers the FX Zones cursor.
- **L1** marks **Cue 1** and **L2** jumps to it. **R1** and **R2** do the same
  for **Cue 2**. Assign each cue to a head on the **Cues** page. Their default
  assignments are H1 and H2. Cues save the head's ring and angle with the project.
  A cue jump pauses that head's motion loop so the new position can take effect.

## Build

Use Bash, JDK 17, Android SDK Platform 34 and Build Tools 34.0.0, and
`zip`. The Thor build additionally requires CMake and Android NDK
`30.0.16248370`; Oboe is vendored. Set `JAVA_HOME` or `ANDROID_SDK_ROOT` if
your tools are outside the standard locations.

```sh
./scripts/build.sh
```

The build writes `build/s3g-nout.apk`. A fresh checkout generates a local
signing key in `.debug/`. Android updates require the same signing key as
the installed app. To use an existing key, set `NOUT_KEYSTORE`,
`NOUT_KEY_ALIAS`, `NOUT_STORE_PASSWORD`, and `NOUT_KEY_PASSWORD` as
needed. Keep the keystore private.

## Play

- Buttons marked **▾** open a menu with the current choice checked.
- Tap **Play** to audition. Move a head across rings to blend neighboring
  sources with an equal-power fade. Drag around the ring to scrub in **Loop**, move the grain center in
  **Grains**, cue cycle groups in **Wavesets**, or scan the source in
  **Formant**. The selected engine's
  controls stay active while you drag. Radius-only drags and radius recording
  let the angular clock keep running. **Rate** sets the head's signed speed.
  In the **Loop** engine, **Pitch lock** lets Rate change playback time
  while preserving the sample's pitch. **Fit rings to A** gives all four
  rings the lap duration of A and aligns their positions. With Pitch lock
  off, Rate still transposes all the rings together. Both controls apply
  to the selected head, and the project saves them.
  Drag a head while paused to hear its ring blend. A head at zero rate
  can also audition while you drag across rings. The sound fades on release
  and the audition only follows the heads you touch. A solid arc marks
  Loop, dots mark Grains, grouped ticks mark Wavesets, and alternating
  ticks mark Formant. The blend line stays visible on deselected heads.
- The **Engine** inspector follows the selected head. Loop shows its
  seam and waveform. Grains plots active reads and stereo position.
  Wavesets draws the measured group and highlights the current cycle.
  Formant shows source pitch and identifies granular fallback.
- **Mixer** sets each head’s level, pan, mute, and solo. Several heads can be soloed
  together. Mute takes precedence over solo. The mixer also holds **Output**
  and its peak and RMS readouts. **Loop join** crossfades the ends of
  **Loop** and **Grains** reads, including backward playback. **Seam duck**
  reduces the level at the middle of the crossfade. The join is capped at
  one-quarter of a short source and uses a slightly shorter loop period.
- **FX** shows **Delay**, **Reverb**, and a pre-send effects mix called
  **FX Zones** on Thor and **Layers** on standard NOUT. Thor groups H1–H4
  sends on the **Sends** page. Standard NOUT shows sends on each effect page.
  Delay and Reverb use parallel stereo returns.
  Delay offers time, feedback, and
  ping-pong. Choose **Delay Field** in Delay for four stereo taps with
  adjustable spacing and movement. Reverb offers Room and a diffused Plate, with decay, predelay,
  and damping. Sends follow level, pan, and mute. Muting a head lets any tails
  already in the returns decay. FX settings are saved with the project.
- **FX Zones** and **Layers** start with Dry, Stutter, Spool, and Rerun. On
  Thor, four movable, weighted zones blend with equal-power gains. Standard
  NOUT uses the square XY pad. In **Edit FX**, select a zone or corner and its
  effect, then adjust its settings. Each position retains its own values
  when effects repeat.
  **Filter** adds low-pass, band-pass, and high-pass responses. **Rotary**
  adds horn and drum motion with stereo Doppler. **Pitch/Detune** shifts
  pitch using waveform-aligned overlap-add with separate left and right offsets.
  **Window** sets the Hann window length. Larger windows give the effect more
  source history and add more delay on upward shifts. With 48 kHz output,
  the shifted path runs at 24 kHz for one Pitch/Detune corner, 12 kHz for two,
  and 8 kHz for three or four.
  **Spectral Blur** mixes the stereo source with a band-limited tail that
  follows the pitch of the captured spectrum. [Thru Layers license](licenses/thru-layers.txt).
  The H1–H4 sends set the pre-send effects mix per head, before that head's Delay
  and Reverb sends. Tap **Rec** and drag to record pad motion. **Loop**
  pauses or resumes the take and **Clear** removes it. The project saves
  the pad position, corner assignments and settings, sends, and take.
- **Engine** assigns a playback engine independently to each head. **Loop**
  uses continuous playback. **Grains** runs up to 120 grain launches per
  second with up to 16 simultaneous grains per head. Busy scenes share a
  grain budget, and the engine view shows the running density. It has
  size, density, position spray,
  timing scatter, pitch, reverse chance, and random stereo spread. Pitch is
  independent of the head’s scan rate. **Freeze** holds the grain center.
  Each grain uses the head’s ring blend when it starts. **Wavesets**, adapted
  from Thru, plays groups of cycles measured at rising zero crossings. Set
  group size, repeats, stride, advance, order, process, depth, and analysis
  detail per head. The angle cues a group and the radius blends independent
  readers on adjacent rings. Hold repeats the chosen group. Saved Cutups
  heads open in Loop.
- **Formant**, adapted from Thru, reads voiced recordings with stereo
  pitch-synchronous windows. **Pitch** transposes the contour. **Formant
  shift** changes vowel color independently. **Pitch lock** blends toward
  a selectable **Target note**. **Freeze** holds the source position, and
  angle drags or recorded angle motion can move it. **Roughness** and
  **Subharmonic** shape the pulse train. Noisy or uncertain passages use
  a granular fallback. [Thru Formant license](licenses/thru-formant.txt).
- **Pulsar**, adapted from Thru, plays a train of windowed sample fragments.
  **Pulse rate** controls their repetition. **Form** controls pulse duration
  and **Size** controls the source span read during each pulse. Deck **Rate**
  moves through the source, including at a fixed position at 0×. The ring
  blend and window are captured when a pulse starts. **Source hold** freezes
  the current angle until you move it again. Skew, Omit, Jitter, Spray,
  Reverse chance, and Burst patterns shape successive pulses. Four readers
  per head bound overlap. Three or four active Pulsar heads share a lower
  overlap limit. The inspector shows the actual duration and when it is limited. [Thru Pulsar license](licenses/thru-pulsar.txt).
- With **Head** selected in **Motion**, tap **Rec**, drag a head, and lift to loop the pass. **Drag both**
  records radius and angle. **Radius only** leaves the angular clock running,
  and **Angle only** lets you record scrubs at a chosen radius. Loop uses short
  audible scrub windows for recorded angle. Grains follows the recorded angle
  with its grain center, and Wavesets cues groups along the recorded angle.
  **Loop** toggles playback and **Clear** removes the selected take. A new
  take replaces that head’s previous one.
- Switch **Head** to **Group**, tap **Rec**, and drag up to
  four heads with separate fingers. The first touch starts the take and the
  last lift ends it. Each touched head keeps its own path on the same loop
  clock. Late touches and early lifts hold their first or last position
  until the shared loop reaches their motion. Only touched heads get new
  paths. With **Group** selected, **Loop** and **Clear**
  act on the selected head's linked take. Switch back to **Head**
  to edit a head independently. Projects save the link and each path.
- Open **Library** to search and preview samples. Each entry has **A**, **B**,
  **C**, and **D** buttons to load it onto that ring. The library stays open as you assign samples.
  **Import WAVs** can add several samples at once. **Import WAV** on the
  deck adds a sample and assigns it to the selected ring. NOUT accepts mono
  or stereo PCM or float WAV, up to 60 seconds at 48 kHz. Device and USB
  imports resample to 48 kHz before saving as 16-bit PCM. Reimport an
  older library sample from its original WAV to convert it. **Record mic**
  pauses playback and records up to 30 seconds from the built-in mic. The take also goes into the shared library. Use **Manage**
  to rename or remove imports and mic takes. Samples assigned in the draft
  or a saved project are protected from deletion.
- **Projects** provides **New project**, **Save project**, **Save as**,
  **Open project**, and **Delete project**. Save captures ring assignments,
  motion takes, head placement, mixer, and engine settings. Projects share
  library audio by ID. Deleting a project keeps its samples available.
  The working draft reopens automatically. When switching, NOUT prompts
  before discarding changes. Existing sessions and ring audio migrate into
  the draft and library on first launch. Both are stored on the device in
  NOUT’s app storage.
- **Output** sets master playback gain from −18 to +18 dB. The default is
  +12 dB. A stereo-linked limiter keeps peaks below full scale. The setting
  is saved with the project. Peak and RMS report the outgoing digital signal.
- **Match level** brings up quiet audio in the selected ring without rewriting
  its WAV. Microphone takes enable it by default. The source readout shows the
  original RMS and any gain applied.
- The footer reports the audio stream's rate, buffer size, and underruns
  during playback. NOUT increases the output buffer for heavier
  combinations of engines and shared effects.

## Record on the tablet

Open **Capture → Record on tablet** and choose a format. On Thor, **Both
screens + stereo audio · MP4** stacks the displays in their physical
proportions. The animated controls beside the lower panel show stick travel
and clicks, D-pad and face buttons, Select and Play/Pause, plus the rear
Mark and Trigger buttons for both cues. **Upper screen + stereo audio · MP4**
captures the upper display. For video, grant Android screen capture and keep NOUT open.
Tap **Stop take** to finish the file.
WAV records the app's mix at 48 kHz in stereo without screen capture.
The MP4 uses hardware H.264 video and stereo AAC audio. Its frame rate
depends on how quickly the tablet can draw and encode.

Recordings stay on the tablet. After pairing over USB, open **Tablet
recordings** in the browser to download or delete finished MP4 or WAV takes.
Select **Refresh** to see takes saved while the list was open.

## USB file transfer

Connect the tablet with a USB data cable and enable USB debugging. In NOUT
tap **Capture → Enable**. On the computer, run the launcher with Python 3
and ADB from Android SDK Platform Tools on PATH.

```sh
python3 scripts/usb-capture.py
```

Enter the eight-digit code once. The browser remembers its pairing at the
same address across reloads and cable reconnects while sharing is active.
Use **Stop sharing** in NOUT to end the session. Closing the app also
ends it. **Forget pairing** removes the saved pairing from the browser.
Use `python3 scripts/usb-capture.py --close` to remove the ADB forward.

- **Tablet recordings** downloads and deletes completed MP4 and WAV takes.
- **Sample library** lists imported WAVs and mic takes, shows their ring
  assignments, and sends one or more WAV files to the tablet's Library.
  Uploads accept the same mono and stereo WAV formats and duration limits
  as the app's file picker. Load a new sample onto a ring from **Library**.
  Samples assigned to rings in the draft or used by a saved project are
  protected from deletion.

## SM-T700 and Audiohub 2×4

A temporary overlay fixes the USB audio capability query on the tested
LineageOS 21 build. The Audiohub opened at 48 kHz and played a test stream
with zero reported underruns. The trial limits USB audio to 48 kHz while
loaded. It leaves the system partition intact and clears on reboot.

With the tablet connected directly to the Mac over USB, pause NOUT and run
`python3 scripts/audiohub-overlay.py apply`. Connect the powered Audiohub
through the OTG adapter and select **1–2** on its headphone selector. Use
`status` to check the overlay or `remove` to restore stock without rebooting.
The helper checks the tested library hash and restores the previous ADB
privilege level after restarting Android audio.
