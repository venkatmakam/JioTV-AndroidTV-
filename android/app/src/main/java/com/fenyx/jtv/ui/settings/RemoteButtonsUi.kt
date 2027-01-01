package com.fenyx.jtv.ui.settings

import com.fenyx.jtv.i18n.text
import com.fenyx.jtv.i18n.UiText
import com.fenyx.jtv.R
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.fenyx.jtv.data.AssignResult
import com.fenyx.jtv.data.KeySpec
import com.fenyx.jtv.data.RemoteAction
import com.fenyx.jtv.data.RemoteKeyMap
import com.fenyx.jtv.data.RemoteKeys
import com.fenyx.jtv.data.SettingsManager
import com.fenyx.jtv.theme.FormFactor
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JText
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.components.JtvClickable
import com.fenyx.jtv.ui.components.KeyHint
import com.fenyx.jtv.ui.components.textStyle
import kotlinx.coroutines.launch

/** Who sees "Remote buttons": TV, or a phone/tablet with a hardware keyboard or D-pad attached. */
@Composable
internal fun remoteButtonsAvailable(): Boolean {
    if (Jtv.isTv) return true
    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    return cfg.keyboard != android.content.res.Configuration.KEYBOARD_NOKEYS ||
        cfg.navigation == android.content.res.Configuration.NAVIGATION_DPAD
}

/** Value shown on the Settings row. */
@Composable
internal fun remoteProfileLabel(map: RemoteKeyMap): String =
    stringResource(map.matchingProfile()?.labelRes ?: R.string.remote_custom)

private val ACTION_GROUPS: List<Pair<Int, List<RemoteAction>>> = listOf(
    R.string.remote_group_quick_channels to listOf(
        RemoteAction.Controls,
        RemoteAction.QuickMenu,
        RemoteAction.PreviousChannel,
        RemoteAction.Favourite,
        RemoteAction.Guide,
        RemoteAction.Catchup,
        RemoteAction.ChannelList,
        RemoteAction.Options,
        RemoteAction.ChannelUp,
        RemoteAction.ChannelDown,
        RemoteAction.NumberEntry,
        RemoteAction.Search,
    ),
    R.string.remote_group_playback to listOf(
        RemoteAction.PlayPause,
        RemoteAction.GoLive,
    ),
    R.string.remote_group_audio_picture to listOf(
        RemoteAction.Language,
        RemoteAction.Quality,
        RemoteAction.Aspect,
        RemoteAction.VoiceBoost,
        RemoteAction.Sleep,
        RemoteAction.Mute,
        RemoteAction.VolumeUp,
        RemoteAction.VolumeDown,
    ),
)

private sealed interface RemoteSheet {
    data object None : RemoteSheet
    data class AddButton(val action: RemoteAction) : RemoteSheet
    data class ReplaceToggle(val action: RemoteAction, val spec: KeySpec, val owner: RemoteAction) : RemoteSheet
}

/**
 * Settings → Remote → Customize remote buttons.
 *
 * Two-column layout on TV/tablet:
 * - Column 1: All customisable actions grouped by purpose (Previous channel near the top).
 * - Column 2: Details and individually editable mapped buttons (Hold toggle + Remove + Add button).
 * Profile, Up-arrow direction, Channel number wait and Reset live in the parent Remote category.
 */
@Composable
internal fun RemoteButtonsScreen(modifier: Modifier, onClose: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { SettingsManager(context) }
    val scope = rememberCoroutineScope()
    val c = Jtv.colors
    val isTv = Jtv.isTv
    val twoColumn = isTv || Jtv.form == FormFactor.Tablet
    val map by settings.remoteKeyMapFlow.collectAsState(initial = RemoteKeys.Default)

    var selected by remember { mutableStateOf(RemoteAction.Controls) }
    var mobileDetail by remember { mutableStateOf<RemoteAction?>(null) }
    var sheet by remember { mutableStateOf<RemoteSheet>(RemoteSheet.None) }
    var detailFocused by remember { mutableStateOf(false) }
    var focusDetailToken by remember { mutableIntStateOf(0) }
    var focusLeftToken by remember { mutableIntStateOf(0) }

    val leftListState = rememberLazyListState()
    val leftRequesters = remember { RemoteAction.entries.associateWith { FocusRequester() } }
    val detailFirstFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        if (isTv) {
            withFrameNanos { }
            runCatching { leftRequesters[selected]?.requestFocus() }
        }
    }
    LaunchedEffect(focusDetailToken) {
        if (focusDetailToken > 0) {
            withFrameNanos { }
            runCatching { detailFirstFocus.requestFocus() }
        }
    }
    LaunchedEffect(focusLeftToken) {
        if (focusLeftToken > 0) {
            withFrameNanos { }
            runCatching { leftRequesters[selected]?.requestFocus() }
        }
    }

    BackHandler(enabled = sheet == RemoteSheet.None) {
        when {
            !twoColumn && mobileDetail != null -> mobileDetail = null
            twoColumn && isTv && detailFocused -> focusLeftToken++
            else -> onClose()
        }
    }

    fun save(m: RemoteKeyMap) = scope.launch {
        if (m.sameAs(RemoteKeys.Default)) settings.resetRemoteKeyMap() else settings.setRemoteKeyMap(m)
    }

    fun returnToLeft() {
        if (twoColumn) focusLeftToken++ else mobileDetail = null
    }

    fun toggleHold(action: RemoteAction, spec: KeySpec) {
        when (val r = map.toggleHold(action, spec)) {
            is AssignResult.Done -> save(r.map)
            is AssignResult.Conflict -> sheet = RemoteSheet.ReplaceToggle(action, spec, r.owner)
            AssignResult.Locked, AssignResult.SystemKey, AssignResult.AlreadySet -> Unit
        }
    }

    fun removeOne(action: RemoteAction, spec: KeySpec) {
        save(map.remove(action, spec))
        if (twoColumn && isTv) focusDetailToken++
    }

    val gutter = when (Jtv.form) { FormFactor.Tv -> 48.dp; FormFactor.Tablet -> 32.dp; else -> 16.dp }
    Column(
        modifier.fillMaxSize().background(c.bg).padding(horizontal = gutter, vertical = if (isTv) 27.dp else 8.dp),
    ) {
        val headerAction = if (!twoColumn) mobileDetail else null
        JText(
            if (headerAction != null) stringResource(headerAction.labelRes) else stringResource(R.string.settings_remote),
            if (isTv) 28.sp else 24.sp,
            weight = FontWeight.Bold,
        )
        Text(
            stringResource(R.string.remote_intro),
            style = textStyle(if (isTv) 16.sp else 15.sp),
            color = c.t2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(14.dp))

        if (twoColumn) {
            Row(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                // Column 1: Setup + grouped actions
                LazyColumn(
                    state = leftListState,
                    modifier = Modifier
                        .width(if (isTv) 320.dp else 260.dp)
                        .fillMaxHeight()
                        .focusRestorer()
                        .onPreviewKeyEvent { ev ->
                            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (ev.key) {
                                Key.DirectionLeft -> true
                                Key.DirectionRight -> {
                                    focusDetailToken++
                                    true
                                }
                                else -> false
                            }
                        },
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    ACTION_GROUPS.forEach { (groupTitleRes, actions) ->
                        item(key = "sec:$groupTitleRes") { SettingsSection(stringResource(groupTitleRes)) }
                        items(actions, key = { "a:${it.id}" }) { action ->
                            val hasDefaultOk = action == RemoteAction.Controls
                            val count = map.keysFor(action).size + if (hasDefaultOk) 1 else 0
                            LeftRow(
                                label = stringResource(action.labelRes),
                                badge = if (hasDefaultOk && count == 1) stringResource(R.string.remote_key_ok)
                                else if (count > 0) count.toString() else "–",
                                selected = selected == action,
                                requester = leftRequesters.getValue(action),
                                onFocused = { selected = action },
                                onClick = {
                                    selected = action
                                    focusDetailToken++
                                },
                            )
                        }
                    }
                }

                // Subtle vertical divider
                Box(Modifier.width(1.dp).fillMaxHeight().background(c.line.copy(alpha = 0.6f)))

                // Column 2: Mapped buttons for the selected action
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .onFocusChanged { detailFocused = it.hasFocus },
                ) {
                    ActionDetailPane(
                        action = selected,
                        keys = map.keysFor(selected),
                        defaultKeys = RemoteKeys.Default.keysFor(selected),
                        firstFocus = detailFirstFocus,
                        onLeftEdge = ::returnToLeft,
                        onToggleHold = { spec -> toggleHold(selected, spec) },
                        onRemove = { spec -> removeOne(selected, spec) },
                        onAdd = { sheet = RemoteSheet.AddButton(selected) },
                        onResetAction = {
                            save(map.resetAction(selected))
                            if (isTv) focusDetailToken++
                        },
                    )
                }
            }
        } else {
            // Compact phone portrait fallback (hardware keyboard attached)
            val detail = mobileDetail
            if (detail != null) {
                ActionDetailPane(
                    action = detail,
                    keys = map.keysFor(detail),
                    defaultKeys = RemoteKeys.Default.keysFor(detail),
                    firstFocus = detailFirstFocus,
                    onLeftEdge = { mobileDetail = null },
                    onToggleHold = { spec -> toggleHold(detail, spec) },
                    onRemove = { spec -> removeOne(detail, spec) },
                    onAdd = { sheet = RemoteSheet.AddButton(detail) },
                    onResetAction = { save(map.resetAction(detail)) },
                )
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    ACTION_GROUPS.forEach { (groupTitleRes, actions) ->
                        item(key = "sec:$groupTitleRes") { SettingsSection(stringResource(groupTitleRes)) }
                        items(actions, key = { "a:${it.id}" }) { action ->
                            val keys = map.keysFor(action)
                            val okLabel = stringResource(R.string.remote_key_ok)
                            val valueText = when {
                                action == RemoteAction.Controls && keys.isEmpty() -> okLabel
                                action == RemoteAction.Controls -> (listOf(okLabel) + keys.map { it.label.text() }).joinToString(", ")
                                keys.isEmpty() -> stringResource(R.string.remote_not_set)
                                else -> keys.map { it.label.text() }.joinToString(", ")
                            }
                            SettingsRow(
                                label = stringResource(action.labelRes),
                                value = valueText,
                                description = null,
                                destructive = false,
                                modifier = Modifier,
                            ) { mobileDetail = action }
                        }
                    }
                }
            }
        }

        if (isTv) {
            Spacer(Modifier.height(8.dp))
            KeyHint(
                if (detailFocused) {
                    listOf(
                        stringResource(R.string.settings_hint_ok_key) to stringResource(R.string.settings_hint_change),
                        stringResource(R.string.common_back) to stringResource(R.string.remote_hint_actions),
                    )
                } else {
                    listOf(
                        stringResource(R.string.settings_hint_ok_key) to stringResource(R.string.remote_hint_edit),
                        stringResource(R.string.common_back) to stringResource(R.string.remote_hint_back),
                    )
                }
            )
        }
    }

    when (val s = sheet) {
        RemoteSheet.None -> Unit
        is RemoteSheet.AddButton -> AddButtonDialog(
            action = s.action,
            map = map,
            onSave = { spec, replace ->
                when (val r = map.assign(s.action, spec, replace = replace)) {
                    is AssignResult.Done -> {
                        save(r.map)
                        sheet = RemoteSheet.None
                        if (twoColumn && isTv) focusDetailToken++
                    }
                    AssignResult.AlreadySet -> sheet = RemoteSheet.None
                    is AssignResult.Conflict, AssignResult.Locked, AssignResult.SystemKey -> Unit
                }
            },
            onDismiss = { sheet = RemoteSheet.None },
        )
        is RemoteSheet.ReplaceToggle -> ConfirmDialog(
            title = stringResource(R.string.remote_replace_title, stringResource(s.owner.labelRes)),
            message = stringResource(
                R.string.remote_replace_message,
                s.spec.copy(hold = !s.spec.hold).label.text(),
                stringResource(s.action.labelRes),
            ),
            confirm = stringResource(R.string.remote_replace),
            onConfirm = {
                (map.toggleHold(s.action, s.spec, replace = true) as? AssignResult.Done)?.let { save(it.map) }
                sheet = RemoteSheet.None
            },
            onDismiss = { sheet = RemoteSheet.None },
        )
    }
}

@Composable
private fun LeftRow(
    label: String,
    badge: String,
    selected: Boolean,
    requester: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    val c = Jtv.colors
    val isTv = Jtv.isTv
    JtvClickable(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (isTv) 44.dp else 48.dp)
            .focusRequester(requester)
            .onFocusChanged { if (it.hasFocus) onFocused() },
        container = if (selected) c.s2 else Color.Transparent,
    ) { focused ->
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp).align(Alignment.CenterStart),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                style = textStyle(if (isTv) 16.sp else 15.sp, if (selected || focused) FontWeight.SemiBold else FontWeight.Normal),
                color = if (focused) c.invTx else if (selected) c.tx else c.t2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (badge.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    badge,
                    style = textStyle(13.sp).copy(fontFeatureSettings = "tnum"),
                    color = if (focused) c.invTx.copy(alpha = 0.75f) else if (selected) c.t2 else c.t3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ActionDetailPane(
    action: RemoteAction,
    keys: List<KeySpec>,
    defaultKeys: List<KeySpec>,
    firstFocus: FocusRequester,
    onLeftEdge: () -> Unit,
    onToggleHold: (KeySpec) -> Unit,
    onRemove: (KeySpec) -> Unit,
    onAdd: () -> Unit,
    onResetAction: () -> Unit,
) {
    val c = Jtv.colors
    val isTv = Jtv.isTv
    val hasDefaultOk = action == RemoteAction.Controls
    val totalCount = keys.size + if (hasDefaultOk) 1 else 0
    val canReset = keys.toSet() != defaultKeys.toSet()
    val backToLeftMod = Modifier.onPreviewKeyEvent { ev ->
        if (isTv && ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionLeft) {
            onLeftEdge()
            true
        } else false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 16.dp),
    ) {
        JText(stringResource(action.labelRes), if (isTv) 22.sp else 20.sp, weight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            if (totalCount == 0) stringResource(R.string.remote_not_set)
            else pluralStringResource(R.plurals.remote_button_count, totalCount, totalCount),
            style = textStyle(15.sp),
            color = c.t2,
        )
        Spacer(Modifier.height(16.dp))

        if (keys.isEmpty() && !hasDefaultOk) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(c.s1)
                    .border(1.dp, c.line, RoundedCornerShape(8.dp))
                    .padding(horizontal = 16.dp, vertical = 18.dp),
            ) {
                Text(stringResource(R.string.remote_no_button), style = textStyle(16.sp), color = c.t2)
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (hasDefaultOk) {
                    // Built-in preferred trigger for Player controls (always stays active).
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(c.s1)
                            .border(1.dp, c.acc.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            JText(stringResource(R.string.remote_key_ok), 17.sp, weight = FontWeight.SemiBold)
                            Text(
                                stringResource(R.string.remote_controls_default_desc),
                                style = textStyle(13.sp),
                                color = c.t2,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(c.acc.copy(alpha = 0.16f))
                                .border(1.dp, c.acc, RoundedCornerShape(6.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(
                                stringResource(R.string.remote_default_badge),
                                style = textStyle(14.sp, FontWeight.SemiBold),
                                color = c.acc,
                                maxLines = 1,
                            )
                        }
                    }
                }
                keys.forEachIndexed { idx, spec ->
                    val holdLocked = RemoteKeys.isLockedTap(spec.code)
                    val firstInRowMod = if (idx == 0) Modifier.focusRequester(firstFocus) else Modifier
                    MappedButtonRow(
                        spec = spec,
                        holdLocked = holdLocked,
                        leftControlModifier = firstInRowMod.then(backToLeftMod),
                        onToggleHold = { onToggleHold(spec) },
                        onRemove = { onRemove(spec) },
                    )
                }
            }
        }

        Spacer(Modifier.height(18.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            JtvButton(
                text = stringResource(R.string.remote_add_button),
                onClick = onAdd,
                icon = Icons.Default.Add,
                primary = true,
                modifier = (if (keys.isEmpty()) Modifier.focusRequester(firstFocus) else Modifier).then(backToLeftMod),
            )
            if (canReset) {
                JtvButton(
                    text = stringResource(R.string.remote_reset_action),
                    onClick = onResetAction,
                )
            }
        }

        Spacer(Modifier.height(20.dp))
        Text(
            stringResource(R.string.remote_note),
            style = textStyle(14.sp),
            color = c.t3,
        )
    }
}

@Composable
private fun MappedButtonRow(
    spec: KeySpec,
    holdLocked: Boolean,
    leftControlModifier: Modifier,
    onToggleHold: () -> Unit,
    onRemove: () -> Unit,
) {
    val c = Jtv.colors
    val buttonName = RemoteKeys.buttonLabel(spec.code, spec.scan).text()
    val modeLabel = stringResource(if (spec.hold) R.string.remote_hold_toggle else R.string.remote_single_press)
    val holdValue = stringResource(if (spec.hold) R.string.remote_hold_state_on else R.string.remote_hold_state_off)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(c.s1)
            .border(1.dp, c.line, RoundedCornerShape(8.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            JText(buttonName, 17.sp, weight = FontWeight.SemiBold)
            Text(
                if (holdLocked) stringResource(R.string.remote_hold_locked_desc) else modeLabel,
                style = textStyle(13.sp),
                color = c.t2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (holdLocked) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .border(1.dp, c.line, RoundedCornerShape(6.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(
                    stringResource(R.string.remote_hold_chip, holdValue),
                    style = textStyle(14.sp, FontWeight.SemiBold),
                    color = c.t3,
                    maxLines = 1,
                )
            }
        } else {
            JtvClickable(
                onClick = onToggleHold,
                modifier = leftControlModifier
                    .heightIn(min = 38.dp)
                    .border(
                        1.dp,
                        if (spec.hold) c.acc else c.line,
                        RoundedCornerShape(6.dp),
                    ),
                container = if (spec.hold) c.acc.copy(alpha = 0.16f) else Color.Transparent,
                focusedContainer = c.inv,
            ) { focused ->
                Text(
                    stringResource(R.string.remote_hold_chip, holdValue),
                    style = textStyle(14.sp, FontWeight.SemiBold),
                    color = when {
                        focused -> c.invTx
                        spec.hold -> c.acc
                        else -> c.tx
                    },
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }
        }

        JtvClickable(
            onClick = onRemove,
            modifier = (if (holdLocked) leftControlModifier else Modifier)
                .heightIn(min = 38.dp)
                .border(1.dp, c.line, RoundedCornerShape(6.dp)),
            container = Color.Transparent,
            focusedContainer = c.inv,
        ) { focused ->
            Row(
                Modifier.align(Alignment.Center).padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = null,
                    tint = if (focused) c.invTx else c.t2,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    stringResource(R.string.remote_remove_one),
                    style = textStyle(14.sp, FontWeight.SemiBold),
                    color = if (focused) c.invTx else c.tx,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Two-step dialog:
 * 1) Listen for a single key-down (no repeat-based hold guessing, so OK / arrows / CEC remotes work cleanly).
 * 2) Confirm the detected button with a single Hold (long press) toggle and Save/Replace.
 */
@Composable
private fun AddButtonDialog(
    action: RemoteAction,
    map: RemoteKeyMap,
    onSave: (KeySpec, replace: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Jtv.colors
    var captured by remember { mutableStateOf<KeySpec?>(null) }
    var hold by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<UiText?>(null) }
    // Raw keyCode of the just-captured press so its KeyUp doesn't immediately activate Save.
    var swallowUpCode by remember { mutableStateOf<Int?>(null) }

    val listenFocus = remember { FocusRequester() }
    val saveFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }

    val currentSpec = captured
    val holdLocked = currentSpec != null && RemoteKeys.isLockedTap(currentSpec.code)
    val candidate = currentSpec?.copy(hold = if (holdLocked) true else hold)
    val owner = candidate?.let { map.ownerOf(it) }
    val alreadyHere = owner == action
    val conflict = owner != null && !alreadyHere

    LaunchedEffect(currentSpec == null) {
        withFrameNanos { }
        if (currentSpec == null) {
            runCatching { listenFocus.requestFocus() }
        } else {
            runCatching { (if (alreadyHere) cancelFocus else saveFocus).requestFocus() }
        }
    }

    DialogPanel(onDismiss, width = 560.dp) {
        if (currentSpec == null) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .focusRequester(listenFocus)
                    .focusable()
                    .onPreviewKeyEvent { e ->
                        val n = e.nativeKeyEvent
                        val code = n.keyCode
                        val down = e.type == KeyEventType.KeyDown
                        when {
                            RemoteKeys.isBack(code) -> {
                                if (!down) onDismiss()
                                true
                            }
                            RemoteKeys.isSystem(code) -> {
                                if (down && n.repeatCount == 0) {
                                    note = UiText.of(R.string.remote_system, RemoteKeys.buttonLabel(code, n.scanCode))
                                }
                                false
                            }
                            down && n.repeatCount == 0 -> {
                                val spec = KeySpec.of(code, n.scanCode, hold = false)
                                val lockedTap = RemoteKeys.isLockedTap(spec.code)
                                captured = spec
                                hold = lockedTap
                                note = null
                                swallowUpCode = code
                                true
                            }
                            else -> true
                        }
                    },
            ) {
                Text(stringResource(action.labelRes), style = textStyle(22.sp, FontWeight.Bold), color = c.tx)
                Spacer(Modifier.height(14.dp))
                Text(stringResource(R.string.remote_press), style = textStyle(20.sp, FontWeight.SemiBold), color = c.acc)
                Spacer(Modifier.height(6.dp))
                Text(
                    note?.text() ?: stringResource(R.string.remote_listen_hint),
                    style = textStyle(15.sp),
                    color = if (note != null) c.acc else c.t2,
                )
                Spacer(Modifier.height(22.dp))
                JtvButton(stringResource(R.string.common_cancel), onDismiss)
            }
        } else {
            val btnName = RemoteKeys.buttonLabel(currentSpec.code, currentSpec.scan).text()
            val holdValue = stringResource(if (candidate!!.hold) R.string.remote_hold_state_on else R.string.remote_hold_state_off)
            Column(
                Modifier
                    .fillMaxWidth()
                    .onPreviewKeyEvent { e ->
                        val n = e.nativeKeyEvent
                        val sw = swallowUpCode
                        if (sw != null && n.keyCode == sw) {
                            if (e.type == KeyEventType.KeyUp) swallowUpCode = null
                            true
                        } else if (RemoteKeys.isBack(n.keyCode)) {
                            if (e.type == KeyEventType.KeyUp) onDismiss()
                            true
                        } else false
                    },
            ) {
                Text(stringResource(action.labelRes), style = textStyle(22.sp, FontWeight.Bold), color = c.tx)
                Spacer(Modifier.height(14.dp))

                Text(stringResource(R.string.remote_detected), style = textStyle(13.sp, FontWeight.SemiBold), color = c.t3)
                Spacer(Modifier.height(2.dp))
                Text(btnName, style = textStyle(24.sp, FontWeight.Bold), color = c.tx)
                Spacer(Modifier.height(16.dp))

                // Single Hold toggle (locked On for OK and arrow keys)
                if (holdLocked) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(c.s2)
                            .border(1.dp, c.line, RoundedCornerShape(8.dp))
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.remote_hold_toggle), style = textStyle(16.sp, FontWeight.SemiBold), color = c.tx)
                            Text(stringResource(R.string.remote_hold_locked_desc), style = textStyle(13.sp), color = c.t2)
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(holdValue, style = textStyle(15.sp, FontWeight.Bold), color = c.acc)
                    }
                } else {
                    JtvClickable(
                        onClick = { hold = !hold },
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, if (hold) c.acc else c.line, RoundedCornerShape(8.dp)),
                        container = if (hold) c.acc.copy(alpha = 0.12f) else c.s2,
                        focusedContainer = c.inv,
                    ) { focused ->
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).align(Alignment.CenterStart),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.remote_hold_toggle),
                                    style = textStyle(16.sp, FontWeight.SemiBold),
                                    color = if (focused) c.invTx else c.tx,
                                )
                                Text(
                                    stringResource(R.string.remote_hold_toggle_desc),
                                    style = textStyle(13.sp),
                                    color = if (focused) c.invTx.copy(alpha = 0.8f) else c.t2,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        when {
                                            focused && hold -> c.invTx
                                            focused -> c.invTx.copy(alpha = 0.2f)
                                            hold -> c.acc
                                            else -> c.line
                                        }
                                    )
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    holdValue,
                                    style = textStyle(14.sp, FontWeight.Bold),
                                    color = when {
                                        focused && hold -> c.inv
                                        focused -> c.invTx
                                        hold -> c.accTx
                                        else -> c.t2
                                    },
                                )
                            }
                        }
                    }
                }

                if (alreadyHere) {
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.remote_already_here), style = textStyle(14.sp), color = c.t2)
                } else if (conflict && owner != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.remote_conflict_inline, stringResource(owner.labelRes)),
                        style = textStyle(14.sp, FontWeight.SemiBold),
                        color = c.acc,
                    )
                }

                Spacer(Modifier.height(22.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!alreadyHere) {
                        JtvButton(
                            text = stringResource(if (conflict) R.string.remote_replace else R.string.common_save),
                            onClick = { onSave(candidate, conflict) },
                            primary = true,
                            modifier = Modifier.focusRequester(saveFocus),
                        )
                    }
                    JtvButton(
                        text = stringResource(R.string.remote_try_again),
                        onClick = {
                            captured = null
                            hold = false
                            note = null
                            swallowUpCode = null
                        },
                    )
                    JtvButton(
                        text = stringResource(R.string.common_cancel),
                        onClick = onDismiss,
                        modifier = if (alreadyHere) Modifier.focusRequester(cancelFocus) else Modifier,
                    )
                }
            }
        }
    }
}
