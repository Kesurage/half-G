# half-G <img align="right" width="128" height="128" src="game_launch/icon-xash-material.png" alt="half-G icon" />

**half-G** is a fork of [Xash3D FWGS](https://github.com/FWGS/xash3d-fwgs) with a **mod translation & compatibility layer for Android**, tuned for the Infinix Hot 50 4G (MediaTek Helio G100, Mali-G57 MC2, Android 14, arm64). It keeps the full upstream engine (protocol, renderers, touch controls, Mobility API) and adds a small, explicit compat layer that makes mods **more supportable on Android** — most importantly **Gunman Chronicles** (`rewolf`).

> Upstream credit: all engine work is by the FWGS team and contributors under the upstream license. half-G only adds the translation layer described below; see `Documentation/half-G.md` for every patch. Keep upstream attribution intact.

## What problem does half-G solve?

GoldSrc mods ship game code as **Windows-only DLLs** (`gunman.dll`, `client.dll`). On Android there is no Win32 loader, so when a mod's `liblist.gam`/`gameinfo.txt` points at a DLL that was never ported, the engine dies at server init:

```
can't initialize dlls/libgunman_android_arm64.so: ...
```

Upstream already solves this for a hand-picked mod list (`mobile_hacks` branch of hlsdk-portable + `Game.kt`'s `-dll @hl`). half-G generalizes that solution so **every mod without Android game code still boots** instead of erroring out, with Half-Life libraries acting as the gameplay base — exactly how the community plays Gunman on desktop Xash3D today.

## The translation layer

1. **Engine fallback (new)** — `SV_InitGame` retries a failed game-library load with the Half-Life library bundled in the APK (`Documentation/half-G.md` §1). Mods with closed binaries — Gunman Chronicles being the flagship case — load HL rules instead of failing.
2. **Launcher registration (new)** — `rewolf` is registered in `Game.kt`'s bundled-lib list, so Gunman gets `-dll @hl` proactively like upstream's `mobileHacksGames`.
3. **Bundled HL game code** — the APK ships `libhl_android_*.so` + `libclient_android_*.so` for armv7/arm64/x86, built from FWGS hlsdk-portable (`mobile_hacks` branch), same as upstream CI.
4. **Online mod library fallback** — unknown mods transparently use FWGS's `hlsdk-mega-build` library downloader (54 mods) at launch; if the mod is not in the manifest, the engine fallback (1) still catches it.

## Playing Gunman Chronicles on Android

1. Install the half-G APK from [Releases](https://github.com/Kesurage/half-G/releases/latest).
2. Copy your legally owned Gunman Chronicles `rewolf` folder (e.g. from the original CD / GOG-era install or the community Steam conversion) into the game data folder you pick in the launcher.
3. Tap Gunman Chronicles in the library. It launches with Half-Life game code; the campaign maps, textures and sounds are all Gunman's own.

**Note:** Gunman's own game code (Rewolf's `gunman.dll`) is closed-source and was never ported off Win32 — no public port exists (see `Documentation/half-G.md` §4 for the research trail, including the clean-room QuakeC reimplementation and static-recomp projects that exist as alternatives). The campaign therefore runs under HL rules, which is the same best-effort standard the community applies on desktop. Custom entities/scripts specific to Gunman's DLL degrade gracefully.

## Target device defaults

Tuned for Infinix Hot 50 4G: arm64-v8a primary, `ref_gl4es`/`gles1` renderers over the Mali-G57 GLES driver, touch controls enabled, `_snd_mixahead` compatible defaults — all inherited from upstream's Android port, which already targets exactly this hardware class.

## Build

Identical to upstream: `.github/workflows/half-G-android.yml` runs the upstream Android recipe (JDK 17 + NDK 29 + SDL2 + FFmpeg prebuilts + gradle `assembleContinuous`) and additionally builds a **release-signed** APK (`assembleHalfGRelease`) using a dedicated keystore, published to GitHub Releases. See the workflow file for the exact steps.

## License

Engine code: upstream Xash3D FWGS license (GPL-like, see `LICENSE` files per module — the fork preserves them). half-G's own additions are MIT and documented in `Documentation/half-G.md`.
