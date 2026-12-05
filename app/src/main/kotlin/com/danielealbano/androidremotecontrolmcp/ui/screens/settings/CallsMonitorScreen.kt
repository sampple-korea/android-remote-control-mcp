@file:Suppress("FunctionNaming")

package com.danielealbano.androidremotecontrolmcp.ui.screens.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielealbano.androidremotecontrolmcp.R
import com.danielealbano.androidremotecontrolmcp.ui.components.MiuixPage
import com.danielealbano.androidremotecontrolmcp.ui.components.SwitchOnlyPreference
import com.danielealbano.androidremotecontrolmcp.ui.viewmodels.ChannelViewModel
import top.yukonga.miuix.kmp.basic.Card

@Composable
fun CallsMonitorScreen(
    viewModel: ChannelViewModel,
    onNavigateBack: () -> Unit,
) {
    val config by viewModel.eventChannelConfig.collectAsStateWithLifecycle()
    MiuixPage(title = stringResource(R.string.calls_monitor_title), onBack = onNavigateBack) {
        Card(modifier = Modifier.fillMaxWidth()) {
            SwitchOnlyPreference(
                title = stringResource(R.string.calls_monitor_notify_ringing),
                summary = stringResource(R.string.calls_monitor_notify_ringing_description),
                checked = config.calls.notifyOnRinging,
                onCheckedChange = viewModel::updateCallsNotifyOnRinging,
            )
            SwitchOnlyPreference(
                title = stringResource(R.string.calls_monitor_notify_started),
                summary = stringResource(R.string.calls_monitor_notify_started_description),
                checked = config.calls.notifyOnStarted,
                onCheckedChange = viewModel::updateCallsNotifyOnStarted,
            )
            SwitchOnlyPreference(
                title = stringResource(R.string.calls_monitor_notify_ended),
                summary = stringResource(R.string.calls_monitor_notify_ended_description),
                checked = config.calls.notifyOnEnded,
                onCheckedChange = viewModel::updateCallsNotifyOnEnded,
            )
            SwitchOnlyPreference(
                title = stringResource(R.string.calls_monitor_notify_missed),
                summary = stringResource(R.string.calls_monitor_notify_missed_description),
                checked = config.calls.notifyOnMissed,
                onCheckedChange = viewModel::updateCallsNotifyOnMissed,
            )
        }
    }
}
