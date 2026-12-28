package com.fenyx.jtv.ui.player

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import com.fenyx.jtv.R
import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.data.CustomPlaylist
import com.fenyx.jtv.data.JioApiClient
import com.fenyx.jtv.data.Net
import com.fenyx.jtv.data.SettingsManager
import com.fenyx.jtv.data.shownNo
import com.fenyx.jtv.player.JioExoPlayerFactory
import com.fenyx.jtv.player.JioLoadErrorHandlingPolicy
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.ChannelPlate
import com.fenyx.jtv.ui.components.JText
import com.fenyx.jtv.ui.components.JtvClickable
import com.fenyx.jtv.ui.components.KeyHint
import com.fenyx.jtv.ui.components.numberStyle
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.main.MainViewModel
import com.fenyx.jtv.ui.main.groupLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lightweight 2-screen (side-by-side) or 4-screen (2×2 grid) multiscreen viewer for Android TV.
 * Each occupied tile runs its own capped-480p ExoPlayer instance with a small buffer; audio follows
 * the focused tile unless the user mutes/pins it.
 */
@Composable
fun MultiScreenScreen(
    initialChannelId: String,
    initialGroup: String?,
    mainViewModel: MainViewModel,
    onOpenSingle: (Channel, String?) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val settings = remember(context) { SettingsManager(context) }
    val scope = rememberCoroutineScope()
    val c = Jtv.colors

    val layoutCount by settings.multiscreenCountFlow.collectAsState(initial = SettingsManager.MULTISCREEN_DEFAULT)
    val preferredLang by settings.defaultLanguageFlow.collectAsState(initial = "hi")
    val hardwareOnly by settings.hardwareDecoderFlow.collectAsState(initial = true)
    val allChannels by mainViewModel.displayChannels.collectAsState()
    val groups by mainViewModel.groups.collectAsState()
    val favoriteOrder by mainViewModel.favoriteOrder.collectAsState()
    val catPrefs by mainViewModel.categoryPrefs.collectAsState()

    val slots = remember { mutableStateListOf<Channel?>(null, null, null, null) }
    val retryTokens = remember { mutableStateListOf(0, 0, 0, 0) }
    val errorFlags = remember { mutableStateListOf(false, false, false, false) }
    var initialized by remember { mutableStateOf(false) }

    var focusedSlot by remember { mutableIntStateOf(0) }
    var muted by remember { mutableStateOf(false) }
    var pickerSlot by remember { mutableStateOf<Int?>(null) }
    var menuSlot by remember { mutableStateOf<Int?>(null) }
    var okLongFired by remember { mutableStateOf(false) }

    val gridFocus = remember { FocusRequester() }

    // Seed slot 0 once channels are loaded.
    LaunchedEffect(allChannels, initialChannelId) {
        if (initialized || allChannels.isEmpty()) return@LaunchedEffect
        val ch = allChannels.firstOrNull { it.id == initialChannelId }
            ?: mainViewModel.allChannels.value.firstOrNull { it.id == initialChannelId }
        if (ch != null) {
            slots[0] = ch
            initialized = true
        } else if (initialChannelId.isBlank()) {
            initialized = true
        }
    }

    // Clamp focus and clear hidden slots when switching from 4 → 2 screens.
    LaunchedEffect(layoutCount) {
        if (focusedSlot >= layoutCount) focusedSlot = layoutCount - 1
        if (layoutCount == 2) {
            slots[2] = null
            slots[3] = null
            errorFlags[2] = false
            errorFlags[3] = false
        }
    }

    LaunchedEffect(pickerSlot, menuSlot) {
        if (pickerSlot == null && menuSlot == null) {
            repeat(4) {
                withFrameNanos { }
                if (runCatching { gridFocus.requestFocus(); true }.getOrDefault(false)) return@LaunchedEffect
            }
        }
    }

    fun exitMultiScreen() {
        val target = slots.getOrNull(focusedSlot) ?: slots.take(layoutCount).firstOrNull { it != null }
        if (target != null) onOpenSingle(target, initialGroup) else onBack()
    }

    BackHandler {
        when {
            pickerSlot != null -> pickerSlot = null
            menuSlot != null -> menuSlot = null
            else -> exitMultiScreen()
        }
    }

    fun moveFocus(key: Key) {
        if (layoutCount == 2) {
            if (key == Key.DirectionLeft || key == Key.DirectionRight) {
                focusedSlot = if (focusedSlot == 0) 1 else 0
            }
        } else {
            focusedSlot = when (key) {
                Key.DirectionLeft -> if (focusedSlot % 2 == 1) focusedSlot - 1 else focusedSlot + 1
                Key.DirectionRight -> if (focusedSlot % 2 == 0) focusedSlot + 1 else focusedSlot - 1
                Key.DirectionUp -> if (focusedSlot >= 2) focusedSlot - 2 else focusedSlot + 2
                Key.DirectionDown -> if (focusedSlot < 2) focusedSlot + 2 else focusedSlot - 2
                else -> focusedSlot
            }
        }
    }

    val pickerGroups = remember(groups, favoriteOrder.isEmpty(), catPrefs) {
        buildList {
            add(MainViewModel.GROUP_ALL)
            if (favoriteOrder.isNotEmpty()) add(MainViewModel.GROUP_FAVORITES)
            addAll(groups)
        }.let { catPrefs.arrange(it, MainViewModel.GROUP_ALL) }
    }

    Box(modifier.fillMaxSize().background(Color.Black)) {
        Column(
            Modifier
                .fillMaxSize()
                .focusRequester(gridFocus)
                .focusable()
                .onPreviewKeyEvent { ev ->
                    if (pickerSlot != null || menuSlot != null) return@onPreviewKeyEvent false
                    when (ev.key) {
                        Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown -> {
                            if (ev.type == KeyEventType.KeyDown) moveFocus(ev.key)
                            true
                        }
                        Key.DirectionCenter, Key.Enter -> {
                            when (ev.type) {
                                KeyEventType.KeyDown -> {
                                    if (ev.nativeKeyEvent.repeatCount == 0) {
                                        okLongFired = false
                                    } else if (!okLongFired && (ev.nativeKeyEvent.isLongPress || ev.nativeKeyEvent.repeatCount >= 4)) {
                                        okLongFired = true
                                        menuSlot = focusedSlot
                                    }
                                    true
                                }
                                KeyEventType.KeyUp -> {
                                    if (!okLongFired) {
                                        val ch = slots[focusedSlot]
                                        when {
                                            ch == null -> pickerSlot = focusedSlot
                                            errorFlags[focusedSlot] -> {
                                                errorFlags[focusedSlot] = false
                                                retryTokens[focusedSlot]++
                                            }
                                            else -> onOpenSingle(ch, initialGroup)
                                        }
                                    }
                                    true
                                }
                                else -> false
                            }
                        }
                        Key.Menu -> {
                            if (ev.type == KeyEventType.KeyDown) menuSlot = focusedSlot
                            true
                        }
                        else -> false
                    }
                }
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (layoutCount == 2) {
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (i in 0..1) {
                        MultiScreenTile(
                            index = i,
                            channel = slots[i],
                            focused = focusedSlot == i,
                            audioActive = focusedSlot == i && !muted && slots[i] != null,
                            preferredLang = preferredLang,
                            hardwareOnly = hardwareOnly,
                            retryToken = retryTokens[i],
                            onErrorChanged = { hasErr -> errorFlags[i] = hasErr },
                            onClick = {
                                focusedSlot = i
                                val ch = slots[i]
                                if (ch == null) pickerSlot = i else onOpenSingle(ch, initialGroup)
                            },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                }
            } else {
                for (row in 0..1) {
                    Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (col in 0..1) {
                            val i = row * 2 + col
                            MultiScreenTile(
                                index = i,
                                channel = slots[i],
                                focused = focusedSlot == i,
                                audioActive = focusedSlot == i && !muted && slots[i] != null,
                                preferredLang = preferredLang,
                                hardwareOnly = hardwareOnly,
                                retryToken = retryTokens[i],
                                onErrorChanged = { hasErr -> errorFlags[i] = hasErr },
                                onClick = {
                                    focusedSlot = i
                                    val ch = slots[i]
                                    if (ch == null) pickerSlot = i else onOpenSingle(ch, initialGroup)
                                },
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                        }
                    }
                }
            }

            // Compact bottom hint bar
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KeyHint(
                    listOf(
                        stringResource(R.string.player_key_left_right) to stringResource(R.string.player_multiscreen_hint_move),
                        stringResource(R.string.player_key_ok) to stringResource(
                            if (slots[focusedSlot] == null) R.string.player_multiscreen_add else R.string.player_multiscreen_fullscreen,
                        ),
                        stringResource(R.string.player_key_hold_ok) to stringResource(R.string.player_hint_menu),
                        stringResource(R.string.player_key_back) to stringResource(R.string.player_multiscreen_exit),
                    ),
                    keyColor = c.t2,
                    color = c.t3,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    stringResource(if (layoutCount == 4) R.string.settings_multiscreen_4 else R.string.settings_multiscreen_2),
                    style = textStyle(12.sp, FontWeight.SemiBold),
                    color = c.t2,
                    maxLines = 1,
                )
            }
        }

        // ── Tile action menu (Hold OK) ──
        menuSlot?.let { idx ->
            val ch = slots[idx]
            TileMenuOverlay(
                channel = ch,
                muted = muted,
                layoutCount = layoutCount,
                onFullscreen = {
                    menuSlot = null
                    if (ch != null) onOpenSingle(ch, initialGroup)
                },
                onChange = {
                    menuSlot = null
                    pickerSlot = idx
                },
                onToggleMute = {
                    muted = !muted
                    menuSlot = null
                },
                onSwitchLayout = {
                    val next = if (layoutCount == 2) 4 else 2
                    scope.launch { settings.setMultiscreenCount(next) }
                    menuSlot = null
                },
                onRemove = {
                    slots[idx] = null
                    errorFlags[idx] = false
                    menuSlot = null
                },
                onExit = {
                    menuSlot = null
                    exitMultiScreen()
                },
                onDismiss = { menuSlot = null },
            )
        }

        // ── Compact channel picker for adding/replacing a tile ──
        pickerSlot?.let { idx ->
            MultiScreenPicker(
                groups = pickerGroups,
                resolveGroup = { g -> mainViewModel.getChannelsByGroup(g) },
                onPick = { ch ->
                    slots[idx] = ch
                    errorFlags[idx] = false
                    retryTokens[idx]++
                    focusedSlot = idx
                    pickerSlot = null
                },
                onDismiss = { pickerSlot = null },
            )
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun MultiScreenTile(
    index: Int,
    channel: Channel?,
    focused: Boolean,
    audioActive: Boolean,
    preferredLang: String,
    hardwareOnly: Boolean,
    retryToken: Int,
    onErrorChanged: (Boolean) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Jtv.colors
    val borderColor = if (focused) c.acc else c.line.copy(alpha = 0.55f)
    val borderWidth = if (focused) 3.dp else 1.dp

    Box(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(c.s1)
            .border(borderWidth, borderColor, RoundedCornerShape(8.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        if (channel == null) {
            Column(
                Modifier.align(Alignment.Center).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("+", style = textStyle(32.sp, FontWeight.Light), color = if (focused) c.acc else c.t2)
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.player_multiscreen_add),
                    style = textStyle(15.sp, FontWeight.SemiBold),
                    color = if (focused) c.tx else c.t2,
                )
            }
            return@Box
        }

        val context = LocalContext.current
        var errorText by remember(channel.id, retryToken) { mutableStateOf<String?>(null) }
        var buffering by remember(channel.id, retryToken) { mutableStateOf(true) }
        val genericError = stringResource(R.string.player_multiscreen_tile_error)

        val built = remember(channel.id, retryToken, preferredLang, hardwareOnly) {
            JioExoPlayerFactory.create(
                context = context,
                preferredAudioLang = preferredLang,
                tunneling = false,
                hardwareOnly = hardwareOnly,
                maxBufferSec = 15,
                fastZap = false,
                multiscreen = true,
            )
        }
        val player = built.player

        LaunchedEffect(player, audioActive) {
            player.volume = if (audioActive) 1f else 0f
        }

        DisposableEffect(player) {
            val listener = object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    buffering = playbackState == Player.STATE_BUFFERING
                    if (playbackState == Player.STATE_READY) {
                        errorText = null
                        onErrorChanged(false)
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    buffering = false
                    errorText = genericError
                    onErrorChanged(true)
                }
            }
            player.addListener(listener)
            onDispose {
                player.removeListener(listener)
                player.release()
            }
        }

        LaunchedEffect(player, channel.id, retryToken) {
            buffering = true
            errorText = null
            onErrorChanged(false)
            val sd = withContext(Dispatchers.IO) {
                if (CustomPlaylist.isCustom(channel.channelNumber)) {
                    CustomPlaylist.streamData(context, channel.id, failed = retryToken > 0)
                } else {
                    val auth = SettingsManager(context).authDataFlow.first() ?: return@withContext null
                    JioApiClient.getStreamUrl(context, channel.id, auth).getOrNull()
                }
            }
            if (sd == null) {
                buffering = false
                errorText = genericError
                onErrorChanged(true)
                return@LaunchedEffect
            }
            val httpFactory = OkHttpDataSource.Factory(Net.client)
                .setDefaultRequestProperties(sd.headers)
            val mediaItem = jioMediaItemBuilder(
                sd,
                MediaMetadata.Builder().setTitle(channel.name).build(),
            ).build()
            val mediaSource = if (sd.licenseUrl.startsWith("jwk:")) {
                val jwkJson = sd.licenseUrl.removePrefix("jwk:")
                val drmCallback = LocalMediaDrmCallback(jwkJson.toByteArray(Charsets.UTF_8))
                val drmSessionManager = DefaultDrmSessionManager.Builder()
                    .setUuidAndExoMediaDrmProvider(androidx.media3.common.C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                    .build(drmCallback)
                DefaultMediaSourceFactory(context)
                    .setDataSourceFactory(httpFactory)
                    .setDrmSessionManagerProvider { drmSessionManager }
                    .setLoadErrorHandlingPolicy(JioLoadErrorHandlingPolicy())
                    .createMediaSource(mediaItem)
            } else {
                DefaultMediaSourceFactory(context)
                    .setDataSourceFactory(httpFactory)
                    .setLoadErrorHandlingPolicy(JioLoadErrorHandlingPolicy())
                    .createMediaSource(mediaItem)
            }
            player.setMediaSource(mediaSource)
            player.volume = if (audioActive) 1f else 0f
            player.prepare()
            player.playWhenReady = true
        }

        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    this.player = player
                }
            },
            update = { view -> if (view.player !== player) view.player = player },
            modifier = Modifier.fillMaxSize(),
        )

        // Subtle label pill at bottom-left
        Row(
            Modifier
                .align(Alignment.BottomStart)
                .padding(8.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color.Black.copy(alpha = 0.65f))
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                channel.name,
                style = textStyle(13.sp, FontWeight.SemiBold),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (audioActive) {
                Spacer(Modifier.width(6.dp))
                Text("♪", style = textStyle(13.sp, FontWeight.Bold), color = c.acc)
            }
        }

        if (errorText != null) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.72f)).padding(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    errorText!!,
                    style = textStyle(14.sp, FontWeight.SemiBold),
                    color = c.error,
                    textAlign = TextAlign.Center,
                )
            }
        } else if (buffering) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(stringResource(R.string.player_loading), style = textStyle(11.sp), color = c.t2)
            }
        }
    }
}

@Composable
private fun TileMenuOverlay(
    channel: Channel?,
    muted: Boolean,
    layoutCount: Int,
    onFullscreen: () -> Unit,
    onChange: () -> Unit,
    onToggleMute: () -> Unit,
    onSwitchLayout: () -> Unit,
    onRemove: () -> Unit,
    onExit: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Jtv.colors
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { first.requestFocus() }.getOrNull()
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .width(360.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(c.s1)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (channel != null) {
                JText(channel.name, 18.sp, weight = FontWeight.Bold, modifier = Modifier.padding(start = 12.dp, bottom = 8.dp))
            }
            if (channel != null) {
                OptionRow(stringResource(R.string.player_multiscreen_fullscreen), "", 46.dp, Modifier.focusRequester(first), onFullscreen)
            }
            OptionRow(
                stringResource(if (channel == null) R.string.player_multiscreen_add else R.string.player_multiscreen_change),
                "",
                46.dp,
                if (channel == null) Modifier.focusRequester(first) else Modifier,
                onChange,
            )
            OptionRow(
                stringResource(if (muted) R.string.player_sound_on else R.string.player_sound_off),
                "",
                46.dp,
                onClick = onToggleMute,
            )
            OptionRow(
                stringResource(if (layoutCount == 2) R.string.player_multiscreen_switch_4 else R.string.player_multiscreen_switch_2),
                "",
                46.dp,
                onClick = onSwitchLayout,
            )
            if (channel != null) {
                OptionRow(stringResource(R.string.player_multiscreen_remove), "", 46.dp, onClick = onRemove)
            }
            OptionRow(stringResource(R.string.player_multiscreen_exit), "", 46.dp, onClick = onExit)
        }
    }
}

@Composable
private fun MultiScreenPicker(
    groups: List<String>,
    resolveGroup: (String?) -> List<Channel>,
    onPick: (Channel) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Jtv.colors
    var activeGroup by remember { mutableStateOf(groups.firstOrNull() ?: MainViewModel.GROUP_ALL) }
    val channels = remember(activeGroup) { resolveGroup(activeGroup) }
    val catState = rememberLazyListState()
    val chState = rememberLazyListState()
    val firstCh = remember(activeGroup) { FocusRequester() }
    val catFocus = remember { FocusRequester() }
    var inCategories by remember { mutableStateOf(false) }

    LaunchedEffect(activeGroup, channels.isNotEmpty()) {
        if (!inCategories && channels.isNotEmpty()) {
            repeat(4) {
                withFrameNanos { }
                if (runCatching { firstCh.requestFocus(); true }.getOrDefault(false)) return@LaunchedEffect
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .padding(horizontal = 56.dp, vertical = 32.dp),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(10.dp))
                .background(c.s1)
                .padding(18.dp),
        ) {
            JText(stringResource(R.string.player_multiscreen_pick_title), 22.sp, weight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                LazyColumn(
                    state = catState,
                    modifier = Modifier
                        .width(200.dp)
                        .fillMaxHeight()
                        .focusRequester(catFocus)
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionRight) {
                                inCategories = false
                                runCatching { firstCh.requestFocus() }.getOrNull()
                                true
                            } else false
                        },
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    itemsIndexed(groups, key = { _, g -> g }) { _, g ->
                        val selected = g == activeGroup
                        JtvClickable(
                            onClick = {
                                activeGroup = g
                                inCategories = false
                            },
                            modifier = Modifier.fillMaxWidth().height(38.dp)
                                .onFocusChanged { if (it.hasFocus) { inCategories = true; activeGroup = g } },
                            container = if (selected) c.s2 else Color.Transparent,
                        ) { focused ->
                            Text(
                                groupLabel(g),
                                style = textStyle(15.sp, if (selected || focused) FontWeight.SemiBold else FontWeight.Normal),
                                color = if (focused) c.invTx else if (selected) c.tx else c.t2,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 10.dp),
                            )
                        }
                    }
                }

                LazyColumn(
                    state = chState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionLeft) {
                                inCategories = true
                                runCatching { catFocus.requestFocus() }.getOrNull()
                                true
                            } else false
                        },
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    itemsIndexed(channels, key = { _, ch -> ch.id }) { i, ch ->
                        JtvClickable(
                            onClick = { onPick(ch) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .then(if (i == 0) Modifier.focusRequester(firstCh) else Modifier),
                        ) { focused ->
                            Row(
                                Modifier.align(Alignment.CenterStart).padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    ch.shownNo.takeIf { it > 0 }?.toString().orEmpty(),
                                    style = numberStyle(14.sp),
                                    color = if (focused) c.invTx else c.t2,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.width(44.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                ChannelPlate(ch.logoUrl, 40.dp, 26.dp)
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    ch.name,
                                    style = textStyle(15.sp, FontWeight.SemiBold),
                                    color = if (focused) c.invTx else c.tx,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
