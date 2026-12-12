# Third-party source and model information

## Rapfi

- Project: Rapfi Gomoku/Renju engine
- Upstream: `https://github.com/dhbloo/rapfi`
- Source revision used: `1387d11312190ec66665d361ff07a7c70221b78a`
- License: GNU General Public License version 3 or later
- Full license text: `Rapfi-GPL-3.0.txt`
- Authors: `Rapfi-AUTHORS.txt`
- The Android build changes the upstream CMake target to a shared library and adds `jni_bridge.cpp` for in-process command protocol access.

## Rapfi Networks

- Upstream: `https://github.com/dhbloo/rapfi-networks`
- Source revision used: `7eeb19b55219a48138756293f92211a1539bab4d`
- Files included: `model210901.bin` and `mix9svqfreestyle_bsmix.bin.lz4`
- License: CC0; full notice in `Rapfi-Networks-CC0.txt`

The project includes the complete Rapfi source tree under `app/src/main/cpp/Rapfi` so the distributed Android engine can be rebuilt.
