package com.andrerinas.openheadunit.main.horizon

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import com.andrerinas.openheadunit.utils.AppLog
import java.io.File

/**
 * The car's headlights, read from the screen dimming they cause ([HeadlightDimming]). Runs for the whole
 * app start, so a switch while CarPlay is in front is not missed.
 *
 * Sources, all read-only and needing no permission:
 *  - Android's brightness setting (Settings.System screen_brightness), watched;
 *  - the backlight driver's requested level (/sys/class/backlight/<device>/brightness and the LCD LED), read every
 *    two seconds.
 * It also logs every other Android system setting that changes, at most [MAX_SETTING_LOGS] per start, so a
 * drive log shows whether TopWay announces the headlights some other way (a key to read directly later).
 */
object HeadlightSensor {

    private const val PREFS = "horizon_headlights"
    private const val ANDROID_SOURCE = "android"
    private const val POLL_MS = 2_000L
    private const val MAX_SETTING_LOGS = 200
    private val BACKLIGHT_DIRS = listOf("/sys/class/backlight")
    private val EXTRA_FILES = listOf("/sys/class/leds/lcd-backlight/brightness")

    @Volatile var headlightsOn: Boolean? = null
        private set

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private var dimming: HeadlightDimming? = null
    private var handler: Handler? = null
    private var files: List<File> = emptyList()
    private val settingValues = HashMap<String, String?>()
    private var settingLogs = 0
    private const val RULE_PREFS = "horizon_headlight_rule"
    private var appContext: Context? = null
    @Volatile private var rule: HeadlightRule? = null
    @Volatile private var ruleValue: Int? = null
    private var ruleChannel: com.andrerinas.openheadunit.connection.carkey.topway.TwUtilChannel? = null

    fun addListener(listener: () -> Unit) { listeners.add(listener) }
    fun removeListener(listener: () -> Unit) { listeners.remove(listener) }

    fun start(context: Context) {
        if (handler != null) return
        val app = context.applicationContext
        appContext = app
        val thread = HandlerThread("headlights").apply { start() }
        val h = Handler(thread.looper)
        handler = h
        h.post {
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val learned = prefs.all.mapNotNull { (key, value) ->
                val parts = (value as? String)?.split(',')?.mapNotNull { it.toIntOrNull() }
                if (parts?.size == 2) key to (parts[0] to parts[1]) else null
            }.toMap()
            dimming = HeadlightDimming(learned)
            files = backlightFiles()
            AppLog.i("HeadlightSensor: sources android=${androidLevel(app)} " +
                files.joinToString(" ") { "${it.path}=${readLevel(it)}" }.ifEmpty { "no backlight files readable" } +
                " learned=${learned.entries.joinToString { "${it.key}:${it.value.first}/${it.value.second}" }.ifEmpty { "none" }}")
            snapshotSettings(app)
            runCatching {
                app.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true,
                    object : ContentObserver(h) {
                        override fun onChange(selfChange: Boolean, uri: Uri?) = onSettingChanged(app, uri)
                    })
            }.onFailure { AppLog.w("HeadlightSensor: cannot watch Android settings: ${it.message}") }
            applyRule(app, loadRule(app))
            read(app)
            h.postDelayed(object : Runnable {
                override fun run() { read(app); h.postDelayed(this, POLL_MS) }
            }, POLL_MS)
        }
    }

    private fun read(context: Context) {
        when (val source = rule?.source) {
            is HeadlightRule.Source.FileValue -> onRuleValue(HeadlightRule.firstNumber(runCatching { File(source.path).readText() }.getOrNull()))
            is HeadlightRule.Source.Setting -> onRuleValue(HeadlightRule.firstNumber(settingText(context, source)))
            else -> Unit
        }
        androidLevel(context)?.let { feed(context, ANDROID_SOURCE, it) }
        files.forEach { file -> readLevel(file)?.let { feed(context, file.path, it) } }
    }

    private fun feed(context: Context, source: String, level: Int) {
        val d = dimming ?: return
        val first = d.settled(source) == null
        // A rule found in the console session decides; the dimming guess is then only logged.
        if (rule != null) {
            d.onLevel(source, level, SystemClock.elapsedRealtime())?.let {
                AppLog.i("HeadlightSensor: screen ${if (it.headlightsOn) "dimmed" else "brightened"} (${it.source} ${it.from} -> ${it.to}); the rule decides")
            }
            return
        }
        val step = d.onLevel(source, level, SystemClock.elapsedRealtime())
        val next = when {
            step != null -> {
                AppLog.i("HeadlightSensor: headlights ${if (step.headlightsOn) "on" else "off"} " +
                    "(${step.source} ${step.from} -> ${step.to})")
                save(context, d)
                step.headlightsOn
            }
            first && headlightsOn == null -> d.classify(source, level)?.also {
                AppLog.i("HeadlightSensor: headlights ${if (it) "on" else "off"} at start ($source=$level, learned)")
            }
            else -> return
        } ?: return
        if (next != headlightsOn) {
            headlightsOn = next
            listeners.forEach { listener -> Handler(Looper.getMainLooper()).post(listener) }
        }
    }

    /** The console's view: the rule, its last raw value and the headlights. */
    fun describe(): String =
        "rule=${rule?.describe() ?: "none (screen dimming, then the clock)"} value=$ruleValue headlights=${headlightsOn ?: "unknown"}"

    /**
     * Sets (or with an empty [source], clears) the rule from the laptop console, keeps it and starts
     * reading it at once. Returns what is now in force, or why the rule was refused.
     */
    fun setRule(context: Context, source: String, mask: String?, on: String?): String {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(RULE_PREFS, Context.MODE_PRIVATE)
        val next = if (source.isBlank()) null else {
            val parsed = HeadlightRule.parseSource(source) ?: return "refused: source must be tw:<id>[:<ctor>]:arg1|arg2|byteN, file:/path or setting:<table>.<name>"
            HeadlightRule(parsed, mask?.let(HeadlightRule::number) ?: -1, on?.let(HeadlightRule::number) ?: 1)
        }
        prefs.edit().clear().apply {
            if (next != null) {
                putString("source", HeadlightRule.format(next.source)); putInt("mask", next.mask); putInt("on", next.on)
            }
        }.commit()
        val h = handler ?: return "saved; the sensor starts with the app"
        val done = java.util.concurrent.CountDownLatch(1)
        h.post { applyRule(app, next); done.countDown() }
        done.await(5, java.util.concurrent.TimeUnit.SECONDS)
        return describe()
    }

    private fun loadRule(context: Context): HeadlightRule? {
        val prefs = context.getSharedPreferences(RULE_PREFS, Context.MODE_PRIVATE)
        val source = prefs.getString("source", null)?.let(HeadlightRule::parseSource) ?: return null
        return HeadlightRule(source, prefs.getInt("mask", -1), prefs.getInt("on", 1))
    }

    /** Headlight thread. */
    private fun applyRule(context: Context, next: HeadlightRule?) {
        ruleChannel?.let { ch -> Handler(Looper.getMainLooper()).post { ch.close() } }
        ruleChannel = null
        rule = next
        ruleValue = null
        AppLog.i("HeadlightSensor: rule ${next?.describe() ?: "none"}")
        val source = next?.source as? HeadlightRule.Source.Tw ?: return
        val ch = com.andrerinas.openheadunit.connection.carkey.topway.TwUtilChannel(
            "headlight", shortArrayOf(source.id.toShort()),
            com.andrerinas.openheadunit.connection.carkey.topway.TwUtilChannel.ctorArgOf(source.ctor))
        ruleChannel = ch
        Handler(Looper.getMainLooper()).post {
            val error = ch.open(context) { what, a1, a2, obj ->
                if (what == source.id) handler?.post { onRuleValue(HeadlightRule.twValue(source.field, a1, a2, obj)) }
            }
            if (error != null) AppLog.w("HeadlightSensor: rule channel: $error")
        }
    }

    /** Headlight thread. */
    private fun onRuleValue(value: Int?) {
        val r = rule ?: return
        if (value == null || value == ruleValue) return
        ruleValue = value
        val on = r.headlightsOn(value)
        AppLog.i("HeadlightSensor: rule value $value -> headlights ${if (on) "on" else "off"}")
        if (on != headlightsOn) {
            headlightsOn = on
            listeners.forEach { listener -> Handler(Looper.getMainLooper()).post(listener) }
        }
    }

    private fun settingText(context: Context, s: HeadlightRule.Source.Setting): String? = runCatching {
        when (s.table) {
            "global" -> Settings.Global.getString(context.contentResolver, s.name)
            "secure" -> Settings.Secure.getString(context.contentResolver, s.name)
            else -> Settings.System.getString(context.contentResolver, s.name)
        }
    }.getOrNull()

    private fun save(context: Context, d: HeadlightDimming) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            d.learnedLevels().forEach { (source, l) -> putString(source, "${l.day},${l.night}") }
        }.apply()
    }

    private fun androidLevel(context: Context): Int? = runCatching {
        Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
    }.getOrNull()

    private fun backlightFiles(): List<File> {
        val found = ArrayList<File>()
        BACKLIGHT_DIRS.forEach { dir ->
            File(dir).listFiles()?.sortedBy { it.name }?.forEach { device -> found.add(File(device, "brightness")) }
        }
        EXTRA_FILES.forEach { found.add(File(it)) }
        return found.filter { readLevel(it) != null }
    }

    private fun readLevel(file: File): Int? = runCatching { file.readText().trim().toInt() }.getOrNull()

    private fun snapshotSettings(context: Context) = runCatching {
        context.contentResolver.query(Settings.System.CONTENT_URI, arrayOf("name", "value"), null, null, null)?.use { c ->
            while (c.moveToNext()) settingValues[c.getString(0)] = c.getString(1)
        }
    }

    private fun onSettingChanged(context: Context, uri: Uri?) {
        val key = uri?.lastPathSegment ?: return
        val value = runCatching { Settings.System.getString(context.contentResolver, key) }.getOrNull()
        val old = settingValues.put(key, value)
        if (old != value && settingLogs < MAX_SETTING_LOGS) {
            settingLogs++
            AppLog.i("HeadlightSensor: setting $key $old -> $value")
        }
        if (key == Settings.System.SCREEN_BRIGHTNESS) androidLevel(context)?.let { feed(context, ANDROID_SOURCE, it) }
    }
}
