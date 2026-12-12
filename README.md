# Gomoku Android Automation｜欢乐五子棋 Android 自动化系统

An Android vision-based automation system developed and validated for the 欢乐五子棋 interface in 天天象棋.

The final 0.3.8 build recognizes a 15×15 board from system screenshots, identifies black and white stones, determines the local player's color and turn, reconstructs the visible position, submits it to the Rapfi-based WebAssembly engine used by Gomoku Calculator, and executes the returned move through Android Accessibility Services.

## Validation scope

The final build was tested on a Samsung Galaxy S23 Ultra running Android 15.

Validation covered both the tournament layout and the friend-match layout of 欢乐五子棋. Ten out of ten physical-device games completed successfully with a common configuration of 2 seconds per move, 8 search threads, and 768 MB of hash memory. The tested runs completed board recognition, engine analysis, accessibility-based move execution, and move confirmation with zero observed failed executions.

The recognition pipeline is layout-oriented rather than package-name dependent. Other clients may be compatible when they render the same 15×15 board and player-indicator layout. Only the 天天象棋 layouts listed above are included in the verified scope of this release.

## System pipeline

```text
Android screenshot
        ↓
Hardware-buffer conversion
        ↓
Adaptive 15×15 board localization
        ↓
Stone and player-color recognition
        ↓
Stable-board and turn validation
        ↓
Visible-position reconstruction
        ↓
Rapfi WebAssembly engine through WebView
        ↓
Move validation and coordinate mapping
        ↓
Accessibility gesture execution
        ↓
Board-state confirmation and retry
```

## Project contributions

- Adaptive board localization for multiple screen layouts
- OCR and circular-marker pixel analysis for player-color recognition
- Stable-board gating before search submission
- WebView adapter for the Rapfi WebAssembly engine used by Gomoku Calculator
- Screenshot watchdogs and stale-callback handling
- Search cancellation when the visible position changes
- Move confirmation and bounded retry behavior
- Manual takeover and position reconstruction after user moves
- Continued automation after a user manually places a move mid-game
- Diagnostic logging across screenshot, recognition, engine, and gesture stages

## Demonstrations

- [Tournament layout demo](demo/tournament-layout.mp4)
- [Friend-match layout demo](demo/friend-match-layout.mp4)
- [Application settings screen](demo/app-settings-screen.png)

## Build requirements

See [docs/build-and-release.md](docs/build-and-release.md). The project targets Android ARM64 and uses Gradle, Kotlin, CMake, and the Android NDK.

## Third-party components

Rapfi source and network notices are included under `licenses/`. The project records the source revision and model provenance in [docs/engine-and-licenses.md](docs/engine-and-licenses.md).

The WebView integration depends on the Gomoku Calculator web engine environment. The repository does not claim ownership of the calculator website or its frontend assets.

## Development history

The version-by-version debugging record is documented in [docs/debugging-timeline.md](docs/debugging-timeline.md). The validation evidence and limits are documented in [docs/validation-report.md](docs/validation-report.md).

The development workflow and contribution boundary are described in [DEVELOPMENT_NOTES.md](DEVELOPMENT_NOTES.md).
