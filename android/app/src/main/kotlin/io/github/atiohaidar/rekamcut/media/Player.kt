package io.github.atiohaidar.rekamcut.media

import android.content.Context
import android.net.Uri
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player.Listener
import androidx.media3.common.Player.STATE_ENDED
import androidx.media3.common.Player.STATE_IDLE
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import io.github.atiohaidar.rekamcut.data.Segment
import io.github.atiohaidar.rekamcut.data.locate

/** Memutar garis waktu sebagai daftar potongan, tanpa menyusun berkas baru. */
@OptIn(UnstableApi::class)
class TimelinePlayer(context: Context, private val uriOf: (String) -> Uri) {
    private val exo = ExoPlayer.Builder(context).build()
    private var loaded: List<Segment> = emptyList()
    var playing by mutableStateOf(false); private set
    var aspect by mutableFloatStateOf(9f / 16f); private set
    var onEnd: () -> Unit = {}
    var onError: (PlaybackException) -> Unit = {}

    init {
        exo.setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true,
        )
        exo.setHandleAudioBecomingNoisy(true)
        exo.addListener(object : Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying || (exo.playWhenReady && exo.playbackState != STATE_ENDED && exo.playbackState != STATE_IDLE)
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == STATE_ENDED && exo.playWhenReady) {
                    exo.playWhenReady = false
                    playing = false
                    onEnd()
                }
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) aspect = size.width * size.pixelWidthHeightRatio / size.height
            }

            override fun onPlayerError(error: PlaybackException) {
                playing = false
                onError(error)
            }
        })
    }

    /** Posisi pada garis waktu. */
    val time: Long
        get() = loaded.take(exo.currentMediaItemIndex).sumOf { it.length } + exo.currentPosition * 1000

    fun show(view: TextureView) = exo.setVideoTextureView(view)
    fun hide(view: TextureView) = exo.clearVideoTextureView(view)

    fun seek(segments: List<Segment>, t: Long) {
        exo.playWhenReady = false
        playing = false
        move(segments, t)
    }

    private fun move(segments: List<Segment>, t: Long) {
        val spot = segments.locate(t) ?: return
        val inside = (spot.source - segments[spot.index].start) / 1000
        if (segments != loaded) {
            loaded = segments
            exo.setMediaItems(segments.map {
                MediaItem.Builder().setUri(uriOf(it.clip)).setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionUs(it.start).setEndPositionUs(it.end).build(),
                ).build()
            }, spot.index, inside)
        } else {
            exo.seekTo(spot.index, inside)
        }
        if (exo.playbackState == STATE_IDLE) exo.prepare()
    }

    /** Selama jari menggeser, gambar boleh mengejar lebih longgar. */
    fun scrub(on: Boolean) = exo.setScrubbingModeEnabled(on)

    fun play(segments: List<Segment>, from: Long) {
        exo.setScrubbingModeEnabled(false)
        move(segments, from)
        playing = true
        exo.playWhenReady = true
    }

    fun pause() {
        exo.playWhenReady = false
        playing = false
    }

    /** Melepas pembaca gambar, karena banyak ponsel hanya punya sedikit. */
    fun rest() {
        pause()
        exo.stop()
    }

    fun release() = exo.release()
}
