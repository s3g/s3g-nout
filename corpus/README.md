# s3g SLAB Corpus

A dual-screen sample instrument for the AYN Thor, based on the controls and layout of s3g ROUT. Eight independent banks each provide six gesture paths. Assign a bank to **TIME**, **SPECTRAL**, or **MIDI CC**.

1. Open **BANK**, select a bank, and choose **TIME** or **SPECTRAL**.
2. On **SOUND**, load one or more WAVs together, or choose a folder. SLAB reads existing WAV cue markers and uses Thru's Material analysis with FluCoMa to find slices and rank similar fragments.
3. In **SOUND**, tap **DRAW** beside **CLIP** to switch to **KEYS**. In **FIELD**, DRAW follows your finger through fragments. KEYS plays the cell under each new touch until release and supports chords. Use **PATH** or **NOTES** with **CAPTURE** to record either gesture. Six paths can play together. **RINGS** shows and scrubs their loops. **SPACE → TERRAIN** shows a 3D surface of the selected material sort. **PRESSURE** shows recorded touch pressure.
4. Use **BROWSE SOUNDS** to choose a sound engine per path and **EDIT** to open Amp ADSR, Filter ADSR, and then the selected engine’s parameter pages. Each path has its own envelopes.
5. Open **CLIPS** from Sound or Scenes and choose one of four slots per bank. Each holds independent engine, envelope, mixer and send movements. Switching slots during playback restarts the selected clip. Recording a control replaces its previous take. The Control Clip window shows the recorded parameters by path, their curves, and a shared playhead. The engine editor's sliders and value readouts follow the same clip during playback. **LENGTH** stretches the recorded timing. **SLEW** smooths continuous engine and envelope parameters over 0–500 ms, with 35 ms as the default and 0 for Off. The curves show the recording and the moving dots show the smoothed values. Save the paths, clips, material layout, mixer, and engine settings in **SCENES**. Projects include referenced WAV files.
6. For controller use, a **MIDI CC** bank can send to USB, modulate other SLAB banks internally, or do both.

Move or resize regions with **MOVE CELLS**. The Field shades its cells using the chosen sort. Timbre uses spectral brightness and noisiness. Level uses relative RMS. Length and Source use fragment duration and position in the import.

## Send samples from a computer

1. On the Thor, open **SETUP → FILES → APP FOLDER**. Select **Documents** and accept the Android folder grant. This creates **Documents / s3g SLAB / Samples**.
2. Select **WI-FI SHARE**. Open the address shown on the Thor from a computer on the same network and enter the pairing code. For a Mac USB connection, choose **USB Finder** and open [Mount SLAB.command](../scripts/Mount%20SLAB.command). Copy WAVs into the mounted **Samples** folder and eject it in Finder when finished.
3. Use **Choose files** to select one or more WAVs, or **Choose WAV folder** to transfer a folder with its subfolders. Click **Send**. One loose WAV goes into **Samples**. Multiple loose WAVs are grouped in a new **WAV selection** folder. A folder upload keeps the original folder structure under **Samples**.
4. Back on the Thor, open **TIME** or **SPECTRAL** and go to **SOUND → FOLDER** and select the folder you sent. **LOAD WAVS** also lets you make a group from a selection. Touch and hold the first filename until the selection count appears, tap the other WAVs, then tap **Select** at the upper right. When an uploaded folder contains subfolders, select the subfolder containing the WAVs you want to play.

## Sample guidelines

- **52 MB per WAV** for transfer and import. Use mono or stereo PCM WAV at 16, 24, or 32 bits, or 32-bit float WAV. Sample rates from 8 to 192 kHz are supported. 44.1 or 48 kHz is a good default.
- On a **TIME** or **SPECTRAL** bank, open **SOUND → MATERIAL** (shown as **CELLS** after loading a corpus). Set the **CELL LIMIT**, **REST CELLS**, **SINGLE WAV** duration, **PER FILE** duration, and **GROUP TOTAL** budget. For example, 12 rests at a limit of 64 leave room for 52 playable cells. SLAB spreads the silent cells across the field and can show fewer than 64 total cells if the import yields fewer fragments. Default limits are 128 cells, 120 seconds for a single WAV, 45 seconds per file in a group, and 600 seconds total. The total is shared evenly across up to 32 selected WAVs or WAVs directly in the chosen folder. Analysis reads from the beginning of each file and retains up to two seconds of audio per fragment in the expanded layout.
- A new corpus makes a playable cell for each retained fragment up to the cell limit. **APPLY & REANALYZE** rebuilds the current corpus from its original WAVs. Previous scenes keep their original layout until you reanalyze, including any fixed edge rests. Reordering a corpus changes what a recorded XY path passes over.

## Cell transitions

Open **SOUND → EDIT → engine tab → SOURCE** for the selected path. **CELL FADE** sets the transition between playable cells. **AUTO** uses the selected engine's usual handoff. Set **1–500 ms** to adjust the handoff. TIME engines can overlap sample readers. In SPECTR, active grains finish as new grains begin on the next plate. Short one-shots can finish before that time. **JOIN** still applies when you leave a playable cell for a rest or lift off.

## TIME engines

- **SAMPLE** reads the selected region in Forward, Reverse, Loop, or Ping Pong. Variation chooses how nearby fragments are selected. Position and Field set the source window and Join controls the fades.
- **GRAINS** has Scan, Freeze, Cloud and Slice source modes. Choose a window, density and stereo spread. Overlap sets grain length to 0.5×–4× the interval between starts, or Free for manual Size. Quality sets the voice limit. Cloud controls vary origin, pitch, direction, duration and level. The Process page adds Stutter, Shrink, Doublets and level-sorted fragment playback.
- **WEAVE** plays up to four long overlapping layers. Overlap sets their spacing from 0.5× to 4×, including fractional layers. Each window can loop inside its source region. Set length, envelope shape, edge fade, stereo spread, origin phase, scan speed and variation.
- **PULSAR** has independent pulse-rate and formant controls. Source span, pulse shape, skew, burst, omission and jitter give the pulse train different rhythms and timbres.

- **MOTION** moves a short playback window through a plate. Use Clock for autonomous movement or Gesture to steer with the horizontal position of a path. In Packets and Motor, a fixed Overlap follows Packet Rate. Free uses Window and Duty.
- **WAVESETS** reads groups of waveform cycles between rising zero crossings. **REPEATS** stretches a group before playback advances. **INTERPOLATE** blends toward the next cycle over the repeats. **TELESCOPE** layers cycle shapes into one period.
- **STOCHASTIC** offers Walk for continuous speed and level deformation and Mutate for a repeating Attack or Body fragment. Mutate reshapes 16 time and amplitude breakpoints. Evolve at 0 Hz holds the current shape. Listen lets each path settle as it becomes prominent in its bank.
- **FORMANT** separates note pitch and formant shift using windows of 1×–3× the local pitch interval, with 2× as the original setting.

Grains and Weave also offer **SPLICE**. Choose **Next Attack** or **Next Body** for landmark-timed handoffs, and **Max Wait** to limit how long a crossing can be held.

## SPECTRAL engines

Open **SPECTR → SOUND → BROWSE** to choose a sound for the selected path.

- **STIPPLE** separates the recording into frequency groups and scatters them as discrete grains.
- **ETCH** picks measured resonances and sounds them in short ascending, descending, bouncing or shuffled figures.
- **SPALL** listens for changes in a plate’s spectral bands and articulates the strongest change as a burst of short grains.

- **SEAM** compares a plate with its neighbor and plays matching or contrasting spectral grains at their shared edge.
- **SHEAR** opens the low and high regions of a sound into a pressure-controlled fan of grains.
- **DENDRITE** uses the interval between two measured resonances to grow a branching figure.

Each engine has eight dedicated parameters and a shared Grains page for Position, Pitch, Density, Size, Window and Overlap. Free uses the saved grain size. Factors from 0.5× to 4× follow the interval between attacks. Older spectral assignments open with Stipple, Etch or Spall. Clips and paths carry over. **SELFSIM** remains available under **Sound → Transform**. See the [Sound manual](../docs/sound.html#engines) for playing examples and parameter descriptions.

## Build and verify

From this directory, run `scripts/build.sh` with Android SDK Platform 34, Build Tools 34.0.0, NDK 30.0.16248370, JDK 17, and the existing SLAB Thor development signing key. The default key location is `../.debug/debug.keystore`. Use `NOUT_DEBUG_KEYSTORE` for a different path.

`scripts/test-material.sh` exercises the analysis and corpus readers off-device. The Android build preserves the `com.s3g.nout.thor` application ID.
