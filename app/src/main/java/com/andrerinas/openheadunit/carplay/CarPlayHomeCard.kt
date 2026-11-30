package com.andrerinas.openheadunit.carplay

import android.content.Context
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.main.theme.UiTheme
import com.andrerinas.openheadunit.main.synthwave.ScopeDrawable
import com.andrerinas.openheadunit.main.synthwave.Synthwave
import com.andrerinas.openheadunit.utils.HomeUiHelper
import com.shilapi.xcertplay.OpenHeadunitBridge

/**
 * The home's Apple CarPlay card (view_sw_carplay_card), the Android Auto card's twin. The whole card
 * is the button; the status reads under the logo:
 *  - no CarPlay: "Tap to connect over USB" (a tap opens CarPlay for a plugged-in iPhone, else says
 *    "No device found");
 *  - connecting: "Connecting to iPhone…" (a tap shows the CarPlay screen);
 *  - running: a cyan edge, the logo pulsing, "iPhone · Connected · tap to open". USB from its
 *    connection on; wireless only once the iPhone projects ([CarPlaySession.active]), so a wireless
 *    attempt that never gets that far reads "Connecting…" while its screen is open.
 */
object CarPlayHomeCard {

    enum class State { IDLE, CONNECTING, RUNNING }

    fun state(): State = when {
        CarPlaySession.active.value || OpenHeadunitBridge.sessionActive() -> State.RUNNING
        OpenHeadunitBridge.screenOpen() -> State.CONNECTING
        else -> State.IDLE
    }

    fun bind(root: View, onTap: () -> Unit) {
        root.findViewById<View>(R.id.carplay_card)?.setOnClickListener { onTap() }
    }

    fun paint(context: Context, root: View) {
        val card = root.findViewById<View>(R.id.carplay_card) ?: return
        val scope = root.findViewById<View>(R.id.carplay_scope)
        if (scope != null && scope.background !is ScopeDrawable) Synthwave.scope(scope)
        val state = state()
        val live = state == State.RUNNING
        // The Neon home's card keeps its neon outline (NeonDecor marks it); the chip and glyph show "live".
        if (card.getTag(R.id.neon_keep_background) != true) {
            card.background = UiTheme.drawable(card.context, if (live) R.attr.uiCardLiveBg else R.attr.uiCardBg)
        }
        val glyph = root.findViewById<View>(R.id.carplay_glyph)
        if (glyph != null) {
            // Aurora: the logo stays white on its tile; the tile itself turns to the accent.
            glyph.setBackgroundResource(if (live) R.drawable.au_glyph_live_bg else R.drawable.au_glyph_bg)
            root.findViewById<View>(R.id.carplay_live)?.visibility = if (live) View.VISIBLE else View.GONE
            root.findViewById<TextView>(R.id.carplay_live_text)?.setText(
                if (OpenHeadunitBridge.sessionWireless()) R.string.au_cp_live_wireless else R.string.au_cp_live_usb)
        } else {
            root.findViewById<ImageView>(R.id.carplay_logo)?.setColorFilter(
                UiTheme.color(context, if (live) R.attr.uiLive else R.attr.uiIconIdle)
            )
        }
        HomeUiHelper.setPulse(root.findViewById(R.id.carplay_pulse), live)

        val title = root.findViewById<TextView>(R.id.carplay_title)
        val subtitle = root.findViewById<TextView>(R.id.carplay_subtitle)
        val ice = UiTheme.color(context, R.attr.uiTextIce)
        val cyan = UiTheme.color(context, R.attr.uiLive)
        val wirelessReady = state == State.IDLE && CarPlayWireless.configured(context)
        when (state) {
            State.IDLE -> if (wirelessReady) {
                // Wireless is set up: say so, and that a tap connects.
                title?.visibility = View.VISIBLE
                title?.text = context.getString(R.string.cpw_card_ready, readyName(context))
                subtitle?.setText(R.string.cpw_card_ready_sub)
                subtitle?.setTextColor(ice)
            } else {
                // The tile is the button: nothing under the logo until an iPhone connects.
                title?.visibility = View.GONE
            }
            State.CONNECTING -> {
                title?.visibility = View.VISIBLE
                title?.setText(R.string.sw_carplay_connecting)
                subtitle?.setText(R.string.sw_carplay_open)
                subtitle?.setTextColor(ice)
            }
            State.RUNNING -> {
                title?.visibility = View.VISIBLE
                title?.setText(R.string.carplay_phone)
                subtitle?.setText(R.string.sw_connected_tap)
                subtitle?.setTextColor(cyan)
            }
        }
        subtitle?.visibility = if (state == State.IDLE && !wirelessReady) View.GONE else View.VISIBLE
    }

    private const val NEON_CYAN = 0xFF3BE8FF.toInt()
    private const val NEON_ICE = 0xFFBFF8FF.toInt()

    /** The iPhone's name for "… ready": the chosen one on Android Bluetooth, else just "iPhone". */
    private fun readyName(context: Context): String =
        if (CarPlayWireless.route(context) == CarPlayWireless.Route.ANDROID_BLUETOOTH)
            com.shilapi.xcertplay.CarPlaySettings.iphoneName(context)
        else context.getString(R.string.carplay_phone)

    /**
     * Aurora's top bar: "CarPlay · Wireless" (or USB) in the accent while CarPlay runs, "CarPlay
     * ready" when wireless is set up, nothing otherwise. Absent from the other looks' layouts.
     */
    fun paintStatusChip(context: Context, root: View) {
        val chip = root.findViewById<View>(R.id.bento_status_carplay) ?: return
        val text = root.findViewById<TextView>(R.id.bento_status_carplay_text)
        val icon = root.findViewById<ImageView>(R.id.bento_status_carplay_icon)
        val state = state()
        val (label, live) = when {
            state == State.RUNNING -> (if (OpenHeadunitBridge.sessionWireless()) R.string.au_cp_status_wireless
                else R.string.au_cp_status_usb) to true
            CarPlayWireless.configured(context) -> R.string.au_cp_status_ready to false
            else -> 0 to false
        }
        if (label == 0) {
            chip.visibility = View.GONE
            return
        }
        chip.visibility = View.VISIBLE
        // The Neon home's chip keeps its cyan look (NeonDecor marks it): ice-white text, cyan logo,
        // all cyan while CarPlay runs. Aurora's turns to its accent.
        val neon = chip.getTag(R.id.neon_keep_background) == true
        if (!neon) chip.setBackgroundResource(if (live) R.drawable.au_chip_accent_bg else R.drawable.au_chip_bg)
        val color = when {
            neon && live -> NEON_CYAN
            neon -> NEON_ICE
            else -> ContextCompat.getColor(context, if (live) R.color.au_accent else R.color.au_text_2)
        }
        text?.setText(label)
        text?.setTextColor(color)
        icon?.setColorFilter(if (neon) NEON_CYAN else color)
    }
}
