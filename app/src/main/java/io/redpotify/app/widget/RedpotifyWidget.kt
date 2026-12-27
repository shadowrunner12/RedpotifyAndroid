package io.redpotify.app.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import io.redpotify.app.MainActivity
import io.redpotify.app.RedpotifyApp

class RedpotifyWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext as? RedpotifyApp
        val state = app?.container?.playerController?.uiState?.value
        val title = state?.currentTrack?.name ?: "Redpotify"
        val artist = state?.currentTrack?.artistDisplay ?: "Tap to play music"
        val isPlaying = state?.isPlaying == true

        provideContent {
            WidgetContent(title = title, artist = artist, isPlaying = isPlaying)
        }
    }

    @Composable
    private fun WidgetContent(title: String, artist: String, isPlaying: Boolean) {
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(ColorProvider(Color(0xFF0A0A0C)))
                .cornerRadius(18.dp)
                .padding(14.dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "REDPOTIFY",
                style = TextStyle(
                    color = ColorProvider(Color(0xFFE50914)),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            )
            Text(
                text = title,
                maxLines = 1,
                style = TextStyle(
                    color = ColorProvider(Color.White),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            )
            Text(
                text = artist,
                maxLines = 1,
                style = TextStyle(
                    color = ColorProvider(Color(0xFFB0B0BA)),
                    fontSize = 12.sp
                )
            )
            Row(
                modifier = GlanceModifier.fillMaxWidth().padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "⏮",
                    modifier = GlanceModifier
                        .clickable(actionRunCallback<WidgetPrevAction>())
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    style = TextStyle(color = ColorProvider(Color.White), fontSize = 18.sp)
                )
                Spacer(GlanceModifier.width(8.dp))
                Text(
                    text = if (isPlaying) "⏸" else "▶",
                    modifier = GlanceModifier
                        .background(ColorProvider(Color(0xFFE50914)))
                        .cornerRadius(20.dp)
                        .clickable(actionRunCallback<WidgetPlayPauseAction>())
                        .padding(horizontal = 18.dp, vertical = 6.dp),
                    style = TextStyle(color = ColorProvider(Color.White), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                )
                Spacer(GlanceModifier.width(8.dp))
                Text(
                    text = "⏭",
                    modifier = GlanceModifier
                        .clickable(actionRunCallback<WidgetNextAction>())
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    style = TextStyle(color = ColorProvider(Color.White), fontSize = 18.sp)
                )
            }
        }
    }
}

class WidgetPlayPauseAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? RedpotifyApp ?: return
        app.container.playerController.togglePlayPause()
        RedpotifyWidget().update(context, glanceId)
    }
}

class WidgetNextAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? RedpotifyApp ?: return
        app.container.playerController.skipNext()
        RedpotifyWidget().update(context, glanceId)
    }
}

class WidgetPrevAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? RedpotifyApp ?: return
        app.container.playerController.skipPrevious()
        RedpotifyWidget().update(context, glanceId)
    }
}

class RedpotifyWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = RedpotifyWidget()
}
