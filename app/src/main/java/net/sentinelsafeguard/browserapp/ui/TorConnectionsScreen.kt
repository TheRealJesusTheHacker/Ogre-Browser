package net.sentinelsafeguard.browserapp.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import net.sentinelsafeguard.browserapp.R
import net.sentinelsafeguard.browserapp.tor.CircuitView
import net.sentinelsafeguard.browserapp.tor.ConnectionsSnapshot
import net.sentinelsafeguard.browserapp.tor.RelayView
import net.sentinelsafeguard.browserapp.tor.TorStatus
import net.sentinelsafeguard.browserapp.ui.theme.SentinelGreen
import net.sentinelsafeguard.browserapp.ui.theme.SentinelMuted

// ---------------------------------------------------------------------------
// Tor connections (1.1.1, owner request): every circuit this
// device's own Tor client has built — hop by hop, entry to exit,
// with each relay's IP address, nickname, and country when the
// daemon answers for them — and every active stream with the
// circuit it rides. Data comes ONLY from the local Tor control
// connection (tor/TorConnectionFetcher); a field the daemon
// does not answer renders as "unavailable", never filled in.
//
// LIVE STATE ONLY: the snapshot is held in this screen's memory,
// refreshed while the screen is open and Tor is READY, and
// dropped the moment either stops being true. Nothing is
// written to disk, nothing is logged, no history exists. The
// copy on the screen says exactly that, and says whose traffic
// this is: this client's own circuits and streams — the view
// cannot and does not show anyone else's.
// ---------------------------------------------------------------------------

@Composable
fun TorConnectionsScreen(vm: BrowserViewModel) {
    val torState by vm.torStateFlow.collectAsState()
    var snapshot by remember { mutableStateOf(ConnectionsSnapshot.EMPTY) }

    // Poll while open + READY; stop the moment either ends, and
    // empty the view when Tor leaves READY (privacy rule).
    LaunchedEffect(torState.isReady) {
        if (!torState.isReady) {
            snapshot = ConnectionsSnapshot.EMPTY
            return@LaunchedEffect
        }
        while (true) {
            snapshot = vm.fetchTorConnections()
            delay(3_000L)
        }
    }

    // 1.2.1: same content-color fix as the Tor space — this
    // screen's default-colored texts (the FAILED title, section
    // labels, relay lines) had no LocalContentColor provider
    // anywhere above them and rendered Color.Black on the dark
    // grounds. Pin onBackground for the screen's subtree.
    CompositionLocalProvider(
        LocalContentColor provides MaterialTheme.colorScheme.onBackground,
    ) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text(
            stringResource(R.string.tor_connections_privacy),
            style = MaterialTheme.typography.bodyMedium,
            color = SentinelMuted,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.tor_connections_scope),
            style = MaterialTheme.typography.bodySmall,
            color = SentinelMuted,
        )
        Spacer(Modifier.height(16.dp))
        when {
            torState.status == TorStatus.FAILED -> {
                Text(
                    stringResource(R.string.tor_status_failed),
                    style = MaterialTheme.typography.titleMedium,
                )
                torState.failure?.let { detail ->
                    Spacer(Modifier.height(6.dp))
                    TorFailureLine(detail)
                }
            }
            !torState.isReady -> {
                Text(
                    stringResource(R.string.tor_connections_waiting),
                    style = MaterialTheme.typography.bodyMedium,
                    color = SentinelMuted,
                )
            }
            else -> ConnectionsList(snapshot)
        }
    }
    }
}

@Composable
private fun ConnectionsList(snapshot: ConnectionsSnapshot) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Text(
                stringResource(R.string.tor_connections_circuits),
                style = MaterialTheme.typography.titleMedium,
                color = SentinelGreen,
            )
            Spacer(Modifier.height(8.dp))
        }
        if (snapshot.circuits.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.tor_connections_no_circuits),
                    style = MaterialTheme.typography.bodyMedium,
                    color = SentinelMuted,
                )
                Spacer(Modifier.height(16.dp))
            }
        }
        items(snapshot.circuits, key = { "circuit-${it.id}" }) { circuit ->
            CircuitBlock(circuit)
            Spacer(Modifier.height(16.dp))
        }
        item {
            Text(
                stringResource(R.string.tor_connections_streams),
                style = MaterialTheme.typography.titleMedium,
                color = SentinelGreen,
            )
            Spacer(Modifier.height(8.dp))
        }
        if (snapshot.streams.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.tor_connections_no_streams),
                    style = MaterialTheme.typography.bodyMedium,
                    color = SentinelMuted,
                )
            }
        }
        items(snapshot.streams, key = { "stream-${it.id}" }) { stream ->
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Text(stream.target, style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(
                        R.string.tor_connections_stream_meta,
                        stream.status,
                        stream.circuitId,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = SentinelMuted,
                )
            }
        }
    }
}

@Composable
private fun CircuitBlock(circuit: CircuitView) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            stringResource(
                R.string.tor_connections_circuit_header,
                circuit.id,
                circuit.status,
            ) + (circuit.purpose?.let { " · $it" } ?: ""),
            style = MaterialTheme.typography.bodyLarge,
        )
        circuit.hops.forEachIndexed { index, relay ->
            HopRow(
                relay = relay,
                role = when {
                    circuit.hops.size == 1 || index == 0 ->
                        stringResource(R.string.tor_hop_entry)
                    index == circuit.hops.lastIndex ->
                        stringResource(R.string.tor_hop_exit)
                    else -> stringResource(R.string.tor_hop_middle)
                },
            )
        }
    }
}

@Composable
private fun HopRow(relay: RelayView, role: String) {
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(
                "$role · ${relay.nickname ?: relay.fingerprint.take(12)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                stringResource(
                    R.string.tor_connections_relay_meta,
                    relay.ip ?: stringResource(R.string.tor_connections_unavailable),
                    relay.country ?: stringResource(R.string.tor_connections_unavailable),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = SentinelMuted,
            )
        }
    }
}
