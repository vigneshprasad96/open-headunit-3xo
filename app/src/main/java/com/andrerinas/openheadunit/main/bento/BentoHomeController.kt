package com.andrerinas.openheadunit.main.bento

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.main.nebula.NebulaHome
import com.andrerinas.openheadunit.main.nebula.NebulaUi
import com.andrerinas.openheadunit.main.theme.UiTheme
import com.andrerinas.openheadunit.carplay.CarPlayHomeCard
import com.andrerinas.openheadunit.carplay.CarPlayLauncher
import com.shilapi.xcertplay.OpenHeadunitBridge
import com.andrerinas.openheadunit.connection.CommManager
import com.andrerinas.openheadunit.connection.carkey.topway.TopwayBluetooth
import com.andrerinas.openheadunit.connection.carkey.topway.TopwayMusicBridge
import com.andrerinas.openheadunit.connection.carkey.topway.TopwayRadio
import com.andrerinas.openheadunit.main.SettingsActivity
import com.andrerinas.openheadunit.main.synthwave.SynthwaveBackdropView
import com.andrerinas.openheadunit.main.synthwave.Synthwave
import com.andrerinas.openheadunit.main.synthwave.TunerScaleView
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.HomeUiHelper
import com.andrerinas.openheadunit.utils.ToastUtils

/**
 * Everything on the synthwave home except the Android Auto card, which HomeFragment drives itself.
 *
 *  - Top bar: the menu (Android Settings, Head Unit Settings, TopWay's Bluetooth app, CarPlay
 *    settings), time, date, and whether a phone is on the car's Bluetooth and the unit on Wi-Fi.
 *  - Now Playing: Android Auto's song while a phone projects; else the car's radio while it plays;
 *    else the phone's Bluetooth audio; else a hint to connect a phone.
 *  - Apple CarPlay: [CarPlayHomeCard].
 *  - Tiles: More Apps (hold for every app) and Radio, with the tuned frequency on its scale.
 *  - A call on the car's Bluetooth while nothing projects: a call card over the home.
 *    [TopwayForegroundKeeper] brings the home back over the unit's own phone screen.
 */
class BentoHomeController(
    private val root: View,
    private val openAppDrawer: () -> Unit,
    private val openProjection: () -> Unit,
) {
    private companion object {
        const val CLOCK_TICK_MS = 10_000L
        const val PROGRESS_TICK_MS = 1_000L
        const val MENU_ANIM_MS = 160L
        const val DIM_ALPHA = 0.35f
    }

    private val context: Context = root.context
    private val component = App.provide(context)
    /** The Nebula home's own chip and phone tiles (2.8.0); null on the other homes. */
    private val nebula: NebulaHome? = if (root.findViewById<View>(R.id.nb_tiles) != null) NebulaHome(root) else null
    private val commManager = component.commManager
    private val callBridge = component.topwayCallBridge
    private val music = TopwayMusicBridge(context)
    private val radio = TopwayRadio.get(context)
    private val main = Handler(Looper.getMainLooper())

    private val topBar = Synthwave.TopBar(
        clock = root.findViewById(R.id.bento_clock),
        date = root.findViewById(R.id.bento_date),
        bluetooth = root.findViewById(R.id.bento_status_bt),
        wifi = root.findViewById(R.id.bento_status_wifi),
    )
    private val menuButton: View = root.findViewById(R.id.bento_menu_button)
    private val menuScrim: View = root.findViewById(R.id.bento_menu_scrim)
    private val menu: View = root.findViewById(R.id.bento_menu)

    private val musicCard: View = root.findViewById(R.id.bento_music_card)
    private val musicChip: View = root.findViewById(R.id.bento_music_chip)
    private val musicSourceIcon: ImageView = root.findViewById(R.id.bento_music_source_icon)
    private val musicSource: TextView = root.findViewById(R.id.bento_music_source)
    /** A long title scrolls across the card (marquee); [setTitle] keeps it from restarting on every update. */
    private val musicTitle: TextView = root.findViewById<TextView>(R.id.bento_music_title).apply {
        // Nebula's title has two lines and stands still; the others scroll a long one.
        if (root.findViewById<View>(R.id.nb_tiles) == null) {
            // Marquee runs only on a single-line view; single-line drops the theme's capitals, so put them back.
            setSingleLine(true)
            isAllCaps = UiTheme.caps(context)
            isSelected = true
        }
    }
    private val musicArtist: TextView = root.findViewById(R.id.bento_music_artist)
    private val musicState: TextView = root.findViewById(R.id.bento_music_state)
    private val musicArt: ImageView = root.findViewById(R.id.bento_music_art)
    private val musicArtIcon: ImageView = root.findViewById(R.id.bento_music_art_icon)
    private val progressRow: View = root.findViewById(R.id.bento_music_progress_row)
    private val progressBar: ProgressBar = root.findViewById(R.id.bento_music_progress)
    private val elapsed: TextView = root.findViewById(R.id.bento_music_elapsed)
    private val remaining: TextView = root.findViewById(R.id.bento_music_remaining)
    private val musicControls: View = root.findViewById(R.id.bento_music_controls)
    private val prevButton: View = root.findViewById(R.id.bento_music_prev)
    private val playButton: View = root.findViewById(R.id.bento_music_play)
    private val nextButton: View = root.findViewById(R.id.bento_music_next)
    private val playIcon: ImageView = root.findViewById(R.id.bento_music_play_icon)

    private val radioScale: TunerScaleView = root.findViewById(R.id.bento_radio_scale)
    private val radioAm: View = root.findViewById(R.id.bento_radio_am)
    private val radioFm: View = root.findViewById(R.id.bento_radio_fm)
    private val radioLevel: View = root.findViewById(R.id.bento_radio_level)

    /**
     * The radio was turned off from the Now Playing card. The card keeps showing it, switched off,
     * so the same button turns it back on, until the home is left or something else plays.
     */
    private var radioOffFromCard = false

    private val callOverlay: View = root.findViewById(R.id.bento_call_overlay)
    private val callAvatar: TextView = root.findViewById(R.id.bento_call_avatar)
    private val callRing: View = root.findViewById(R.id.bento_call_ring)
    private val callState: TextView = root.findViewById(R.id.bento_call_state)
    private val callName: TextView = root.findViewById(R.id.bento_call_name)
    private val callNumber: TextView = root.findViewById(R.id.bento_call_number)
    private val callChip: TextView = root.findViewById(R.id.bento_call_chip)
    private val callAnswer: View = root.findViewById(R.id.bento_call_answer)
    private val callHangupLabel: TextView = root.findViewById(R.id.bento_call_hangup_label)

    private var lastCallState = TopwayBluetooth.CallState.IDLE
    private val homeListener: () -> Unit = {
        val state = callBridge.callState
        if (state != lastCallState) {
            lastCallState = state
            TopwayForegroundKeeper.onCallStateChanged()
        }
        renderAll()
    }
    private val nowPlayingListener: () -> Unit = { renderMusic() }

    /** What the iPhone plays over CarPlay (2.6.3), from CarPlay itself: cover, position, play state. */
    private var carPlaySong: OpenHeadunitBridge.Song? = null
    private var stopCarPlaySong: (() -> Unit)? = null
    /** The cover and track last written to the drive log (2.6.5), so each change is logged once. */
    private var loggedCover: android.graphics.Bitmap? = null
    private var loggedTitle: String? = null
    private val radioListener: () -> Unit = {
        renderMusic()
        renderRadioTile()
    }

    private val clockTick = object : Runnable {
        override fun run() {
            topBar.render()
            main.postDelayed(this, CLOCK_TICK_MS)
        }
    }

    /** Moves Android Auto's and CarPlay's progress bar along between the phone's reports. */
    private val progressTick = object : Runnable {
        override fun run() {
            if (renderProgress()) main.postDelayed(this, PROGRESS_TICK_MS)
        }
    }

    fun onViewCreated() {
        // Frosted glass under every card, and the grid panels inside them.
        root.findViewById<SynthwaveBackdropView>(R.id.bento_backdrop)?.frost(
            musicCard,
            root.findViewById(R.id.home_primary_card),
            root.findViewById(R.id.carplay_card),
            root.findViewById(R.id.bento_tile_more),
            root.findViewById(R.id.bento_tile_radio),
        )
        root.findViewById<SynthwaveBackdropView>(R.id.bento_call_backdrop)?.fullBlur = true
        // Aurora: no grid panel in Now Playing, and a Sound tile with its own frost.
        root.findViewById<View>(R.id.bento_music_scope)?.let(Synthwave::scope)
        if (nebula == null) Synthwave.scope(root.findViewById(R.id.bento_call_scope))
        root.findViewById<View>(R.id.bento_tile_sound)?.let { sound ->
            root.findViewById<SynthwaveBackdropView>(R.id.bento_backdrop)?.frost(sound)
            sound.setOnClickListener { SoundActivity.open(context) }
            BentoUi.addPressFeedback(sound, focusScale = 1.02f)
        }
        root.findViewById<View>(R.id.bento_radio_play)?.let { play ->
            play.setOnClickListener { if (radio.isPlaying) radio.stop() else radio.playInBackground() }
            BentoUi.addPressFeedback(play)
        }

        menuButton.setOnClickListener { if (menuScrim.visibility == View.VISIBLE) closeMenu() else openMenu() }
        menuScrim.setOnClickListener { closeMenu() }
        root.findViewById<View>(R.id.bento_menu_android_settings).setOnClickListener {
            closeMenu()
            launch(Intent(android.provider.Settings.ACTION_SETTINGS), context.getString(R.string.tv_menu_android_settings))
        }
        root.findViewById<View>(R.id.bento_menu_headunit_settings).setOnClickListener {
            closeMenu()
            context.startActivity(Intent(context, SettingsActivity::class.java))
        }
        root.findViewById<View>(R.id.bento_menu_bluetooth).setOnClickListener {
            closeMenu()
            if (nebula != null) BentoBluetoothActivity.open(context) else openTopwayBluetooth(musicPage = false)
        }
        root.findViewById<View>(R.id.nb_play_radio)?.let { play ->
            play.setOnClickListener {
                // Without an answer from the tuner its own screen says what is wrong.
                if (radio.error == null && radio.frequency > 0) {
                    AppLog.i("BentoHome: radio turned on from the empty Now Playing card")
                    radio.playInBackground()
                } else BentoRadioActivity.open(context)
            }
            BentoUi.addPressFeedback(play, focusScale = 1.02f)
        }
        root.findViewById<View>(R.id.bento_tile_radio).setOnClickListener { BentoRadioActivity.open(context) }
        root.findViewById<View>(R.id.bento_tile_more).apply {
            setOnClickListener { MoreAppsActivity.open(context) }
            // Every installed app, as the old App Library tile showed.
            setOnLongClickListener { openAppDrawer(); true }
        }
        musicCard.setOnClickListener { onMusicCardClicked() }
        prevButton.setOnClickListener { mediaAction(MediaAction.PREVIOUS) }
        playButton.setOnClickListener { mediaAction(MediaAction.PLAY_PAUSE) }
        nextButton.setOnClickListener { mediaAction(MediaAction.NEXT) }
        CarPlayHomeCard.bind(root) { onCarPlayAction() }
        callAnswer.setOnClickListener { callBridge.answer() }
        root.findViewById<View>(R.id.bento_call_hangup).setOnClickListener { callBridge.endCall() }

        listOf(
            R.id.bento_music_card, R.id.bento_tile_radio, R.id.bento_tile_more, R.id.carplay_card, R.id.home_primary_card,
            R.id.bento_music_prev, R.id.bento_music_play, R.id.bento_music_next, R.id.bento_menu_button,
            R.id.bento_call_answer, R.id.bento_call_hangup,
        ).forEach { id -> root.findViewById<View>(id)?.let { BentoUi.addPressFeedback(it, focusScale = 1.02f) } }

        TopwayForegroundKeeper.start(context)
        callBridge.attachHome()
        callBridge.onHomeStateChanged = homeListener
        lastCallState = callBridge.callState
        if (callBridge.isAvailable) {
            music.onChanged = { renderMusic() }
            music.attach()
        }
        radio.attach(this, radioListener)
        AaNowPlaying.onChanged = nowPlayingListener
        stopCarPlaySong = OpenHeadunitBridge.observeNowPlaying { song ->
            carPlaySong = song
            renderMusic()
        }
        main.post(clockTick)
        renderAll()
    }

    fun onResume() {
        TopwayForegroundKeeper.onResumed(TopwayForegroundKeeper.Screen.HOME)
        radio.refresh()
        renderAll()
    }

    fun onPause() {
        TopwayForegroundKeeper.onPaused(TopwayForegroundKeeper.Screen.HOME)
        radioOffFromCard = false
        closeMenu(animate = false)
        main.removeCallbacks(progressTick)
    }

    fun onDestroyView() {
        main.removeCallbacksAndMessages(null)
        if (callBridge.onHomeStateChanged === homeListener) callBridge.onHomeStateChanged = null
        callBridge.detachHome()
        music.detach()
        radio.detach(this, radioListener)
        if (AaNowPlaying.onChanged === nowPlayingListener) AaNowPlaying.onChanged = null
        stopCarPlaySong?.invoke()
        stopCarPlaySong = null
    }

    /** Called by HomeFragment whenever the connection state it watches changes, CarPlay's included. */
    fun onConnectionChanged() = renderAll()

    private fun renderAll() {
        topBar.render()
        renderMusic()
        renderRadioTile()
        CarPlayHomeCard.paint(context, root)
        CarPlayHomeCard.paintStatusChip(context, root)
        renderCall()
    }

    private fun renderNebula() {
        nebula?.render(projecting(), callBridge.isAvailable && callBridge.moduleConnected, radio)
    }

    // --- Top bar menu -------------------------------------------------------------------------

    private fun openMenu() {
        menuScrim.visibility = View.VISIBLE
        menuButton.isSelected = true
        menu.alpha = 0f
        menu.translationY = -12f * context.resources.displayMetrics.density
        menu.animate().alpha(1f).translationY(0f).setDuration(MENU_ANIM_MS).start()
    }

    private fun closeMenu(animate: Boolean = true) {
        if (menuScrim.visibility != View.VISIBLE) return
        menuButton.isSelected = false
        if (!animate) {
            menuScrim.visibility = View.GONE
            return
        }
        menu.animate().alpha(0f).translationY(-12f * context.resources.displayMetrics.density)
            .setDuration(MENU_ANIM_MS).withEndAction { menuScrim.visibility = View.GONE }.start()
    }

    // --- Apple CarPlay ------------------------------------------------------------------------

    private fun onCarPlayAction() {
        // Back to CarPlay while it runs; USB for a plugged-in iPhone; wireless when set up; else a note.
        CarPlayLauncher.connect(context)
    }

    // --- Radio tile ---------------------------------------------------------------------------

    private fun renderRadioTile() {
        if (nebula != null) { renderNebula(); return }
        val range = radio.range
        radioScale.setTuning(range.min, range.max, range.step, !radio.isFm, radio.frequency)
        radioAm.alpha = if (radio.isFm) DIM_ALPHA else 1f
        radioFm.alpha = if (radio.isFm) 1f else DIM_ALPHA
        radioLevel.alpha = if (radio.isPlaying) 1f else DIM_ALPHA
        // Aurora: the frequency in big digits, a play/stop button, and an accent edge while it plays.
        root.findViewById<TextView>(R.id.bento_radio_freq)?.let { freq ->
            freq.text = TopwayRadio.format(radio.band, radio.frequency)
            root.findViewById<TextView>(R.id.bento_radio_unit)?.text = TopwayRadio.unitOf(radio.band)
            root.findViewById<ImageView>(R.id.bento_radio_play_icon)?.setImageResource(
                if (radio.isPlaying) R.drawable.sw_ic_pause else R.drawable.sw_ic_play)
            root.findViewById<View>(R.id.bento_radio_play)?.isSelected = radio.isPlaying
            root.findViewById<View>(R.id.bento_tile_radio)?.let { tile ->
                // The Neon home's radio card keeps its neon outline (NeonDecor marks it): replacing it
                // here took the outline away the first time the radio was tuned or played.
                if (tile.getTag(R.id.neon_keep_background) != true) {
                    tile.background = UiTheme.drawable(context, if (radio.isPlaying) R.attr.uiCardLiveBg else R.attr.uiCardAltBg)
                }
            }
        }
    }

    // --- Now Playing --------------------------------------------------------------------------

    private enum class Source { ANDROID_AUTO, RADIO, CARPLAY, BLUETOOTH, NONE }

    /**
     * 2.6.3: CarPlay comes before Bluetooth. Until then a CarPlay session showed TopWay's Bluetooth
     * feed of the same iPhone: no cover, no position, a title that lagged the skips, and buttons that
     * went through TopWay's Bluetooth app instead of CarPlay.
     */
    private fun source(): Source = when {
        projecting() -> Source.ANDROID_AUTO
        radio.isPlaying -> Source.RADIO
        OpenHeadunitBridge.sessionActive() -> Source.CARPLAY
        radioOffFromCard -> Source.RADIO
        callBridge.isAvailable && callBridge.moduleConnected -> Source.BLUETOOTH
        else -> Source.NONE
    }

    /** Sets the song title only when it changed: setting it again would send a scrolling title back to the start. */
    private fun setTitle(text: CharSequence) {
        if (musicTitle.text?.toString() != text.toString()) musicTitle.text = text
        musicTitle.isSelected = true
    }

    private fun renderMusic() {
        if (projecting()) radioOffFromCard = false
        musicArtIcon.setImageResource(icon(R.drawable.sw_ic_music))
        // No chip in the card's corner: the source reads in the centre line (setState).
        musicControls.alpha = 1f
        val source = source()
        musicChip.visibility = if (nebula != null && source != Source.NONE) View.VISIBLE else View.GONE
        if (nebula != null) {
            val idle = source == Source.NONE
            musicControls.visibility = if (idle) View.GONE else View.VISIBLE
            root.findViewById<View>(R.id.nb_play_radio)?.visibility = if (idle) View.VISIBLE else View.GONE
        }
        // The card opens a screen of this app: Android Auto, the radio, or (2.6.3) Now Playing for
        // CarPlay and Bluetooth music. With nothing playing it is not pressable; its buttons still work.
        val cardOpens = source != Source.NONE
        musicCard.isClickable = cardOpens
        musicCard.isFocusable = cardOpens
        // The radio gets one button, its power; the others get previous, play and next.
        val radioCard = source == Source.RADIO
        prevButton.visibility = if (radioCard) View.GONE else View.VISIBLE
        nextButton.visibility = if (radioCard) View.GONE else View.VISIBLE
        val lit = !radioCard || radio.isPlaying
        playButton.isSelected = lit
        ImageViewCompat.setImageTintList(playIcon, ColorStateList.valueOf(when {
            // Aurora's play button is a white disc: a dark icon on it, dimmed while the source is off.
            UiTheme.isAurora(context) -> ContextCompat.getColor(context, R.color.au_play_icon)
            nebula != null -> ContextCompat.getColor(context, R.color.nb_on_blue)
            lit -> UiTheme.color(context, R.attr.uiHighlight)
            else -> ContextCompat.getColor(context, R.color.tv_white)
        }))
        if (UiTheme.isAurora(context)) playButton.alpha = if (lit) 1f else 0.55f
        playButton.contentDescription = context.getString(if (radioCard) R.string.tv_radio_power else R.string.tv_play_pause)
        when (source) {
            Source.ANDROID_AUTO -> {
                setChip(R.drawable.sw_ic_android_auto, context.getString(R.string.tv_source_aa))
                setTitle(AaNowPlaying.title.ifBlank { context.getString(R.string.tv_nothing_playing) })
                musicArtist.text = AaNowPlaying.artist
                showArt(AaNowPlaying.albumArt)
                playIcon.setImageResource(icon(if (AaNowPlaying.isPlaying) R.drawable.sw_ic_pause else R.drawable.sw_ic_play))
                setState(if (AaNowPlaying.isPlaying) R.string.sw_playing else R.string.sw_paused)
            }
            Source.RADIO -> {
                setChip(R.drawable.sw_ic_radio, TopwayRadio.bandName(radio.band))
                setTitle(context.getString(R.string.bento_radio_frequency,
                    TopwayRadio.format(radio.band, radio.frequency), TopwayRadio.unitOf(radio.band)))
                musicArtist.text = if (radio.isPlaying) radio.stationName.ifBlank { radio.radioText }
                    else context.getString(R.string.tv_radio_off)
                showArt(null)
                musicArtIcon.setImageResource(icon(R.drawable.sw_ic_radio))
                // The tuner has no pause, so its one button turns it on and off.
                playIcon.setImageResource(icon(R.drawable.sw_ic_power))
                setState(if (radio.isPlaying) R.string.sw_playing else null)
            }
            Source.CARPLAY -> {
                val song = carPlaySong?.takeIf { it.hasTrack }
                setChip(R.drawable.sw_ic_carplay, context.getString(R.string.tv_source_carplay))
                setTitle(song?.info?.title?.takeIf { it.isNotBlank() } ?: context.getString(R.string.tv_nothing_playing))
                musicArtist.text = song?.info?.artist.orEmpty()
                showArt(song?.artwork)
                if (song?.artwork !== loggedCover || song?.info?.title != loggedTitle) {
                    loggedCover = song?.artwork
                    loggedTitle = song?.info?.title
                    AppLog.i("BentoHome: CarPlay cover " + (loggedCover?.let { "shown ${it.width}x${it.height}" } ?: "none") +
                        " for track ${loggedTitle?.take(40) ?: "-"} (cover id ${song?.info?.artworkTransferId})")
                }
                playIcon.setImageResource(icon(if (song?.playing == true) R.drawable.sw_ic_pause else R.drawable.sw_ic_play))
                setState(when {
                    song == null -> null
                    song.playing -> R.string.sw_playing
                    else -> R.string.sw_paused
                })
            }
            Source.BLUETOOTH -> {
                setChip(R.drawable.sw_ic_bluetooth, context.getString(R.string.tv_source_bt))
                setTitle(songText(music.title).ifBlank { context.getString(R.string.tv_source_bt) })
                musicArtist.text = songText(music.artist)
                showArt(null)
                // The unit reports no play state for Bluetooth audio, so one button does both.
                playIcon.setImageResource(icon(R.drawable.sw_ic_play_pause))
                setState(null)
            }
            Source.NONE -> {
                sourceLabel = ""
                setTitle(context.getString(R.string.tv_nothing_playing))
                musicArtist.setText(if (nebula != null) R.string.nb_idle_hint else R.string.tv_connect_to_play)
                showArt(null)
                if (nebula != null) musicArtIcon.setImageResource(R.drawable.nb_clover_waves)
                playIcon.setImageResource(icon(R.drawable.sw_ic_play))
                musicControls.alpha = DIM_ALPHA
                setState(null)
            }
        }
        main.removeCallbacks(progressTick)
        if (renderProgress()) main.postDelayed(progressTick, PROGRESS_TICK_MS)
    }

    /** The centre line under the song: the source and, when known, whether it plays ("● Bluetooth · Playing"). */
    private fun setState(text: Int?) {
        val parts = listOfNotNull(
            sourceLabel.takeIf { it.isNotBlank() },
            text?.let { context.getString(it).removePrefix("● ") },
        )
        musicState.visibility = if (parts.isEmpty()) View.GONE else View.VISIBLE
        musicState.text = "● " + parts.joinToString(" · ")
    }

    /** [BentoUi.songText]: Bluetooth placeholders ("Not Provided") count as no song. */
    private fun songText(value: String): String = BentoUi.songText(value)

    /** The source's name, shown by [setState]. */
    private var sourceLabel = ""

    /** The Nebula home's drawing of the same icon. */
    private fun icon(id: Int): Int = if (nebula != null) NebulaUi.icon(id) else id

    private fun setChip(icon: Int, text: String) {
        musicSourceIcon.setImageResource(icon)
        musicSource.text = text
        sourceLabel = text
    }

    /** Android Auto's or CarPlay's elapsed and remaining time. True while it should keep ticking. */
    private fun renderProgress(): Boolean {
        val now = SystemClock.elapsedRealtime()
        var duration = 0L
        var position = -1L
        var playing = false
        when (source()) {
            Source.ANDROID_AUTO -> {
                duration = AaNowPlaying.durationMs
                position = AaNowPlaying.currentPositionMs(now)
                playing = AaNowPlaying.isPlaying
            }
            Source.CARPLAY -> carPlaySong?.takeIf { it.hasTrack }?.let { song ->
                duration = song.durationMillis ?: 0L
                position = song.elapsedMillis(now) ?: -1L
                playing = song.playing
            }
            else -> Unit
        }
        if (duration <= 0L || position < 0L) {
            progressRow.visibility = View.GONE
            return false
        }
        progressRow.visibility = View.VISIBLE
        progressBar.progress = ((position * 1000L) / duration).toInt().coerceIn(0, 1000)
        elapsed.text = BentoUi.formatTime(position)
        remaining.text = if (nebula != null) BentoUi.formatTime(duration) else "-" + BentoUi.formatTime(duration - position)
        return playing
    }

    private fun showArt(bitmap: android.graphics.Bitmap?) {
        if (bitmap != null) {
            musicArt.setImageBitmap(bitmap)
            musicArtIcon.visibility = View.GONE
        } else {
            musicArt.setImageDrawable(null)
            musicArtIcon.visibility = View.VISIBLE
        }
        showAmbient(bitmap)
    }

    private var ambientSource: android.graphics.Bitmap? = null

    /**
     * Aurora: the album's colours across the whole Now Playing card. The art is shrunk to a few pixels
     * and drawn back up with filtering, which gives a soft blur on any Android version for almost no
     * work; a shade over it keeps the text readable.
     */
    private fun showAmbient(bitmap: android.graphics.Bitmap?) {
        val ambient = root.findViewById<ImageView>(R.id.bento_music_ambient) ?: return
        val shade = root.findViewById<View>(R.id.bento_music_ambient_shade)
        if (bitmap == null || bitmap.isRecycled) {
            ambientSource = null
            ambient.setImageDrawable(null)
            ambient.visibility = View.GONE
            shade?.visibility = View.GONE
            return
        }
        if (bitmap !== ambientSource) {
            ambientSource = bitmap
            val tiny = runCatching { android.graphics.Bitmap.createScaledBitmap(bitmap, 6, 6, true) }.getOrNull()
            ambient.setImageDrawable(tiny?.let {
                android.graphics.drawable.BitmapDrawable(context.resources, it).apply { isFilterBitmap = true }
            })
        }
        ambient.visibility = View.VISIBLE
        shade?.visibility = View.VISIBLE
    }

    // --- Call card ----------------------------------------------------------------------------

    private fun renderCall() {
        val state = callBridge.callState
        val show = state.inCall && !projecting()
        callOverlay.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) {
            HomeUiHelper.setPulse(callRing, false)
            return
        }
        val incoming = state == TopwayBluetooth.CallState.INCOMING
        callState.setText(when (state) {
            TopwayBluetooth.CallState.INCOMING -> R.string.sw_call_incoming
            TopwayBluetooth.CallState.OUTGOING -> R.string.sw_call_outgoing
            else -> R.string.sw_call_active
        })
        callChip.setText(when (state) {
            TopwayBluetooth.CallState.INCOMING -> R.string.sw_call_chip_incoming
            TopwayBluetooth.CallState.OUTGOING -> R.string.sw_call_chip_outgoing
            else -> R.string.sw_call_chip_active
        })
        // The contact name when the phonebook knows the number; the number otherwise.
        val name = callBridge.callerName
        val number = callBridge.callerNumber
        val shown = name.ifBlank { number.ifBlank { context.getString(R.string.bento_call_unknown_caller) } }
        callName.text = shown
        callNumber.text = if (name.isNotBlank()) number else ""
        callNumber.visibility = if (callNumber.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        val initial = name.trim().firstOrNull()
        callAvatar.text = if (initial != null && initial.isLetter()) initial.uppercaseChar().toString() else "#"
        callAnswer.visibility = if (incoming) View.VISIBLE else View.GONE
        callHangupLabel.setText(if (incoming) R.string.tv_decline else R.string.tv_end_call)
        // The ring round the caller breathes while the phone rings, and stands still on a call.
        HomeUiHelper.setPulse(callRing, incoming)
        if (!incoming) {
            callRing.visibility = View.VISIBLE
            callRing.scaleX = 1f
            callRing.scaleY = 1f
            callRing.alpha = 0.8f
        }
    }

    // --- Actions ------------------------------------------------------------------------------

    private enum class MediaAction { PREVIOUS, PLAY_PAUSE, NEXT }

    private fun mediaAction(action: MediaAction) {
        when (source()) {
            Source.ANDROID_AUTO -> {
                val key = when (action) {
                    MediaAction.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    MediaAction.PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                    MediaAction.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
                }
                commManager.sendKey(key, true, null, "home")
                commManager.sendKey(key, false, null, "home")
            }
            Source.RADIO -> when (action) {
                // Stored stations first, as the stock radio's wheel buttons do; a seek with none.
                MediaAction.PREVIOUS -> radio.nextPreset(forward = false)?.let { radio.selectPreset(it.slot) } ?: radio.seekDown()
                MediaAction.NEXT -> radio.nextPreset(forward = true)?.let { radio.selectPreset(it.slot) } ?: radio.seekUp()
                MediaAction.PLAY_PAUSE -> if (radio.isPlaying) {
                    AppLog.i("BentoHome: radio turned off from Now Playing")
                    radio.stop() // The tuner's answer redraws the card.
                    // With a phone on Bluetooth its music takes over and the card shows it; with
                    // none, the card stays on the radio, switched off, so this button turns it on.
                    radioOffFromCard = !callBridge.returnToBluetoothMusic()
                } else {
                    AppLog.i("BentoHome: radio turned on from Now Playing")
                    radioOffFromCard = false
                    radio.playInBackground()
                }
            }
            Source.BLUETOOTH -> when (action) {
                MediaAction.PREVIOUS -> music.previous()
                MediaAction.PLAY_PAUSE -> music.playPause()
                MediaAction.NEXT -> music.next()
            }
            // As presses, the way the steering wheel's go (2.6.3; before, TopWay's Bluetooth app).
            Source.CARPLAY -> {
                val sent = when (action) {
                    MediaAction.PREVIOUS -> OpenHeadunitBridge.previous()
                    MediaAction.PLAY_PAUSE -> OpenHeadunitBridge.playPause()
                    MediaAction.NEXT -> OpenHeadunitBridge.next()
                }
                AppLog.i("BentoHome: ${action.name.lowercase()} to CarPlay from Now Playing (sent=$sent)")
            }
            Source.NONE -> Unit
        }
    }

    private fun onMusicCardClicked() {
        when (source()) {
            Source.ANDROID_AUTO -> openProjection()
            Source.RADIO -> BentoRadioActivity.open(context)
            // The full Now Playing page; TopWay's Bluetooth app stays closed.
            Source.CARPLAY, Source.BLUETOOTH -> NowPlayingActivity.open(context)
            Source.NONE -> Unit
        }
    }

    /**
     * TopWay's own Bluetooth app (`com.tw.bt`): pairing, phonebook and the car's name and PIN live
     * there. [musicPage] opens it on its Bluetooth music page (its `showui=a2dp` extra).
     */
    private fun openTopwayBluetooth(musicPage: Boolean) {
        val label = context.getString(R.string.tv_menu_bluetooth)
        val direct = Intent().apply {
            component = ComponentName(TopwayBluetooth.PACKAGE, "${TopwayBluetooth.PACKAGE}.ATBluetoothActivity")
            if (musicPage) putExtra("showui", "a2dp")
        }
        if (launch(direct, label, quiet = true)) return
        val fallback = context.packageManager.getLaunchIntentForPackage(TopwayBluetooth.PACKAGE)
        if (fallback == null || !launch(fallback, label, quiet = true)) {
            ToastUtils.showToast(context, context.getString(R.string.bento_app_missing, label), Toast.LENGTH_SHORT, force = true)
        }
    }

    private fun projecting(): Boolean =
        commManager.connectionState.value is CommManager.ConnectionState.TransportStarted

    private fun launch(intent: Intent, label: String, quiet: Boolean = false): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) {
        AppLog.w("BentoHome: could not open $label: ${e.message}")
        if (!quiet) {
            ToastUtils.showToast(context, context.getString(R.string.bento_app_missing, label), Toast.LENGTH_SHORT, force = true)
        }
        false
    }
}
