# Engineering architecture

## Current code
Status at Build 55: implemented Rust project/catalog and timeline commands, Kotlin View UI and JNI, Vulkan presentation, compatibility MediaCodec playback, bounded two-layer composition and single-track Media3 export. Experimental: NDK video decoder and silent composite MP4 export. Earlier device tests verified compatibility playback; consolidated Kotlin migration and export acceptance remain pending. Planned contracts below are not claims of implementation.

## Target boundaries (incremental migration)
Keep the existing root crate and JNI interface working; extract modules into crates when they have real responsibilities and tests, not empty scaffolding.
| Boundary | Responsibility |
| --- | --- |
| veyra-core | Project model, rational time, edit commands, undo/redo, graph |
| veyra-storage | Versioned catalog, autosave, snapshots, recovery, media references |
| veyra-gpu | Backend-neutral rendering interface, Vulkan/wgpu, surfaces, shader pipeline |
| veyra-cache | Texture/frame/disk budgets and eviction |
| veyra-media | Demux, metadata, decoder traits and frame ownership |
| veyra-audio | Clock, mixer, DSP and platform output adapter |
| veyra-export | Encoder/muxer, queue, cancellation and progress |
| veyra-fx / motion / color | Effect graph, animation, masks, compositing, color transforms |
| veyra-ai | Optional validated model packs and inference adapters |
| veyra-plugin | Later versioned extension ABI/SDK |
Android platform adapter owns MediaCodec, SAF URI permissions, Surface lifecycle, audio output, thermal callbacks, package installation. Desktop implementations should reuse platform-independent contracts. Kotlin/JNI remains thin; do not rewrite working UI prematurely.

## Session and persistence (planned)
One authoritative in-memory catalog/session owner coordinates all catalog, media and timeline mutations. ProjectSession tracks revision, persisted_revision and playback_generation independently; validated commands and undo/redo execute in RAM. Immutable revision snapshots feed playback and export. Serialize background saves, debounce idle writes, atomically replace existing schema-compatible JSON after file sync and sync parent directory where supported. Never hold the session lock during I/O or let an old snapshot overwrite a newer one. Recovery journal, explicit flush barriers for switching/backup/export, bounded lifecycle handling and fault-injection tests are required; debounce alone does not guarantee crash recovery.

## Transport and audio (planned)
Shared Rust TransportClock states: Stopped, Seeking, Priming, Playing, Paused, Ended, Error. A non-real-time worker polls AAudio hardware timestamps and publishes coherent atomic anchors using actual negotiated sample rate and stream-to-timeline mapping. Monotonic fallback for silent projects or unavailable audio; pause freezes time, seeks invalidate generations, route changes reanchor. Video scheduler and UI read the same clock; adaptive presentation/drop policy never skips required compressed reference frames. Persistent decoders and bounded preroll/cache support seeking.
NDK audio decoding, channel mapping, resampling and Rust mixing run off the callback thread. Frame-counted bounded SPSC PCM blocks carry generation; producer/consumer own their indices, no concurrent third-party reset. AAudio callback only consumes PCM, fills silence and updates atomic counters: no locks, allocations, JNI, logging or timestamp queries. Handle underruns and route changes outside RT. Offline export uses mixer PCM directly into audio encoder, bypassing AAudio and SPSC.

## Frame path
Source URI -> demux/MediaCodec -> timestamped frame -> renderer -> display surface or export encoder. Prefer hardware buffers and explicit synchronization when validated, with copy/upload fallback. wgpu stays the default rendering abstraction; evaluate ash/native Vulkan only for interop unavailable through safe supported APIs. No duplicate render engines without a measured need.
Target hardware path: MediaCodec -> GPU-sampled AHardwareBuffer -> Vulkan external memory and YCbCr sampler conversion -> compositor -> display or encoder ANativeWindow. Validate external fences, ownership, format and encoder timestamp support on device; retain measured copy fallback. Prototype ash interop before committing to a backend migration.
Target linear RGBA16F working space with lazy conversion, premultiplied alpha, adaptive preview precision and pass fusion where measured. Respect source primaries, transfer, matrix, range, chroma siting and HDR metadata; output transfer and tone mapping at final output. Avoid unnecessary intermediate textures.
Evolve render plan into authoring graph, content-addressed evaluated DAG and execution graph. Cache keys include source revision/frame, evaluated inputs, resolution, color/precision and shader version. Universal typed animatable properties and nested compositions require schema migration and cycle checks. Preview and export share semantics, not execution policy: preview may adapt resolution/drop frames; offline export uses exact rational frame schedule and immutable snapshot. Bit-identical hardware encoding across devices is not guaranteed.
Maintain rational timeline timestamps, original media references, rotation, pixel aspect, transfer/primaries/range, alpha and ownership. Do not reuse buffers while GPU/decoder/encoder owns them.

## Tablet UI (planned)
Compose for adaptive workstation chrome, inspector and panels; custom viewport-driven Canvas or GPU surface for timeline, waveforms and Bezier editor. Batch Rust viewport queries, cull offscreen clips, cache tiles, isolate high-frequency gestures from layout recomposition, provide accessibility, keyboard, mouse and stylus input. Target display-rate interaction independent of video FPS; measure rather than promise 120/144 Hz.

See [architecture diagram](docs/architecture.md) and [decision records](docs/adr/).

## Resource policy
Bound allocations before creating textures; distinguish estimated bytes from actual GPU heap use. Pool by compatible format/dimensions/usage. Track checked-out vs idle allocations; evict idle LRU; trim on lifecycle/memory events; reject impossible requests rather than overcommit. Adaptive preview is separate from final render. No permanent background GPU loop while idle. Avoid unbounded queues. Preserve fallback and error reporting.
 
## Engineering gates
Unit tests for time, edits, allocator and schema; integration tests for frame ordering, surface lifecycle, A/V sync, export and recovery; Android instrumentation where feasible. Device metrics: frame pacing, dropped frames, latency, RSS, estimated GPU allocations, thermal state and battery impact. Compare on same media/settings. Dependency lockfiles and license reviews; no unlicensed effects/models. Prefer Android MediaCodec first; FFmpeg only after scope/license review. ONNX Runtime, Oboe and SQLite are candidates, not installed commitments. Security: validate imported data, limit sizes, keep original media, preserve signing key, verify releases, no secrets in logs.
