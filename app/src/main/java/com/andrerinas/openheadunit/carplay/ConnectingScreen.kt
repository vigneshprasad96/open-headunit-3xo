package com.andrerinas.openheadunit.carplay

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.carplay.ConnectingSteps.Event
import com.andrerinas.openheadunit.carplay.ConnectingSteps.Headline
import com.andrerinas.openheadunit.carplay.ConnectingSteps.Step
import com.andrerinas.openheadunit.main.bento.BentoRadioActivity
import com.andrerinas.openheadunit.main.bento.TopwayForegroundKeeper
import com.andrerinas.openheadunit.main.horizon.HorizonDecor
import com.andrerinas.openheadunit.main.horizon.HorizonLook
import com.andrerinas.openheadunit.main.horizon.HorizonSceneView
import com.andrerinas.openheadunit.utils.AppLog
import com.shilapi.xcertplay.CarPlaySettings
import com.shilapi.xcertplay.OpenHeadunitBridge
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import com.shilapi.xcertplay.transport.HotspotNeighbors
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * The connecting screen of the Horizon look (2.7.3): the home's scene under a veil, what is happening, the
 * four steps of a wireless connection ([ConnectingSteps]) and what the driver can do about the stuck one.
 * USB has no steps to show: it gets DiPlay's own words in the same layout.
 */
class ConnectingScreen(
    context: Context,
    private val actions: OpenHeadunitBridge.WaitingActions,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : FrameLayout(context), OpenHeadunitBridge.WaitingScreen {

    private val density = resources.displayMetrics.density
    private val steps = ConnectingSteps()
    private val scene = HorizonSceneView(context)
    private val veil = View(context)
    private val title = label(42f, R.font.inter_semibold)
    private val body = label(22f, R.font.inter_regular)
    private val stepRow = LinearLayout(context)
    private val stepViews = List(4) { StepView() }
    private val retry = button(R.string.connecting_try_again) { tapped("Try again"); actions.retry() }
    private val password = button(R.string.connecting_show_password) { showPassword = !showPassword; refresh() }
    private val reset = button(R.string.connecting_reset_wifi) { tapped("Reset Wi-Fi"); actions.resetWifi() }
    private val radio = button(R.string.connecting_radio) { tapped("Radio"); BentoRadioActivity.open(context) }
    private val home = button(R.string.connecting_home) {
        tapped("Home")
        runCatching { context.startActivity(TopwayForegroundKeeper.homeIntent(context)) }
    }

    private var info = OpenHeadunitBridge.WaitingInfo("", null, wireless = true, canReset = false)
    private var started = false
    private var night = HorizonLook.night(context)
    private var showPassword = false
    private var lastHeadline: Headline? = null
    private var hotspotInterface = "wlan0"
    private var joinCheck = 0
    private var nextLogCheck = 0L
    private var watcher: HorizonLook.Watcher? = null

    override val view: View get() = this

    init {
        isClickable = true
        addView(scene, LayoutParams(-1, -1))
        addView(veil, LayoutParams(-1, -1))
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        title.letterSpacing = -0.02f
        addView(title, at(top = 56, right = 44))
        body.maxLines = 3
        body.ellipsize = TextUtils.TruncateAt.END
        body.setLineSpacing(0f, 1.12f)
        addView(body, at(top = 116, right = 44))
        body.maxWidth = dp(900)
        stepViews.forEachIndexed { i, step ->
            stepRow.addView(step.root, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) leftMargin = dp(16) })
        }
        addView(stepRow, at(top = 236, right = 44))
        val row = LinearLayout(context)
        listOf(retry, password, reset).forEach { row.addView(it, LinearLayout.LayoutParams(-2, dp(64)).apply { rightMargin = dp(14) }) }
        row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(radio, LinearLayout.LayoutParams(-2, dp(64)).apply { rightMargin = dp(14) })
        row.addView(home, LinearLayout.LayoutParams(-2, dp(64)))
        addView(row, LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(44), 0, dp(44), dp(36)) })
        refresh()
    }

    // --- What DiPlay reports -------------------------------------------------------------------

    override fun status(status: CarPlayStatus) {
        val now = clock()
        val event = when (status) {
            CarPlayStatus.DiscoveringMfi, CarPlayStatus.StartingHotspot -> Event.STARTING
            is CarPlayStatus.HotspotReady -> { findInterface(status.address); Event.HOTSPOT_READY }
            CarPlayStatus.WaitingForPairedIphone, CarPlayStatus.ConnectingBluetooth -> Event.BLUETOOTH
            CarPlayStatus.RunningWireless -> Event.BLUETOOTH_READY
            CarPlayStatus.WirelessActive, CarPlayStatus.WirelessActiveFallback -> Event.CARPLAY_ACTIVE
            is CarPlayStatus.Failed -> Event.FAILED
            else -> null
        }
        if (event != null) {
            started = true
            steps.on(event, now)
            // A mark in the unit's log: only refusals after it belong to this attempt.
            if (event == Event.BLUETOOTH_READY) { Log.i(MARK, "waiting for the iPhone on the hotspot"); nextLogCheck = now + LOG_EVERY_MS }
        }
        refresh()
    }

    override fun info(info: OpenHeadunitBridge.WaitingInfo) {
        this.info = info
        refresh()
    }

    // --- Watching ------------------------------------------------------------------------------

    private val tick = object : Runnable {
        override fun run() {
            if (isShown) { watch(); refresh() }
            postDelayed(this, TICK_MS)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        watcher = HorizonLook.Watcher(context) { night = it; refresh() }.also { it.start() }
        post(tick)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        watcher?.stop()
        watcher = null
        super.onDetachedFromWindow()
    }

    private fun watch() {
        if (!info.wireless || !steps.waitingForWifi) return
        val now = clock()
        if (HotspotNeighbors.phoneJoined(hotspotInterface)) {
            AppLog.i("Connecting screen: a phone is on the hotspot")
            steps.phoneOnWifi(now)
            return
        }
        if (now < nextLogCheck) return
        nextLogCheck = now + LOG_EVERY_MS
        val check = ++joinCheck
        val app = context.applicationContext
        Thread({
            val log = RootAccess.shellCommand(app, "logcat -d -v time -b main,system 2>/dev/null | " +
                "awk '/$MARK/{n=0;next} /POSSIBLE-PSK-MISMATCH/{n++; l[n]=\$0} END{for(i=1;i<=n&&i<=5;i++)print l[i]}'").orEmpty()
            if (ConnectingSteps.rejectedIn(log)) post {
                if (check == joinCheck && steps.waitingForWifi) { steps.passwordRejected(); refresh() }
            }
        }, "oh-join-check").apply { isDaemon = true }.start()
    }

    private fun findInterface(address: String) {
        Thread({
            runCatching { NetworkInterface.getByInetAddress(InetAddress.getByName(address.substringBefore('%').removePrefix("/")))?.name }
                .getOrNull()?.let { name -> post { hotspotInterface = name } }
        }, "oh-hotspot-iface").apply { isDaemon = true }.start()
    }

    // --- Painting ------------------------------------------------------------------------------

    private fun refresh() {
        val ink = if (night) HorizonDecor.INK_LIGHT else HorizonDecor.INK_DARK
        val soft = HorizonDecor.withAlpha(ink, if (night) 0.82f else 0.8f)
        scene.night = night
        veil.setBackgroundColor(if (night) Color.argb(158, 20, 12, 32) else Color.argb(158, 255, 246, 234))
        title.setTextColor(ink)
        body.setTextColor(soft)

        val model = steps.model(clock())
        val stepsShown = info.wireless && started
        val headline = if (stepsShown) model.headline else Headline.CONNECTING
        if (stepsShown && headline != lastHeadline) {
            AppLog.i("Connecting screen: $headline ${model.steps}")
            lastHeadline = headline
        }
        val network = CarPlaySettings.hotspotName(context).ifBlank { text(R.string.connecting_the_hotspot) }
        val phone = CarPlaySettings.iphoneName(context).ifBlank { text(R.string.connecting_your_iphone) }
        val secret = CarPlaySettings.hotspotPassword(context)
        val wifiTrouble = headline == Headline.NOT_JOINED || headline == Headline.PASSWORD_REJECTED
        if (!wifiTrouble || secret.isEmpty()) showPassword = false

        title.text = when (headline) {
            Headline.CONNECTING -> context.getString(R.string.connecting_title, phone)
            Headline.HOTSPOT_FAILED -> text(R.string.connecting_hotspot_failed)
            Headline.NO_IPHONE -> text(R.string.connecting_no_iphone)
            Headline.NOT_JOINED -> context.getString(R.string.connecting_not_joined, network)
            Headline.PASSWORD_REJECTED -> context.getString(R.string.connecting_password_rejected, network)
            Headline.CARPLAY_SLOW -> text(R.string.connecting_carplay_slow)
        }
        body.text = when {
            showPassword -> context.getString(R.string.connecting_password_is, network, secret)
            !stepsShown -> listOfNotNull(info.stage, info.help).filter { it.isNotBlank() }.joinToString("\n")
            headline == Headline.HOTSPOT_FAILED -> info.help ?: info.stage
            headline == Headline.NO_IPHONE -> text(R.string.connecting_no_iphone_help)
            headline == Headline.NOT_JOINED -> context.getString(R.string.connecting_not_joined_help, network)
            headline == Headline.PASSWORD_REJECTED -> context.getString(R.string.connecting_password_rejected_help, network)
            headline == Headline.CARPLAY_SLOW -> text(R.string.connecting_carplay_slow_help)
            else -> text(when (model.steps.indexOf(Step.NOW)) {
                0 -> R.string.connecting_now_hotspot
                1 -> R.string.connecting_now_bluetooth
                2 -> R.string.connecting_now_wifi
                else -> R.string.connecting_now_carplay
            })
        }

        stepRow.visibility = if (stepsShown) View.VISIBLE else View.INVISIBLE
        val names = listOf(text(R.string.connecting_step_hotspot), text(R.string.connecting_step_bluetooth),
            context.getString(R.string.connecting_step_wifi, network), text(R.string.connecting_step_carplay))
        stepViews.forEachIndexed { i, step -> step.paint(names[i], i, model.steps[i], headline, ink, soft) }

        password.visibility = if (wifiTrouble && secret.isNotEmpty()) View.VISIBLE else View.GONE
        password.text = text(if (showPassword) R.string.connecting_hide_password else R.string.connecting_show_password)
        reset.visibility = if (info.canReset) View.VISIBLE else View.GONE
        val main = when {
            headline == Headline.PASSWORD_REJECTED && password.visibility == View.VISIBLE -> password
            headline != Headline.CONNECTING -> retry
            else -> null
        }
        listOf(retry, password, reset, radio, home).forEach { paintButton(it, it === main, ink) }
    }

    private inner class StepView {
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        private val bar = View(context)
        private val name = label(18f, R.font.inter_regular)
        private val state = label(15f, R.font.inter_regular)

        init {
            name.maxLines = 1
            name.ellipsize = TextUtils.TruncateAt.END
            root.addView(bar, LinearLayout.LayoutParams(-1, dp(4)))
            root.addView(name, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            root.addView(state, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
        }

        fun paint(label: String, index: Int, step: Step, headline: Headline, ink: Int, soft: Int) {
            bar.setBackgroundColor(when (step) {
                Step.DONE -> if (night) HorizonDecor.READY else Color.parseColor("#1E7A3A")
                Step.NOW -> ink
                Step.STUCK -> Color.parseColor(if (night) "#FFD08A" else "#8A4B00")
                Step.NEXT -> HorizonDecor.withAlpha(ink, 0.16f)
            })
            val current = step == Step.NOW || step == Step.STUCK
            name.text = label
            name.setTextColor(if (current) ink else soft)
            name.typeface = font(if (current) R.font.inter_semibold else R.font.inter_regular)
            state.setTextColor(soft)
            state.text = text(when (step) {
                Step.DONE -> if (index == 0) R.string.connecting_state_on else R.string.connecting_state_connected
                Step.NEXT -> R.string.connecting_state_next
                Step.NOW -> when (index) {
                    0 -> R.string.connecting_state_starting
                    2 -> R.string.connecting_state_joining
                    3 -> R.string.connecting_state_opening
                    else -> R.string.connecting_state_connecting
                }
                Step.STUCK -> when {
                    index == 0 -> R.string.connecting_state_off
                    index == 1 -> R.string.connecting_state_not_connected
                    headline == Headline.PASSWORD_REJECTED -> R.string.connecting_state_rejected
                    else -> R.string.connecting_state_waiting
                }
            })
        }
    }

    private fun paintButton(button: TextView, main: Boolean, ink: Int) {
        button.setTextColor(if (!main) ink else if (night) HorizonDecor.INK_DARK else HorizonDecor.CREAM)
        val shape = GradientDrawable().apply {
            cornerRadius = 32 * density
            setColor(when {
                main -> if (night) HorizonDecor.CREAM else HorizonDecor.INK_DARK
                night -> Color.argb(168, 29, 20, 42)
                else -> Color.argb(204, 240, 234, 228)
            })
            if (!main) setStroke(dp(1), HorizonDecor.withAlpha(ink, if (night) 0.16f else 0.1f))
        }
        button.background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(HorizonDecor.withAlpha(ink, 0.2f)), shape, null)
    }

    private fun button(textId: Int, action: () -> Unit) = label(20f, R.font.inter_semibold).apply {
        setText(textId)
        gravity = Gravity.CENTER
        maxLines = 1
        setPadding(dp(32), 0, dp(32), 0)
        isClickable = true
        isFocusable = true
        setOnClickListener { action() }
    }

    private fun label(sp: Float, fontId: Int) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        includeFontPadding = false
        typeface = font(fontId)
    }

    private fun font(id: Int) = runCatching { ResourcesCompat.getFont(context, id) }.getOrNull()
    private fun text(id: Int): String = context.getString(id)
    private fun tapped(what: String) = AppLog.i("Connecting screen: tapped $what (${steps.model(clock())})")
    private fun dp(value: Int) = (value * density).toInt()
    private fun at(top: Int, right: Int) = LayoutParams(-1, -2, Gravity.TOP).apply { setMargins(dp(44), dp(top), dp(right), 0) }

    companion object {
        private const val TICK_MS = 1_000L
        private const val LOG_EVERY_MS = 12_000L
        const val MARK = "OhJoinMark"
    }
}
