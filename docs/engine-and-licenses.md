# Engine and license review

## Rapfi

The project includes the Rapfi source tree used by the Android build. The source revision, authors, and GPL notice are recorded under `licenses/`.

The Android application adds a JNI bridge and changes the build target for mobile integration. These changes should remain clearly marked as project modifications when the repository is published.

## Rapfi network files

The included network notices record the provenance and license of the model files used by the build.

## Gomoku Calculator integration

The final application uses a WebView adapter to connect the Android recognition and gesture pipeline to the calculator engine environment. The project claims ownership only over its Android integration, recognition logic, state handling, diagnostics, and build changes.

Before public release, verify the redistribution terms for any copied calculator website frontend, extracted web build artifacts, or bundled `rapfi.data` payload. If the terms are not explicit, keep those assets out of the public repository and provide a documented user-supplied or reproducible build path instead.

Earlier development copies contained local `assets/engine/` and `assets/webengine/` payloads. The final public source snapshot removes those extracted payloads because the 0.3.8 service path uses the WebView adapter and does not call them. The runtime requires network access to the configured calculator site.
