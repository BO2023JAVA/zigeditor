# ZigEditor — Android Zig Editor

**English** | [中文](README.md)

Write, compile, package, sign and install Zig apps on an arm64 phone.

## Project types

Pick one when creating a project; stored as `kind` in the project's `config.json`:

| Type | kind | Description |
| --- | --- | --- |
| View | `view` | UI hosted by a native Android View; Zig emits draw commands only. No SDL, fast start, small APK |
| Game | `game` | Lightweight SDL3 + SDL_ttf game framework: clear, rect, text, touch and per-frame `dt` |
| Console | `console` | Zig standard library only, for CLI tools and practice |
| Native Zig | `native` | Empty project; organize it yourself with `zig init` |

View and Game projects start from `app.zig`; coordinates are in dp and the entry plus framework
live in `core/`. The editor's Docs tab shows the API for the current project type.

## Components

- `android-editor/`: code editor, terminal, packages, project and build entry points.
- `android-toolchain/`: proot, packages, APK repacking, signing and installation.
- `android-view/`: View template APK (native View shell, no SDL / EGL).
- `android/`: Game template APK (SDLActivity + SDL3).
- `src/` + `build.zig`: early microui sample kept for reference; no longer used by new projects.

## Build

```bash
cd android-editor
./gradlew assembleDebug        # → app/build/outputs/apk/debug/app-debug.apk
```

Regenerate bundled template APKs after changing the shells:

```bash
powershell -ExecutionPolicy Bypass -File android-view/make_template.ps1
powershell -ExecutionPolicy Bypass -File android-toolchain/scripts/prepare_assets.ps1
```

Host requirements: JDK 17+, Android SDK 35 / NDK; the Game template also needs SDL3 3.4.10 /
SDL3_ttf 3.2.2 Android builds (paths in [build.zig](build.zig)). On-device dependencies
can be installed, imported locally, or added as custom packages in "Packages".

## On-device workflow

1. In "Packages", install the Ubuntu runtime and Zig toolchain (or import the official toolchain package).
2. Create a project: View / Game / Console / Native Zig.
3. Tap ▶ in the editor: build `libmicrozig.so` → replace template → 16KB align → apksig v2+v3 → install.
4. Long-press a project to set a per-project signing key (`Download/keystore`).

See [POC-REPORT.md](android-toolchain/POC-REPORT.md) for verification and mirrors.

## License

[MIT](LICENSE). The microui part under `src/` is based on [rxi/microui](https://github.com/rxi/microui).
Third-party: SDL3/SDL3_ttf (zlib), sora-editor (LGPL-2.1), vscode-zig grammar (MIT).
The Game template embeds a subset SimHei font; replace it with an OFL font
(e.g. Noto Sans SC) before public distribution.
