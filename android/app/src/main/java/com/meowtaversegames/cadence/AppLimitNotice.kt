package com.meowtaversegames.cadence

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Keep the card until the screen is unlocked; count its ten seconds only while visible. */
@Composable
fun AppLimitNotice(delivery: AppLimitDelivery, body: String, active: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val dismiss by rememberUpdatedState(onDismiss)
    DisposableEffect(delivery.token, active) {
        val audio = context.getSystemService(AudioManager::class.java)
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setOnAudioFocusChangeListener { }.build()
        if (active) audio.requestAudioFocus(focus)
        onDispose { if (active) audio.abandonAudioFocusRequest(focus) }
    }
    LaunchedEffect(delivery.token, active) {
        if (active) { delay(10_000); dismiss() }
    }
    Box(Modifier.fillMaxSize().clickable(onClickLabel = "知らせを閉じる", onClick = { dismiss() })
        .safeDrawingPadding().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.fillMaxWidth().homeGlassPlate(LocalHomeColors.current).padding(28.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive },
            verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Text(APP_LIMIT_TITLE, style = MaterialTheme.typography.headlineLarge)
            Text(body, style = MaterialTheme.typography.titleLarge)
        }
    }
}
