package br.louis.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanGuardTest {
    private fun ip(s: String) = s.split(".").map { it.toInt().toByte() }.toByteArray()

    @Test fun sameSubnet24() = assertTrue(LanGuard.sameSubnet(ip("192.168.1.10"), ip("192.168.1.200"), 24))
    @Test fun otherSubnet24() = assertFalse(LanGuard.sameSubnet(ip("192.168.1.10"), ip("192.168.2.10"), 24))
    @Test fun publicIp() = assertFalse(LanGuard.sameSubnet(ip("192.168.1.10"), ip("8.8.8.8"), 24))
    @Test fun prefix16() = assertTrue(LanGuard.sameSubnet(ip("10.0.1.1"), ip("10.0.200.9"), 16))
    @Test fun prefix32() = assertFalse(LanGuard.sameSubnet(ip("10.0.0.1"), ip("10.0.0.2"), 32))
    @Test fun badPrefix() = assertFalse(LanGuard.sameSubnet(ip("10.0.0.1"), ip("10.0.0.1"), 0))
}
