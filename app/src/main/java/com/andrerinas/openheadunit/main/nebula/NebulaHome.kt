package com.andrerinas.openheadunit.main.nebula

import android.content.res.ColorStateList
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.carplay.CarPlayHomeCard
import com.andrerinas.openheadunit.carplay.CarPlayWireless
import com.andrerinas.openheadunit.connection.carkey.topway.TopwayRadio
import com.andrerinas.openheadunit.main.theme.UiTheme
import com.andrerinas.openheadunit.utils.AppLog
import com.shilapi.xcertplay.CarPlaySettings
import com.shilapi.xcertplay.OpenHeadunitBridge

/**
 * What only the Nebula home shows: the phone chip in the top bar, the radio's tile and the two phone tiles.
 * BentoHomeController calls [render] with everything else it paints.
 *
 * The large card is CarPlay's. Android Auto takes it only while it is really connected, and gives it back
 * when it ends; the other one stays as a small tile. Nothing is guessed from USB or Bluetooth (2.5.0 did,
 * and was wrong too often).
 */
class NebulaHome(private val root: View) {

    private val context = root.context
    private val tiles: NebulaTiles = root.findViewById(R.id.nb_tiles)
    private val carPlay: View = root.findViewById(R.id.carplay_card)
    private val androidAuto: View = root.findViewById(R.id.home_primary_card)
    private val radioTile: View = root.findViewById(R.id.bento_tile_radio)
    private var logged: String? = null

    init {
        // The shared painters leave these two cards' backgrounds alone.
        carPlay.setTag(R.id.neon_keep_background, true)
        androidAuto.setTag(R.id.neon_keep_background, true)
        name(radioTile, R.drawable.nb_ic_radio, R.string.tv_radio)
        name(carPlay, R.drawable.nb_ic_carplay, R.string.horizon_carplay)
        name(androidAuto, R.drawable.nb_ic_android_auto, R.string.tv_android_auto)
        root.findViewById<View>(R.id.bento_music_art)?.let { NebulaUi.round(it, 30f) }
    }

    /** [phoneOnBluetooth]: a phone is on the car's own Bluetooth. [projecting]: Android Auto is connected. */
    fun render(projecting: Boolean, phoneOnBluetooth: Boolean, radio: TopwayRadio) {
        val state = CarPlayHomeCard.state()
        val carPlayRuns = state == CarPlayHomeCard.State.RUNNING
        val androidAutoLarge = androidAutoLarge(projecting, carPlayRuns)
        place(androidAutoLarge)
        val iphoneHere = phoneOnBluetooth && CarPlayWireless.isCarPlayPhone(context, CarPlayWireless.carBluetoothPhone())
        status(carPlay, context.getString(when {
            carPlayRuns -> R.string.nb_connected
            state == CarPlayHomeCard.State.CONNECTING -> R.string.nb_connecting
            phoneOnBluetooth && CarPlayWireless.configured(context) && (iphoneHere || CarPlayWireless.carBluetoothPhone() == null) -> R.string.nb_ready
            else -> R.string.nb_not_connected
        }))
        status(androidAuto, androidAutoStatus(projecting))
        status(radioTile, when {
            radio.frequency <= 0 -> context.getString(R.string.nb_radio_bands)
            radio.isPlaying -> context.getString(R.string.nb_radio_playing, TopwayRadio.format(radio.band, radio.frequency), bandOf(radio))
            else -> context.getString(R.string.nb_radio_station, TopwayRadio.format(radio.band, radio.frequency), bandOf(radio))
        })
        chip(projecting && !carPlayRuns, carPlayRuns, phoneOnBluetooth, iphoneHere)
        val line = "large=${if (androidAutoLarge) "Android Auto" else "CarPlay"} carplay=$state androidAuto=$projecting bluetoothPhone=$phoneOnBluetooth " +
            "radioPlaying=${radio.isPlaying} radioKnown=${radio.frequency > 0}"
        if (line != logged) { logged = line; AppLog.i("NebulaHome: $line") }
    }

    private fun bandOf(radio: TopwayRadio) = context.getString(if (radio.isFm) R.string.bento_radio_fm else R.string.bento_radio_am)

    private fun place(androidAutoLarge: Boolean) {
        tiles.androidAutoLarge = androidAutoLarge
        listOf(carPlay to !androidAutoLarge, androidAuto to androidAutoLarge).forEach { (card, large) ->
            if (card.getTag(R.id.nb_large) == large) return@forEach
            card.setTag(R.id.nb_large, large)
            card.setBackgroundResource(if (large) R.drawable.nb_blue_36 else R.drawable.nb_card_32)
            card.findViewById<View>(R.id.nb_large).visibility = if (large) View.VISIBLE else View.GONE
            card.findViewById<View>(R.id.nb_small).visibility = if (large) View.GONE else View.VISIBLE
        }
    }

    /** HomeUiHelper writes the connection's progress into views this home keeps hidden; the tile's one line says it. */
    private fun androidAutoStatus(projecting: Boolean): String {
        val title = root.findViewById<TextView>(R.id.home_primary_title)
        val countdown = root.findViewById<TextView>(R.id.home_countdown)
        val cancel = root.findViewById<View>(R.id.home_primary_cancel)
        androidAuto.findViewById<View>(R.id.nb_small).findViewById<View>(R.id.nb_tile_open)?.visibility =
            if (cancel?.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        return when {
            projecting -> context.getString(R.string.nb_connected)
            title == null || title.getTag(R.id.sw_idle_hidden) != false -> context.getString(R.string.au_aa_hint)
            countdown?.visibility == View.VISIBLE -> context.getString(R.string.nb_reconnecting_in, countdown.text)
            else -> title.text.toString()
        }
    }

    private fun chip(androidAutoOn: Boolean, carPlayOn: Boolean, phoneOnBluetooth: Boolean, iphoneHere: Boolean) {
        val chip = root.findViewById<View>(R.id.nb_phone_chip) ?: return
        val on = androidAutoOn || carPlayOn || phoneOnBluetooth
        val ink = UiTheme.color(context, if (on) R.attr.nbOk else R.attr.nbMuted)
        chip.setBackgroundResource(if (on) R.drawable.nb_chip_ok else R.drawable.nb_chip_off)
        val iphone = CarPlaySettings.iphoneName(context).ifBlank { context.getString(R.string.carplay_phone) }
        root.findViewById<TextView>(R.id.nb_phone_name)?.apply {
            text = when {
                androidAutoOn -> context.getString(R.string.nb_android_phone)
                carPlayOn || iphoneHere -> iphone
                phoneOnBluetooth -> context.getString(R.string.nb_phone)
                else -> context.getString(R.string.nb_no_phone)
            }
            setTextColor(ink)
        }
        fun icon(id: Int, show: Boolean) = root.findViewById<ImageView>(id)?.apply {
            visibility = if (show) View.VISIBLE else View.GONE
            imageTintList = ColorStateList.valueOf(ink)
        }
        icon(R.id.nb_phone_dot, true)
        icon(R.id.nb_phone_bt, phoneOnBluetooth)
        icon(R.id.nb_phone_wifi, carPlayOn && OpenHeadunitBridge.sessionWireless())
        icon(R.id.nb_phone_usb, carPlayOn && !OpenHeadunitBridge.sessionWireless())
    }

    /** A tile has the same name and logo small and large. */
    private fun name(tile: View, icon: Int, label: Int) = sizes(tile).forEach {
        it.findViewById<ImageView>(R.id.nb_tile_icon).setImageResource(icon)
        it.findViewById<TextView>(R.id.nb_tile_name).setText(label)
    }

    private fun status(tile: View, text: String) = sizes(tile).forEach {
        it.findViewById<TextView>(R.id.nb_tile_status).apply { if (this.text.toString() != text) this.text = text }
    }

    private fun sizes(tile: View) = listOfNotNull(tile.findViewById<View>(R.id.nb_small), tile.findViewById(R.id.nb_large))

    companion object {
        /** Android Auto takes the large card only while it is connected and CarPlay is not. */
        fun androidAutoLarge(androidAutoConnected: Boolean, carPlayConnected: Boolean): Boolean =
            androidAutoConnected && !carPlayConnected
    }
}
