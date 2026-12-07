package app.musicremote.media

import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import app.musicremote.data.ArtworkRepository
import app.musicremote.net.ConnState
import app.musicremote.net.ConnectionManager
import app.musicremote.protocol.PlayState
import app.musicremote.protocol.RepeatMode
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * A Media3 Player that plays nothing locally: it mirrors the computer's state and forwards commands.
 *
 * The playlist is [previous placeholder, current track, next placeholder] so the system shows working
 * previous/next buttons; seeking to index 0 or 2 becomes previtem/nextitem on the computer.
 * Device info is REMOTE with 0..[VOLUME_STEPS], so hardware volume keys change the computer's volume.
 */
@UnstableApi
class RemotePlayer(
    private val connection: ConnectionManager,
    private val artwork: ArtworkRepository,
) : SimpleBasePlayer(Looper.getMainLooper()) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        scope.launch {
            combine(connection.state, connection.status, connection.volume, artwork.nowPlaying) { _, _, _, _ -> }
                .collect { invalidateState() }
        }
    }

    override fun getState(): State {
        val conn = connection.state.value
        val st = connection.status.value
        val connected = conn is ConnState.Connected
        val b = State.Builder()
            .setDeviceInfo(DEVICE_INFO)
            .setDeviceVolume(toSteps(connection.volume.value))

        if (!connected || st == null || !st.hasTrack) {
            return b.setAvailableCommands(Player.Commands.Builder().addAll(
                Player.COMMAND_GET_DEVICE_VOLUME, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA,
            ).build())
                .setPlaybackState(Player.STATE_IDLE)
                .setPlaylist(emptyList())
                .build()
        }

        val art = artwork.nowPlaying.value?.takeIf { it.itemId == st.itemId }
        val metadata = MediaMetadata.Builder()
            .setTitle(st.title)
            .setArtist(st.artist)
            .setAlbumTitle(st.album)
            .setGenre(st.genre)
            .setDisplayTitle(st.title)
            .setSubtitle(listOfNotNull(st.artist, st.album).joinToString(" — "))
            .apply { art?.let { setArtworkData(it.bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER) } }
            .build()
        val current = MediaItemData.Builder("track-${st.itemId}-${st.title}")
            .setMediaItem(MediaItem.Builder().setMediaId("item:${st.itemId}").setMediaMetadata(metadata).build())
            .setMediaMetadata(metadata)
            .setDurationUs(st.totalMs?.let { it * 1000 } ?: C.TIME_UNSET)
            .setIsSeekable(st.totalMs != null)
            .build()

        val playing = st.state == PlayState.PLAYING
        val positionMs = st.totalMs?.let { t -> t - (st.remainingMs ?: t) }?.coerceAtLeast(0) ?: 0
        val position = if (playing) {
            val elapsed = SystemClock.elapsedRealtime() - st.receivedAtMs
            PositionSupplier.getExtrapolating(positionMs + elapsed, 1f)
        } else {
            PositionSupplier.getConstant(positionMs)
        }

        return b.setAvailableCommands(COMMANDS)
            .setPlaylist(listOf(placeholder("prev"), current, placeholder("next")))
            .setCurrentMediaItemIndex(1)
            .setContentPositionMs(position)
            .setPlaybackState(if (st.state == PlayState.STOPPED) Player.STATE_ENDED else Player.STATE_READY)
            .setPlayWhenReady(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            .setShuffleModeEnabled(st.shuffle)
            .setRepeatMode(
                when (st.repeat) {
                    RepeatMode.OFF -> Player.REPEAT_MODE_OFF
                    RepeatMode.ONE -> Player.REPEAT_MODE_ONE
                    RepeatMode.ALL -> Player.REPEAT_MODE_ALL
                },
            )
            .build()
    }

    private fun placeholder(id: String) = MediaItemData.Builder(id)
        .setMediaItem(MediaItem.Builder().setMediaId(id).build())
        .build()

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        val playing = connection.status.value?.state == PlayState.PLAYING
        if (playWhenReady != playing) connection.playPause()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        when {
            mediaItemIndex == 2 -> connection.next()
            mediaItemIndex == 0 -> connection.previous()
            positionMs != C.TIME_UNSET -> connection.seek(positionMs)
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int): ListenableFuture<*> {
        connection.setVolume(fromSteps(deviceVolume))
        return Futures.immediateVoidFuture()
    }

    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        connection.setVolume(fromSteps(toSteps(connection.volume.value) + 1))
        return Futures.immediateVoidFuture()
    }

    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        connection.setVolume(fromSteps(toSteps(connection.volume.value) - 1))
        return Futures.immediateVoidFuture()
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        connection.setShuffle(shuffleModeEnabled)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        connection.setRepeat(
            when (repeatMode) {
                Player.REPEAT_MODE_ONE -> RepeatMode.ONE
                Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                else -> RepeatMode.OFF
            },
        )
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleRelease(): ListenableFuture<*> {
        scope.cancel()
        return Futures.immediateVoidFuture()
    }

    companion object {
        const val VOLUME_STEPS = 20

        private val DEVICE_INFO = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE)
            .setMinVolume(0)
            .setMaxVolume(VOLUME_STEPS)
            .build()

        private val COMMANDS = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SET_SHUFFLE_MODE,
            Player.COMMAND_SET_REPEAT_MODE,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_GET_METADATA,
            Player.COMMAND_GET_DEVICE_VOLUME,
            Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
        ).build()

        fun toSteps(percent: Int) = VolumeSteps.toSteps(percent, VOLUME_STEPS)
        fun fromSteps(steps: Int) = VolumeSteps.fromSteps(steps, VOLUME_STEPS)
    }
}

/** Maps Music's 0–100 volume onto the coarser steps the system volume panel and keys use. */
object VolumeSteps {
    fun toSteps(percent: Int, steps: Int) = Math.round(percent.coerceIn(0, 100) * steps / 100f)
    fun fromSteps(step: Int, steps: Int) = (step.coerceIn(0, steps) * 100) / steps
}
