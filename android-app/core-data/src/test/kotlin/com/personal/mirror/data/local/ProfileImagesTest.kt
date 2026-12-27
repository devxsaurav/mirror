package com.personal.mirror.data.local

import java.net.InetAddress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileImagesTest {
    @Test fun rejectsLocalAndReservedAddresses() {
        for (host in listOf("127.0.0.1", "169.254.169.254", "100.64.0.1", "10.1.1.1",
            "192.168.0.1", "172.20.0.1", "::1", "::ffff:127.0.0.1", "fe80::1", "fd00::1", "2002:7f00:1::")) {
            assertFalse(host, ProfileImages.isPublic(InetAddress.getByName(host)))
        }
        assertTrue(ProfileImages.isPublic(InetAddress.getByName("8.8.8.8")))
        assertTrue(ProfileImages.isPublic(InetAddress.getByName("2606:4700:4700::1111")))
    }

    @Test fun rejectsUnsafeLinksBeforeConnecting() = runBlocking {
        for (url in listOf("http://example.org", "https://user:pass@example.org", "file:///tmp/a.png",
            "https://127.0.0.1", "https://[::1]")) {
            assertTrue(url, runCatching { ProfileImages.preview(url) }.exceptionOrNull() is IllegalArgumentException)
        }
    }
}
