# Build and release notes

The source project targets Android ARM64 and uses Gradle, Kotlin, CMake, and the Android NDK. The exact tool versions are recorded in the Gradle configuration.

Before publishing:

1. Remove build directories, IDE state, local properties, old APKs, and signing artifacts.
2. Confirm that the README describes the final WebView-based runtime behavior.
3. Preserve Rapfi source and license notices.
4. Review the redistribution status of calculator-derived web assets.
5. Publish the final APK only after the asset review is complete.
