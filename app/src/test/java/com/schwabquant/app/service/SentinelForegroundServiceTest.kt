package com.schwabquant.app.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SentinelForegroundServiceTest {

    @Test
    fun `resolveCommand maps Android service intent actions to SentinelCommand accurately`() {
        assertEquals(SentinelCommand.START_EXPLICIT, SentinelForegroundService.resolveCommand(SentinelForegroundService.ACTION_START))
        assertEquals(SentinelCommand.STOP, SentinelForegroundService.resolveCommand(SentinelForegroundService.ACTION_STOP))
        assertEquals(SentinelCommand.DISARM_ALL, SentinelForegroundService.resolveCommand(SentinelForegroundService.ACTION_DISARM_ALL))
        assertEquals(SentinelCommand.START_STICKY_RESTART, SentinelForegroundService.resolveCommand(null))
        assertEquals(SentinelCommand.START_STICKY_RESTART, SentinelForegroundService.resolveCommand("com.schwabquant.UNKNOWN"))
    }

    @Test
    fun `service action constants and drain timeout contract remain stable`() {
        assertEquals("com.schwabquant.app.service.ACTION_START_SENTINEL", SentinelForegroundService.ACTION_START)
        assertEquals("com.schwabquant.app.service.ACTION_STOP_SENTINEL", SentinelForegroundService.ACTION_STOP)
        assertEquals("com.schwabquant.app.service.ACTION_DISARM_ALL_SENTINEL", SentinelForegroundService.ACTION_DISARM_ALL)
        assertEquals(20_000L, SentinelForegroundService.IN_FLIGHT_DRAIN_TIMEOUT_MS)
        assertEquals(SentinelSessionController.IN_FLIGHT_DRAIN_TIMEOUT_MS, SentinelForegroundService.IN_FLIGHT_DRAIN_TIMEOUT_MS)
    }
}
