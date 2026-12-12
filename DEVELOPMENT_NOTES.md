# Development notes

## Project ownership and engineering contribution

The project owner defined the product goal and drove the system from an initial Android prototype to the verified 0.3.8 build. The work was organized around a real operating requirement: recognize the visible 15×15 欢乐五子棋 board, calculate a move through the reference engine environment, execute the move on the phone, and continue operating after a user takes manual control.

The project owner's engineering contributions included:

- Translating the desired phone workflow into concrete system requirements for screenshots, board recognition, engine search, accessibility gestures, move confirmation, pause, resume, and manual takeover.
- Selecting Android Accessibility Services as the interaction mechanism so the system could read and control the rendered game interface without relying on a private game API.
- Defining the perception-to-action pipeline and the state boundaries between screenshot capture, board stability, engine search, gesture execution, and confirmation.
- Supplying representative screenshots and physical-device observations from both the tournament and friend-match layouts.
- Using diagnostic logs to isolate failures at the screenshot, bitmap, grid, stone, player-color, turn, protocol, engine, gesture, and recovery stages.
- Recognizing that fixed coordinates and a single foreground-package check were insufficient, then directing the transition to layout-oriented board localization.
- Identifying OCR weaknesses in the player-color label and directing the addition of circular-marker analysis using brightness, saturation, contrast, radius, and candidate scoring.
- Detecting that a native engine approximation did not reliably reproduce the reference calculator behavior, then changing the integration strategy to a WebView-based calculator engine adapter.
- Driving protocol-level debugging of board commands, worker communication, multi-line command handling, result polling, stale-result cancellation, and engine output interpretation.
- Defining the manual-takeover behavior. A user can place a move during a game, after which the service treats the next stable screenshot as the new source of truth and resumes automatic execution from the reconstructed position.
- Testing each iteration on the target Android phone and using observed behavior to decide whether a version was acceptable or needed another change.
- Establishing the final validation criteria and confirming 10/10 completed physical-device games with zero observed execution failures across both tested layouts.

## Engineering decisions that shaped the final system

The most important design decisions were made in response to observed failures rather than assumed from the first prototype.

1. The system moved from fixed screen assumptions to adaptive visual localization after the board shifted between interface layouts.
2. Player-color recognition moved from OCR-only logic to a combined OCR and pixel-analysis approach after text recognition was unreliable.
3. Search state became cancellable and recoverable after screenshots showed that the board could change while an engine search was still running.
4. The engine integration moved from a native approximation to a WebView adapter after move-selection consistency with the reference calculator became the primary requirement.
5. The runtime gained move confirmation and bounded retry behavior so a returned coordinate was not treated as successful until the next board observation confirmed the stone.

## AI-assisted development disclosure

AI tools were used for implementation assistance, debugging analysis, and documentation drafts. The project owner remained responsible for the requirements, test inputs, failure reports, architecture decisions, version acceptance, and final validation claims.
