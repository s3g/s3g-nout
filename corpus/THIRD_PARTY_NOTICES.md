# Third-party notices

NOUT's ROUT-derived interface, gesture transport, MIDI routing, scenes, and mix use the [BSD 3-Clause License](LICENSE). The control clip recording adapts the per-control recording and interpolation behavior in s3g FIZR.

- Thru's Material source decoder, cue parser, analysis, offline phase-vocoder and sinusoidal resynthesis, and convolution FFT are under the [BSD 3-Clause notice](native/thru/LICENSE). NOUT adds multi-file arrangement and a JNI bridge.
- Thru uses the vendored [FluCoMa core headers](third_party/flucoma-core) for Mel bands, MFCCs, and spectral shape. See the [FluCoMa notice](assets/licenses/flucoma-BSD-3-Clause.txt).
- FluCoMa uses [Eigen](third_party/eigen). The build defines `EIGEN_MPL2_ONLY`. See [Eigen licensing](third_party/eigen/COPYING.README) and the [MPL 2.0 text](third_party/eigen/COPYING.MPL2).
- IBM Plex Mono Regular and Medium are distributed under the [SIL Open Font License 1.1](assets/fonts/OFL.txt).
- The optional USB MIDI switch uses Shizuku API, provider, shared, and AIDL 13.1.5, distributed under the [MIT License](assets/licenses/Shizuku-API-LICENSE.txt).
- SLAB’s reverb, stereo rotary cabinet and aligned tape processor adapt s3g Thru DSP under the [BSD 3-Clause License](assets/licenses/Thru-Reverb-LICENSE.txt). The ROUT-derived synthesis sources retain their Thru notices.
- Stochastic Mutate adapts the breakpoint deformation and level-responsive evolution in s3g Thru under its [BSD 3-Clause License](native/thru/LICENSE).
- The APK includes the Android NDK toolchain notice when present in the installed NDK.
