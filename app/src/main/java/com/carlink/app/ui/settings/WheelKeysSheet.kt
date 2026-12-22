package com.carlink.app.ui.settings

import android.view.KeyEvent
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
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
import com.carlink.app.ui.flow.FlowSegmented
import com.carlink.app.ui.premium.GlassButton
import com.carlink.app.ui.premium.GlassCard
import com.carlink.app.ui.theme.CarLinkTokens
import com.carlink.core.connection.ReglinkKeyLearning
import com.carlink.core.settings.ReglinkButton
import com.carlink.core.settings.ReglinkKeyMap
import com.carlink.core.settings.WheelAction
import com.carlink.core.settings.WheelKeys
import com.carlink.core.settings.WheelMediaLearning
import kotlinx.coroutines.delay

/** How long Learn waits for a button. */
internal const val WHEEL_LEARN_SECONDS = 15

/** Which button map [WheelKeysSheet] edits on a Reglink head unit. */
internal enum class WheelKeyTab { REGLINK, ANDROID }

/** The Reglink button map (Reglink head units only), edited in [WheelKeysSheet]'s Reglink tab. */
internal class ReglinkKeySettings(
    val keys: Map<WheelAction, Int>,
    /** True while the map is still the built-in default (`UnifiedSettings.reglinkKeys == null`). */
    val isDefault: Boolean,
    val onChange: (Map<WheelAction, Int>) -> Unit,
    val onReset: () -> Unit,
)

/**
 * Settings › Car › Steering-wheel buttons: one row per [WheelAction] with its learned key and a
 * Learn button, and Reset. Learn accepts keys delivered to the window, to a media session or as the
 * stereo's key broadcasts.
 *
 * On a Reglink head unit [reglink] is set and the sheet gains a Reglink buttons | Android keys tab
 * pair: Reglink's own key codes (learnt by binding the Reglink key service) and the Android key
 * events used by a rotary knob, remote or key broadcast. Reglink's own codes are not Android keys.
 */
@Composable
internal fun WheelKeysSheet(
    keys: Map<WheelAction, Int>,
    onChange: (Map<WheelAction, Int>) -> Unit,
    onDismiss: () -> Unit,
    initialLearning: WheelAction? = null,
    reglink: ReglinkKeySettings? = null,
    initialTab: WheelKeyTab = if (reglink != null) WheelKeyTab.REGLINK else WheelKeyTab.ANDROID,
) {
    var learning by rememberSaveable { mutableStateOf(initialLearning) }
    var timedOut by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf(if (reglink == null) WheelKeyTab.ANDROID else initialTab) }
    val activeTab = if (reglink == null) WheelKeyTab.ANDROID else tab
    val reglinkTab = reglink?.takeIf { activeTab == WheelKeyTab.REGLINK }
    val gap = CarLinkTokens.dimens.targetGap
    SettingsSheet(onDismiss) {
        val action = learning
        if (action != null) {
            // Alone in the sheet, so Cancel stays in view on a 600dp-tall head unit.
            LearnPanel(action,
                onKey = { code ->
                    val reg = reglinkTab
                    if (reg != null) reg.onChange(ReglinkKeyMap.assign(reg.keys, action, code))
                    else onChange(WheelKeys.assign(keys, action, code))
                    learning = null
                },
                onTimeout = { learning = null; timedOut = true },
                onCancel = { learning = null },
                reglink = reglinkTab != null,
                onClear = reglinkTab?.let { reg -> { reg.onChange(ReglinkKeyMap.clear(reg.keys, action)); learning = null } })
            return@SettingsSheet
        }
        SheetTitle(stringResource(R.string.carlink_wheel_keys),
            stringResource(when {
                reglinkTab != null -> R.string.carlink_reglink_keys_sheet_body
                reglink != null -> R.string.carlink_wheel_keys_android_body_reglink
                else -> R.string.carlink_wheel_keys_sheet_body
            }),
            nextConnection = true)
        if (reglink != null) {
            Spacer(Modifier.height(gap))
            FlowSegmented(
                listOf(WheelKeyTab.REGLINK to stringResource(R.string.carlink_wheel_keys_tab_reglink),
                    WheelKeyTab.ANDROID to stringResource(R.string.carlink_wheel_keys_tab_android)),
                activeTab, { next -> tab = next; timedOut = false })
        }
        if (timedOut) {
            Spacer(Modifier.height(gap))
            Text(stringResource(R.string.carlink_wheel_key_timed_out), style = MaterialTheme.typography.bodyMedium,
                color = CarLinkTokens.colors.warning, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        Spacer(Modifier.height(gap))
        val learn: (WheelAction) -> Unit = { timedOut = false; learning = it }
        GlassGroup {
            WheelAction.entries.forEachIndexed { index, a ->
                if (index > 0) GroupDivider()
                if (reglinkTab != null) {
                    SettingsRow(stringResource(a.label), value = reglinkCodeLabel(reglinkTab.keys[a]), icon = a.icon,
                        onClick = { learn(a) }, role = Role.Button) {
                        GlassButton(stringResource(R.string.carlink_reglink_key_learn), { learn(a) })
                    }
                } else {
                    SettingsRow(stringResource(a.label), value = keyLabel(keys[a]), icon = a.icon, onClick = { learn(a) },
                        role = Role.Button, description = a.detail?.let { stringResource(it) }) {
                        GlassButton(stringResource(R.string.carlink_wheel_key_learn), { learn(a) })
                    }
                }
            }
        }
        Spacer(Modifier.height(CarLinkTokens.dimens.gutter))
        if (reglinkTab != null) {
            GlassButton(stringResource(R.string.carlink_reglink_key_reset), { if (!reglinkTab.isDefault) reglinkTab.onReset() },
                Modifier.alpha(if (reglinkTab.isDefault) 0.4f else 1f), icon = R.drawable.carlink_ic_restart_alt)
        } else {
            GlassButton(stringResource(R.string.carlink_wheel_key_reset), { if (keys.isNotEmpty()) onChange(emptyMap()) },
                Modifier.alpha(if (keys.isEmpty()) 0.4f else 1f), icon = R.drawable.carlink_ic_restart_alt)
        }
    }
}

/**
 * "Press a button on the steering wheel…" with a countdown and Cancel. Takes the focus so key
 * events reach it; a key counts on its release, and only when its press also came here (so the
 * Enter that pressed Learn is not learnt). Back cancels (it is the key learnt for the Back action); volume, Home and Power pass on.
 *
 * With [reglink] the press is a Reglink key code from the Reglink key service (or the Mazda CANBox)
 * instead of an Android key event, and [onClear] offers "Leave to the stereo" to unmap it.
 */
@Composable
internal fun LearnPanel(
    action: WheelAction,
    onKey: (Int) -> Unit,
    onTimeout: () -> Unit,
    onCancel: () -> Unit,
    reglink: Boolean = false,
    onClear: (() -> Unit)? = null,
) {
    val dimens = CarLinkTokens.dimens
    val scheme = MaterialTheme.colorScheme
    val car = isCar
    val focus = remember { FocusRequester() }
    var remaining by remember(action, reglink) { mutableIntStateOf(WHEEL_LEARN_SECONDS) }
    var pressed by remember(action) { mutableIntStateOf(KeyEvent.KEYCODE_UNKNOWN) }
    var learned by remember(action) { mutableStateOf(false) }
    val context = LocalContext.current
    val acceptKey by rememberUpdatedState<(Int) -> Unit> { code ->
        if (!learned) {
            learned = true
            onKey(code)
        }
    }
    val timeout by rememberUpdatedState(onTimeout)
    LifecycleResumeEffect(action, reglink) {
        val listener = if (reglink) ReglinkKeyLearning.listen(context, remaining * 1000L) { acceptKey(it) }
        else WheelMediaLearning.listen(context, remaining * 1000L) { acceptKey(it) }
        onPauseOrDispose { listener.close() }
    }
    // Predictive back (Android 13+) hands the car's Back button over as a back gesture, never as a key event:
    // for the Back action that is the button being learnt; for the others it cancels, as the key does.
    BackHandler { if (!reglink && action == WheelAction.BACK) acceptKey(KeyEvent.KEYCODE_BACK) else onCancel() }
    LaunchedEffect(action, reglink) {
        if (!reglink) runCatching { focus.requestFocus() }
        while (remaining > 0) { delay(1_000); remaining-- }
        timeout()
    }
    val cardModifier = Modifier.fillMaxWidth().testTag(LEARN_PANEL_TAG)
    val keyboardModifier = if (reglink) cardModifier else cardModifier.focusRequester(focus).focusable().onPreviewKeyEvent { event ->
        val native = event.nativeKeyEvent
        val code = native.keyCode
        val down = native.action == KeyEvent.ACTION_DOWN
        when {
            code == KeyEvent.KEYCODE_BACK -> { if (!down) { if (action == WheelAction.BACK) acceptKey(code) else onCancel() }; true }
            !WheelKeys.canLearn(action, code) -> false
            down -> { if (native.repeatCount == 0) pressed = code; true }
            native.action == KeyEvent.ACTION_UP && code == pressed -> {
                pressed = KeyEvent.KEYCODE_UNKNOWN
                if (!native.isCanceled) acceptKey(code)
                true
            }
            else -> true
        }
    }
    GlassCard(
        keyboardModifier,
        contentPadding = PaddingValues(if (car) 40.dp else 24.dp),
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (car) 14.dp else 10.dp)) {
            Icon(painterResource(R.drawable.carlink_ic_search_hands_free), null, Modifier.size(if (car) 72.dp else 48.dp),
                tint = scheme.primary)
            Text(stringResource(R.string.carlink_wheel_key_waiting), style = MaterialTheme.typography.headlineMedium,
                color = scheme.onSurface, textAlign = TextAlign.Center, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Text(stringResource(R.string.carlink_wheel_key_waiting_for, stringResource(action.label)),
                style = MaterialTheme.typography.titleMedium, color = scheme.primary, textAlign = TextAlign.Center)
            Text(pluralStringResource(R.plurals.carlink_wheel_key_seconds, remaining, remaining),
                style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            Text(stringResource(if (reglink) R.string.carlink_reglink_key_waiting_note else R.string.carlink_wheel_key_waiting_note),
                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
            Spacer(Modifier.height(dimens.targetGap))
            if (reglink && onClear != null) {
                GlassButton(stringResource(R.string.carlink_reglink_key_leave), onClear, icon = R.drawable.carlink_ic_close)
            }
            GlassButton(stringResource(R.string.carlink_wheel_key_cancel), onCancel, icon = R.drawable.carlink_ic_close)
        }
    }
}

internal const val LEARN_PANEL_TAG = "wheel-learn"

@get:StringRes
internal val WheelAction.label: Int
    get() = when (this) {
        WheelAction.VOICE -> R.string.carlink_wheel_action_voice
        WheelAction.ANSWER -> R.string.carlink_wheel_action_answer
        WheelAction.HANG_UP -> R.string.carlink_wheel_action_hang_up
        WheelAction.PLAY_PAUSE -> R.string.carlink_wheel_action_play_pause
        WheelAction.PLAY -> R.string.carlink_wheel_action_play
        WheelAction.PAUSE -> R.string.carlink_wheel_action_pause
        WheelAction.NEXT -> R.string.carlink_wheel_action_next
        WheelAction.PREVIOUS -> R.string.carlink_wheel_action_previous
        WheelAction.LEFT -> R.string.carlink_wheel_action_left
        WheelAction.RIGHT -> R.string.carlink_wheel_action_right
        WheelAction.UP -> R.string.carlink_wheel_action_up
        WheelAction.DOWN -> R.string.carlink_wheel_action_down
        WheelAction.SELECT -> R.string.carlink_wheel_action_select
        WheelAction.BACK -> R.string.carlink_wheel_action_back
        WheelAction.HOME -> R.string.carlink_wheel_action_home
        WheelAction.CARLINK -> R.string.carlink_wheel_action_carlink
    }

@get:StringRes
internal val WheelAction.detail: Int?
    get() = when (this) {
        WheelAction.VOICE -> R.string.carlink_wheel_action_voice_detail
        WheelAction.LEFT -> R.string.carlink_wheel_action_left_detail
        WheelAction.RIGHT -> R.string.carlink_wheel_action_right_detail
        WheelAction.BACK -> R.string.carlink_wheel_action_back_detail
        WheelAction.HOME -> R.string.carlink_wheel_action_home_detail
        WheelAction.CARLINK -> R.string.carlink_wheel_action_carlink_detail
        else -> null
    }

@get:DrawableRes
internal val WheelAction.icon: Int
    get() = when (this) {
        WheelAction.VOICE -> R.drawable.carlink_ic_mic
        WheelAction.ANSWER -> R.drawable.carlink_ic_call
        WheelAction.HANG_UP -> R.drawable.carlink_ic_call_end
        WheelAction.PLAY_PAUSE -> R.drawable.carlink_ic_play_pause
        WheelAction.PLAY -> R.drawable.carlink_ic_play_arrow
        WheelAction.PAUSE -> R.drawable.carlink_ic_pause_circle
        WheelAction.NEXT -> R.drawable.carlink_ic_skip_next
        WheelAction.PREVIOUS -> R.drawable.carlink_ic_skip_previous
        WheelAction.LEFT, WheelAction.BACK -> R.drawable.carlink_ic_arrow_back
        WheelAction.RIGHT -> R.drawable.carlink_ic_arrow_forward
        WheelAction.UP -> R.drawable.carlink_ic_expand_less
        WheelAction.DOWN -> R.drawable.carlink_ic_expand_more
        WheelAction.SELECT -> R.drawable.carlink_ic_check_circle
        WheelAction.HOME -> R.drawable.carlink_ic_home
        WheelAction.CARLINK -> R.drawable.carlink_ic_link
    }

/** "MEDIA_NEXT · 87", "Key 312" for a vendor code Android has no name for, or "Not set". */
@Composable
private fun keyLabel(code: Int?): String {
    if (code == null) return stringResource(R.string.carlink_settings_not_set)
    val name = KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
    return if (name.all(Char::isDigit)) stringResource(R.string.carlink_wheel_key_unnamed, code)
    else stringResource(R.string.carlink_wheel_key_value, name, code)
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
