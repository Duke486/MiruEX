package com.spatialmedia.data.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class LogRedactorTest {

    @Test
    fun `redact replaces unique hosts and IPs deterministically`() {
        val raw = buildString {
            appendLine("Request 1: https://secret.emby.example:8096/emby/Items")
            appendLine("Request 2: http://192.168.1.50:8096/emby/Users")
            appendLine("Redirect to cdn.example.com for playback")
            appendLine("Retry: https://secret.emby.example:8096/emby/Sessions and 192.168.1.50")
        }

        val redacted = RedactingDiagnosticLogger.redact(raw)

        assertFalse(redacted.contains("secret.emby.example"))
        assertFalse(redacted.contains("192.168.1.50"))
        assertFalse(redacted.contains("cdn.example.com"))
        assertTrue(redacted.contains("https://[HOST_A]:8096/emby/Items"))
        assertTrue(redacted.contains("http://[HOST_B]:8096/emby/Users"))
        assertTrue(redacted.contains("Redirect to [HOST_C] for playback"))
        assertTrue(redacted.contains("Retry: https://[HOST_A]:8096/emby/Sessions and [HOST_B]"))
    }

    @Test
    fun `redact scrubs sensitive query parameters`() {
        val raw = "GET https://my.emby.net:8920/Videos/42/stream?static=true&api_key=SECRET_API&token=TOK_123&access_token=ACC_999&password=P@ssw0rd&sign=SIG_XYZ"

        val redacted = RedactingDiagnosticLogger.redact(raw)

        assertFalse(redacted.contains("SECRET_API"))
        assertFalse(redacted.contains("TOK_123"))
        assertFalse(redacted.contains("ACC_999"))
        assertFalse(redacted.contains("P@ssw0rd"))
        assertFalse(redacted.contains("SIG_XYZ"))
        assertTrue(redacted.contains("static=true"))
        assertTrue(redacted.contains("api_key=[REDACTED]"))
        assertTrue(redacted.contains("token=[REDACTED]"))
        assertTrue(redacted.contains("access_token=[REDACTED]"))
        assertTrue(redacted.contains("password=[REDACTED]"))
        assertTrue(redacted.contains("sign=[REDACTED]"))
    }

    @Test
    fun `redact scrubs sensitive headers and X-Emby-Authorization token`() {
        val raw = """
            Authorization: Bearer super_secret_jwt_token
            X-Emby-Token: emby_raw_token_12345
            X-MediaBrowser-Token: mb_raw_token_67890
            Cookie: session_id=abc123; theme=dark
            X-Emby-Authorization: MediaBrowser Client="SpatialCinemaVR", Device="Meta Quest 3", Token="embedded_secret_token"
        """.trimIndent()

        val redacted = RedactingDiagnosticLogger.redact(raw)

        assertFalse(redacted.contains("super_secret_jwt_token"))
        assertFalse(redacted.contains("emby_raw_token_12345"))
        assertFalse(redacted.contains("mb_raw_token_67890"))
        assertFalse(redacted.contains("abc123"))
        assertFalse(redacted.contains("embedded_secret_token"))

        assertTrue(redacted.contains("Authorization: [REDACTED]"))
        assertTrue(redacted.contains("X-Emby-Token: [REDACTED]"))
        assertTrue(redacted.contains("X-MediaBrowser-Token: [REDACTED]"))
        assertTrue(redacted.contains("Cookie: [REDACTED]"))
        assertTrue(
            redacted.contains(
                """X-Emby-Authorization: MediaBrowser Client="SpatialCinemaVR", Device="Meta Quest 3", Token="[REDACTED]""""
            )
        )
    }

    @Test
    fun `redact masks path values and quoted media filenames into sha256 item tokens`() {
        val raw = """
            Resolving path=/mnt/nas/Movies/Private.Title.2025.mkv
            Opening "Secret_VR180_Clip.mp4" and 'Hidden.Show.S01E01.strm'
        """.trimIndent()

        val redacted = RedactingDiagnosticLogger.redact(raw)
        val expectedPathHash = RedactingDiagnosticLogger.hashItemToken("/mnt/nas/Movies/Private.Title.2025.mkv")
        val expectedMp4Hash = RedactingDiagnosticLogger.hashItemToken("Secret_VR180_Clip.mp4")
        val expectedStrmHash = RedactingDiagnosticLogger.hashItemToken("Hidden.Show.S01E01.strm")

        assertFalse(redacted.contains("Private.Title.2025.mkv"))
        assertFalse(redacted.contains("Secret_VR180_Clip.mp4"))
        assertFalse(redacted.contains("Hidden.Show.S01E01.strm"))

        assertTrue(Regex("""\[ITEM_[0-9a-f]{8}]""").matches(expectedPathHash))
        assertTrue(redacted.contains("path=$expectedPathHash"))
        assertTrue(redacted.contains(expectedMp4Hash))
        assertTrue(redacted.contains(expectedStrmHash))
    }

    @Test
    fun `ring buffer enforces maxEntries and exports redacted report`() {
        val logger = RedactingDiagnosticLogger(maxEntries = 3)
        logger.log("Net", "call 1 https://private.emby.org:8096/a?api_key=k1")
        logger.log("Net", "call 2 https://private.emby.org:8096/b?api_key=k2")
        logger.log("Net", "call 3 https://10.0.0.42:8096/c?token=t3")
        logger.log("Net", "call 4 https://private.emby.org:8096/d?sign=s4")

        assertEquals(3, logger.entryCount())
        val report = logger.exportRedactedReport()
        assertFalse(report.contains("call 1"))
        assertTrue(report.contains("call 2"))
        assertTrue(report.contains("call 3"))
        assertTrue(report.contains("call 4"))
        assertFalse(report.contains("private.emby.org"))
        assertFalse(report.contains("10.0.0.42"))
        assertFalse(report.contains("k2"))
        assertFalse(report.contains("t3"))
        assertFalse(report.contains("s4"))
        assertTrue(report.contains("[HOST_A]"))
        assertTrue(report.contains("[HOST_B]"))

        logger.clear()
        assertEquals(0, logger.entryCount())
    }

    @Test
    fun `logger is thread safe under concurrent writes`() {
        val logger = RedactingDiagnosticLogger(maxEntries = 100)
        val threads = 8
        val perThread = 25
        val executor = Executors.newFixedThreadPool(threads)
        val latch = CountDownLatch(threads)

        try {
            repeat(threads) { t ->
                executor.execute {
                    try {
                        repeat(perThread) { i ->
                            logger.log(
                                "Worker$t",
                                "msg=$i url=https://srv$t.example.com:8096/x?token=secret_$t"
                            )
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await()
        } finally {
            executor.shutdownNow()
        }

        assertEquals(100, logger.entryCount())
        val report = logger.exportRedactedReport()
        assertFalse(report.contains("example.com"))
        assertFalse(report.contains("secret_"))
    }

    @Test
    fun `redact scrubs search query terms and spaced or CJK path and library values`() {
        val raw = """
            GET https://nas.example.net:8096/emby/Items?SearchTerm=SensitiveKeyword&query=PrivateTerm&q=SecretQ
            Failed to browse path="/私密文件夹/带空格 目录/Sample Clip.mkv"
            Scan failed library="/我的私人库/子目录" and library=/UnquotedFolder/Sub
        """.trimIndent()

        val redacted = RedactingDiagnosticLogger.redact(raw)

        assertFalse(redacted.contains("SensitiveKeyword"))
        assertFalse(redacted.contains("PrivateTerm"))
        assertFalse(redacted.contains("SecretQ"))
        assertFalse(redacted.contains("私密文件夹"))
        assertFalse(redacted.contains("带空格"))
        assertFalse(redacted.contains("我的私人库"))
        assertFalse(redacted.contains("UnquotedFolder"))
        assertTrue(redacted.contains("SearchTerm=[REDACTED]"))
        assertTrue(redacted.contains("query=[REDACTED]"))
        assertTrue(redacted.contains("q=[REDACTED]"))
        assertTrue(redacted.contains("path=${RedactingDiagnosticLogger.hashItemToken("/私密文件夹/带空格 目录/Sample Clip.mkv")}"))
        assertTrue(redacted.contains("library=${RedactingDiagnosticLogger.hashItemToken("/我的私人库/子目录")}"))
        assertTrue(redacted.contains("library=${RedactingDiagnosticLogger.hashItemToken("/UnquotedFolder/Sub")}"))
    }

    @Test
    fun `redact scrubs JSON secrets, unquoted Emby Token, extra headers and query params, Bearer Basic and sk keys`() {
        val raw = """
            {"password":"json_pwd_1","accessToken":"json_acc_2","apiKey":"json_api_3","aiApiKey":"json_ai_4","tmdbApiKey":"json_tmdb_5","volcAsrAccessToken":"json_volc_6","token":"json_tok_7"}
            X-Emby-Authorization: MediaBrowser Client="SpatialCinemaVR", Token=unquoted_emby_tok_8, Device="Quest3"
            Proxy-Authorization: Basic cHJveHk6c2VjcmV0
            X-Auth-Token: auth_hdr_9
            Api-Key: apikey_hdr_10
            GET https://srv.example.com/v?pwd=qp_pwd&auth=qp_auth&key=qp_key&x-emby-token=qp_emby&client_secret=qp_csec
            Using Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig and Basic dXNlcjpwYXNz with sk-proj-abcdef1234567890
            Basic playback failed due to network reset
        """.trimIndent()

        val redacted = RedactingDiagnosticLogger.redact(raw)

        listOf(
            "json_pwd_1", "json_acc_2", "json_api_3", "json_ai_4", "json_tmdb_5",
            "json_volc_6", "json_tok_7", "unquoted_emby_tok_8", "cHJveHk6c2VjcmV0",
            "auth_hdr_9", "apikey_hdr_10", "qp_pwd", "qp_auth", "qp_key", "qp_emby",
            "qp_csec", "eyJhbGciOiJIUzI1NiJ9", "dXNlcjpwYXNz", "sk-proj-abcdef1234567890"
        ).forEach { secret ->
            assertFalse("Expected secret '$secret' to be redacted", redacted.contains(secret))
        }

        assertTrue(redacted.contains("Proxy-Authorization: [REDACTED]"))
        assertTrue(redacted.contains("X-Auth-Token: [REDACTED]"))
        assertTrue(redacted.contains("Api-Key: [REDACTED]"))
        assertTrue(redacted.contains("Token=[REDACTED]"))
        assertTrue(redacted.contains("Using Bearer [REDACTED] and Basic [REDACTED] with [REDACTED]"))
        assertTrue("Normal prose must not be corrupted", redacted.contains("Basic playback failed"))
    }

    @Test
    fun `hostAliases map stays bounded under high cardinality hosts`() {
        val logger = RedactingDiagnosticLogger(maxEntries = 400)
        repeat(320) { idx ->
            logger.log("Net", "connect https://host$idx.example.com:8096/ping")
        }
        assertTrue(
            "hostAliases must stay bounded at <= ${RedactingDiagnosticLogger.MAX_HOST_ALIASES}",
            logger.hostAliasCount() <= RedactingDiagnosticLogger.MAX_HOST_ALIASES
        )
        val report = logger.exportRedactedReport()
        assertFalse(report.contains("example.com"))
    }

    @Test
    fun `fast path preserves plain status logs while redacting throwables and mixed-case tokens without lock contention`() {
        val logger = RedactingDiagnosticLogger(maxEntries = 20)
        logger.log("Scan", "准备扫描媒体库目录，共发现 128 个文件")
        logger.log(
            "Net",
            "Request failed with bEaReR jwt_secret_token_99 and sk-live1234567890abcd",
            IllegalStateException("GET https://vault.home.lan:8096/play?api_key=ERR_KEY_777 failed")
        )

        val report = logger.exportRedactedReport()
        assertTrue(report.contains("准备扫描媒体库目录，共发现 128 个文件"))
        assertFalse(report.contains("jwt_secret_token_99"))
        assertFalse(report.contains("sk-live1234567890abcd"))
        assertFalse(report.contains("vault.home.lan"))
        assertFalse(report.contains("ERR_KEY_777"))
        assertTrue(report.contains("bEaReR [REDACTED]"))
        assertTrue(report.contains("https://[HOST_A]:8096/play?api_key=[REDACTED]"))
    }
}
