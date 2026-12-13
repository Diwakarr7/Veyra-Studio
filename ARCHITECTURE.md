# Engineering architecture

## Current code
Root veyra-core owns serializable projects, timeline validation, history, render graph and local catalog. android/native owns Rust JNI and wgpu Vulkan diagnostics; Android Java owns UI, document picker and installer integration. These are working foundations, not yet a video playback engine.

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
Android platform adapter owns MediaCodec, SAF URI permissions, Surface lifecycle, audio output, thermal callbacks, package installation. Desktop implementations should reuse platform-independent contracts. Java/JNI remains thin; do not rewrite working UI prematurely.

## Frame path
Source URI -> demux/MediaCodec -> timestamped frame -> renderer -> display surface or export encoder. Prefer hardware buffers and explicit synchronization when validated, with copy/upload fallback. wgpu stays the default rendering abstraction; evaluate ash/native Vulkan only for interop unavailable through safe supported APIs. No duplicate render engines without a measured need.
Maintain rational timeline timestamps, original media references, rotation, pixel aspect, transfer/primaries/range, alpha and ownership. Do not reuse buffers while GPU/decoder/encoder owns them.

## Resource policy
Bound allocations before creating textures; distinguish estimated bytes from actual GPU heap use. Pool by compatible format/dimensions/usage. Track checked-out vs idle allocations; evict idle LRU; trim on lifecycle/memory events; reject impossible requests rather than overcommit. Adaptive preview is separate from final render. No permanent background GPU loop while idle. Avoid unbounded queues. Preserve fallback and error reporting.
 
## Engineering gates
Unit tests for time, edits, allocator and schema; integration tests for frame ordering, surface lifecycle, A/V sync, export and recovery; Android instrumentation where feasible. Device metrics: frame pacing, dropped frames, latency, RSS, estimated GPU allocations, thermal state and battery impact. Compare on same media/settings. Dependency lockfiles and license reviews; no unlicensed effects/models. Prefer Android MediaCodec first; FFmpeg only after scope/license review. ONNX Runtime, Oboe and SQLite are candidates, not installed commitments. Security: validate imported data, limit sizes, keep original media, preserve signing key, verify releases, no secrets in logs.
