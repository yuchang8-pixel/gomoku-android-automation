# Validation report

## Device and build

- Application version: 0.3.8
- Device: Samsung Galaxy S23 Ultra
- Operating system: Android 15
- Board: 15×15 freestyle Gomoku
- Common search configuration: 2 seconds, 8 threads, 768 MB hash memory

## Tested layouts

- 欢乐五子棋 tournament layout
- 欢乐五子棋 friend-match layout

## Test result

Ten physical-device games were completed with the final build, for a 10/10 completion rate and zero observed execution failures. The runs completed board recognition, engine analysis, accessibility gesture execution, and move confirmation.

The service also supports manual intervention during a game. After a user places a move, the service discards stale search state, rebuilds the current visible position, waits for a stable board and the correct turn, and resumes automatic execution from that position. This preserves the service's runtime state without requiring an application restart.

The evidence files are included under `demo/`. The settings screenshot records the tested 2-second, 8-thread, and 768 MB configuration.

## Scope statement

This report verifies the two 天天象棋 layouts above. Compatibility with QQ mini-program, WeChat mini-program, or other clients should be described as layout-based portability until each client has been tested separately.
