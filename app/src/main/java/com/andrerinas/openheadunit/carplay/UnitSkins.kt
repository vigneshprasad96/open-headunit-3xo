package com.andrerinas.openheadunit.carplay

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.utils.AppLog
import java.io.File

/**
 * Nebula's look for the car's own apps (2.8.0, a test with the Radio first).
 *
 * TopWay's apps are not changed: Android 8 can lay a second, pictures-only app over another one (a runtime
 * resource overlay). Installing and switching on such an app is allowed to the unit's ADB shell, which this
 * app already reaches for the logs. Turning the switch off removes the skin, and the old look is back.
 * The skins are built by skins/build-radio.sh into assets/skins.
 */
object UnitSkins {

    enum class Skin(val app: String, val pack: String, val asset: String) {
        RADIO("com.tw.radio", "com.andrerinas.openheadunit.skin.radio", "skins/radio.apk"),
    }

    enum class Outcome(val text: Int) {
        ON(R.string.skin_on),
        OFF(R.string.skin_off),
        NO_ADB(R.string.skin_no_adb),
        NOT_INSTALLED(R.string.skin_not_installed),
        NOT_SWITCHED_ON(R.string.skin_not_switched_on),
        NOT_REMOVED(R.string.skin_not_removed),
    }

    private const val PREFS = "unit_skins"
    private const val TEMP = "/data/local/tmp/oh-skin.apk"
    private const val LIST_MARK = "OH-LIST"
    /** Installing is slow on this unit. */
    private const val SHELL_MS = 90_000

    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile var working: Skin? = null
        private set

    /** The car has the app this skin is for. */
    fun isFor(context: Context, skin: Skin): Boolean = installed(context, skin.app)

    fun isOn(context: Context, skin: Skin): Boolean = prefs(context).getBoolean(skin.pack, false) && installed(context, skin.pack)

    /** What the last try led to, for the screen; null before the first. */
    fun lastResult(context: Context, skin: Skin): String? = prefs(context).getString("result_${skin.pack}", null)

    /** Main thread. Puts [skin] on or takes it off in the background, then runs [done] on the main thread. */
    fun set(context: Context, skin: Skin, on: Boolean, done: () -> Unit) {
        if (working != null) return
        working = skin
        val app = context.applicationContext
        Thread({
            val (outcome, answer) = runCatching { if (on) putOn(app, skin) else takeOff(app, skin) }
                .getOrElse { (if (on) Outcome.NOT_INSTALLED else Outcome.NOT_REMOVED) to "${it.javaClass.simpleName} ${it.message}" }
            AppLog.i("UnitSkins: ${skin.app} ${if (on) "on" else "off"}: $outcome; the unit answered: ${answer.trim().replace('\n', '|').take(600)}")
            main.post {
                val why = if (outcome == Outcome.ON || outcome == Outcome.OFF || outcome == Outcome.NO_ADB) "" else reason(answer)
                prefs(app).edit().apply {
                    if (outcome == Outcome.ON) putBoolean(skin.pack, true)
                    if (outcome == Outcome.OFF) putBoolean(skin.pack, false)
                    putString("result_${skin.pack}", app.getString(outcome.text) + if (why.isEmpty()) "" else " ($why)")
                }.apply()
                working = null
                done()
            }
        }, "oh-unit-skin").apply { isDaemon = true }.start()
    }

    private fun putOn(app: Context, skin: Skin): Pair<Outcome, String> {
        // The shell user cannot read this app's private files, but it can read its folder on the shared storage.
        val file = File(app.getExternalFilesDir(null) ?: return Outcome.NOT_INSTALLED to "no shared storage", "skin.apk")
        app.assets.open(skin.asset).use { source -> file.outputStream().use { source.copyTo(it) } }
        val answer = try { shell(app, installScript(file.path, skin)) } finally { file.delete() }
        return (answer?.let { afterInstall(it, skin) } ?: Outcome.NO_ADB) to answer.orEmpty()
    }

    private fun takeOff(app: Context, skin: Skin): Pair<Outcome, String> {
        val answer = shell(app, removeScript(skin))
        return (answer?.let { afterRemove(it, skin) } ?: Outcome.NO_ADB) to answer.orEmpty()
    }

    // The driver is at the screen, so the unit may ask them to allow debugging.
    private fun shell(app: Context, script: String): String? = RootAccess.shellCommand(app, script, SHELL_MS, mayAsk = true)

    internal fun installScript(file: String, skin: Skin): String =
        "cp '$file' $TEMP && chmod 644 $TEMP && pm install -r $TEMP 2>&1; rm -f $TEMP; " +
            "cmd overlay enable --user 0 ${skin.pack} 2>&1; echo $LIST_MARK; cmd overlay list 2>&1 | grep ${skin.pack}"

    internal fun removeScript(skin: Skin): String =
        "cmd overlay disable --user 0 ${skin.pack} 2>&1; pm uninstall ${skin.pack} 2>&1; echo $LIST_MARK; pm list packages ${skin.pack} 2>&1"

    /** Android's own list is the proof: "[x] name" is on, "[ ] name" installed but off. */
    internal fun afterInstall(answer: String, skin: Skin): Outcome {
        val line = answer.substringAfter(LIST_MARK, "").lines().firstOrNull { skin.pack in it }
        return when {
            line == null -> Outcome.NOT_INSTALLED
            line.trim().startsWith("[x]") -> Outcome.ON
            else -> Outcome.NOT_SWITCHED_ON
        }
    }

    internal fun afterRemove(answer: String, skin: Skin): Outcome = when {
        LIST_MARK !in answer -> Outcome.NOT_REMOVED
        skin.pack in answer.substringAfter(LIST_MARK) -> Outcome.NOT_REMOVED
        else -> Outcome.OFF
    }

    /** The unit's own words for a refusal, short enough for the screen. */
    internal fun reason(answer: String): String = answer.substringBefore(LIST_MARK).lines().map { it.trim() }
        .lastOrNull { it.isNotEmpty() && !it.startsWith("Success") }.orEmpty().take(120)

    private fun installed(context: Context, name: String) = runCatching { context.packageManager.getPackageInfo(name, 0) }.isSuccess
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
