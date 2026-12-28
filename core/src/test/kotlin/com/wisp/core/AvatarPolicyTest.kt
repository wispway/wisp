package com.wisp.core

import com.wisp.core.util.AvatarPolicy
import org.junit.Assert.*
import org.junit.Test

class AvatarPolicyTest {
    @Test fun onlyProviderHttpsOriginsAreAccepted() {
        for (host in listOf("avatars.githubusercontent.com", "lh3.googleusercontent.com", "googleusercontent.com:443")) {
            val url = "https://$host/photo"
            assertEquals(url, AvatarPolicy.trustedUrl(" $url "))
        }
        for (url in listOf(
            "http://avatars.githubusercontent.com/u", "https://googleusercontent.com.example.org/",
            "https://notgoogleusercontent.com/", "https://lh3.googleusercontent.com:8443/",
            "https://user@lh3.googleusercontent.com/", "https://avatars.githubusercontent.com/" + "x".repeat(512),
        )) assertNull(url, AvatarPolicy.trustedUrl(url))
    }

    @Test fun decodedDimensionsAreBoundedWithoutMultiplicationOverflow() {
        assertTrue(AvatarPolicy.canDecode(1024, 1024))
        assertFalse(AvatarPolicy.canDecode(0, 1))
        assertFalse(AvatarPolicy.canDecode(1025, 1))
        assertFalse(AvatarPolicy.canDecode(1, 1025))
        assertFalse(AvatarPolicy.canDecode(Int.MAX_VALUE, Int.MAX_VALUE))
    }
}
