package com.spatialmedia.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun composeBaseUrl_preservesUserInfoDotsAndHandlesIpv6AndInvalidEmbeddedPortOrOctets() {
        val withUserInfo = ServerAddressHelper.composeBaseUrl("http", "user.name:p..ss@192.168..1.25", "5244")
        assertTrue(withUserInfo.isSuccess)
        assertEquals("http://user.name:p..ss@192.168.1.25:5244", withUserInfo.getOrThrow())

        val bareIpv6 = ServerAddressHelper.composeBaseUrl("http", "2001:db8::1", "8096")
        assertTrue(bareIpv6.isSuccess)
        assertEquals("http://[2001:db8::1]:8096", bareIpv6.getOrThrow())

        val bracketedIpv6 = ServerAddressHelper.composeBaseUrl("https", "[2001:db8::1]:8920/emby", "8096")
        assertTrue(bracketedIpv6.isSuccess)
        assertEquals("https://[2001:db8::1]:8920/emby", bracketedIpv6.getOrThrow())

        val nonNumericPort = ServerAddressHelper.composeBaseUrl("http", "example.com:abc", "8096")
        assertTrue(nonNumericPort.isFailure)

        val badIpv4 = ServerAddressHelper.composeBaseUrl("http", "192.168.1.300", "8096")
        assertTrue(badIpv4.isFailure)
        assertTrue(badIpv4.exceptionOrNull()?.message?.contains("255") == true)
    }

    @Test
    fun parseBaseUrl_supportsDavAndDavsSchemes() {
        val dav = ServerAddressHelper.parseBaseUrl("dav://nas.local:5244/dav/")
        assertEquals("http", dav.scheme)
        assertEquals("nas.local/dav", dav.host)
        assertEquals("5244", dav.port)

        val davs = ServerAddressHelper.parseBaseUrl("davs://cloud.example.com/dav")
        assertEquals("https", davs.scheme)
        assertEquals("cloud.example.com/dav", davs.host)
        assertEquals("", davs.port)
    }

    @Test
    fun isPrivateRfc1918Ipv4_restricts172RangeTo16Through31() {
        assertTrue(ServerAddressHelper.isPrivateRfc1918Ipv4("192.168.5.10"))
        assertTrue(ServerAddressHelper.isPrivateRfc1918Ipv4("10.0.0.1"))
        assertTrue(ServerAddressHelper.isPrivateRfc1918Ipv4("172.16.0.1"))
        assertTrue(ServerAddressHelper.isPrivateRfc1918Ipv4("172.31.255.254"))
        assertFalse(ServerAddressHelper.isPrivateRfc1918Ipv4("172.15.0.1"))
        assertFalse(ServerAddressHelper.isPrivateRfc1918Ipv4("172.32.0.1"))
        assertFalse(ServerAddressHelper.isPrivateRfc1918Ipv4("172.217.16.14"))
    }
}
