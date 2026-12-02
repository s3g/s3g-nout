# s3g-nout

NOUT is a standalone landscape sampler for Android 8.0 or later. It opens
with four demo sources and four independently clocked stereo read heads.

## Install

Download [NOUT 0.10](dist/s3g-nout-0.10.apk) and open it on the Android
device, or install it over USB with ADB. The distributed APK is signed
with the certificate used by the earlier `com.s3g.nout` builds.

```sh
adb install --no-streaming -r dist/s3g-nout-0.10.apk
```

## Build

Use Bash, JDK 17, Android SDK Platform 34 and Build Tools 34.0.0, and
`zip`. Set `JAVA_HOME` or `ANDROID_SDK_ROOT` if your tools are outside
the standard locations.

```sh
./scripts/build.sh
```

The build writes `build/s3g-nout.apk`. A fresh checkout generates a local
signing key in `.debug/`. Android updates require the same signing key as
the installed app. To use an existing key, set `NOUT_KEYSTORE`,
`NOUT_KEY_ALIAS`, `NOUT_STORE_PASSWORD`, and `NOUT_KEY_PASSWORD` as
needed. Keep the keystore private.

## Play

- Tap **Play** to audition. Move a head across rings to blend neighboring
  sources with an equal-power fade. Drag around the ring to scrub in **Loop**, move the grain center in
  **Grains**, cue cycle groups in **Wavesets**, or scan the source in
  **Formant**. The selected engine's
  controls stay active while you drag. Radius-only drags and radius recording
  let the angular clock keep running. **Rate** sets the head's signed speed.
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
- **FX** provides per-head sends to shared **Delay** and **Reverb** returns
  along with **Color** and **Tape**. Delay offers time, feedback, and
  ping-pong. Reverb offers Room and a diffused Plate, with decay, predelay,
  and damping. Sends follow level, pan, and mute. Muting a head lets any tails
  already in the returns decay. Color applies Tone and Drive to the selected
  head before the sends. Tape applies Age and Wow to the summed mix through
  its Mix control. FX settings are saved with the project.
- **Engine** assigns a playback engine independently to each head. **Loop**
  uses continuous playback. **Grains** has size, density, position spray,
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
- With **Single head** selected, tap **Rec motion**, drag a head, and lift to loop the pass. **Drag both**
  records radius and angle. **Radius only** leaves the angular clock running,
  and **Angle only** lets you record scrubs at a chosen radius. Loop uses short
  audible scrub windows for recorded angle. Grains follows the recorded angle
  with its grain center, and Wavesets cues groups along the recorded angle.
  **Motion** toggles playback and **Clear** removes the selected take. A new
  take replaces that head’s previous one.
- Switch **Single head** to **Group**, tap **Rec motion**, and drag up to
  four heads with separate fingers. The first touch starts the take and the
  last lift ends it. Each touched head keeps its own path on the same loop
  clock. Late touches and early lifts hold their first or last position
  until the shared loop reaches their motion. Only touched heads get new
  paths. With **Group** selected, **Group on/off** and **Clear group**
  act on the selected head's linked take. Switch back to **Single head**
  to edit a head independently. Projects save the link and each path.
- Select **A–D** and open **Library** to search, preview, and load a sample
  onto that ring. **Import WAVs** can add several samples at once. **Import
  WAV** on the deck adds a sample and immediately assigns it to the selected
  ring. NOUT accepts mono or stereo PCM or float WAV, up to 60 seconds at
  48 kHz. **Record mic** pauses playback and records up to 30 seconds from
  the built-in mic. The take also goes into the shared library. Use **Manage**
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

Open **Capture → Record on tablet** and choose **Video + stereo audio ·
MP4** or **Stereo audio only · WAV**. For video, grant Android screen
capture. The recorder captures the display while NOUT is open. Tap
**Stop take** to finish the file.
WAV records the app's mix at 48 kHz in stereo without screen capture.
The MP4 uses hardware H.264 video and stereo AAC audio. Its frame rate
depends on how quickly the tablet can draw and encode.

Recordings stay on the tablet. After pairing over USB, open **Tablet
recordings** in the browser to download finished MP4 or WAV takes.
Select **Refresh** to see takes saved while the list was open.

## USB audio and file transfer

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

- **Monitor on computer** plays the stereo mix over USB while NOUT is
  playing. Leave it off to use the page for transfers alone.
- **Tablet recordings** downloads completed MP4 and WAV takes.
- **Sample library** sends one or more WAV files to the tablet's Library.
  Uploads accept the same mono and stereo WAV formats and duration limits
  as the app's file picker. Load a new sample onto a ring from **Library**.

### Live input in Max on macOS

Create a two-channel virtual device named **NOUT** in Loopback and add
the capture browser as its application source. Enable **Monitor on
computer** on the USB capture page. In Max, open **Options → Audio
Status**, choose **Core Audio**, and select **NOUT** as the input device.
Use `adc~ 1 2` in the patch. Set Max's output to the physical interface
or speakers. This route carries all audio from the selected browser.
See the [Loopback setup guide](https://rogueamoeba.com/support/manuals/loopback/).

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
