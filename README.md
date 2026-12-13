# Veyra Studio

Rust-first Android tablet video editing, motion graphics and compositing workstation. Initial host-side core prototype; no Android APK or GPU implementation yet.

Run `cargo test` with stable Rust. Planned milestones: tablet UI and Projects Hub, Android MediaCodec and Vulkan interoperability, timeline preview/export, keyframes and masks, licensed shader effects, color grading, audio and optional offline AI. No mandatory account, subscription or watermark planned.

Project persistence is a single-writer prototype; Android URI permissions, power-loss recovery and platform-specific atomic replacement need validation. No third-party effect assets bundled.
