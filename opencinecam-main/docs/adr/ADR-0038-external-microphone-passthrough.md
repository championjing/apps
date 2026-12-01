# ADR-0038: External microphone passthrough

- Status: Accepted
- Date: 2026-11-30
- Decision owners: OpenCineCam architecture maintainers
- Related: ADR-0029, `docs/plans/2026-11-30-audio-pipeline-migration.md`, PLAN-074
- Supersedes: PLAN-074 decision 2 (external inputs keep AudioRecord; low-latency AAudio is built-in only)

## Context

The product goal for external microphones is zero processing: preserve every detail of the original sound. The v1 migration plan preserved the full processing chain and let SoftAgc engage on external inputs by default (the user AGC setting defaults to true, and hardware AGC is usually unavailable on external devices), which contradicts the goal. The v1 fallback design widened PCM16 into a 24-bit container, impersonating a precision the source never had. A grilling session on 2026-11-30 resolved the conflict in favour of a verifiable passthrough guarantee.

## Decision

1. External USB/wired microphones record in **passthrough mode**: the processing chain (input equalizer, SoftAgc, recording gain) is bypassed entirely — the code path does not execute. Time-domain operations (mute, selectAudio shared pause) and the read-only tees (level meter, listening) remain.
2. Passthrough is **graded and honest**, never silently degraded (ADR-0029 decision 9):
   - **24-bit byte-exact**: I24_PACKED negotiated; captured bytes reach the `ipcm` track unchanged (S24_LE, `pcmC` sampleSize=24).
   - **float-converted**: FLOAT source; a fixed, tested float→S24 rounding is the only mathematical operation; recorded as "float source, converted, no processing".
   - **16-bit byte-exact**: I16 source; written as `ipcm` S16_LE (`pcmC` sampleSize=16). A 16-bit source is never widened to impersonate 24-bit.
   The engaged grade and the true source precision (`captureBits`) are disclosed in the UI and Knowledge.
3. **App-side zero processing boundary**: the UNPROCESSED audio source is forced (a failure to obtain it is reported, never a silent acceptance of VOICE_RECOGNITION/MIC); hardware NS/AEC/AGC are forced disabled and their states reported. Absence of OEM DSP is never claimed (ADR-0029).
4. Built-in microphones keep the existing processing-chain semantics unchanged (SoftAgc may still engage, bundled EQ as today).
5. External routing moves from AudioRecord-only to AAudio UNPROCESSED capture (24-bit) where negotiation succeeds; AudioRecord remains the fallback path.
6. Validation anchors the promise: a byte-level assertion (capture-buffer bytes == track bytes) for the byte-exact grades, and a fixed-rounding test for float-converted.

## Alternatives considered

- **Identity chain** (keep the chain, run it at identity defaults): rejected — the float round-trip's losslessness was neither specified nor verifiable per run; "any processing / every detail" demands a verifiable guarantee.
- **UNPROCESSED-only** (v1 wording): rejected — SoftAgc still processes by default.
- **Silent PCM16+widening fallback into a 24-bit container**: rejected — impersonates precision, contradicts ADR-0029 decision 9 and the goal.

## Consequences

### Positive

The zero-processing promise is testable (byte-exact) and honestly graded. The disclosure language ("app-side zero processing") stays within what the platform makes observable.

### Negative

The `ipcm` muxer supports two sample sizes (24/16), doubling NLE-compatibility validation. AGC convenience is lost on external microphones. More UI states (bypass disclosure, grade display).

### Operational consequences

When passthrough engages, the audio settings disclose "external passthrough: processing bypassed" and the equalizer/AGC/gain controls are disabled and marked built-in-only. Bluetooth inputs are excluded from passthrough (the link itself is lossy); they keep the fallback path and an explicit no-original disclosure.

## Revisit conditions

Revisit when the platform publishes stronger microphone/effect provenance APIs, or when `ipcm` (ISO 23003-5) interoperability proves inadequate and the QuickTime `lpcm` fallback question (open in the plan) must be settled.
