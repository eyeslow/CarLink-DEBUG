package com.carlink.app.ui.settings

import androidx.annotation.StringRes
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.carlink.app.R
import com.carlink.app.ui.premium.GlassButton
import com.carlink.app.ui.premium.GlassCard
import com.carlink.app.ui.theme.CarLinkTokens
import com.carlink.core.connection.ReglinkKeyLearning
import com.carlink.core.settings.ReglinkButton
import com.carlink.core.settings.ReglinkKeyMap
import com.carlink.core.settings.WheelAction
import kotlinx.coroutines.delay

/**
 * Settings › Car › Reglink buttons (Reglink head units only): one row per [WheelAction] with the
 * Reglink key code mapped to it and a Learn button, plus Restore defaults. Learn binds the Reglink
 * key service itself, so it works with no projection session; the Reglink codes are not Android
 * keys, so this is the Reglink counterpart of [WheelKeysSheet].
 */
@Composable
internal fun ReglinkKeysSheet(
    keys: Map<WheelAction, Int>,
    isDefault: Boolean,
    onChange: (Map<WheelAction, Int>) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
    initialLearning: WheelAction? = null,
) {
    var learning by rememberSaveable { mutableStateOf(initialLearning) }
    var timedOut by rememberSaveable { mutableStateOf(false) }
    val gap = CarLinkTokens.dimens.targetGap
    SettingsSheet(onDismiss) {
        val action = learning
        if (action != null) {
            // Alone in the sheet, so the buttons stay in view on a 600dp-tall head unit.
            ReglinkLearnPanel(action,
                onKey = { code -> onChange(ReglinkKeyMap.assign(keys, action, code)); learning = null },
                onClear = { onChange(ReglinkKeyMap.clear(keys, action)); learning = null },
                onTimeout = { learning = null; timedOut = true },
                onCancel = { learning = null })
            return@SettingsSheet
        }
        SheetTitle(stringResource(R.string.carlink_reglink_keys), stringResource(R.string.carlink_reglink_keys_sheet_body),
            nextConnection = true)
        if (timedOut) {
            Text(stringResource(R.string.carlink_reglink_key_timed_out), style = MaterialTheme.typography.bodyMedium,
                color = CarLinkTokens.colors.warning, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Spacer(Modifier.height(gap))
        }
        val learn: (WheelAction) -> Unit = { timedOut = false; learning = it }
        GlassGroup {
            WheelAction.entries.forEachIndexed { index, a ->
                if (index > 0) GroupDivider()
                SettingsRow(stringResource(a.label), value = reglinkCodeLabel(keys[a]), icon = a.icon,
                    onClick = { learn(a) }, role = Role.Button) {
                    GlassButton(stringResource(R.string.carlink_reglink_key_learn), { learn(a) })
                }
            }
        }
        Spacer(Modifier.height(CarLinkTokens.dimens.gutter))
        GlassButton(stringResource(R.string.carlink_reglink_key_reset), { if (!isDefault) onReset() },
            Modifier.alpha(if (isDefault) 0.4f else 1f), icon = R.drawable.carlink_ic_restart_alt)
    }
}

/**
 * Waits for one Reglink button press with a countdown, Cancel and "Leave to the stereo". The key
 * service is bound only while the panel is in front; no projection session is needed.
 */
@Composable
private fun ReglinkLearnPanel(
    action: WheelAction,
    onKey: (Int) -> Unit,
    onClear: () -> Unit,
    onTimeout: () -> Unit,
    onCancel: () -> Unit,
) {
    val dimens = CarLinkTokens.dimens
    val scheme = MaterialTheme.colorScheme
    val car = isCar
    var remaining by remember(action) { mutableIntStateOf(WHEEL_LEARN_SECONDS) }
    var learned by remember(action) { mutableStateOf(false) }
    val context = LocalContext.current
    val acceptKey by rememberUpdatedState<(Int) -> Unit> { code ->
        if (!learned) {
            learned = true
            onKey(code)
        }
    }
    val timeout by rememberUpdatedState(onTimeout)
    LifecycleResumeEffect(action) {
        val listener = ReglinkKeyLearning.listen(context, remaining * 1000L) { acceptKey(it) }
        onPauseOrDispose { listener.close() }
    }
    BackHandler { onCancel() }
    LaunchedEffect(action) {
        while (remaining > 0) { delay(1_000); remaining-- }
        timeout()
    }
    GlassCard(
        Modifier.fillMaxWidth().testTag(LEARN_PANEL_TAG),
        contentPadding = PaddingValues(if (car) 40.dp else 24.dp),
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (car) 14.dp else 10.dp)) {
            Icon(painterResource(R.drawable.carlink_ic_search_hands_free), null, Modifier.size(if (car) 72.dp else 48.dp),
                tint = scheme.primary)
            Text(stringResource(R.string.carlink_wheel_key_waiting), style = MaterialTheme.typography.headlineMedium,
                color = scheme.onSurface, textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Text(stringResource(R.string.carlink_wheel_key_waiting_for, stringResource(action.label)),
                style = MaterialTheme.typography.titleMedium, color = scheme.primary, textAlign = TextAlign.Center)
            Text(pluralStringResource(R.plurals.carlink_wheel_key_seconds, remaining, remaining),
                style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            Text(stringResource(R.string.carlink_reglink_key_waiting_note), style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
            Spacer(Modifier.height(dimens.targetGap))
            GlassButton(stringResource(R.string.carlink_reglink_key_leave), onClear, icon = R.drawable.carlink_ic_close)
            GlassButton(stringResource(R.string.carlink_wheel_key_cancel), onCancel, icon = R.drawable.carlink_ic_close)
        }
    }
}

/** "Previous · 65", "Key 99" for a code without a known name, or "Left to the stereo". */
@Composable
private fun reglinkCodeLabel(code: Int?): String {
    if (code == null) return stringResource(R.string.carlink_reglink_key_unassigned)
    val known = ReglinkButton.of(code)
    return if (known != null) stringResource(R.string.carlink_reglink_key_value, stringResource(reglinkButtonLabel(known)), code)
    else stringResource(R.string.carlink_reglink_key_unnamed, code)
}

@StringRes
private fun reglinkButtonLabel(button: ReglinkButton): Int = when (button) {
    ReglinkButton.PREVIOUS -> R.string.carlink_wheel_action_previous
    ReglinkButton.NEXT -> R.string.carlink_wheel_action_next
    ReglinkButton.PLAY -> R.string.carlink_wheel_action_play
    ReglinkButton.PAUSE -> R.string.carlink_wheel_action_pause
    ReglinkButton.PLAY_PAUSE -> R.string.carlink_wheel_action_play_pause
    ReglinkButton.VOICE -> R.string.carlink_wheel_action_voice
    ReglinkButton.PHONE -> R.string.carlink_reglink_button_phone
    ReglinkButton.HANG_UP -> R.string.carlink_wheel_action_hang_up
    ReglinkButton.VOLUME_UP -> R.string.carlink_reglink_button_volume_up
    ReglinkButton.VOLUME_DOWN -> R.string.carlink_reglink_button_volume_down
    ReglinkButton.MODE -> R.string.carlink_reglink_button_mode
}
