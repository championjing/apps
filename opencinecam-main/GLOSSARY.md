# OpenCineCam

A portable, evidence-driven cinema camera for Android. This glossary fixes the canonical meaning of terms whose ambiguity has caused design conflicts.

## Audio

**Passthrough**:
The external-input recording mode in which captured samples reach the audio track without passing through any sample-value-changing stage. Graded: 24-bit byte-exact, float-converted, or 16-bit byte-exact (ADR-0038).
_Avoid_: Direct mode, raw recording, unprocessed mode

**App-side zero processing**:
The honest boundary of the zero-processing claim: everything the app controls is off (UNPROCESSED source, hardware effects disabled, processing chain bypassed). Absence of OEM/vendor DSP is never claimed (ADR-0029).
_Avoid_: "Raw" or "unprocessed" as proof that device-side DSP is absent

**Processing chain**:
The sample-value-changing stages: input equalizer, SoftAgc, recording gain.
_Avoid_: Effects (ambiguous with hardware NS/AGC/AEC)

**Time-domain operations**:
Operations that alter the timeline or silence spans on user command (mute, selectAudio shared pause) without changing the value of retained samples. Allowed in passthrough.
_Avoid_: Calling them "processing"

**Widening**:
Re-encoding PCM16 samples into a wider container (e.g. 24-bit) without adding source precision. Never used to impersonate a higher-precision source (ADR-0038).
_Avoid_: Upscaling, bit expansion, "24-bit" without a source-precision qualifier
