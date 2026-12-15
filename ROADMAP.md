# Veyra Studio development roadmap

## Goal and constraints
Rust-first cross-platform editing engine, Android ARM64 tablets first. CapCut accessibility, After Effects motion graphics, DaVinci-style color, Fusion compositing and Fairlight-inspired audio. Offline-first, no mandatory account, subscription or watermark. Preserve all existing features and project compatibility. Functionality before cosmetic redesign. OnePlus Pad 3 / Adreno 830 is the initial physical test device, not the only supported hardware.

## Status at adoption
- [x] Phase 1 Rust project/timeline foundation (host tests).
- [x] Phase 2 Android JNI and APK foundation (device tested).
- [x] Phase 3 basic native UI and appearance (device tested).
- [x] Phase 4 project catalog and composition settings (device tested).
- [x] Phase 5A Vulkan shader rendering and pixel verification (device tested).
- [x] Backup/restore of project metadata (device tested).
- [x] Permanent signing, release publishing and in-app update from build 13 to 14 (user confirmed device test).
- [x] Phase 5B persistent context: device tested on build 15.
- [x] Phase 5C bounded texture pool: CI and device testing passed on build 15.
- [x] Phase 5D direct Android Vulkan surface: device tested on build 16.
- [x] Phase 6A media import, metadata and session restoration: user confirmed device tests on build 19.
- [x] Phase 6B MediaCodec decode diagnostic: user confirmed AVC/HEVC 720p, AVC 4K, repeat and cancellation on build 20; extended stress testing deferred.
- [x] Phase 6C: AVC/HEVC and 4K still rendering, visual SDR comparison, switching and decoder regression verified; per-project preview restoration user-confirmed.
- [ ] Phase 7A: build 23 device verified 720p playback, pause/resume and seeking; resume delay observed; 4K, HEVC and lifecycle performance pending.
- [x] Phase 7A.1: persistent codec session and Rust clock; user confirmed no noticeable pause/resume delay on build 24.
- [ ] Phase 7A.2: build 25 fallback playback confirmed; native backend not verified.
- [ ] Phase 7A.2.1: native stage diagnostics, explicit CPU-readable YUV reader, flexible color request and zero-size surface output handling; device retest pending.

## Milestone 1: usable editing vertical slice
Keep existing phase identifiers where possible; this is the new execution order.
| Step | Scope | Acceptance gate |
| --- | --- | --- |
| 5B | Persistent Vulkan context | Two diagnostic renders reuse generation; explicit release recreates context; background handling verified |
| 5C | Bounded texture pool, checked byte accounting and trim | Reuse and eviction tests; bounded estimated allocation; repeated renders and low-memory behavior on device |
| 5D | Android live rendering surface | Visible GPU-rendered frames; resize, rotation, pause/resume and surface destruction safe |
| 6A | Media import and metadata | SAF picker, persistent URI permission, video metadata and missing-media handling |
| 6B | Hardware decode | MediaCodec capability probe and timed frames; support documented by codec/profile; copy-based fallback; investigate AHardwareBuffer/Vulkan interop separately |
| 6C | Decoded frames to Vulkan | Copy-based YUV upload, strides, crop, rotation and color conversion verified; zero-copy research separately |
| 7A | Preview playback | Clock, play/pause/seek, orientation and aspect ratio; timestamp-based frame selection |
| 7B | Timeline editing | Multiple clips, trim/split/reorder/merge, undo/redo, save/reopen, non-destructive original media |
| 7C | Basic audio and A/V sync | Audio playback, volume/mute, timestamp synchronization |
| 7D | First export | Hardware H.264/AAC MP4 where supported; progress, cancel, output URI, verify exported duration and playback |
| 5E | Multilayer compositing | Image/video/text layers, opacity, transforms and blend ordering |
A usable MVP is achieved only when a real clip can be imported, previewed, edited, saved, reopened and exported on device.

## Milestone 2: reliability and real-workload optimization
- 5F shader/pipeline caching; 5G adaptive preview resolution; 5H performance benchmark; 5I thermal/battery/resource policy.
- Proxy generation and relinking; render cache with invalidation; disk quotas; memory pressure handling; crash recovery, atomic autosave, snapshots and recovery tests.
- Zero-copy decoder-to-Vulkan and encoder interop via supported hardware buffers and explicit synchronization; verify driver extensions, format/color metadata, lifetimes and fences. Never assume universal support. Keep measured copy fallback.
- Balanced, battery saver, performance, maximum quality and smart adaptive modes. Preview quality independent of export quality. Benchmark real 1080p/4K clips, frame pacing, dropped frames, memory and thermal behavior. 8K is capability-dependent, not a guarantee.
- Background export with Android lifecycle/foreground service compliance, cancellation and resource arbitration.

## Milestone 3: professional feature expansion
8. Free licensed shader effects and transitions: registry, presets, asset attribution and license audit.
9. Motion: keyframes, interpolation, graph editor, text animation, nested compositions, adjustment layers.
10. Masking and compositing: blend modes, track mattes, node-based compositing, reusable graphs.
11. Color: scopes, curves, LUTs, color management, 10-bit/HDR pipeline when supported.
12. Audio: mixer, waveforms, DSP, EQ, dynamics, automation, audio effects.
13. Tracking and 3D: motion tracking, camera/lights and 3D layers as feasible.
14. Optional offline AI: downloadable/importable/removable model packs, ONNX compatibility validation, model hashes/licenses, CPU/GPU/accelerator selection and resource limits. Denoise, speech enhancement, subtitles, segmentation, tracking, upscale, interpolation and scene detection.
15. Advanced export: codec/profile/color capabilities, presets, queue, background processing and quality controls.
16. Optimization and portability: profiling, resource policies, desktop platform adapters, compatibility testing.
17. Premium tablet UI: dockable/resizable panels, gestures, shortcuts, custom workspaces, theme and accessibility. Preserve functionality.
18. Plugin SDK, integration testing and stable release. Desktop ports follow platform adapter validation.

## Parallel distribution track (blocking stable updates, not GPU work)
Permanent signing configured; signed builds 13 and 14 published and user confirmed in-app update. Preserve pinned signing identity, never commit key material, and continue signed-release testing. Android consent and relaunch limits apply.

## Delivery policy
For each code milestone: inspect current APIs and repository, implement bounded scope, add tests, commit, verify exact-commit CI, provide actual artifact, run device acceptance. Separate implemented/compiled/device-tested statuses. Keep earlier APIs and stored projects compatible; version migrations explicitly. No fabricated performance claims or successful builds. No cosmetic rewrite until MVP unless necessary for access or accessibility.

## Adopted flagship-first strategy and batched delivery
Reference: OnePlus Pad 3, Snapdragon 8 Elite / Adreno 830; modern flagship ARM64 devices first, capability checks instead of chipset allowlists. Rust core, Kotlin migration (7A.4), C/C++ selectively through safe FFI, wgpu/Vulkan/WGSL, native hardware codecs. Preserve Java fallback until verified. 7A.2.1 native compatibility gate remains open; 7A.3 adds measured performance, bounded reusable buffers, diagnostics and capability abstraction, followed by Kotlin migration and 7B. Phase 19 expands device support to other GPUs, older flagships and midrange through adaptive profiles. No manifest restriction change. Library candidates require license and benchmark review.

Routine pushes run core tests and Android compilation/signature verification; APK stays a CI artifact. Only explicitly dispatched main workflow with publish=true creates a public signed testing milestone. Existing updater continues using latest published release; stable promotion remains a device acceptance decision, not an automatic label. Batch related fixes and ask for tablet installations only at meaningful acceptance gates or hardware blockers. Preserve signing identity, increasing version codes and existing release assets. Future work: combined hardware diagnostics, shareable report, separate stable release channel and updater usability improvements. Android install approval remains necessary.

### Batched diagnostics milestone
Settings > Run engine diagnostics runs core status, hardware inventory and Vulkan pixel test in one action; report excludes pixel array and personal media references. Edit > Decoder diagnostics reports last backend reason and approximate active-segment presentation FPS and upload call latency; share via Android chooser. These are observational metrics, not GPU execution time or dropped-frame counts. Physical decoder acceptance remains required before deeper optimization.

A main push explicitly marked `[device-test]` may also publish a consolidated signed milestone after successful CI. Unmarked pushes do not publish. This provides a controlled release path when workflow dispatch is unavailable.

### 7A.3 preparatory internal batch
Added reusable checked plane packing and reclaim oldest native frame allocation only when uniquely owned; newest frame references remain available for surface recreation. Four-frame store bound unchanged. Host tests cover allocation reuse and invalid input preservation. No frame dropping or adaptive preview changes until native playback is measured on the reference tablet. Fix diagnostics report line breaks. No new device release for this internal commit.

### Phase 7A.2.2 — Qualcomm linear YUV compatibility
Build 28 tablet: core and 256x128 Vulkan pixel test passed (2.073438 ms); 720p HEVC fallback 30 FPS, 1.02 ms mean upload call, 236 presented frames. Native failure c2.qti.hevc.decoder: format 2141391876 (0x7fa30c04), three planes. Allow only this known linear vendor format for Qualcomm codec names, require accessible three planes and valid byte luma/matching chroma strides; reject compressed/10-bit and unknown formats, keep bounds checks and Java fallback. Device verification of actual plane access, colors, playback and seeking pending. Include internal buffer reuse changes in this device-test milestone. No claim of native success yet.

### Accelerated engine-first sprint: 7B foundation
Build 30 remains the published physical-test baseline; defer optional device checks while working Java fallback exists. New Rust frame-timebase timeline commands: append timed media, add track, split, trim, move, reorder (compacts track), merge adjacent source ranges, remove, bounded session undo/redo, timeline-to-source mapping. Validate overlap, duration, overflow, catalog membership and project limits. JNI catalog transaction persists edits atomically via existing save; serialize catalog operations. UI, timeline-driven playback and export are separate remaining tasks. Keep routine commits internal, CI on each push; fix discovered failures before dependent changes. One-day goal is a usable vertical slice, not professional parity.

### 7B.2–7B.3 first interactive vertical slice
Edit workspace provides track/clip controls, append, trim, split, move, compact reorder, merge, remove, undo/redo through Rust JNI. Rust preview plan explicitly supports contiguous single video track only; rejects gaps, audio-only and multiple populated tracks until compositor/audio work. Shared playback clock and mapped frame timestamps, exclusive trim boundary, native-first fallback, clip transitions and timeline seek/pause/resume. No audio, compositor, export, drag gestures or Kotlin migration yet. Internal build; device validation deferred. 

### 7A.4.1 Kotlin migration foundation
Pin Kotlin 2.1.21 with AGP 8.7.2 and existing Gradle 8.9/JDK 17 (one patch change to align documented compatibility). Migrate EngineDiagnostics, VideoFrame and MediaProbe to Kotlin preserving Java static entry points and public frame fields; keep native JNI declarations, MainActivity and decoder ownership in Java until staged conversion. No Compose, signing, minSdk or project schema changes. Internal CI only. Device acceptance deferred.

### 7A.4.2 Kotlin playback and lifecycle components
Build 33 compiled successfully. Migrate PlaybackSession, NativeVideo and UpdateReceiver to Kotlin with Java-callable methods and matching instance JNI receivers. Condition lock preserves pause, cancellation, range mapping and producer backpressure. MainActivity and compatibility VideoDecode/VulkanPreview remain Java for now; Kotlin migration is not complete. Keep signed update identity and explicit publication policy. Device checks deferred.

### 7C.1 Audio foundation (internal)
Add Rust bounded float PCM mixing, gain ramp and sample-time conversion with host tests. Add Kotlin AudioPreview using Android MediaPlayer without a display surface, video-presentation timestamp correction, asynchronous preparation, source/trim mapping for contiguous single-track timeline, volume/mute, lifecycle cleanup and audio focus. Preview only: no actual Rust mixer connection, audio-only/multitrack playback, sample-accurate sync, Oboe or export yet. Device validation pending; preserve existing native/Java video decoders. Fix stale presented timestamp on source seek by clearing preview at start.

### 7D.1 Initial timeline MP4 export
Build 34 and 35 CI passed. Integrate pinned AndroidX Media3 Transformer/effect 1.5.1 (verified upstream APIs), consuming Rust preview plan for contiguous single video track with trim ranges/order. H.264/AAC MP4, optional original audio with silence for missing segments, requested fit resolution up to even 4K UHD pixels, progress/cancel, private staging then SAF Save As. No original file edits. Source cadence retained (no fixed project FPS, effects or native Rust/Vulkan export integration yet). Export is foreground/activity-scoped, no background service, hardware codecs and actual output need device test. Internal CI until consolidated device-test milestone.

### 5E.1 Ordered GPU compositor foundation
Rust layer planning follows timeline track order bottom-to-top. Add validated 2D style (normalized position, independent scale, clockwise rotation, opacity; normal/add blending), aspect-correct transform matrix and opaque-reference blend tests. Reusable RGBA Vulkan/wgpu pipeline draws ordered textures to an offscreen target with GPU blending; 3-layer synthetic pixel test checks transform and blending, accessible in Settings. Naga host WGSL validation added. No live multilayer decode, persistent clip transform properties, user editing controls or export compositor wiring yet. Existing single-track preview/export unchanged. Device pixel test pending; CI only.

Build 36 Android packaging failed at checkDebugAarMetadata: AndroidX disabled. Enabled android.useAndroidX in project Gradle properties; revalidation pending. Rust tests and native compilation passed on build 36.

### 5E.2A Real-media still-frame compositing
Build 38 passed Rust and Android CI after AndroidX fix. Persist backward-compatible per-clip style; split copies style, merge requires equal style, history/backup include style automatically. Clip transform dialog edits position, nonuniform scale, rotation, opacity and normal/add blend. New Rust layer plan filters video layers and maps source timestamps; bounded Android closest-frame decode (API 27+, eight active layers, source longest edge 640, canvas 960) -> Vulkan RGBA compositor -> still image dialog. Audio ignored for still frame only. Legacy playback/export explicitly reject transformed or multilayer clips to avoid silently losing edits. Real-time multi-decoder scheduling and transformed export remain pending. No actual-device validation yet. Internal CI.

### 5E.2B first live composition slice
Build 39 passed CI. Rust validates an immutable clip plan, checks overlap capacity with a sweep, maps rational frame time, and limits initial live preview to two overlapping video sources <=1080p, 1–60 FPS, 24-hour duration. Kotlin persistent pull decoders hold one current and one lookahead YUV frame each on the serialized decode worker; close inactive clips before opening new ones. Existing playback clock/backpressure with pause, seek, cancellation and gaps rendered black. New direct YUV Vulkan layer pipeline uses reusable per-slot textures, project aspect, transforms and normal/add blending; no per-frame GPU readback. Host WGSL and planning tests added. Explicit silent experimental preview, Android MediaCodec (not simultaneous native NDK), no transformed/multilayer export, no throughput claim. Keep existing single-track path. Physical test required before performance expansion; publish consolidated device-test only after CI confirms current batch. 

### Device acceptance gate — automatic signed milestone publication
Build 40 passed Rust regression tests, Android packaging and permanent signing verification. Developer may publish consolidated device-test builds without asking the owner for separate approval each time, as explicitly authorized on 2026-12-14. Keep CI-only internal builds for ordinary changes; when hardware acceptance is recommended or required and CI passes, mark the main commit `[device-test]` to trigger the existing signed release workflow. Never bypass CI or permanent certificate verification. Notify the owner of the actual release link and precise test steps when published; distinguish queued publication from an available APK.

Current gate: test single-track trim/split/reorder, audio/mute/seek and H.264/AAC export, plus two overlapping <=1080p clips with position/scale/rotation/opacity, play/pause/seek, and the compositor pixel diagnostic on OnePlus Pad 3. Live composition is silent by design for now; transformed/multilayer export remains unsupported. Report decoder backend, frame pacing, errors and whether exported MP4 plays. Existing signing and updater remain unchanged.

### Build 41 device report — playback freeze mitigation
User reported a static frame during timeline playback. Screenshot shows native Qualcomm HEVC backend and presented timestamp 7.533333 s; root cause not established by a still screenshot. Restore previously device-verified Java MediaCodec flexible-YUV compatibility path as default for source and single-track playback; explicit experimental Rust NDK toggle persists preference and retains native fallback. Track actual presented object separately from upload and preserve latest presented PTS during pending uploads to avoid transient invalid audio clock; expose last PTS in diagnostics, retain error reason. Device-test signed release required to confirm symptom resolved; native decoder investigation remains open.

### Audio hiccup mitigation
Device report: audible interruptions during preview. Existing compatibility audio sync paused after 350 ms of unchanged video PTS and hard-sought for >250 ms drift as often as every 750 ms. Reduce interruptions using 1.2 s stall threshold, one initial alignment, small pitch-preserving 0.97–1.03x drift adjustment with rate hysteresis, hard resync only after >650 ms sustained drift and >=5 s between corrective seeks. Explicit pause, trim bounds, focus and lifecycle behavior remain. Expose drift, seek count and rate in audio status. Throttle playback diagnostic text to four updates per second to reduce UI relayout. This is a compatibility mitigation, not sample-accurate PCM integration; actual cause and improvement require device confirmation.

### Build 43 device feedback — seek and transport latency
Observed 720p compatibility playback 30.63 FPS across 17 frames, mean upload call 0.71 ms; user reports remaining seek delay and A/V play-pause delay. Audio drift snapshot -321 ms. Preserve successful anti-hiccup policy. Prewarm/seek source audio concurrently with video decoder startup while keeping it paused until presentation, recheck alignment on explicit resume, update transport at 50 ms, pause during scrubbing while preserving prior play state, show scrub target time immediately, gate queued Vulkan presentation during pause. Decoder reinitialization and keyframe preroll still occur on seek; this does not promise instant seek or sample-accurate synchronization. New signed device-test milestone requires verification before claiming latency improvement.

### 5E.3A Offline composition export planning
Build 44 device feedback: functional seeking and play/pause checks marked; observed 30.58 FPS across 45 frames, mean upload call 0.68 ms; audio drift snapshot -452 ms, native PCM synchronization remains open. Preserve compatibility baseline. Add Rust immutable composite export plan and JNI entry point, same bottom-to-top layer order, gaps and transforms as live preview. Initial scope explicit video-only, up to two overlapping <=1080p sources, even output up to 1080p pixels, 1–60 FPS, <=10 minutes. Reject audio-inclusive request rather than silently omit audio. Host regression test covers timing, transforms, gaps and invalid requests. Encoder/render adapter and UI wiring are separate next steps; no new user-facing export button or claim of completed MP4 generation. Internal CI only.

### 5E.3B Experimental offline silent MP4 exporter
Build 45 passed CI. Share persistent two-layer decode/frame schedule between preview and export. Reuse Vulkan YUV layer renderer on offscreen RGBA target and read back into bounded BT.709 limited-range I420 with host conversion tests. Use flexible YUV AVC encoder input images with validated strides, project PTS and MP4 muxer; fail unsupported codec/format and incomplete output. Reuse SAF staging and cancellation; explicit video-only export, up to 1080p and ten minutes. CPU readback and conversion are temporary compatibility approach, not zero-copy; device encoder layout, exact duration and colors need acceptance. Existing single-track Media3 export preserved. Internal CI before device publication.

### 7A.4.3 Compatibility decoder migration
Build 46 passed Android and Rust CI; offline composition exporter still awaits physical acceptance. Replace VideoDecode.java with Kotlin object, retaining @JvmStatic run/stream overloads, Consumer<VideoFrame> ABI, codec ranking, flexible YUV validation, diagnostic JSON, seek preroll, stall deadlines, cancellation and cleanup. No native ABI change, no intended playback behavior change. Remaining Java sources: VulkanPreview and MainActivity. Internal CI; consolidate device tests after migration. 

### 7A.4.4 Kotlin Vulkan preview migration
Replace VulkanPreview.java with Kotlin class while preserving public Java-callable methods, one shared serialized worker, surface lifecycle and generation checks, identity-based frame presentation acknowledgements, pause gate, native handle and composite upload, performance counters and diagnostic throttling. Seven JNI receivers migrated from static JClass to instance JObject, symbol names/argument types retained. Mark nativeOpen failure explicitly. Remaining Java source MainActivity.java. Internal CI; device acceptance pending, including offline export. 

### 7A.4.5A MainActivity decomposition: updater
Build 47 passed; Build 48 pending at start. Extract release lookup, bounded download, exact package/version/signature verification, PackageInstaller session and installed notice to Kotlin AppUpdates. Preserve existing UI entry points, release URL, signer checks, download limits and project-safe update flow. MainActivity still Java; continue decomposing independent features before final translation. Internal CI, no new APK publication.

### 7A.4.5B MainActivity decomposition: diagnostics
Build 48 passed Android/Rust CI. Move engine report sharing, hardware/Vulkan checks, compositor pixel validation, GPU diagnostic bitmap display, and GPU trim/release to Kotlin DiagnosticsController. Five native methods move to instance JNI receivers, keeping Rust implementation intact. One serialized GPU executor and busy guard remain shared across activity instances. MainActivity delegates actions and memory-trim events. Internal CI only. 

### 7A.4.5C Kotlin project and media gateway
Build 50 passed. Move catalog operations, timeline commands, render plans, bounded backup I/O, media metadata/import and source checks to Kotlin ProjectStore. Six JNI receivers moved to instance methods with unchanged Rust data contracts and storage path. Keep UI-thread catalog commits, persistent source permissions, serialized media worker and existing backup-copy semantics. MainActivity retains activity/result routing and UI only for this slice. Internal CI; no device publication. User approved consolidated physical testing only at meaningful gates.

### 7A.4.5D Kotlin export controller
Move Media3 and offline composite export orchestration, cancellation, progress, private staging, state restoration and SAF destination handling into ExportController. Retain shared decoder executor and UI-thread state, serial save worker, original output formats and renderer adapters. Both export paths now protect an unsaved previous output instead of deleting it. MainActivity retains options dialogs and delegates lifecycle/result routing. Internal CI; physical acceptance still pending.

### 7A.4.5E Kotlin transport controller
Build 51 failed Kotlin compilation due to ProjectStore accessibility URI signature; corrected to String as required by MediaProbe and existing call site. Move preview transport, decoder ownership, source/timeline/composite playback, seeking, audio preview, lifecycle, restoration and decoder diagnostics to Kotlin PlaybackController. Keep one shared serial decoder worker for export and still composition preview; preserve existing native fallback, rational timeline mapping and 50 ms UI ticker. No new playback timing algorithm. Java activity retains UI controls and delegates. Internal CI and consolidated device acceptance pending.

### 7A.4.5F Final activity migration
Build 53 passed Android and Rust CI, including Kotlin PlaybackController and corrected URI contract. Replace MainActivity.java with MainActivity.kt, retain activity class/manifest, existing View-based UI, project/session/preferences, timeline commands, transforms, source picker, diagnostics, backups, export dialogs and controller delegates. Three remaining native methods become instance JNI receivers. No Java application sources remain; platform Android APIs are still used via Kotlin. CI then consolidated signed device acceptance required before declaring migration runtime-verified. No Compose redesign yet. 

### 7A.4.6 Consolidated device acceptance gate
Build 54 passed Rust core and Android APK CI. Publish signed ARM64 acceptance build with unchanged application sources. Verify update/install, project restoration, media import, source preview and seek/pause/resume, timeline editing and playback, two-layer preview, single-track audio MP4 and silent composite MP4 export/save. Record failures and audio drift; no runtime pass claimed before device evidence. Next engineering phase: shared Rust transport clock and native audio pipeline.

## Approved architecture-first sequence (Build 55 baseline)
This supersedes earlier future ordering, not historical implementation records. Documentation pass only; no runtime changes. Track completed acceptance criteria separately from estimated maturity.
- [x] Architecture contracts, README, roadmap, GPU targets, diagram and ADR-001–004/010.
- [ ] Baseline acceptance: compare Kotlin activity behavior against prior Java and fix regressions; device-test Build 55 or corrected successor.
- [ ] 1A.1 Session ownership, in-memory commands, revisions and undo parity.
- [ ] 1A.2 Serialized asynchronous atomic persistence, recovery and fault injection.
- [ ] 1A.3 JNI/Kotlin lifecycle, catalog coherence and immutable export snapshots.
- [ ] 1B.1 Shared transport state machine, coherent clock and generation tests.
- [ ] 1B.2 Frame-counted SPSC PCM and concurrency tests.
- [ ] 1B.3 PCM conversion, resampling, channel mapping and mixing.
- [ ] 1C.1 AAudio FFI/output and lifecycle; 1C.2 native audio decoding; 1C.3 hardware timing; 1C.4 adaptive video pacing; 1C.5 persistent seek; 1C.6 consolidated device acceptance.
- [ ] 2 Hardware-buffer Vulkan input/output feasibility, measured fallback, linear FP16 and color metadata; audio-inclusive offline export.
- [ ] 3 Evaluated Render DAG, typed animation, nested compositions, caching and effects.
- [ ] 4 Tablet Compose shell and custom timeline/graph canvas; professional feature expansion and portability follow existing scope.
Draft ADR-005–009 immediately before relevant implementation using device evidence. Targets: steady A/V drift within ±20 ms, cached seek under 100 ms, zero callback allocations/locks, no immediate edit-path disk writes, bounded memory, schema compatibility. Targets are not measured results. Keep compatibility paths until acceptance; no bit-identical cross-device encoder guarantee.

### 1A.1A — Isolated session core
Introduce catalog-wide ProjectSession with Arc immutable snapshots, checked revisions, independent playback generation, transactional catalog/media/timeline operations and existing bounded timeline history. Preserve JSON schema; no Android/JNI integration or disk writes changed yet. Media and settings changes conservatively invalidate affected history. Persistence acknowledgements, journal, lifecycle and baseline device gate remain open. Add host tests for snapshot isolation, rollback, no-op revision, rename generation, undo/redo and schema parity. Internal CI only.

### 1A.2A — Persistence primitives
Add bounded coalescing snapshot queue (450 ms debounce, 2 s maximum delay), serialized revision-aware writer, atomic recovery snapshot before main catalog replacement, fail-closed recovery, save acknowledgements and host interruption/coalescing tests. Existing catalog JSON unchanged. No actual background thread or JNI wiring yet; exclusive ownership required before integration. Unjournaled edits may be lost on sudden process death. Journal is full snapshot, not per-command WAL. Internal CI only.

### 1A.2B — Background persistence worker
Add dedicated serialized worker thread, bounded coalescing queue, async submit/flush request, revision status, timed flush barrier, error reporting and retry. Disk writes outside queue/session locks. Explicit flush before shutdown; shutdown/join must run off UI thread. Tests for latest revision durability and failed-path recovery. Still isolated from Android; legacy writer must be retired atomically at integration. Internal CI only.

### 1A.3A — Android catalog session cutover
Switch all six ProjectStore JNI operations to one process-lifetime catalog owner, with immutable snapshots for plans and backups, asynchronous worker submission and revision acknowledgements. Remove legacy synchronous writer and separate timeline history. Preserve existing JSON response/schema; request nonblocking flush on pause and report autosave failures while resumed. First load/recovery still synchronous; explicit non-UI durability barriers, history parity review, Kotlin migration comparison and physical acceptance pending. Debounce means a sudden kill can lose unjournaled edits. Internal CI only; no new device release yet.

### 1A.3B — Durability barriers and backup offloading
Add cloneable revision wait handle, JNI flush outside the catalog lock, coalesced lifecycle flush, off-UI backup I/O and export-start durability checks. Import failures after in-memory commit explicitly warn that copies may already exist. Existing export plan snapshots remain captured before asynchronous wait; flush covers revision observed at barrier entry or newer. Process kill before journal remains a possible loss window. CI and migration parity audit pending; no runtime acceptance claimed.

### 1A.3C — Persistence/FFI review fixes
Replace 50 ms idle polling with condition-variable sleep and exact debounce/max-delay deadlines. Cap retry backoff at 15 s (500 ms, 1 s, 2 s, 5 s, 15 s); reset on accepted newer revision or explicit flush, preserving concurrent requests during I/O. Poisoned worker reports error and fails closed, wakes waiters on terminal failure; contain unwinding panics at all eight catalog JNI boundaries including flush. Add deadline/backoff and poison tests. Full-snapshot journal double-write and explicit corrupt-journal recovery UI remain follow-up design items; do not silently discard recovery data. Android status polling remains separate. Internal CI and physical acceptance pending.

### 1A.4 — Consolidated signed acceptance gate
Rust CI #61 and Android #62 passed after review fixes. Targeted source comparison against pre-migration Java activity f48c0af confirms inspected preference keys, library name, workspace navigation, project/timeline request fields, transform schema, media metadata, picker IDs and controller delegation. Not exhaustive semantic equivalence or runtime verification. Publish signed acceptance build with unchanged application code. Test update without data loss, project switching and undo/redo, edit then background/reopen after autosave, backup, source seek/play/pause, timeline audio and two-layer preview, single-track audio and silent composite export. Report failures before retiring compatibility paths. Sudden kill before durable save can still lose pending edits; corrupt-journal recovery UI remains open.

### 1B.1A — Shared transport model
Add isolated Rust state machine, checked generation invalidation, rational audio hardware anchor mapping using negotiated sample rate, monotonic fallback, pause/seek/prime/ready/end/error transitions and coherent snapshots. Initial publication uses RwLock for non-RT readers/writers; atomic publication and AAudio integration remain pending. Legacy Android playback unchanged. Host tests for timing, stale generations and route loss. Baseline device acceptance still pending; internal CI only.

### Slice 2 preparatory measurement — composition export telemetry
Add aggregate monotonic timing for decode/schedule, GPU render/readback/color conversion, encoder input/drain, finalization and total throughput. Display and copy report on successful render before SAF save. Measurements are CPU wall-clock stage timings, not isolated GPU timestamps; encoder output overlaps input and setup/cleanup are not completely attributed. Existing rendering pipeline unchanged. Internal CI pending; no device release for this instrumentation alone.

### Build 63 audio export regression
User reports regular MP4 export without audible audio. Inspect Media3 adapter: audio requested via removeAudio=false, AAC MIME and force-audio-track; root cause not established. Add off-main-thread output sample validation, reject audio-requested MP4 with no audio samples, preserve cancellation identity. Presence of audio samples does not establish audible PCM or prove the reported bug fixed. Next inspect decoded audio signal/source mapping and report Media3 export diagnostics; device retest required. Internal CI only.
