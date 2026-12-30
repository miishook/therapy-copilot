package ru.therapycopilot.app.cue

import android.content.Context
import android.content.Intent
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.view.KeyEvent

class CueMediaSession(
    context: Context,
    private val onCue: () -> Unit,
) {
    private val session = MediaSession(context, "therapy-cue")

    init {
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() {
                onCue()
            }

            override fun onPause() {
                onCue()
            }

            override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                val event = if (Build.VERSION.SDK_INT >= 33) {
                    mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                }
                if (event?.action == KeyEvent.ACTION_DOWN && isCueKey(event.keyCode)) {
                    onCue()
                    return true
                }
                return super.onMediaButtonEvent(mediaButtonIntent)
            }
        })
        session.setFlags(
            MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS,
        )
    }

    fun activateAfterProbe() {
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)
                .setState(PlaybackState.STATE_PLAYING, 0L, 1f)
                .build(),
        )
        session.isActive = true
    }

    fun deactivate() {
        session.isActive = false
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(0)
                .setState(PlaybackState.STATE_STOPPED, 0L, 0f)
                .build(),
        )
    }

    fun release() {
        deactivate()
        session.release()
    }

    companion object {
        fun isCueKey(keyCode: Int): Boolean = keyCode == KeyEvent.KEYCODE_MEDIA_PLAY ||
            keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE ||
            keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
            keyCode == KeyEvent.KEYCODE_HEADSETHOOK
    }
}
