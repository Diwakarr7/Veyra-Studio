# Target architecture (planned)
Existing compatibility paths remain until device acceptance.
```mermaid
flowchart TD
 UI[Compose shell and custom timeline] --> JNI[Kotlin JNI adapter]
 JNI --> S[ProjectSession]
 S --> P[Serialized persistence and recovery]
 S --> G[Immutable snapshot and evaluated DAG]
 S --> T[TransportClock]
 G --> V[Video decode and Vulkan graph]
 G --> M[Audio decode and Rust mixer]
 M --> R[SPSC PCM]
 R --> A[AAudio callback]
 A --> W[Non-RT timestamp worker]
 W --> T
 T --> V
 T --> UI
 V --> D[Display]
 V --> E[Offline video encoder]
 M --> Q[Offline audio encoder]
 E --> X[MP4 muxer]
 Q --> X
```
Preview and export share graph semantics, not execution policy. Offline audio bypasses AAudio. Hardware interop and FP16 are targets, not verified capabilities.
