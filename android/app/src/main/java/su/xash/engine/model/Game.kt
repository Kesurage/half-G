package su.xash.engine.model

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Log
import androidx.core.net.toUri
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import su.xash.engine.R
import su.xash.engine.XashActivity
import su.xash.engine.util.showDownloadProgressDialog
import java.io.File
import java.io.FileInputStream
import java.io.IOException

class Game(val ctx: Context, val basedir: File, val gameInfoFile: File, previous: Game? = null) {
	private var iconName = "game.ico"
	var title = "Unknown Game"
	var icon: Bitmap? = null
	var cover: Bitmap? = null
	val iconSignature: String?
	val coverSignature: String?

	// half-G: mods whose game code never shipped outside Win32 DLLs get the
	// Half-Life library from this APK via -dll @hl, exactly like upstream
	// does for the mobile_hacks list. The engine also has a matching
	// load-time fallback (SV_InitGame) as a safety net. Gunman Chronicles
	// (rewolf) now ships its own compat build (see compatLibGames).
	val mobileHacksGames = arrayOf("aom", "bdlands", "biglolly", "bshift", "caseclosed",
		"hl_urbicide", "induction", "redempt", "secret",
		"sewer_beta", "tot", "valve", "vendetta")

	// half-G: mods for which this APK carries a compat game library built
	// from open SDK sources. The launcher passes -dll @<gamedir> so the
	// engine resolves the bundled library directly, skipping the
	// missing-library warning entirely:
	//  - prava: Kesurage/hlsdk-prava (SOHL 1.2 based), The Last Goodbye
	//  - rewolf: Kesurage/half-G-gunman-sdk (Hammermaps gunman-sdk fork +
	//    rewolf entity compat), Gunman Chronicles
	val compatLibGames = arrayOf("prava", "rewolf")

	// a1ba: follow the behavior of Xash3D's game_launch.
	// for hl mods we put `valve` as game directory
	// for any other game that's not hl this string must be replaced with your
	// main game directory
	// mods always use -game command line parameter
	var defaultGameDir = "valve"

	private val pref = ctx.getSharedPreferences(basedir.name, Context.MODE_PRIVATE)

	init {
		parseGameInfo(gameInfoFile)

		val iconFile = File(basedir, iconName)
		val iconSig = if (iconFile.isFile) {
			"${iconFile.absolutePath}:${iconFile.length()}:${iconFile.lastModified()}"
		} else {
			null
		}
		iconSignature = iconSig
		if (iconSig != null) {
			icon = if (previous != null && previous.iconSignature == iconSig) {
				previous.icon
			} else {
				BitmapFactory.decodeFile(iconFile.path)
			}
		}

		val coverSig = try {
			BackgroundBitmap.getBackgroundSignature(basedir)
		} catch (e: Exception) {
			Log.w(TAG, "Failed to fingerprint the background of $basedir", e)
			null
		}
		coverSignature = coverSig
		cover = if (coverSig != null && previous != null && previous.coverSignature == coverSig) {
			previous.cover
		} else {
			try {
				BackgroundBitmap.createBackground(basedir)
			} catch (e: Exception) {
				// Most mods have no background tiles at all, this is not an error.
				Log.d(TAG, "No background for $basedir: ${e.message}")
				null
			}
		}
	}

	fun startEngine(ctx: Context) {
		val packageNames = getPackageNamesForGameDir(basedir.name)
		var externalGame = false
		var commandLineArgs = ""

		if (basedir.name != defaultGameDir)
			commandLineArgs += "-game ${basedir.name} "

		if (compatLibGames.any { it.equals(basedir.name, ignoreCase = true) }) {
			// bundled SOHL compat library implements the mod's entities
			// (prop_static, trigger_videoplayer, env_elight, player_freeze)
			commandLineArgs += "-dll @${basedir.name.lowercase()} "
			installBundledCompatLibs(ctx)
		}

		if (packageNames != null) {
			if (packageNames.contains("su.xash.engine")) {
				commandLineArgs += "-dll @hl "
			} else if (packageNames.contains("su.xash.cs16client")) {
				if (pref.getBoolean("enable_yapb_bots", true)) {
					commandLineArgs += "-dll @yapb "
				}
				externalGame = true
			}
		}

		commandLineArgs += pref.getString("arguments", "-console -log") ?: ""

		if (externalGame && packageNames != null) {
			var packageName: String? = null
			var gameLibDir: String? = null

			for (pn in packageNames) {
				gameLibDir = try {
					getGameLibDir(ctx, pn)
				} catch (e: PackageManager.NameNotFoundException) {
					null
				} catch (e: Exception) {
					e.printStackTrace()
					null
				}

				if (gameLibDir != null) {
					packageName = pn
					break
				}
			}

			if (gameLibDir == null) {
				MaterialAlertDialogBuilder(ctx).apply {
					setTitle(R.string.game_apk_required)
					setMessage(R.string.game_apk_message)
					setPositiveButton(R.string.game_apk_install) { _, _ ->
						val intent = Intent(Intent.ACTION_VIEW,
							getDownloadPageForGameDir(basedir.name).toUri())
						ctx.startActivity(intent)
					}
					show()
				}
				return
			}

			launchEngine(ctx, commandLineArgs, packageName = packageName, gameLibDir = gameLibDir)
			return
		}

		if (packageNames == null) {
			// Unknown game — try to use downloaded libraries from hlsdk-mega-build
			val downloader = GameLibDownloader(ctx)
			val args = commandLineArgs

			if (downloader.isDownloaded(basedir.name)) {
				downloader.logExistingLibs(basedir.name)
				launchEngine(ctx, args)
				return
			}

			val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
			scope.launch {
				when (val r = downloader.lookupBuild(basedir.name)) {
					is GameLibDownloader.Lookup.Available -> showDownloadDialog(ctx, downloader, args)
					is GameLibDownloader.Lookup.NotInManifest -> launchEngine(ctx, args)
					is GameLibDownloader.Lookup.Error -> showManifestErrorDialog(ctx, args, r.cause)
				}
			}
			return
		}

		launchEngine(ctx, commandLineArgs)
	}

	private fun showDownloadDialog(ctx: Context, downloader: GameLibDownloader, commandLineArgs: String) {
		showDownloadProgressDialog(
			ctx = ctx,
			titleRes = R.string.downloading_game_libs,
			cancelable = true,
			scope = CoroutineScope(Dispatchers.Main + SupervisorJob()),
			download = { onProgress -> downloader.download(basedir.name, onProgress) },
			onSuccess = { launchEngine(ctx, commandLineArgs) },
		)
	}

	private fun showManifestErrorDialog(ctx: Context, commandLineArgs: String, cause: Throwable) {
		MaterialAlertDialogBuilder(ctx)
			.setTitle(R.string.manifest_error_title)
			.setMessage(ctx.getString(R.string.manifest_error_message, cause.message ?: cause.javaClass.simpleName))
			.setPositiveButton(R.string.launch_anyway) { _, _ -> launchEngine(ctx, commandLineArgs) }
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun launchEngine(
		ctx: Context,
		commandLineArgs: String,
		packageName: String? = null,
		gameLibDir: String? = null
	) {
		ctx.startActivity(Intent(ctx, XashActivity::class.java).apply {
			flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK

			putExtra("gamedir", defaultGameDir)
			putExtra("argv", commandLineArgs)
			putExtra("usevolume", pref.getBoolean("use_volume_buttons", false))
			putExtra("basedir", basedir.parent)

			if (gameLibDir != null) putExtra("gamelibdir", gameLibDir)
			if (packageName != null) putExtra("package", packageName)
		})
	}

	private fun parseGameInfo(file: File) {
		FileInputStream(file).use { inputStream ->
			inputStream.bufferedReader().use { reader ->
				reader.forEachLine {
					val tokens = it.split("\\s+".toRegex(), limit = 2)
					if (tokens.size >= 2) {
						val k = tokens[0]
						val v = tokens[1].trim().removeSurrounding("\"")

						if (k == "title" || k == "game") title = v
						if (k == "icon") iconName = v
					}
				}
			}
		}
	}

	private fun getPackageNamesForGameDir(gamedir: String): Array<String>? {
		if (gamedir.equals("cstrike", ignoreCase = true)
			|| gamedir.equals("czero", ignoreCase = true))
			return arrayOf("su.xash.cs16client.test", "su.xash.cs16client")

		if (gamedir.equals("tfc", ignoreCase = true))
			return arrayOf("su.xash.tf15client.test", "su.xash.tf15client")

		// mobile_hacks hlsdk-portable branch allows us to have few more mods out of the box
		if (mobileHacksGames.any { it.equals(gamedir, ignoreCase = true) })
			return arrayOf("su.xash.engine")

		return null
	}

	private fun getDownloadPageForGameDir(gamedir: String): String {
		if (gamedir.equals("cstrike", ignoreCase = true)
			|| gamedir.equals("czero", ignoreCase = true))
			return "https://github.com/Velaron/cs16-client/releases/download/continuous/CS16Client-Android.apk"

		if (gamedir.equals("tfc", ignoreCase = true))
			return "https://github.com/Velaron/tf15-client/releases/download/continuous/TF15Client-Android.apk"

		// just so we don't return null
		return "https://github.com/Kesurage/half-G/releases/download/continuous/half-G-android.apk"
	}

	private fun getGameLibDir(ctx: Context, packageName: String): String? {
		val packageInfo: PackageInfo = ctx.packageManager.getPackageInfo(packageName, 0)
		return packageInfo.applicationInfo?.nativeLibraryDir
	}

	// half-G: the APK bundles compat game libraries (jniLibs/lib<mod>_android_<arch>.so,
	// built by the CI from Kesurage/hlsdk-prava). The engine resolves them through the
	// VFS rodir (files/gamelibs/<gamedir>/dlls/), not through jniLibs, so stage them
	// there once per install. Idempotent: existing files with a matching size are
	// kept, so this is a no-op on every launch after the first.
	private fun installBundledCompatLibs(ctx: Context) {
		try {
			val gamedir = basedir.name
			val libPrefix = "lib${gamedir.lowercase()}_android_"
			val nativeDirStr = ctx.applicationInfo.nativeLibraryDir
				?: throw IllegalStateException("nativeLibraryDir is null")
			val nativeDir = File(nativeDirStr)
			val outDir = File(File(ctx.filesDir, "gamelibs"), "$gamedir/dlls")
			outDir.mkdirs()

			for (abi in Build.SUPPORTED_ABIS) {
				val arch = when (abi) {
					"arm64-v8a" -> "arm64"
					"armeabi-v7a" -> "armv7l"
					"x86_64" -> "amd64"
					"x86" -> "i386"
					else -> continue
				}
				val src = File(nativeDir, "$libPrefix$arch.so")
				if (!src.isFile) continue

				val dst = File(outDir, src.name)
				if (dst.isFile && dst.length() == src.length()) continue

				src.inputStream().use { input ->
					dst.outputStream().use { output -> input.copyTo(output) }
				}
				// dlopen needs the execute bit to mmap with PROT_EXEC; the
				// copy above does not preserve it from nativeLibraryDir
				dst.setExecutable(true, false)
				Log.i(TAG, "staged bundled compat library ${src.name} for $gamedir")
			}
		} catch (e: Exception) {
			// staging is best-effort: the engine's SV_InitGame fallback still
			// runs the mod with Half-Life rules if this fails
			Log.e(TAG, "failed to stage bundled compat libraries: ${e.message}")
		}
	}

	companion object {
		private const val TAG = "Game"

		suspend fun getGames(ctx: Context, root: File, previous: List<Game> = emptyList()): List<Game> {
			val known = previous.associateBy { it.basedir }
			val games = mutableListOf<Game>()

			val entries = root.listFiles() ?: throw IOException("Cannot list $root")

			for (dir in entries) {
				currentCoroutineContext().ensureActive()

				try {
					if (!dir.isDirectory) continue
					val gameInfoFile = checkIfGamedir(dir) ?: continue

					games.add(Game(ctx, dir, gameInfoFile, known[dir]))
				} catch (e: Exception) {
					Log.w(TAG, "Skipping game directory $dir", e)
				}
			}

			return games
		}

		fun checkIfGamedir(gamedir: File): File? {
			gamedir.listFiles()?.forEach {
				if (it.isFile) {
					if (it.name.equals("liblist.gam", ignoreCase = true))
						return it

					if (it.name.equals("gameinfo.txt", ignoreCase = true))
						return it
				}
			}

			return null
		}
	}
}
