package io.github.cfraz89.slipstream.scenarios

import io.github.cfraz89.slipstream.scenarios.Device.settings
import io.github.cfraz89.slipstream.scenarios.Device.sh
import io.github.cfraz89.slipstream.scenarios.Device.stopServers
import org.junit.After
import org.junit.Before

/** Each from no server, Developer options on and wireless debugging off. */
abstract class Scenario {
    @Before
    fun reset() {
        sh("settings put global package_verifier_enable 0; svc power stayon true")
        stopServers()
        settings(developerOptions = true, wirelessDebugging = false)
    }

    @After
    fun stop() = stopServers()
}
