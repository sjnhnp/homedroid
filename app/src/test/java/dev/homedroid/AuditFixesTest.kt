package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** Regression tests for security and reliability audit fixes, isolated for clean upstream merges. */
class AuditFixesTest {
    @Rule @JvmField val tmp = TemporaryFolder()
    @Test fun domainsRejectBacktickAndBraceHeaderInjection() {
        val base = JSONObject()
            .put("host", "a.example.com")
            .put("target", JSONObject().put("type", "port").put("port", 3000))
        fun fail(name: String, value: String) {
            val form = JSONObject(base.toString()).put("headers", JSONObject().put(name, value))
            assertTrue("$name=$value must be rejected", DomainsCore.domain(form, "id1", "tok", null).isFailure)
        }
        fail("`", "foo` x } file_server { root / } handle { #")
        fail("X-Test`", "ok")
        fail("X-Test", "foo`bar")
        fail("X-Test", "{\$CADDY_ADMIN}")
        fail("X-Test", "a}b")
        val ok = JSONObject(base.toString()).put("headers", JSONObject().put("X-Frame-Options", "DENY").put("-Server", ""))
        assertTrue(DomainsCore.domain(ok, "id1", "tok", null).isSuccess)
    }

    @Test fun clusterBlocksPeerOnlyEndpointsOnForwardedRequests() {
        assertTrue(Cluster.isPeerOnlyApi(listOf("deploys", "app1", "config")))
        assertTrue(Cluster.isPeerOnlyApi(listOf("deploys", "app1", "replica")))
        assertTrue(Cluster.isPeerOnlyApi(listOf("modules", "jellyfin", "export")))
        assertTrue(Cluster.isPeerOnlyApi(listOf("files", "home", "pack")))
        assertFalse(Cluster.isPeerOnlyApi(listOf("deploys", "app1", "logs")))
        assertFalse(Cluster.isPeerOnlyApi(listOf("modules")))
        assertFalse(Cluster.isPeerOnlyApi(listOf("overview")))
    }

    @Test fun ociValidatesDigestFormatAndSha256() {
        val valid = Oci.sha256Digest("hello".toByteArray())
        assertEquals(valid, Oci.requireDigest(valid))
        assertThrows(IOException::class.java) { Oci.requireDigest("sha256:not-hex") }
        assertThrows(IOException::class.java) { Oci.requireDigest("sha256:../../etc/passwd") }
    }

    @Test fun updaterComparesPreReleaseVersions() {
        assertTrue(Updater.newer("1.2.0-beta.2", "1.2.0-beta.1"))
        assertTrue(Updater.newer("1.2.0-beta.10", "1.2.0-beta.2"))
        assertFalse(Updater.newer("1.2.0-beta.1", "1.2.0-beta.2"))
        assertTrue(Updater.newer("1.2.0", "1.2.0-beta.9"))
        assertFalse(Updater.newer("1.2.0-beta.9", "1.2.0"))
    }

    @Test fun pep440VersionComparisonHandlesEpochAndDevOrdering() {
        assertTrue(AppUpdatesCore.comparePypiVersion("1!1.0", "2.0") > 0)
        assertTrue(AppUpdatesCore.comparePypiVersion("1.0.0a1.dev1", "1.0.0a1") < 0)
        assertTrue(AppUpdatesCore.comparePypiVersion("1.0.0.post1.dev0", "1.0.0.post1") < 0)
        assertTrue(AppUpdatesCore.comparePypiVersion("1.0.0.post1.dev0", "1.0.0") > 0)
        assertTrue(AppUpdatesCore.isPreRelease("1.0.0.dev0"))
        assertTrue(AppUpdatesCore.isPreRelease("1.0.0a1.dev1"))
        assertFalse(AppUpdatesCore.isPreRelease("1.0.0.post1"))
    }

    @Test fun alpineTrustDistinguishesApkMirrorFromExternalWget() {
        assertTrue(AlpineTrustCore.isApkMirrorTlsError("WARNING: fetching https://dl-cdn.alpinelinux.org/alpine/v3.24/main/armv7/APKINDEX.tar.gz: TLS: server certificate not trusted"))
        assertFalse(AlpineTrustCore.isApkMirrorTlsError("wget: https://example.com/file.tar.gz: certificate verify failed"))
    }

    @Test fun firewallParseIpRejectsMalformedBracketsAndZones() {
        assertNull(FirewallCore.parseIp("[::1]junk"))
        assertNull(FirewallCore.parseIp("::1]"))
        assertNull(FirewallCore.parseIp("1.2.3.4%eth0"))
        assertNull(FirewallCore.parseIp("fe80::1%"))
        assertNotNull(FirewallCore.parseIp("[::1]"))
        assertNotNull(FirewallCore.parseIp("fe80::1%wlan0"))
    }

    @Test fun socks5UdpRejectsZeroPort() {
        val pkt = byteArrayOf(0, 0, 0, 1, 1, 1, 1, 1, 0, 0, 42)
        assertNull(RepeaterCore.Socks5.parseUdp(pkt))
        val ok = byteArrayOf(0, 0, 0, 1, 1, 1, 1, 1, 0, 53, 42)
        assertEquals(53, RepeaterCore.Socks5.parseUdp(ok)?.port)
    }

    @Test fun routineHtmlHandlesOutOfRangeHexEntitiesWithoutCrashing() {
        assertEquals("&#xFFFFFF; ok", RoutineText.html("&#xFFFFFF; ok"))
        assertEquals("A", RoutineText.html("&#x41;"))
    }

    @Test fun authSecurityExemptsPanelFromGlobalLockoutAndToleratesSmallClockSkew() {
        var now = 1_000_000L
        val auth = AuthSecurity(clock = { now })
        repeat(AuthSecurity.ACCOUNT_LIMIT) { auth.password("10.0.0.$it") { false } }
        assertTrue(auth.password("10.0.0.99") { true }.retrySeconds > 0)
        assertTrue("panel must not be locked out by remote floods", auth.password("panel") { true }.accepted)

        val tok = auth.newSession()
        now -= 60_000L // 1 minute backward NTP step
        assertTrue(auth.session(tok))
    }

    @Test fun directShareEnforcesPerClientLobbyLimits() {
        val core = DirectShareCore()
        repeat(DirectShareCore.MAX_VISITORS_PER_CLIENT) {
            core.handle("enter", JSONObject().put("kind", "browser"), "lan", "192.168.1.50")
        }
        val ex = assertThrows(DirectShareCore.Problem::class.java) {
            core.handle("enter", JSONObject().put("kind", "browser"), "lan", "192.168.1.50")
        }
        assertEquals(429, ex.status)
        // A different LAN client can still enter.
        assertNotNull(core.handle("enter", JSONObject().put("kind", "phone"), "lan", "192.168.1.51"))
    }

    @Test fun mcpValidateRejectsTrailingNewline() {
        val schema = JSONObject().put("properties", JSONObject().put("id", JSONObject().put("type", "string").put("pattern", "^[a-z0-9]{1,20}$")))
        assertNull(McpCore.validate(schema, JSONObject().put("id", "abc123")))
        assertNotNull(McpCore.validate(schema, JSONObject().put("id", "abc123\n")))
    }

    @Test fun writeDurablyLeavesNoTempFilesUnderConcurrency() {
        val dir = tmp.newFolder("durable")
        val target = File(dir, "resolv.conf")
        val threads = (0 until 8).map { idx ->
            Thread {
                repeat(15) { iter ->
                    assertTrue(writeDurably(target, "nameserver 1.1.1.1 # $idx-$iter\n".toByteArray()))
                }
            }.apply { start() }
        }
        threads.forEach { it.join(5_000) }
        assertTrue(target.isFile)
        assertEquals(listOf("resolv.conf"), dir.listFiles()?.map { f -> f.name })
    }
}
