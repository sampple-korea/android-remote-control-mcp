@file:Suppress("FunctionNaming", "LongMethod", "MagicNumber", "LongParameterList")

package com.danielealbano.androidremotecontrolmcp.ui.screens.settings

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielealbano.androidremotecontrolmcp.R
import com.danielealbano.androidremotecontrolmcp.ui.components.MiuixPage
import com.danielealbano.androidremotecontrolmcp.ui.theme.isInDarkTheme
import com.danielealbano.androidremotecontrolmcp.ui.viewmodels.MainViewModel
import com.danielealbano.androidremotecontrolmcp.utils.PermissionUtils
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
private fun enabledColor(): Color = if (isInDarkTheme()) Color(0xFF81C784) else Color(0xFF4CAF50)

@Composable
private fun disabledColor(): Color = if (isInDarkTheme()) Color(0xFFEF5350) else Color(0xFFF44336)

@Composable
fun PermissionsSettingsScreen(
    onBack: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onRequestMicrophonePermission: () -> Unit,
    onRequestLocationPermission: () -> Unit,
    onRequestContactsPermission: () -> Unit,
    onRequestCallsPermission: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: MainViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val isAccessibilityEnabled by viewModel.isAccessibilityEnabled.collectAsStateWithLifecycle()
    val isNotificationPermissionGranted by viewModel.isNotificationPermissionGranted.collectAsStateWithLifecycle()
    val isNotificationListenerEnabled by viewModel.isNotificationListenerEnabled.collectAsStateWithLifecycle()
    val isCameraPermissionGranted by viewModel.isCameraPermissionGranted.collectAsStateWithLifecycle()
    val isMicrophonePermissionGranted by viewModel.isMicrophonePermissionGranted.collectAsStateWithLifecycle()
    val isLocationPermissionGranted by viewModel.isLocationPermissionGranted.collectAsStateWithLifecycle()

    val isContactsPermissionGranted by viewModel.isContactsPermissionGranted.collectAsStateWithLifecycle()

    val isCallsPermissionGranted by viewModel.isCallsPermissionGranted.collectAsStateWithLifecycle()

    // Refresh permissions on ON_RESUME
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    viewModel.refreshPermissionStatus(context)
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    MiuixPage(
        title = stringResource(R.string.settings_permissions_title),
        modifier = modifier,
        onBack = onBack,
    ) {
        // ---- Required ----
        PermissionSectionHeader(
            title = stringResource(R.string.permission_section_required_title),
            subtitle = stringResource(R.string.permission_section_required_subtitle),
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            PermissionRow(
                label = stringResource(R.string.permission_accessibility),
                rationale = stringResource(R.string.permission_accessibility_rationale),
                isEnabled = isAccessibilityEnabled,
                buttonText =
                    if (isAccessibilityEnabled) {
                        stringResource(R.string.permission_enabled)
                    } else {
                        stringResource(R.string.permission_enable)
                    },
                onAction = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                actionEnabled = !isAccessibilityEnabled,
            )
        }

        // ---- Required if you use a feature ----
        PermissionSectionHeader(
            title = stringResource(R.string.permission_section_required_if_title),
            subtitle = stringResource(R.string.permission_section_required_if_subtitle),
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            PermissionRow(
                label = stringResource(R.string.permission_notifications),
                rationale = stringResource(R.string.permission_notifications_rationale),
                isEnabled = isNotificationPermissionGranted,
                buttonText =
                    if (isNotificationPermissionGranted) {
                        stringResource(R.string.permission_granted)
                    } else {
                        stringResource(R.string.permission_grant)
                    },
                onAction = onRequestNotificationPermission,
                actionEnabled = !isNotificationPermissionGranted,
            )

            PermissionRow(
                label = stringResource(R.string.permission_notification_listener),
                rationale = stringResource(R.string.permission_notification_listener_rationale),
                isEnabled = isNotificationListenerEnabled,
                buttonText =
                    if (isNotificationListenerEnabled) {
                        stringResource(R.string.permission_enabled)
                    } else {
                        stringResource(R.string.permission_enable)
                    },
                onAction = { PermissionUtils.openNotificationListenerSettings(context) },
                actionEnabled = !isNotificationListenerEnabled,
            )

            PermissionRow(
                label = stringResource(R.string.permission_camera),
                rationale = stringResource(R.string.permission_camera_rationale),
                isEnabled = isCameraPermissionGranted,
                buttonText =
                    if (isCameraPermissionGranted) {
                        stringResource(R.string.permission_granted)
                    } else {
                        stringResource(R.string.permission_grant)
                    },
                onAction = onRequestCameraPermission,
                actionEnabled = !isCameraPermissionGranted,
            )

            PermissionRow(
                label = stringResource(R.string.permission_location),
                rationale = stringResource(R.string.permission_location_rationale),
                isEnabled = isLocationPermissionGranted,
                buttonText =
                    if (isLocationPermissionGranted) {
                        stringResource(R.string.permission_granted)
                    } else {
                        stringResource(R.string.permission_grant)
                    },
                onAction = onRequestLocationPermission,
                actionEnabled = !isLocationPermissionGranted,
            )

            PermissionRow(
                label = stringResource(R.string.permission_contacts),
                rationale = stringResource(R.string.permission_contacts_rationale),
                isEnabled = isContactsPermissionGranted,
                buttonText =
                    if (isContactsPermissionGranted) {
                        stringResource(R.string.permission_granted)
                    } else {
                        stringResource(R.string.permission_grant)
                    },
                onAction = onRequestContactsPermission,
                actionEnabled = !isContactsPermissionGranted,
            )

            PermissionRow(
                label = stringResource(R.string.permission_calls),
                rationale = stringResource(R.string.permission_calls_rationale),
                isEnabled = isCallsPermissionGranted,
                buttonText =
                    if (isCallsPermissionGranted) {
                        stringResource(R.string.permission_granted)
                    } else {
                        stringResource(R.string.permission_grant)
                    },
                onAction = onRequestCallsPermission,
                actionEnabled = !isCallsPermissionGranted,
            )
        }

        // ---- Optional ----
        PermissionSectionHeader(
            title = stringResource(R.string.permission_section_optional_title),
            subtitle = stringResource(R.string.permission_section_optional_subtitle),
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            PermissionRow(
                label = stringResource(R.string.permission_microphone),
                rationale = stringResource(R.string.permission_microphone_rationale),
                isEnabled = isMicrophonePermissionGranted,
                buttonText =
                    if (isMicrophonePermissionGranted) {
                        stringResource(R.string.permission_granted)
                    } else {
                        stringResource(R.string.permission_grant)
                    },
                onAction = onRequestMicrophonePermission,
                actionEnabled = !isMicrophonePermissionGranted,
            )
        }
    }
}

@Composable
internal fun PermissionRow(
    label: String,
    rationale: String,
    isEnabled: Boolean,
    buttonText: String,
    onAction: () -> Unit,
    actionEnabled: Boolean,
    spokenButtonText: String = buttonText,
) {
    val actionDescription = stringResource(R.string.permission_action_description, label, spokenButtonText)
    Layout(
        contents =
            listOf(
                {
                    // Decorative: the button says the state ("Granted", "Grant", ...), or a [spokenButtonText] does
                    Icon(
                        imageVector = if (isEnabled) Icons.Default.CheckCircle else Icons.Default.Error,
                        contentDescription = null,
                        tint = if (isEnabled) enabledColor() else disabledColor(),
                        modifier = Modifier.size(24.dp),
                    )
                },
                {
                    Column {
                        Text(text = label, style = MiuixTheme.textStyles.body1)
                        Text(
                            text = rationale,
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                },
                {
                    Button(
                        onClick = onAction,
                        enabled = actionEnabled,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        // On the text: the button reads its content, and the description replaces the bare "Grant"
                        Text(
                            text = buttonText,
                            modifier = Modifier.semantics { contentDescription = actionDescription },
                        )
                    }
                },
            ),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
    ) { (icon, text, button), constraints ->
        val gap = 8.dp.roundToPx()
        val iconPlaceable = icon.single().measure(Constraints())
        val buttonPlaceable = button.single().measure(Constraints(maxWidth = constraints.maxWidth))
        val textMeasurable = text.single()
        // Unbounded (a horizontal scroll, an intrinsic measurement): everything side by side at its natural width
        val width =
            if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                val natural = textMeasurable.maxIntrinsicWidth(Constraints.Infinity)
                maxOf(constraints.minWidth, iconPlaceable.width + gap + natural + gap + buttonPlaceable.width)
            }
        val besideWidth = width - iconPlaceable.width - gap - gap - buttonPlaceable.width
        // The text's min intrinsic width is its longest word: narrower than that, words would break
        val stacked = isPermissionButtonBelowText(besideWidth, textMeasurable.minIntrinsicWidth(Constraints.Infinity))
        val textWidth = if (stacked) width - iconPlaceable.width - gap else besideWidth
        val textPlaceable = textMeasurable.measure(Constraints(maxWidth = textWidth.coerceAtLeast(0)))
        val top = maxOf(iconPlaceable.height, textPlaceable.height, if (stacked) 0 else buttonPlaceable.height)
        val height = if (stacked) top + gap + buttonPlaceable.height else top
        // Relative: mirrored in right-to-left layouts, like a Row
        layout(width, height) {
            iconPlaceable.placeRelative(0, (top - iconPlaceable.height) / 2)
            textPlaceable.placeRelative(iconPlaceable.width + gap, (top - textPlaceable.height) / 2)
            val buttonY = if (stacked) top + gap else (top - buttonPlaceable.height) / 2
            buttonPlaceable.placeRelative(width - buttonPlaceable.width, buttonY)
        }
    }
}

/**
 * Whether a permission row's button goes below its text, aligned to the end: when the text beside it, [besideWidth]
 * wide, would be narrower than its longest word ([longestWordWidth]) and so break words, as at large fonts.
 */
internal fun isPermissionButtonBelowText(
    besideWidth: Int,
    longestWordWidth: Int,
): Boolean = besideWidth < longestWordWidth

@Composable
private fun PermissionSectionHeader(
    title: String,
    subtitle: String,
) {
    Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
        Text(
            text = title,
            style = MiuixTheme.textStyles.subtitle,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = subtitle,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}
