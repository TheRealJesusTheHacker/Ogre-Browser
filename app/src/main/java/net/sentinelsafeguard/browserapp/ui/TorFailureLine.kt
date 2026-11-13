package net.sentinelsafeguard.browserapp.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import net.sentinelsafeguard.browserapp.R
import net.sentinelsafeguard.browserapp.tor.TorFailureDetail
import net.sentinelsafeguard.browserapp.tor.TorFailureStage
import net.sentinelsafeguard.browserapp.ui.theme.SentinelAmber

// ---------------------------------------------------------------------------
// The 1.1.1 failure line: under the generic Tor failure headline,
// the CONCRETE failed stage (localized) + the captured underlying
// error (verbatim — daemon text, exception text, probe fact).
// Rendered by every failure surface (Tor space, tab tray,
// Settings > Tor, Tor connections) so any screenshot of a failure
// is a diagnosis. The stage name is localized; the error is data
// and is never translated or paraphrased.
// ---------------------------------------------------------------------------

@Composable
fun TorFailureLine(detail: TorFailureDetail, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(
            R.string.tor_failure_detail,
            stringResource(
                when (detail.stage) {
                    TorFailureStage.SERVICE_START -> R.string.tor_stage_service_start
                    TorFailureStage.BROADCAST_WAIT -> R.string.tor_stage_broadcast_wait
                    TorFailureStage.SOCKS_PROBE -> R.string.tor_stage_socks_probe
                    TorFailureStage.PREFS -> R.string.tor_stage_prefs
                    TorFailureStage.RUNTIME -> R.string.tor_stage_runtime
                },
            ),
            detail.error,
        ),
        modifier = modifier,
        color = SentinelAmber,
        style = MaterialTheme.typography.bodySmall,
    )
}
