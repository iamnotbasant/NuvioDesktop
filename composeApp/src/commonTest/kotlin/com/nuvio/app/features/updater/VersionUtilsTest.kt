package com.nuvio.app.features.updater

import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

class VersionUtilsTest {
    @Test
    fun `fresh start 0_0_1 is newer than pre-reset 0_0_4`() {
        assertTrue(VersionUtils.isRemoteNewer("v0.0.1", "0.0.4"))
        assertTrue(VersionUtils.isRemoteNewerLegacy("v0.0.1", "0.0.4"))
        assertFalse(VersionUtils.isRemoteNewer("v0.0.4", "0.0.1"))
        assertTrue(VersionUtils.isRemoteNewer("v0.0.2", "0.0.1"))
    }

    @Test
    fun `stable release is newer than its prerelease`() {
        assertTrue(VersionUtils.isRemoteNewer("1.1.0", "1.1.0-rc.2"))
    }

    @Test
    fun `beta identifiers use numeric ordering`() {
        assertTrue(VersionUtils.isRemoteNewer("1.1.0-beta.10", "1.1.0-beta.9"))
    }

    @Test
    fun `prerelease for a later minor is newer than current stable`() {
        assertTrue(VersionUtils.isRemoteNewer("1.1.0-beta.1", "1.0.3"))
    }

    @Test
    fun `stable channel patch is not newer than later minor beta`() {
        assertFalse(VersionUtils.isRemoteNewer("1.0.4", "1.1.0-beta.2"))
    }

    @Test
    fun `version prefix and build metadata do not affect precedence`() {
        assertFalse(VersionUtils.isRemoteNewer("v1.0.0+18", "1.0.0+17"))
    }

    @Test
    fun `invalid remote version is not offered`() {
        assertFalse(VersionUtils.isRemoteNewer("latest", "1.0.0"))
    }

    @Test
    fun `legacy comparison accepts changed release labels`() {
        assertTrue(VersionUtils.isRemoteNewerLegacy("desktop-preview", "desktop-alpha"))
        assertFalse(VersionUtils.isRemoteNewerLegacy("desktop-preview", "desktop-preview"))
        assertFalse(VersionUtils.isRemoteNewerLegacy("", "desktop-preview"))
    }

    @Test
    fun `change count version is newer than old beta scheme`() {
        assertTrue(VersionUtils.isRemoteNewer("v0.0.4", "0.1.56-beta"))
        assertTrue(VersionUtils.isRemoteNewerLegacy("v0.0.4", "0.1.56-beta"))
        assertFalse(VersionUtils.isRemoteNewer("v0.1.56-beta", "0.0.4"))
        assertTrue(VersionUtils.isRemoteNewer("v0.0.5", "0.0.4"))
        assertTrue(VersionUtils.isRemoteNewer("v0.1.6", "0.0.9"))
    }

    @Test
    fun `current beta naming is recognized as prerelease`() {
        assertTrue(VersionUtils.isPrerelease("0.8.12-beta"))
    }
}
