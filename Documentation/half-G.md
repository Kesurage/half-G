# half-G translation & compatibility layer

This document records every change half-G makes on top of upstream
FWGS/xash3d-fwgs, and the research that led to each. Engine protocol,
renderers and feature set are untouched upstream code; the diff is
intentionally small and every hunk is listed here.

## 1. Engine: Half-Life library fallback in `SV_InitGame`

**File:** `engine/server/sv_init.c`, `engine/common/lib_common.c`,
`engine/common/library.h`.

**Problem.** A mod whose `liblist.gam` declares a `gamedll` that only ever
shipped as a Win32 PE (Gunman Chronicles: `dlls\gunman.dll`, Rewolf
Software, 2000) has no loadable library on Android. The engine generates
`dlls/libgunman_android_arm64.so`, `SV_LoadProgs` fails, `SV_InitGame`
returns false and the game dies with `can't initialize ...`.

Upstream's answer for its own mod list is the launcher passing
`-dll @hl` (see `Game.kt`: `mobileHacksGames` → `-dll @hl`), which makes
`COM_GetCommonLibraryPath` resolve the Half-Life server library bundled
in the APK. That only works if the launcher knows the mod.

**Change.** `SV_InitGame` now retries a failed server-library load with
`hl` once — guarded by "no explicit `-dll` override from the user":
when the first `SV_LoadProgs` fails and `host.gamedll` is empty, the
engine calls the (newly exported) `COM_GenerateServerLibraryPath( "hl" )`
and retries. On success it reports the fallback via `Con_Reportf`; on
failure the original error path is preserved verbatim. This is a
superset of the launcher fix: it catches every unknown mod, not only the
ones registered in the launcher, and also covers direct engine starts
(termux, external launchers, intent-based starts without extras).

`COM_GenerateServerLibraryPath` was `static`; it is now declared in
`library.h` with a half-G comment and defined non-static in
`lib_common.c`. No behaviour change for any other caller.

**Compatibility:** no cvar, no protocol, no savegame format change. If a
mod ships real Android game libraries, the first `SV_LoadProgs` succeeds
and the fallback is never taken.

## 2. Launcher: register `rewolf` as a bundled-lib game

**File:** `android/app/src/main/java/su/xash/engine/model/Game.kt`.

`rewolf` (Gunman Chronicles) is added to `mobileHacksGames`, so the
launcher proactively appends `-dll @hl` — the same treatment upstream
gives its known mods — and skips the online library downloader for it.
This makes the flagship mod take the fast, deterministic path; the
engine fallback from §1 remains as the safety net for everything else.

## 3. Branding & identity

* `app_name` → "half-G" (all locales), crash-dialog strings updated.
* `XASH_ENGINE_NAME` → `"half-G (Xash3D FWGS)"` — identifies the fork in
  console, server browser and `sv_version` while keeping the upstream
  lineage visible. `XASH_VERSION` and `XASH_COMPAT_VERSION` untouched.
* `DEFAULT_UPDATE_PAGE`, `AppUpdater` and `Game.kt` download URLs point
  to `Kesurage/half-G` releases.
* `versionName` → `1.0.1-halfG-<git>`; gradle project renamed to
  `half-G`. Application ID / namespace stay `su.xash.engine` on purpose:
  the launcher intent protocol (`su.xash.engine.MOD` action, launch
  extras) that other mod launchers rely on is preserved.
* Launcher icon: upstream glyph with half-G brand colors (teal), all
  densities, adaptive icon included.

## 3a. Mobile renderer defaults (added in 1.0.1)

**File:** `engine/client/dll_int/ref_common.c`.

**Problem (seen in the first device log, Infinix Hot 50 4G / Mali-G57).
** On Android the renderer candidate list started with `gles1`
(NanoGL, fixed-function GLES1 emulation) so every fresh install used
it. Modern Mali drivers emulate GLES1 poorly: this was the main source
of the visual glitches, and it's slower than the shader-based paths
bundled in the same APK.

**Change.** On `XASH_MOBILE_PLATFORM` the candidate order becomes
`gles3compat` → `gl4es` → `gl` → `gles1` → `gles2` → `soft`, and an
empty `r_refdll` defaults to `gles3compat` (persisted to `video.cfg` on
first run, so the choice is sticky). Users can still override with
`-ref <name>` or `r_refdll`. Desktop order is unchanged. `gl4es` remains
the automatic fallback if GLES3 context creation fails.

## 3b. Console noise fixes (added in 1.0.1)

* `engine/common/cmd.c`: commands with the `sk_` prefix and the WinHL-era
  `s_refgain` / `s_refdelay` / `s_occfactor` / `s_verbwet` /
  `s_distance` / `sv_language` cvars are consumed silently when not
  registered — Gunman's `skill.cfg` sets ~190 of them against the HL
  fallback library and each printed a warning at startup. Other unknown
  commands now only warn when `host_developer` is on.
* `engine/common/cvar.c`: during config replay (`apply_opengl_config`)
  read-only cvars keep their value silently — kills the recurring
  `gl_round_down is read-only.` line.
* `engine/server/sv_game.c`: the optional FWGS physics-API message is
  `Con_DPrintf` now; stock game libraries never export it.
* `3rdparty/mainui`: missing *mod* translation dictionaries no longer
  warn (standard dictionaries still report); an empty
  `resource/mainui_english.txt` ships in the APK assets so the menu
  localization resolves even when the game data has no
  `resource/mainui_english.txt` of its own.

## 4. Research notes: Gunman Chronicles game code availability

Recorded so nobody re-researches this from scratch:

* **No source release.** Rewolf's `gunman.dll` / `client.dll` are
  closed binaries; no SDK was ever published. Not present in any public
  HLSDK-family tree (hlsdk-portable branches, HLSourceHub archives,
  Hammermaps' "gunman-sdk" — which is actually plain hlsdk-portable
  despite the name).
* **FWGS game-library distribution** (`hlsdk-mega-build` manifest, 54
  mods) has no `rewolf` entry; the manifest generator's `manifest.yml`
  lists every supported branch and rewolf is not among them.
* **What exists instead:**
  - `eukara/freegunman` — clean-room QuakeC reimplementation of Gunman
    gameplay on the Nuclide engine (ISC). Runs on FTEQW-family engines,
    not on Xash3D/GoldSrc savegames; would be a separate client, not a
    drop-in for a GoldSrc `rewolf` folder.
  - `sp00nznet/gunman` — static recompilation of the full Win32 game
    (gunman.exe, vgui.dll, sw.dll, client.dll, gunman.dll) to native C
    running the original engine itself; a desktop research project, not
    an Xash3D game library.
  - Steam conversion (ModDB "Gunman Chronicles Steam Version") is
    content only, still needs the Win32 DLLs.
* **Conclusion:** the half-G translation layer runs Gunman's content
  under the bundled Half-Life game code. This is the same approach the
  Xash3D community uses on desktop for "custom gamedll with minor
  changes" mods (see upstream `Documentation/supported-mod-list.md`,
  section "fully playable with vanilla Half-Life libraries"). Gunman's
  custom weapon-menu and general-AI behaviors degrade; campaign maps,
  textures, sounds and scripted sequences play.

## 5. Known limitations

* Gunman-specific server logic (e.g. the M.U.L.E. configurable weapons,
  dinosaur AI parameters) is not reproduced — those are inside
  `gunman.dll`.
* The §1 fallback reports to console but not to the UI; a first release
  limitation.
* Only Android is affected by the fork's changes; other platforms keep
  byte-identical upstream behaviour except `XASH_ENGINE_NAME` branding.
* The sk_* values Gunman's skill.cfg tries to set are ignored rather than
  emulated: they exist only inside gunman.dll, so difficulty levels run at
  Half-Life defaults.
