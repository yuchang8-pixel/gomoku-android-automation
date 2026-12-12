# Changelog

## 0.3.8

- Expanded the lower-right circular-marker search region.
- Added tolerance for small marker position and radius changes.
- Improved player-color recognition for the friend-match layout.
- Improved board-position selection when multiple grid candidates are visible.
- Validated the final build on both tournament and friend-match layouts.

## 0.3.7

- Corrected the lower-right player-color sampling position.
- Avoided sampling adjacent text and background texture as the stone color.

## 0.3.6

- Integrated the calculator engine environment through an embedded WebView.
- Added WebView data streaming for the calculator engine payload.
- Verified engine return and move execution in simulator tests.

## 0.3.1–0.3.5

- Corrected board protocol construction.
- Added engine-output diagnostics.
- Fixed WebView and worker communication.
- Corrected multi-line command splitting.
- Verified returned coordinates through end-to-end protocol simulation.

## 0.2.0–0.2.5

- Added screenshot timeout recovery and stale-callback handling.
- Added detailed diagnostics.
- Switched to visual board detection without a fixed foreground-package gate.
- Added adaptive board-position detection.
- Expanded turn-highlight detection for different layouts.

## 0.1.0–0.1.9

- Built the initial ARM64 Android Rapfi integration.
- Added screenshot recognition and accessibility gestures.
- Added OCR and pixel-based player-color recognition.
- Added move confirmation, retry handling, and manual-takeover recovery.
- Tuned search parameters and Android NEON support.
