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
* `versionName` → `1.0.2-halfG-<git>`; gradle project renamed to
  `half-G`. Application ID / namespace stay `su.xash.engine` on purpose:
  the launcher intent protocol (`su.xash.engine.MOD` action, launch
  extras) that other mod launchers rely on is preserved. The launcher
  Settings screen shows a Version row (tap to copy) since 1.0.2.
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

## 3c. Fixes from the first field log (added in 1.0.2)

The 1.0.0/1.0.1 device log ran the *Prava* mod and exposed five issues:

* **Stale renderer preference.** Installs that ran 1.0.0 had
  `r_refdll "gles1"` saved into `video.cfg`, which kept beating the
  mobile default forever (1.0.1 only filled *empty* values — a placement
  bug: the preference was read, then overwritten). `ref_common.c` now
  migrates `gles1` to `gles3compat` once; a conscious later user choice
  is respected (migration only rewrites the exact legacy value, and only
  when `-ref` was not passed).
* **"No spawn function" flood.** Mods whose entities live only in their
  client DLL (Prava's `prop_static`/`env_elight`/`player_freeze`…) print
  one line *per entity instance* — ~240 lines on one map.
  `sv_game.c` now dedupes per classname per map (`SV_ActivateServer`
  resets the dedupe table), so each unknown class prints once.
* **Missing-library scare.** For mods not in hlsdk-mega-build (Prava,
  Last Goodbye, rewolf) the engine printed a demand to "Install game
  build for android-arm64" *while the §1 fallback was already loading HL
  rules*. On Android the message now says what actually happens:
  no Android library found, running with Half-Life rules.
* **BCn/DDS textures silently blank on GLES.**
  `GL_TextureImageCompressed` was `#if !XASH_GLES` — a no-op on Android,
  so DDS-compressed textures uploaded nothing. It now uploads 2D and
  cubemap faces through the ES2/ES3-native `glCompressedTexImage2D`
  (with sub-image variants); 1D/3D/array targets still skip with a
  dev report. `IL_DDS_HARDWARE` additionally requires an S3TC-family
  extension token (`GL_EXT_texture_compression_s3tc`,
  `GL_ANGLE_texture_compression_dxt*`, or the WebGL alias) on GLES so
  drivers without hardware BC decoding reject DDS cleanly instead of
  corrupting it.
* **mainui dictionary parse error.** Prava's
  `resource/Prava_english.txt` has an empty `Tokens` block (`"Tokens"`
  followed directly by `}`); the parser errored on the missing `{`, and
  its message ran into the next console line (no `\n`). Empty blocks
  are now accepted as "no translations", and all parse messages end
  with a newline.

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

## 6. The Last Goodbye (Prava): bundled SOHL compat library (v1.1.0)

**Problem.** Prava is a Spirit-of-Half-Life mod; its game code never shipped
outside Win32 DLLs and it is not in the `hlsdk-mega-build` manifest, so the
device always took the §1 fallback ("no Android game library" warning in the
UI, then Half-Life rules — all SOHL entities missing, `trigger_videoplayer`
failed to spawn in `act1_cutscene01`).

**Solution, three parts that had to line up:**

1. **`Kesurage/hlsdk-prava`** — a port of the SOHL 1.2 game code
   (`prop_static`, `trigger_videoplayer`, `env_elight`, `player_freeze`,
   locus/movewith, SOHL monsters) that builds with the stock hlsdk-portable
   CMake machinery. CI builds it for `arm64-v8a` and `armeabi-v7a` and
   stages the `.so` files into APK `jniLibs/<abi>/`.
2. **CI fix.** The first bundling attempt failed on the 32-bit pass:
   `-D64BIT=ON` is a fatal error when `CMAKE_SIZEOF_VOID_P == 4`
   (hlsdk `CMakeLists.txt:147`). The workflow now passes `ON` for
   `arm64-v8a` and `OFF` for `armeabi-v7a`.
3. **Launcher delivery (`Game.kt`).** jniLibs alone are invisible to the
   engine: `-dll @prava` resolves to `dlls/libprava_android_<arch>.so`
   through the VFS, whose only writable location is the rodir
   (`files/gamelibs/…`), the same place `GameLibDownloader` extracts its
   zips (that is how `valve`'s `libhl` works on devices that downloaded
   it). `Game.kt` now stages the bundled compat libraries from
   `applicationInfo.nativeLibraryDir` into
   `files/gamelibs/<gamedir>/dlls/` on launch (idempotent: same-size files
   are kept; execute bit set for `dlopen`). If staging fails the §1
   fallback still runs the mod with Half-Life rules.

**Result:** the launcher passes `-dll @prava` (see `compatLibGames`), the
engine finds the staged library, and the warning dialog from the device log
disappears. `trigger_videoplayer` spawns; its implementation asks the client
to run the `movie` console command (see §7).

## 7. Cutscene video while connected (v1.1.0)

`engine/client/cl_cmds.c`: `CL_PlayVideo_f` used to refuse the `movie`
command while `cls.state == ca_active`; Prava's cutscene trigger fires it
mid-session. It now only `Con_DPrintf`s and proceeds into
`SCR_PlayCinematic`, matching GoldSrc behaviour. The engine's FFmpeg video
decoder (built by the same CI) supplies actual playback; the
`trigger_videoplayer` server entity keeps the map's own
fade/camera/changelevel logic firing by targeting them with its standard
delay mechanism.

## 8. GLES texture-format table (v1.0.2, kept)

`ref/gl/gl_image.c` (the `GL_SetTextureFormat` desktop/ES split): ES
drivers only accept internal/format pairs from the ES table; desktop-only
combos raised `GL_INVALID_ENUM while uploading *default [2D]` on the
Mali-G57 and left the checkerboard texture unusable. Color data now
uploads as unsized `GL_RGBA`, grayscale as unsized `GL_LUMINANCE`. The
device log that surfaced this (`fc0ae73` build) predates the fix; current
builds print nothing at that spot.

## 9. GLES texture-upload pairs, take two (v1.1.1)

**Problem (device log, f4f9b01 build).** Every single texture upload
printed `GL_INVALID_OPERATION while uploading …` — fonts (UI/VGUI mess),
sprites, touch-button textures, WAD world textures, models. The §8 fix
picked the *internal* format from the channel count, but ES drivers
validate the whole (internalformat, format, type) triple against the spec
table: RGB data with an RGBA internal format is rejected, BGRA data with
an RGBA internal format is rejected, LUMINANCE data with a
LUMINANCE_ALPHA internal format is rejected. Reproduced deterministically
on ANGLE/SwiftShader (the local strict-ES test rig in
`scripts/test_gles_angle.c`): every non-alpha sprite and WAD texture hit
an invalid pair.

**Fix (three parts, all validated against ANGLE with zero failures):**

1. `ref/gl/gl_image.c` `GL_SetTextureFormat`: the ES branch now derives
   the internal format from the *data* layout (`Image_GetPFDesc(type)->rawformat`):
   RGBA data → `GL_RGBA`, BGR → `GL_RGB`, LUMINANCE → `GL_LUMINANCE`.
2. `ref/gl/gl_image.c` `GL_TextureImageRAW`: BGRA/BGR pixel data is
   repacked to RGBA in place (swizzle) before upload; LUMINANCE data that
   ends up with a `GL_LUMINANCE_ALPHA` internal format (2-channel images)
   is expanded to LA in a temp buffer. The uploaded triple is always
   spec-legal.
3. `ref/gl/gl2_shim/gl2_shim.c` `GL2_TexImage2D`: the shim no longer
   blindly rewrites every legacy internal format to GL_RGBA (that *made*
   the pair invalid for RGB data). It rewrites only genuinely invalid
   pairs, and `GL_RGB` data with a `GL_RGB` internal format now passes
   through untouched.

**Result:** all texture classes from the device log (RGBA fonts, BGRA
BMP-sourced, BGR sprites/WAD, luminance) upload without a single GL
error; UI, world textures, sprites and model skins are expected to render
correctly.
