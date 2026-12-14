# Native PERC and SYNTH engines

The FULL engine adapters, parameter pages, and preset recipes come from
s3g TRKR at revision `5a3e8d8`. The synthesis cores in `thru/` are the
s3g Thru headers distributed with TRKR from Thru revision `f57f032`.
[Thru license](thru/LICENSE)

In PERC, ROUT runs each FULL engine with a fixed patch per strike. The native
bridge renders stereo blocks into the same mixer and ADSR used by the
LITE engines. RESON's density detector follows overlapping voices on
each node. The factory presets use ROUT's drum categories and strike
pitch and pressure mapping.

SYNTH uses the same FM, TABLE, NOISE, and RESON cores, plus the LOWFORM
adapter and headers distributed with TRKR. Each path has a native voice.
The path's note gate runs separate amp and filter ADSRs. ROUT sums the
engine's two outputs before applying the path's pan and send settings.
