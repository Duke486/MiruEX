package com.spatialmedia.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class ServerAddressHelperTest {

    @Test
    fun composeBaseUrl_buildsHttpWithPortAndFixesDoubleDots() {
        val result = ServerAddressHelper.composeBaseUrl("http", "192.168..1.100", "8096")
        assertTrue(result.isSuccess)
        assertEquals("http://192.168.1.100:8096", result.getOrThrow())
    }

    @Test
    fun composeBaseUrl_supportsHttpsWithoutPortAndSubpath() {
        val result = ServerAddressHelper.composeBaseUrl("https", "emby.example.com/emby/", "")
        assertTrue(result.isSuccess)
        assertEquals("https://emby.example.com/emby", result.getOrThrow())
    }

    @Test
    fun composeBaseUrl_stripsEmbeddedSchemeAndPortCleanly() {
        val result = ServerAddressHelper.composeBaseUrl("http", "https://media.example.com:8920", "")
        assertTrue(result.isSuccess)
        assertEquals("https://media.example.com:8920", result.getOrThrow())
    }

    @Test
    fun composeBaseUrl_rejectsIncompleteSubnetAndBadPort() {
        val incomplete = ServerAddressHelper.composeBaseUrl("http", "192.168.1.", "8096")
        assertTrue(incomplete.isFailure)
        assertTrue(incomplete.exceptionOrNull()?.message?.contains("不完整") == true)

        val badPort = ServerAddressHelper.composeBaseUrl("http", "192.168.1.10", "99999")
        assertTrue(badPort.isFailure)
        assertTrue(badPort.exceptionOrNull()?.message?.contains("65535") == true)
    }

    @Test
    fun parseBaseUrl_roundTripsHostPortAndPath() {
        val parsed = ServerAddressHelper.parseBaseUrl("http://192.168.1.100:8096")
        assertEquals("http", parsed.scheme)
        assertEquals("192.168.1.100", parsed.host)
        assertEquals("8096", parsed.port)

        val parsedHttps = ServerAddressHelper.parseBaseUrl("https://emby.demo.org/emby")
        assertEquals("https", parsedHttps.scheme)
        assertEquals("emby.demo.org/emby", parsedHttps.host)
        assertEquals("", parsedHttps.port)
    }

    @Test
    fun describeConnectionError_translatesCommonFailuresToChinese() {
        assertTrue(ServerAddressHelper.describeConnectionError(ConnectException("Connection refused")).contains("连接被拒绝"))
        assertTrue(ServerAddressHelper.describeConnectionError(UnknownHostException("no host")).contains("无法解析"))
        assertTrue(ServerAddressHelper.describeConnectionError(SocketTimeoutException("timeout")).contains("超时"))
        assertTrue(ServerAddressHelper.describeConnectionError(SSLHandshakeException("ssl")).contains("SSL"))
        assertTrue(ServerAddressHelper.describeConnectionError(IllegalStateException("HTTP 401 Unauthorized")).contains("401"))
    }
}
