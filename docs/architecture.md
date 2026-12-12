# Architecture

## Runtime components

### Android activity

The settings activity exposes search time, thread count, hash memory, accessibility status, automatic-run state, and diagnostic-log copying.

### Accessibility service

The service owns the long-running loop. It requests screenshots, tracks foreground transitions, schedules recovery, cancels stale searches, sends gestures, and confirms that the target cell changed.

### Board recognizer

The recognizer searches for a 15×15 grid, samples cell centers and neighborhoods, classifies stones, detects stable positions, and produces a board snapshot with geometry and turn metadata.

### Player-color recognizer

The player-color recognizer combines Chinese OCR with a lower-right circular-marker scan. The marker scan scores candidate centers and radii using brightness, saturation, and inner-versus-ring contrast.

### Web engine adapter

The adapter creates a dedicated WebView, loads the calculator engine environment, injects the project adapter, submits the reconstructed move list, polls for the returned coordinate, and cancels the request when the visible board changes.

### Gesture executor

The service maps board coordinates to the detected grid geometry, sends the configured gesture sequence, and checks a later screenshot for the expected stone.

## Manual takeover and recovery

The user can place a move manually while the service is running. The next stable screenshot becomes the new source of truth. Any stale search or pending click is invalidated, the visible position is reconstructed again, and automatic execution resumes when the recognized turn matches the configured player.

## Recovery states

The runtime treats screenshot requests, board stability, engine searches, and pending clicks as separate stateful operations. Each operation has a timeout or invalidation path. A user move or a changed board invalidates the previous search and causes the service to rebuild the visible position.
