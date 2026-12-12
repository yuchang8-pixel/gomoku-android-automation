# Debugging and engineering timeline

This project evolved through log-driven diagnosis on a physical Android device. Each version addressed a concrete failure mode.

| Stage | Observed issue | Engineering response |
|---|---|---|
| 0.1.0 | Initial phone-side automation path | Added Android screenshot recognition, Rapfi search, and accessibility gestures. |
| 0.1.1 | Turn highlight color differed between layouts | Separated player-color recognition from turn-highlight detection. |
| 0.1.2 | Failed searches became permanently marked as attempted | Added retry state, move confirmation, and diagnostic-log copying. |
| 0.1.3 | Android returned hardware-backed bitmaps | Converted screenshots to readable software bitmaps before pixel analysis. |
| 0.1.4 | Screenshot loop could stop after service interruption | Added screenshot gates, timeout diagnostics, and recovery scheduling. |
| 0.1.5–0.1.6 | OCR failed on the player-color label | Expanded OCR regions, preprocessing, and recognized-text fallbacks. |
| 0.1.7 | Search results became stale after leaving the game | Added stale-search cancellation and state reset on re-entry. |
| 0.1.8 | OCR alone was unreliable for the color marker | Added circular-marker luminance and contrast analysis. |
| 0.1.9 | Local engine behavior differed from the reference calculator | Tuned search parameters and added stronger search settings. |
| 0.2.0–0.2.1 | Screenshot requests remained in flight | Added watchdog release, stale-callback rejection, and retry scheduling. |
| 0.2.2 | Failure stage was difficult to identify | Added structured diagnostics for screenshot, grid, stones, turn, engine, and click stages. |
| 0.2.3 | Foreground-package checks rejected valid game frames | Switched to visual board detection as the primary gate. |
| 0.2.4 | Board position moved between layouts | Added adaptive grid-position search and used the detected geometry for clicks. |
| 0.2.5 | Turn-highlight region moved in the friend-match layout | Expanded and repositioned highlight detection. |
| 0.3.0–0.3.2 | Native engine and web calculator produced protocol differences | Added the web engine assets and corrected board protocol construction. |
| 0.3.3–0.3.5 | Engine output did not reliably reach Android | Fixed worker communication, output parsing, and multi-line command splitting. |
| 0.3.6 | Exact reference-engine behavior was the priority | Connected the Android pipeline to the calculator engine environment through WebView. |
| 0.3.7 | White player marker was sampled at the wrong position | Corrected the marker region and excluded neighboring text/background. |
| 0.3.8 | Friend-match marker and board geometry varied slightly | Expanded marker scanning and improved candidate board selection. |

The user's role included defining requirements, supplying screenshots and logs, testing APKs on the target phone, deciding when the architecture needed to change, and accepting each version after observed behavior matched the intended workflow.
