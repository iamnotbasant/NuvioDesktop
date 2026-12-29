package com.nuvio.app.features.updater

import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.core.storage.DesktopStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.updates_download_failed
import nuvio.composeapp.generated.resources.updates_download_failed_http
import nuvio.composeapp.generated.resources.updates_downloaded_file_missing
import nuvio.composeapp.generated.resources.updates_empty_download_body
import org.jetbrains.compose.resources.getString
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.OpenOption
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.time.Duration
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

private const val desktopUpdaterPreferencesName = "nuvio_updater"
private const val ignoredTagKey = "ignored_release_tag"
private const val updateChannelKey = "update_channel"
private const val autoUpdateKey = "auto_update_enabled"
private const val pendingTagKey = "pending_silent_tag"
private const val pendingPathKey = "pending_silent_path"
private const val pendingNotesKey = "pending_silent_notes"

private val desktopUpdaterHttpClient: HttpClient = HttpClient.newBuilder()
    .connectTimeout(Duration.ofSeconds(60))
    .followRedirects(HttpClient.Redirect.NORMAL)
    .build()

actual object AppUpdaterPlatform {
    private val currentOs: DesktopUpdaterOs = DesktopUpdaterOs.current()
    private val store = DesktopStorage.store(desktopUpdaterPreferencesName)
    actual val isDebugBuild: Boolean = false
    actual val hasSingleUpdateChannel: Boolean = true

    // Linux ships four package formats and the running app is the only place
    // that can tell which one it was installed from, so the format is resolved
    // once and then drives both the asset choice and the install command.
    private val linuxInstallMethod: LinuxInstallMethod by lazy {
        if (currentOs == DesktopUpdaterOs.LINUX) detectLinuxInstallMethod() else LinuxInstallMethod.UNKNOWN
    }

    // A Flatpak cannot install anything for itself: the sandbox has no write
    // access to /app and the manifest grants no talk-name for the host Flatpak
    // service, so the update belongs to the user's store, not to this dialog.
    // Nuvio Enhanced checks its own fork's releases, never the official
    // ones, so an update can never replace it with the original Nuvio and
    // lose the Buffer & Parallel features. Windows only: that is the only
    // platform this fork publishes builds for.
    actual val isSupported: Boolean
        get() = currentOs == DesktopUpdaterOs.WINDOWS

    actual val releaseSource: AppUpdateReleaseSource = AppUpdateReleaseSource(
        owner = "iamnotbasant",
        repo = "NuvioDesktop",
        channelBranch = null,
        includePrereleases = true,
        userAgent = "NuvioEnhanced",
    )

    actual val assetSelector: AppUpdateAssetSelector
        get() = currentOs.assetSelector(linuxInstallMethod)

    actual val currentVersionName: String = AppVersionConfig.DESKTOP_VERSION_NAME

    actual fun getSupportedAbis(): List<String> = emptyList()

    actual fun getIgnoredTag(): String? = store.getString(ignoredTagKey)

    actual fun setIgnoredTag(tag: String?) {
        store.putString(ignoredTagKey, tag)
    }

    actual fun getUpdateChannel(): String? = store.getString(updateChannelKey)

    actual fun setUpdateChannel(channel: String) {
        store.putString(updateChannelKey, channel)
    }

    actual val supportsSilentAutoUpdate: Boolean
        get() = currentOs == DesktopUpdaterOs.WINDOWS

    actual fun getAutoUpdateEnabled(): Boolean? = store.getBoolean(autoUpdateKey)

    actual fun setAutoUpdateEnabled(enabled: Boolean) {
        store.putBoolean(autoUpdateKey, enabled)
    }

    actual fun pendingSilentUpdate(): PendingSilentUpdate? {
        val tag = store.getString(pendingTagKey)?.takeIf(String::isNotBlank) ?: return null
        val path = store.getString(pendingPathKey)?.takeIf(String::isNotBlank) ?: return null
        return PendingSilentUpdate(tag = tag, notes = store.getString(pendingNotesKey).orEmpty(), path = path)
    }

    actual fun clearPendingSilentUpdate(deleteFile: Boolean) {
        val path = store.getString(pendingPathKey)
        store.putString(pendingTagKey, null)
        store.putString(pendingPathKey, null)
        store.putString(pendingNotesKey, null)
        if (deleteFile && path != null) deleteDownloadedUpdate(path)
    }

    /**
     * Arms install-on-close: a JVM shutdown hook launches a tiny detached
     * helper that waits for this process to fully exit (so no file is
     * locked) and then runs the MSI silently. If the app is killed and the
     * hook never runs, the pending record survives and the next launch
     * re-arms it; the old version keeps working either way.
     */
    actual fun stageSilentUpdate(path: String, tag: String, notes: String): Result<Unit> = runCatching {
        val updateFile = File(path)
        check(currentOs == DesktopUpdaterOs.WINDOWS) { "Silent auto-update is Windows-only." }
        check(updateFile.isFile && updateFile.length() > 0L) {
            runBlocking { getString(Res.string.updates_downloaded_file_missing) }
        }
        store.putString(pendingTagKey, tag)
        store.putString(pendingPathKey, updateFile.absolutePath)
        store.putString(pendingNotesKey, notes.take(4000))
        registerSilentInstallHook(updateFile)
    }

    @Volatile
    private var silentHookRegisteredFor: String? = null

    private fun registerSilentInstallHook(updateFile: File) {
        if (silentHookRegisteredFor == updateFile.absolutePath) return
        silentHookRegisteredFor = updateFile.absolutePath
        val pid = ProcessHandle.current().pid()
        Runtime.getRuntime().addShutdownHook(
            Thread({
                runCatching {
                    val helper = writeSilentInstallHelper(updateFile)
                    ProcessBuilder(
                        "cmd", "/c", "start", "/min", "",
                        helper.absolutePath, pid.toString(),
                    ).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .start()
                }
            }, "nuvio-silent-update"),
        )
    }

    private fun writeSilentInstallHelper(updateFile: File): File {
        val directory = updateDirectory(DesktopStorage.rootDir)
        val helper = directory.resolve("install-silent-update.cmd").toFile()
        helper.writeText(silentInstallHelperScript(updateFile.absolutePath))
        return helper
    }

    actual fun deleteDownloadedUpdate(path: String) {
        runCatching {
            val file = File(path).toPath()
            if (file.parent == updateDirectory(DesktopStorage.rootDir) && Files.isRegularFile(file, NOFOLLOW_LINKS)) {
                Files.deleteIfExists(file)
            }
        }
    }

    actual suspend fun downloadUpdateAsset(
        assetUrl: String,
        assetName: String,
        expectedSizeBytes: Long?,
        expectedSha256: String?,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = assetName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            require(safeName.isNotEmpty() && safeName != "." && safeName != "..")

            val directory = updateDirectory(DesktopStorage.rootDir)
            val destination = directory.resolve(safeName)
            // Deterministic .part name so a download cut by slow/no net can
            // resume next launch instead of starting from zero. A partial
            // file is never installed: size + SHA-256 must match first.
            val partFile = directory.resolve("$safeName.part")
            val resumeFrom = if (Files.isRegularFile(partFile, NOFOLLOW_LINKS)) {
                Files.size(partFile).takeIf { size ->
                    size > 0L && (expectedSizeBytes == null || size < expectedSizeBytes)
                } ?: 0L
            } else {
                0L
            }

            val requestBuilder = HttpRequest.newBuilder().uri(URI(assetUrl)).GET()
            if (resumeFrom > 0L) {
                requestBuilder.header("Range", "bytes=$resumeFrom-")
            }
            val response = desktopUpdaterHttpClient.send(
                requestBuilder.build(),
                HttpResponse.BodyHandlers.ofInputStream(),
            )
            if (response.statusCode() !in 200..299) {
                error(runBlocking { getString(Res.string.updates_download_failed_http, response.statusCode()) })
            }
            val appending = resumeFrom > 0L && response.statusCode() == 206
            val totalBytes = expectedSizeBytes ?: response.headers()
                .firstValue("Content-Length").orElse(null)?.toLongOrNull()
                ?.takeIf { it > 0L }?.plus(if (appending) resumeFrom else 0L)
            var downloadedBytes = if (appending) resumeFrom else 0L
            response.body()?.use { input ->
                val options = if (appending) {
                    arrayOf<OpenOption>(CREATE, APPEND, NOFOLLOW_LINKS)
                } else {
                    arrayOf<OpenOption>(CREATE, WRITE, TRUNCATE_EXISTING, NOFOLLOW_LINKS)
                }
                Files.newOutputStream(partFile, *options).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloadedBytes += read.toLong()
                        onProgress(downloadedBytes, totalBytes)
                    }
                }
            } ?: error(runBlocking { getString(Res.string.updates_empty_download_body) })

            if (totalBytes != null && downloadedBytes != totalBytes) {
                error(runBlocking { getString(Res.string.updates_download_failed) })
            }
            if (!expectedSha256.isNullOrBlank()) {
                val actual = sha256Hex(partFile)
                if (!actual.equals(expectedSha256, ignoreCase = true)) {
                    Files.deleteIfExists(partFile)
                    error("Downloaded update failed SHA-256 verification; file discarded.")
                }
            }
            clearOldUpdates(directory, assetSelector.fileExtensions, partFile)
            Files.deleteIfExists(destination)
            Files.move(partFile, destination).toAbsolutePath().toString()
        }
    }

    actual fun canInstallDownloadedUpdate(): Boolean = true

    actual fun openInstallPermissionSettings() = Unit

    actual fun installDownloadedUpdate(path: String): Result<Unit> = runCatching {
        val updateFile = File(path)
        check(updateFile.exists()) { runBlocking { getString(Res.string.updates_downloaded_file_missing) } }

        launchInstaller(updateFile)
        scheduleAppExit()
    }

    private fun launchInstaller(updateFile: File) {
        val command = when (currentOs) {
            DesktopUpdaterOs.WINDOWS -> windowsInstallerCommand(updateFile)
            DesktopUpdaterOs.MACOS -> listOf("open", updateFile.absolutePath)
            DesktopUpdaterOs.LINUX -> linuxInstallerCommand(
                method = linuxInstallMethod,
                updateFile = updateFile,
                appImagePath = System.getenv(appImageEnvName),
                currentPid = ProcessHandle.current().pid(),
            )
            DesktopUpdaterOs.UNKNOWN -> error("Desktop updates are not supported on this operating system.")
        }
        ProcessBuilder(command).start()
    }

    private fun scheduleAppExit() {
        thread(name = "nuvio-updater-exit", isDaemon = true) {
            Thread.sleep(500)
            exitProcess(0)
        }
    }
}

private enum class DesktopUpdaterOs {
    WINDOWS,
    MACOS,
    LINUX,
    UNKNOWN;

    fun assetSelector(linuxInstallMethod: LinuxInstallMethod): AppUpdateAssetSelector {
        val archFragments = desktopArchitectureFragments()
        return when (this) {
            WINDOWS -> AppUpdateAssetSelector(
                fileExtensions = listOf(".msi", ".exe"),
                preferredNameFragments = archFragments + listOf("windows", "win"),
                fallbackNameFragments = listOf("universal", "all"),
            )
            MACOS -> AppUpdateAssetSelector(
                fileExtensions = listOf(".dmg", ".pkg"),
                preferredNameFragments = archFragments + listOf("macos", "mac", "darwin"),
                fallbackNameFragments = listOf("universal", "all"),
            )
            LINUX -> AppUpdateAssetSelector(
                fileExtensions = linuxUpdateFileExtensions(linuxInstallMethod),
                preferredNameFragments = archFragments + listOf("linux"),
                fallbackNameFragments = listOf("universal", "all"),
            )
            UNKNOWN -> AppUpdateAssetSelector(fileExtensions = emptyList())
        }
    }

    companion object {
        fun current(): DesktopUpdaterOs {
            val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
            return when {
                osName.contains("win") -> WINDOWS
                osName.contains("mac") -> MACOS
                osName.contains("linux") -> LINUX
                else -> UNKNOWN
            }
        }
    }
}

private fun desktopArchitectureFragments(): List<String> {
    val arch = System.getProperty("os.arch").orEmpty().lowercase(Locale.ROOT)
    return when {
        arch == "aarch64" || arch == "arm64" -> listOf("arm64", "aarch64")
        arch == "x86" || arch == "i386" || arch == "i686" -> listOf("x86", "i386", "i686")
        arch.contains("64") -> listOf("x64", "x86_64", "amd64")
        else -> emptyList()
    }
}

internal fun windowsInstallerCommand(updateFile: File): List<String> {
    if (!updateFile.extension.equals("msi", ignoreCase = true)) {
        return listOf(updateFile.absolutePath)
    }

    return listOf("msiexec", "/i", updateFile.absolutePath, "/quiet", "/norestart")
}

internal enum class LinuxInstallMethod {
    APP_IMAGE,
    FLATPAK,
    RPM,
    DEB,
    UNKNOWN,
}

internal const val appImageEnvName = "APPIMAGE"
private const val flatpakIdEnvName = "FLATPAK_ID"
private const val flatpakInfoPath = "/.flatpak-info"
private const val jpackageAppPathProperty = "jpackage.app-path"
private const val javaExecutableName = "java"
private const val packageQueryTimeoutSeconds = 3L
private const val appImageExitWaitTicks = 100

// A release carries every Linux format at once, so the extension list has to be
// the one the running install can actually consume. An unresolved install keeps
// the previous list, leaving source and tarball builds no worse off than before.
internal fun linuxUpdateFileExtensions(method: LinuxInstallMethod): List<String> = when (method) {
    LinuxInstallMethod.APP_IMAGE -> listOf(".AppImage")
    LinuxInstallMethod.RPM -> listOf(".rpm")
    LinuxInstallMethod.DEB -> listOf(".deb")
    LinuxInstallMethod.FLATPAK -> emptyList()
    LinuxInstallMethod.UNKNOWN -> listOf(".deb", ".AppImage")
}

internal fun resolveLinuxInstallMethod(
    appImagePath: String?,
    appImageExists: Boolean,
    flatpakId: String?,
    flatpakInfoExists: Boolean,
    launcherPath: String?,
    isOwnedByRpm: (String) -> Boolean,
    isOwnedByDpkg: (String) -> Boolean,
): LinuxInstallMethod {
    if (!appImagePath.isNullOrBlank() && appImageExists) return LinuxInstallMethod.APP_IMAGE
    if (!flatpakId.isNullOrBlank() || flatpakInfoExists) return LinuxInstallMethod.FLATPAK

    val path = launcherPath?.takeIf { it.isNotBlank() } ?: return LinuxInstallMethod.UNKNOWN
    if (isOwnedByRpm(path)) return LinuxInstallMethod.RPM
    if (isOwnedByDpkg(path)) return LinuxInstallMethod.DEB
    return LinuxInstallMethod.UNKNOWN
}

private fun detectLinuxInstallMethod(): LinuxInstallMethod {
    val appImagePath = System.getenv(appImageEnvName)
    return resolveLinuxInstallMethod(
        appImagePath = appImagePath,
        appImageExists = !appImagePath.isNullOrBlank() && File(appImagePath).exists(),
        flatpakId = System.getenv(flatpakIdEnvName),
        flatpakInfoExists = File(flatpakInfoPath).exists(),
        launcherPath = linuxLauncherPath(),
        isOwnedByRpm = { path -> packageQuerySucceeds(listOf("rpm", "-qf", path)) },
        isOwnedByDpkg = { path -> packageQuerySucceeds(listOf("dpkg", "-S", path)) },
    )
}

private fun linuxLauncherPath(): String? = linuxLauncherPathFrom(
    jpackageAppPath = System.getProperty(jpackageAppPathProperty),
    processCommand = ProcessHandle.current().info().command().orElse(null),
)

// jpackage records the launcher it started, which is the only path that belongs
// to this app's package. Without it the process command is the JVM itself, and
// the JVM belongs to the distribution's own java package -- asking rpm or dpkg
// who owns that would report a packaged install that is not Nuvio, so a source
// or tarball run is left unresolved instead.
internal fun linuxLauncherPathFrom(
    jpackageAppPath: String?,
    processCommand: String?,
): String? {
    jpackageAppPath?.takeIf { it.isNotBlank() }?.let { return it }

    return processCommand?.takeIf { it.isNotBlank() && File(it).name != javaExecutableName }
}

private fun packageQuerySucceeds(command: List<String>): Boolean = runCatching {
    val process = ProcessBuilder(command)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    if (!process.waitFor(packageQueryTimeoutSeconds, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        return@runCatching false
    }
    process.exitValue() == 0
}.getOrDefault(false)

internal fun linuxInstallerCommand(
    method: LinuxInstallMethod,
    updateFile: File,
    appImagePath: String?,
    currentPid: Long,
): List<String> {
    if (method == LinuxInstallMethod.APP_IMAGE && !appImagePath.isNullOrBlank()) {
        return listOf("sh", "-c", appImageReplaceScript(updateFile.absolutePath, appImagePath, currentPid))
    }

    return listOf("xdg-open", updateFile.absolutePath)
}

// An AppImage has no installer: updating one means replacing the file that is
// running. The copy waits for this process to exit first, both because the
// running image is still mounted from that file and because a half-written one
// would leave nothing to start. When the image sits somewhere this user cannot
// write, the download is handed to the desktop rather than failing in silence.
internal fun appImageReplaceScript(
    downloadedPath: String,
    appImagePath: String,
    currentPid: Long,
): String {
    val downloaded = singleQuote(downloadedPath)
    val target = singleQuote(appImagePath)
    return buildString {
        append("i=0; ")
        append("while [ \$i -lt $appImageExitWaitTicks ] && kill -0 $currentPid 2>/dev/null; do ")
        append("sleep 0.1; i=\$((i+1)); ")
        append("done; ")
        append("if cp -f -- $downloaded $target; then ")
        append("chmod +x -- $target; rm -f -- $downloaded; exec $target; ")
        append("else xdg-open $downloaded; fi")
    }
}

private fun singleQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

internal fun sha256Hex(file: java.nio.file.Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(file, NOFOLLOW_LINKS).use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/**
 * Detached helper run after the app closes: waits for the app PID to exit,
 * installs the MSI silently, and removes the installer on success. On
 * failure it leaves the MSI and pending record alone so the next launch
 * can retry; the old version keeps working.
 */
internal fun silentInstallHelperScript(msiPath: String): String {
    val quoted = "\"" + msiPath.replace("\"", "") + "\""
    return listOf(
        "@echo off",
        ":waitloop",
        "tasklist /FI \"PID eq %~1\" /NH 2>nul | findstr /R /C:\" %~1 \" >nul",
        "if not errorlevel 1 (",
        "  timeout /t 1 /nobreak >nul",
        "  goto waitloop",
        ")",
        "msiexec /i $quoted /quiet /norestart",
        "if not errorlevel 1 del /q $quoted",
        "del /q \"%~f0\"",
    ).joinToString("\r\n") + "\r\n"
}
