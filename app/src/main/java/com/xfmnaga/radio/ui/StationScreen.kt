package com.xfmnaga.radio.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xfmnaga.radio.NowPlaying
import com.xfmnaga.radio.Playback
import com.xfmnaga.radio.Updater
import com.xfmnaga.radio.R
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** How often the Icecast status endpoint is polled while the stream is active. */
private const val TRACK_MAX_LINES = 3

@Composable
fun StationScreen() {
    val state by Playback.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var elapsedSeconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.startedAtMillis) {
        val startedAt = state.startedAtMillis
        if (startedAt == null) {
            elapsedSeconds = 0
            return@LaunchedEffect
        }
        while (true) {
            elapsedSeconds = ((System.currentTimeMillis() - startedAt) / 1000L).toInt().coerceAtLeast(0)
            delay(500)
        }
    }

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    // Checks the latest GitHub Release once per launch and offers a newer build.
    UpdatePrompt()

    val onTogglePlayback = {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        Playback.toggle()
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .stationBackground(),
    ) {
        val brandUnit = maxWidth

        // Oversized watermark X, exactly like the page background mark.
        Text(
            text = "X",
            color = Color.White.copy(alpha = 0.07f),
            fontSize = (brandUnit.value * 0.58f).sp,
            fontWeight = FontWeight.Black,
            letterSpacing = (-0.08f).em,
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset(x = brandUnit * 0.12f, y = -(brandUnit * 0.16f)),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState()),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 720.dp)
                    .align(Alignment.CenterHorizontally)
                    .padding(horizontal = 20.dp),
            ) {
                Spacer(Modifier.height(18.dp))
                TopBar(playing = state.playing)
                Spacer(Modifier.height(30.dp))
                Text(
                    text = "LIVE FROM THE HEART OF BICOL",
                    color = Color.White.copy(alpha = 0.74f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 2.2.sp,
                )
                Spacer(Modifier.height(14.dp))
                HeroTitle()
                Spacer(Modifier.height(26.dp))
                PlayerCard(
                    state = state,
                    elapsedSeconds = elapsedSeconds,
                    onToggle = onTogglePlayback,
                )
                Spacer(Modifier.height(28.dp))
            }
        }
    }
}

private fun Modifier.stationBackground(): Modifier = drawWithCache {
    val base = Brush.linearGradient(
        colors = listOf(Color(0xFFEC1231), Color(0xFFD40024), Color(0xFF9B0018)),
        start = Offset(size.width * 0.72f, 0f),
        end = Offset(size.width * 0.28f, size.height),
    )
    val glowTop = Brush.radialGradient(
        colors = listOf(Color(0xFFFF5570), Color.Transparent),
        center = Offset(size.width * 0.88f, -size.height * 0.12f),
        radius = size.width * 0.95f,
    )
    val glowBottom = Brush.radialGradient(
        colors = listOf(Color(0xFFA3001C).copy(alpha = 1f), Color.Transparent),
        center = Offset(-size.width * 0.1f, size.height * 1.05f),
        radius = size.width * 0.9f,
    )
    onDrawBehind {
        drawRect(base)
        drawRect(glowTop)
        drawRect(glowBottom)
    }
}

@Composable
private fun TopBar(playing: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Image(
            painter = painterResource(R.drawable.xfm_x),
            contentDescription = "X FM Naga",
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(14.dp)),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        )
        LiveChip(playing = playing)
    }
}

@Composable
private fun LiveChip(playing: Boolean) {
    val transition = rememberInfiniteTransition(label = "live")
    val dotAlpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "dot",
    )

    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (playing) Color.White else Color.White.copy(alpha = 0.14f))
            .border(
                width = 1.dp,
                color = if (playing) Color.White else Color.White.copy(alpha = 0.28f),
                shape = CircleShape,
            )
            .padding(horizontal = 13.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .alpha(if (playing) dotAlpha else 1f)
                .clip(CircleShape)
                .background(if (playing) XfmRed else Color.White),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "LIVE",
            color = if (playing) XfmRed else Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 1.8.sp,
        )
    }
}

@Composable
private fun HeroTitle() {
    val lines = remember { listOf("Naga City's", "One & Only", "Hit Music Station") }
    val measurer = rememberTextMeasurer()

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val availableWidthPx = with(density) { maxWidth.toPx() }
        val outlineWidth = with(density) { 2.dp.toPx() }

        // Shrink until every headline line fits on one line, like the web clamp() does.
        val titleSize = remember(availableWidthPx) {
            var candidate = 46
            while (candidate > 20) {
                val style = TextStyle(
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-0.02f).em,
                    fontSize = candidate.sp,
                )
                val fits = lines.all { line ->
                    measurer.measure(
                        text = line.uppercase(),
                        style = style,
                        maxLines = 1,
                        softWrap = false,
                    ).size.width <= availableWidthPx
                }
                if (fits) break
                candidate -= 1
            }
            candidate
        }

        Column {
            lines.forEachIndexed { index, line ->
                val outlined = index == lines.lastIndex && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                Text(
                    text = line.uppercase(),
                    color = Color.White,
                    maxLines = 1,
                    softWrap = false,
                    style = TextStyle(
                        fontSize = titleSize.sp,
                        lineHeight = (titleSize * 0.93f).sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = (-0.02f).em,
                        drawStyle = if (outlined) Stroke(width = outlineWidth) else null,
                    ),
                )
            }
        }
    }
}

@Composable
private fun PlayerCard(
    state: Playback.State,
    elapsedSeconds: Int,
    onToggle: () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val compact = maxWidth < 420.dp
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(28.dp),
            color = Color.White,
            shadowElevation = 24.dp,
        ) {
            if (compact) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Artwork(playing = state.playing, size = 132.dp)
                    Spacer(Modifier.height(16.dp))
                    PlayerDetails(state, elapsedSeconds, onToggle)
                }
            } else {
                Row(
                    modifier = Modifier.padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Artwork(playing = state.playing, size = 160.dp)
                    Spacer(Modifier.width(20.dp))
                    PlayerDetails(state, elapsedSeconds, onToggle)
                }
            }
        }
    }
}

@Composable
private fun Artwork(playing: Boolean, size: androidx.compose.ui.unit.Dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(20.dp))
            .background(Color.White)
            .border(1.dp, XfmInk.copy(alpha = 0.08f), RoundedCornerShape(20.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.xfm_logo),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(0.82f),
        )
        EqualizerBadge(
            playing = playing,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(7.dp),
        )
    }
}

@Composable
private fun EqualizerBadge(playing: Boolean, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "eq")
    val bars = (0 until 5).map { index ->
        transition.animateFloat(
            initialValue = 3f,
            targetValue = 10f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = 700 + index * 90,
                    easing = LinearEasing,
                ),
                repeatMode = RepeatMode.Reverse,
                initialStartOffset = StartOffset(index * 80),
            ),
            label = "bar$index",
        )
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(7.dp))
            .background(XfmRed)
            .padding(horizontal = 5.dp, vertical = 4.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        bars.forEach { bar ->
            val animated by bar
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height((if (playing) animated else 3f).dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White),
            )
        }
    }
}

/**
 * Looks for a newer GitHub Release when the app opens. Android always shows its own installer
 * confirmation for a sideloaded self-update, so this only decides when to hand the APK over.
 */
@Composable
private fun UpdatePrompt() {
    val context = LocalContext.current
    var update by remember { mutableStateOf<Updater.Update?>(null) }
    LaunchedEffect(Unit) { update = Updater.check(context) }

    val pending = update ?: return
    AlertDialog(
        onDismissRequest = { update = null },
        title = { Text("Update available") },
        text = { Text("X FM Naga ${pending.versionName} is ready to install.") },
        confirmButton = {
            TextButton(
                onClick = {
                    if (Updater.canInstall(context)) {
                        Updater.install(context, pending.apk)
                    } else {
                        Updater.openInstallPermissionSettings(context)
                    }
                    update = null
                },
            ) { Text("Install") }
        },
        dismissButton = {
            TextButton(onClick = { update = null }) { Text("Later") }
        },
    )
}

@Composable
private fun PlayerDetails(
    state: Playback.State,
    elapsedSeconds: Int,
    onToggle: () -> Unit,
) {
    // The service polls the station and publishes the track, so the line keeps updating (and
    // reaches Android Auto) even when this screen is not running.
    val nowPlaying by NowPlaying.title.collectAsStateWithLifecycle()

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(XfmRed)
                    .padding(horizontal = 9.dp, vertical = 4.dp),
            ) {
                Text(
                    text = "ON AIR",
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.6.sp,
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = formatTime(elapsedSeconds),
                color = XfmInkSoft,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
            )
        }

        Spacer(Modifier.height(8.dp))
        Text(
            text = "X FM Naga City, Philippines",
            color = XfmInk,
            fontSize = 20.sp,
            fontWeight = FontWeight.Black,
        )
        val track = nowPlaying.takeIf { state.active }
        Spacer(Modifier.height(4.dp))
        // The status line doubles as the now-playing line: it shows the current track while the
        // stream is active and falls back to the playback status otherwise. Both use the same quiet
        // style, and long titles wrap up to TRACK_MAX_LINES before they are ellipsized.
        Text(
            text = track ?: state.status,
            color = XfmInkSoft,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            maxLines = TRACK_MAX_LINES,
            overflow = TextOverflow.Ellipsis,
        )

        Spacer(Modifier.height(16.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            PlayButton(state = state, onClick = onToggle)
            VolumeControls(modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun VolumeControls(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val audioManager = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVolume = remember(audioManager) {
        audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    }
    var volume by remember(audioManager) {
        mutableFloatStateOf(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat())
    }
    val muted by Playback.muted.collectAsStateWithLifecycle()

    // Follow changes made with the hardware volume keys while the screen is visible.
    DisposableEffect(audioManager) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                volume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
            }
        }
        context.contentResolver.registerContentObserver(
            Settings.System.CONTENT_URI,
            true,
            observer,
        )
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val muteLabel = if (muted) "Unmute" else "Mute"
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(XfmInk.copy(alpha = 0.06f))
                .clickable(role = Role.Button, onClickLabel = muteLabel, onClick = Playback::toggleMute),
            contentAlignment = Alignment.Center,
        ) {
            SpeakerIcon(muted = muted)
        }

        Slider(
            value = volume,
            onValueChange = { next ->
                volume = next
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next.roundToInt(), 0)
            },
            valueRange = 0f..maxVolume.toFloat(),
            colors = SliderDefaults.colors(
                thumbColor = XfmRed,
                activeTrackColor = XfmRed,
                inactiveTrackColor = XfmInk.copy(alpha = 0.12f),
            ),
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SpeakerIcon(muted: Boolean) {
    Canvas(modifier = Modifier.size(15.dp)) {
        val w = size.width
        val h = size.height

        val speaker = Path().apply {
            moveTo(w * 0.08f, h * 0.38f)
            lineTo(w * 0.30f, h * 0.38f)
            lineTo(w * 0.56f, h * 0.14f)
            lineTo(w * 0.56f, h * 0.86f)
            lineTo(w * 0.30f, h * 0.62f)
            lineTo(w * 0.08f, h * 0.62f)
            close()
        }
        drawPath(speaker, XfmInk)

        if (muted) {
            drawLine(
                color = XfmInk,
                start = Offset(w * 0.66f, h * 0.30f),
                end = Offset(w * 0.96f, h * 0.70f),
                strokeWidth = 1.4.dp.toPx(),
                cap = StrokeCap.Round,
            )
        } else {
            drawArc(
                color = XfmInk,
                startAngle = -50f,
                sweepAngle = 100f,
                useCenter = false,
                topLeft = Offset(w * 0.56f - w * 0.22f, h * 0.5f - w * 0.22f),
                size = androidx.compose.ui.geometry.Size(w * 0.44f, w * 0.44f),
                style = Stroke(width = 1.3.dp.toPx(), cap = StrokeCap.Round),
            )
            drawArc(
                color = XfmInk,
                startAngle = -50f,
                sweepAngle = 100f,
                useCenter = false,
                topLeft = Offset(w * 0.56f - w * 0.42f, h * 0.5f - w * 0.42f),
                size = androidx.compose.ui.geometry.Size(w * 0.84f, w * 0.84f),
                style = Stroke(width = 1.3.dp.toPx(), cap = StrokeCap.Round),
            )
        }
    }
}

@Composable
private fun PlayButton(state: Playback.State, onClick: () -> Unit) {
    val label = when {
        state.active -> "Pause the live stream"
        state.failed -> "Retry the live stream"
        else -> "Play the live stream"
    }

    Box(
        modifier = Modifier
            .size(60.dp)
            .clip(CircleShape)
            .background(XfmRed)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        when {
            state.connecting || state.buffering -> CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                color = Color.White,
                strokeWidth = 2.5.dp,
            )

            state.playing -> Canvas(modifier = Modifier.size(26.dp)) {
                val barWidth = size.width * 0.17f
                val radius = CornerRadius(size.width * 0.05f, size.width * 0.05f)
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(size.width * 0.26f, 0f),
                    size = Size(barWidth, size.height),
                    cornerRadius = radius,
                )
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(size.width * 0.57f, 0f),
                    size = Size(barWidth, size.height),
                    cornerRadius = radius,
                )
            }

            else -> Canvas(modifier = Modifier.size(26.dp)) {
                val path = Path().apply {
                    moveTo(size.width * 0.22f, size.height * 0.03f)
                    lineTo(size.width * 0.22f, size.height * 0.97f)
                    lineTo(size.width * 0.94f, size.height * 0.5f)
                    close()
                }
                drawPath(path, Color.White)
            }
        }
    }
}

private fun formatTime(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    val minutes = safe / 60
    val seconds = safe % 60
    return "%02d:%02d".format(minutes, seconds)
}
