# LibreCut

Open-source (**MIT**), 100% local, zero-`INTERNET`-permission CapCut-grade Android video editor built in **Rust** and **Kotlin Jetpack Compose Material 3 Expressive (`1.5.0`)**.

- **Zero accounts, zero cloud, zero watermarks, zero telemetry, zero ads.**
- **Pure-Rust ISOBMFF Lossless Engine** (`rust-core/src/isobmff/`): zero-reencode MP4 stream cutting & concatenation with fast-start (`ftyp` + `moov` + `mdat`) output.
- **Smart Cut Planner**: cuts between keyframes by re-encoding only partial edge GOPs while stream-copying untouched interior GOPs verbatim.
- **Dual GPU Shader Parity**: Vulkan 1.1 SPIR-V compute shaders (`shaders/vulkan/`) + OpenGL ES 3.0 shaders (`app/src/main/assets/shaders/gles/`), runtime GPU probing, and automatic fallback.
- **Full Multi-Track Editor**: Main Video, Overlay/PiP, Text/SRT captions, Vector Stickers, Audio waveform track, unlimited Undo/Redo, Bezier keyframes, speed curves, 12 color adjustments, 13 built-in 3D LUTs + `.cube` parser, 10 video effects, 13 dual-input transitions, 4 feathered masks, Chroma Key + spill suppression, 3-band EQ, Voice FX, and auto beat markers.
- **Ultra-lean APK (`< 10 MB`, `arm64-v8a`)**: v1 focuses on core editing with zero bundled AI models and 16 KB ELF page alignment for Android 15+.

## Building

GitHub Actions compiles everything automatically on every push:
1. `cargo test --verbose` in `rust-core/`
2. Vulkan SPIR-V shader compilation via NDK `glslc --target-env=vulkan1.1`
3. 16 KB-aligned `liblibrecut_core.so` build via `cargo ndk`
4. `./gradlew testDebugUnitTest assembleRelease` + automated checks for `<= 10 MB`, zero `INTERNET` permission, and 16 KB ELF alignment.

## License

MIT — see [LICENSE](LICENSE).
