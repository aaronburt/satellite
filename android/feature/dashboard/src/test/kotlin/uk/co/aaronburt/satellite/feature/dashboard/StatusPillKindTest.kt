package uk.co.aaronburt.satellite.feature.dashboard

import org.junit.Assert.assertEquals
import org.junit.Test
import uk.co.aaronburt.satellite.model.ConnectionState
import uk.co.aaronburt.satellite.model.Transport

class StatusPillKindTest {

    private val connected = ConnectionState.Connected("tcp://broker.local:1883", 0L)

    @Test
    fun `paused wins over everything`() {
        val state = StatusUiState(reportingEnabled = false, connectionState = connected)
        assertEquals(StatusPillKind.PAUSED, state.pillKind())
    }

    @Test
    fun `nothing saved for the selected transport is not configured`() {
        listOf(Transport.MQTT, Transport.WEBHOOK, Transport.HOME_ASSISTANT).forEach { transport ->
            val state = StatusUiState(transport = transport, configured = false)
            assertEquals(transport.name, StatusPillKind.NOT_CONFIGURED, state.pillKind())
        }
    }

    @Test
    fun `MQTT follows the broker connection`() {
        fun kind(connection: ConnectionState) =
            StatusUiState(transport = Transport.MQTT, connectionState = connection).pillKind()

        assertEquals(StatusPillKind.CONNECTED, kind(connected))
        assertEquals(StatusPillKind.CONNECTING, kind(ConnectionState.Connecting))
        assertEquals(StatusPillKind.ERROR, kind(ConnectionState.Error("refused")))
        assertEquals(StatusPillKind.DISCONNECTED, kind(ConnectionState.Disconnected))
    }

    @Test
    fun `a configured Home Assistant or webhook transport is never reported as not configured`() {
        listOf(Transport.WEBHOOK, Transport.HOME_ASSISTANT).forEach { transport ->
            // The MQTT connection is idle on these transports, so it must be ignored.
            val idle = StatusUiState(transport = transport, connectionState = ConnectionState.Disconnected)
            assertEquals(transport.name, StatusPillKind.READY, idle.pillKind())

            val sent = idle.copy(lastPublishedAtMillis = 1_000L)
            assertEquals(transport.name, StatusPillKind.REPORTING, sent.pillKind())

            val staleMqttError = sent.copy(connectionState = ConnectionState.Error("old broker"))
            assertEquals(transport.name, StatusPillKind.REPORTING, staleMqttError.pillKind())
        }
    }
}
