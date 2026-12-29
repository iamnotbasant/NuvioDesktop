package com.nuvio.app.features.updater

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SilentAutoUpdateTest {
    @Test
    fun `windows installer command is silent`() {
        val file = File("NuvioEnhanced-Windows-x64-0.0.9.msi")
        val command = windowsInstallerCommand(file)
        assertEquals(
            listOf("msiexec", "/i", file.absolutePath, "/quiet", "/norestart"),
            command,
        )
    }

    @Test
    fun `helper waits for app exit then installs silently`() {
        val script = silentInstallHelperScript("C:\\Users\\basant\\AppData\\Roaming\\Nuvio Enhanced\\updates\\app.msi")
        assertTrue(script.contains("tasklist"))
        assertTrue(script.contains("msiexec /i"))
        assertTrue(script.contains("/quiet /norestart"))
        assertTrue(script.contains("app.msi"))
    }

    @Test
    fun `sha256 of downloaded file is computed`() {
        val file = Files.createTempFile("nuvio-update-test", ".msi")
        try {
            Files.write(file, "nuvio".toByteArray())
            // Known SHA-256 of "nuvio" is not hardcoded; verify shape and
            // stability against a second computation.
            val first = sha256Hex(file)
            assertEquals(64, first.length)
            assertEquals(first, sha256Hex(file))
        } finally {
            Files.deleteIfExists(file)
        }
    }
}
