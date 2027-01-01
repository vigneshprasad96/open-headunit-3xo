package com.andrerinas.openheadunit.main.bento

import com.andrerinas.openheadunit.main.nebula.NebulaUi
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.app.BaseActivity
import com.andrerinas.openheadunit.carplay.CarPlayLauncher
import com.andrerinas.openheadunit.connection.carkey.topway.TopwayMusicBridge
import com.andrerinas.openheadunit.main.synthwave.Synthwave
import com.andrerinas.openheadunit.utils.AppLog
import com.shilapi.xcertplay.OpenHeadunitBridge

/**
 * Now Playing, full screen (2.6.3), opened from the home's music bar.
 *
 * While CarPlay runs it shows what the iPhone sends over CarPlay itself: the cover, song, artist and
 * album, and the position, moved on every half second between the iPhone's reports. Its buttons go to
 * CarPlay as presses, the way the steering wheel's do. Otherwise it shows the car's Bluetooth music,
 * which carries only the song and artist (no cover, no position), driven through TopWay's Bluetooth app.
 */
class NowPlayingActivity : BaseActivity() {

    companion object {
        private const val TICK_MS = 500L
        private const val CLOCK_TICK_MS = 10_000L

        fun open(context: Context) {
            context.startActivity(Intent(context, NowPlayingActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }


    override val lookChange get() = LookChange.LIVE
    private var nebula = false
    private val main = Handler(Looper.getMainLooper())
    private lateinit var topBar: Synthwave.TopBar
    private lateinit var ambient: ImageView
    private lateinit var ambientShade: View
    private lateinit var art: ImageView
    private lateinit var artIcon: ImageView
    private lateinit var source: TextView
    private lateinit var title: TextView
    private lateinit var artist: TextView
    private lateinit var album: TextView
    private lateinit var progressRow: View
    private lateinit var progress: ProgressBar
    private lateinit var elapsed: TextView
    private lateinit var remaining: TextView
    private lateinit var playIcon: ImageView
    private lateinit var openCarPlay: View

    private var song: OpenHeadunitBridge.Song? = null
    private var stopSong: (() -> Unit)? = null
    private var music: TopwayMusicBridge? = null
    private var shownArt: Bitmap? = null

    private val clockTick = object : Runnable {
        override fun run() {
            topBar.render()
            main.postDelayed(this, CLOCK_TICK_MS)
        }
    }

    /** Moves the progress bar along between the iPhone's position reports. */
    private val progressTick = object : Runnable {
        override fun run() {
            if (renderProgress()) main.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        nebula = setLookContentView(R.layout.activity_nebula_now_playing, R.layout.activity_bento_now_playing)
        findViewById<TextView>(R.id.sw_header_title).setText(R.string.np_header)
        topBar = Synthwave.TopBar(
            clock = findViewById(R.id.sw_header_clock),
            date = null,
            bluetooth = findViewById(R.id.sw_header_bt),
            wifi = findViewById(R.id.sw_header_wifi),
        )
        ambient = findViewById(R.id.np_ambient)
        ambientShade = findViewById(R.id.np_ambient_shade)
        art = findViewById(R.id.np_art)
        artIcon = findViewById(R.id.np_art_icon)
        source = findViewById(R.id.np_source)
        title = findViewById<TextView>(R.id.np_title).apply { isSelected = true } // marquee
        artist = findViewById(R.id.np_artist)
        album = findViewById(R.id.np_album)
        progressRow = findViewById(R.id.np_progress_row)
        progress = findViewById(R.id.np_progress)
        elapsed = findViewById(R.id.np_elapsed)
        remaining = findViewById(R.id.np_remaining)
        playIcon = findViewById(R.id.np_play_icon)
        openCarPlay = findViewById(R.id.np_open)
        if (nebula) NebulaUi.round(art, 34f)

        findViewById<View>(R.id.bento_back).setOnClickListener { finish() }
        findViewById<View>(R.id.np_prev).setOnClickListener { press(-1) }
        findViewById<View>(R.id.np_play).setOnClickListener { press(0) }
        findViewById<View>(R.id.np_next).setOnClickListener { press(1) }
        openCarPlay.setOnClickListener {
            CarPlayLauncher.connect(this)
            finish()
        }
        listOf(R.id.np_prev, R.id.np_play, R.id.np_next, R.id.np_open).forEach {
            BentoUi.addPressFeedback(findViewById(it), focusScale = 1.02f)
        }
    }

    override fun onStart() {
        super.onStart()
        stopSong = OpenHeadunitBridge.observeNowPlaying { next ->
            song = next
            render()
        }
        if (App.provide(this).topwayCallBridge.isAvailable) {
            music = TopwayMusicBridge(this).also {
                it.onChanged = { render() }
                it.attach()
            }
        }
        main.post(clockTick)
        render()
    }

    override fun onStop() {
        stopSong?.invoke()
        stopSong = null
        music?.detach()
        music = null
        main.removeCallbacksAndMessages(null)
        super.onStop()
    }

    private fun carPlay(): Boolean = OpenHeadunitBridge.sessionActive()

    private fun press(direction: Int) {
        val name = when (direction) { -1 -> "previous"; 1 -> "next"; else -> "play/pause" }
        if (carPlay()) {
            val sent = when (direction) {
                -1 -> OpenHeadunitBridge.previous()
                1 -> OpenHeadunitBridge.next()
                else -> OpenHeadunitBridge.playPause()
            }
            AppLog.i("Now Playing: $name to CarPlay (sent=$sent)")
        } else {
            val bluetooth = music ?: return
            when (direction) {
                -1 -> bluetooth.previous()
                1 -> bluetooth.next()
                else -> bluetooth.playPause()
            }
            AppLog.i("Now Playing: $name to the car's Bluetooth music")
        }
    }

    private fun render() {
        if (carPlay()) renderCarPlay() else renderBluetooth()
        main.removeCallbacks(progressTick)
        if (renderProgress()) main.postDelayed(progressTick, TICK_MS)
    }

    private fun renderCarPlay() {
        val now = song?.takeIf { it.hasTrack }
        val info = now?.info
        setTitle(info?.title?.takeIf { it.isNotBlank() } ?: getString(R.string.tv_nothing_playing))
        artist.text = info?.artist.orEmpty()
        setAlbum(info?.album)
        showArt(now?.artwork)
        val app = info?.sourceApp?.trim()?.takeIf { it.isNotEmpty() && !it.contains('.') }
        setSource(listOfNotNull(app, getString(R.string.tv_source_carplay),
            now?.let { getString(if (it.playing) R.string.sw_playing else R.string.sw_paused).removePrefix("● ") }))
        setPlayIcon(if (now?.playing == true) R.drawable.sw_ic_pause else R.drawable.sw_ic_play)
        findViewById<View>(R.id.nb_np_hint)?.visibility = View.GONE
        openCarPlay.visibility = View.VISIBLE
    }

    private fun renderBluetooth() {
        val bluetooth = music
        setTitle(BentoUi.songText(bluetooth?.title).ifBlank { getString(R.string.tv_nothing_playing) })
        artist.text = BentoUi.songText(bluetooth?.artist)
        setAlbum(null)
        showArt(null)
        setSource(listOf(getString(R.string.tv_source_bt)))
        // The unit reports no play state for Bluetooth audio, so one button does both.
        setPlayIcon(R.drawable.sw_ic_play_pause)
        findViewById<TextView>(R.id.nb_np_hint)?.apply {
            val on = App.provide(this@NowPlayingActivity).topwayCallBridge.moduleConnected
            setText(if (on) R.string.nb_bluetooth_music else R.string.nb_connect_for_music)
            visibility = View.VISIBLE
        }
        openCarPlay.visibility = View.GONE
    }

    /** The bar, elapsed and remaining time; true while it should keep moving. */
    private fun renderProgress(): Boolean {
        val now = song?.takeIf { carPlay() && it.hasTrack }
        val duration = now?.durationMillis
        val position = now?.elapsedMillis(SystemClock.elapsedRealtime())
        if (duration == null || position == null) {
            progressRow.visibility = if (nebula) View.GONE else View.INVISIBLE
            return false
        }
        progressRow.visibility = View.VISIBLE
        progress.progress = ((position * 1000L) / duration).toInt().coerceIn(0, 1000)
        elapsed.text = BentoUi.formatTime(position)
        remaining.text = if (nebula) BentoUi.formatTime(duration) else "-" + BentoUi.formatTime(duration - position)
        return now.playing
    }

    private fun setPlayIcon(id: Int) = playIcon.setImageResource(if (nebula) NebulaUi.icon(id) else id)

    /** Sets the title only when it changed: setting it again sends a scrolling title back to the start. */
    private fun setTitle(text: String) {
        if (title.text?.toString() != text) title.text = text
    }

    private fun setAlbum(value: String?) {
        val text = value?.trim().orEmpty()
        album.text = text
        album.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun setSource(parts: List<String>) {
        source.text = (if (nebula) "" else "● ") + parts.filter { it.isNotBlank() }.joinToString(" · ")
    }

    private fun showArt(bitmap: Bitmap?) {
        val usable = bitmap?.takeUnless { it.isRecycled }
        if (usable === shownArt) return
        shownArt = usable
        // 2.6.5: whether a cover reached the screen, and why not, in the drive log.
        AppLog.i("Now Playing: cover " + (usable?.let { "shown ${it.width}x${it.height}" } ?: "none") + " (" +
            (if (carPlay()) "CarPlay, track ${song?.info?.title?.take(40) ?: "-"}, cover id ${song?.info?.artworkTransferId}"
            else "Bluetooth music: TopWay passes no cover") + ")")
        if (usable == null) {
            art.setImageDrawable(null)
            artIcon.visibility = View.VISIBLE
            ambient.setImageDrawable(null)
            ambient.visibility = View.GONE
            ambientShade.visibility = View.GONE
        } else {
            art.setImageBitmap(usable)
            artIcon.visibility = View.GONE
            ambient.setImageDrawable(BentoUi.ambient(this, usable))
            ambient.visibility = View.VISIBLE
            ambientShade.visibility = View.VISIBLE
        }
    }
}
