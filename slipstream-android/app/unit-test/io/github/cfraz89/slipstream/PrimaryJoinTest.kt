package io.github.cfraz89.slipstream

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrimaryJoinTest {
    @Test
    fun refusedWhereTheShellMayNotConnect() {
        assertTrue(
            PrimaryJoin.refused(
                """

                Exception occurred while executing 'connect-network':
                java.lang.SecurityException: Uid 2000 does not have access to connect-network wifi command (or such command doesn't exist)
                	at com.android.server.wifi.WifiShellCommand.onCommand(WifiShellCommand.java:483)
                """.trimIndent(),
            ),
        )
    }

    @Test
    fun notRefusedWhereItTried() {
        assertFalse(PrimaryJoin.refused(""))
        assertFalse(PrimaryJoin.refused("Connection initiated \n"))
        assertFalse(PrimaryJoin.refused("Connection failed\n"))
    }
}
