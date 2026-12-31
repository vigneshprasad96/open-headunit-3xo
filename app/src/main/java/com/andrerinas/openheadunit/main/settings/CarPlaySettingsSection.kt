package com.andrerinas.openheadunit.main.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.andrerinas.openheadunit.BuildConfig
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.carplay.CarPlayLauncher
import com.andrerinas.openheadunit.carplay.CarPlayWireless
import com.andrerinas.openheadunit.carplay.IphoneAutoPair
import com.andrerinas.openheadunit.carplay.IphonePairingDialog
import com.andrerinas.openheadunit.carplay.WirelessCheckDialog
import com.andrerinas.openheadunit.carplay.console.RemoteConsoleDialog
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.ToastUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.shilapi.xcertplay.CarPlaySettings

/**
 * The Apple CarPlay tab of Head Unit Settings: the CarPlay options that apply to this head unit,
 * over USB and wireless, in the settings list's own rows. Each change is saved at once (CarPlay
 * keeps its own settings, apart from Android Auto's Save button) and applies at the iPhone's next
 * connection.
 *
 * [refresh] rebuilds the list after a change, so a row shows its new value.
 */
class CarPlaySettingsSection(private val context: Context, private val refresh: () -> Unit) {

    fun items(): List<SettingItem> {
        val c = context
        val items = mutableListOf<SettingItem>()

        items.add(SettingItem.CategoryHeader("cpConnection", R.string.cp_category_connection))
        if (!CarPlayLauncher.hasIdentity(c)) {
            items.add(SettingItem.InfoBanner("cpNoIdentity", R.string.cp_info_no_identity))
        }
        wirelessItems(items)
        items.add(SettingItem.SettingEntry(
            stableId = "cpHowTo",
            nameResId = R.string.cp_how_to_connect,
            value = c.getString(if (CarPlaySettings.wireless(c)) R.string.cpw_how_to_connect_value else R.string.cp_how_to_connect_value),
            onClick = { },
        ))
        items.add(SettingItem.InfoBanner("cpNextConnection", R.string.cp_info_next_connection))

        // --- Picture ------------------------------------------------------------------------
        items.add(SettingItem.CategoryHeader("cpPicture", R.string.cp_category_picture))
        items.add(toggle("cpRightHandDrive", R.string.cp_right_hand_drive, R.string.cp_right_hand_drive_desc,
            CarPlaySettings.rightHandDrive(c)) { CarPlaySettings.setRightHandDrive(c, it) })

        val nightModes = CarPlaySettings.NightMode.entries
        val nightLabels = listOf(R.string.cp_night_follow_android, R.string.cp_night_light_sensor,
            R.string.cp_night_day, R.string.cp_night_night).map { c.getString(it) }
        items.add(choice("cpNightMode", R.string.cp_night_mode, nightLabels,
            nightModes.indexOf(CarPlaySettings.nightMode(c))) { CarPlaySettings.setNightMode(c, nightModes[it]) })

        val sizes = CarPlaySettings.sizesMm
        val savedSize = CarPlaySettings.sizeMm(c)
        val sizeLabels = sizes.map { sizeLabel(it) }
        items.add(choice("cpSize", R.string.cp_size, sizeLabels, sizes.indexOf(savedSize),
            current = if (savedSize in sizes) null else c.getString(R.string.cp_size_custom, savedSize)) {
            CarPlaySettings.setSizeMm(c, sizes[it])
        })

        val resolutions = CarPlaySettings.resolutions
        items.add(choice("cpResolution", R.string.cp_resolution,
            resolutions.map { c.getString(R.string.cp_resolution_value, it) },
            resolutions.indexOf(CarPlaySettings.resolution(c)),
            current = c.getString(R.string.cp_resolution_value, CarPlaySettings.resolution(c))) {
            CarPlaySettings.setResolution(c, resolutions[it])
        })

        val rates = CarPlaySettings.frameRates
        items.add(choice("cpFrameRate", R.string.cp_frame_rate,
            rates.map { c.getString(R.string.cp_frame_rate_value, it) }, rates.indexOf(CarPlaySettings.frameRate(c)),
            current = c.getString(R.string.cp_frame_rate_value, CarPlaySettings.frameRate(c))) {
            CarPlaySettings.setFrameRate(c, rates[it])
        })

        items.add(toggle("cpHideBars", R.string.cp_hide_bars, R.string.cp_hide_bars_desc,
            CarPlaySettings.hideSystemBars(c)) { CarPlaySettings.setHideSystemBars(c, it) })

        val radii = CarPlaySettings.cornerRadii
        items.add(choice("cpCorners", R.string.cp_corners, radii.map { cornerLabel(it) },
            radii.indexOf(CarPlaySettings.cornerRadius(c))) { CarPlaySettings.setCornerRadius(c, radii[it]) })

        items.add(toggle("cpHevc", R.string.cp_hevc, R.string.cp_hevc_desc, CarPlaySettings.hevc(c)) {
            CarPlaySettings.setHevc(c, it)
        })
        items.add(toggle("cpSmooth", R.string.cp_smooth, R.string.cp_smooth_desc, CarPlaySettings.smoothVideo(c)) {
            CarPlaySettings.setSmoothVideo(c, it)
        })
        items.add(toggle("cpLowLatency", R.string.cp_low_latency, R.string.cp_low_latency_desc, CarPlaySettings.lowLatency(c)) {
            CarPlaySettings.setLowLatency(c, it)
        })
        items.add(toggle("cpFrameEnd", R.string.cp_frame_end, R.string.cp_frame_end_desc,
            com.andrerinas.openheadunit.carplay.CarPlaySession.frameEndMarker(c)) {
            com.andrerinas.openheadunit.carplay.CarPlaySession.setFrameEndMarker(c, it)
        })
        // DiPlay 0.2.23's video decoder guard (off by default there too): one decoder set up at a time, a refused
        // start retried a second later. A candidate for the crashes; its report line says lifecycleGuard=true.
        items.add(toggle("cpDecoderGuard", R.string.cp_decoder_guard, R.string.cp_decoder_guard_desc,
            com.shilapi.xcertplay.AirPlayPersistence.loadVideoLifecycleGuard(c)) {
            com.shilapi.xcertplay.AirPlayPersistence.saveVideoLifecycleGuard(c, it)
        })

        // --- Sound and calls ----------------------------------------------------------------
        items.add(SettingItem.CategoryHeader("cpSound", R.string.cp_category_sound))
        val levels = CarPlaySettings.navigationLevels
        items.add(choice("cpNavVolume", R.string.cp_nav_volume, levels.map { navLabel(it) },
            levels.indexOf(CarPlaySettings.navigationLevel(c)),
            current = navLabel(CarPlaySettings.navigationLevel(c))) { CarPlaySettings.setNavigationLevel(c, levels[it]) })

        val boosts = com.andrerinas.openheadunit.carplay.CarPlaySession.micBoosts
        val boostLabels = listOf(R.string.cp_mic_boost_normal, R.string.cp_mic_boost_loud, R.string.cp_mic_boost_louder).map { c.getString(it) }
        items.add(choice("cpMicBoost", R.string.cp_mic_boost, boostLabels,
            boosts.indexOf(com.andrerinas.openheadunit.carplay.CarPlaySession.micBoost(c))) {
            com.andrerinas.openheadunit.carplay.CarPlaySession.setMicBoost(c, boosts[it])
        })

        val session = com.andrerinas.openheadunit.carplay.CarPlaySession
        val channelLabels = listOf(R.string.cp_mic_channel_auto, R.string.cp_mic_channel_left, R.string.cp_mic_channel_right,
            R.string.cp_mic_channel_mix, R.string.cp_mic_channel_mono).map { c.getString(it) }
        items.add(choice("cpMicChannel", R.string.cp_mic_channel, channelLabels,
            session.micChannels.indexOf(session.micChannel(c))) { session.setMicChannel(c, session.micChannels[it]) })
        val trackLabels = listOf(R.string.cp_wheel_tracks_auto, R.string.cp_wheel_tracks_carplay, R.string.cp_wheel_tracks_car)
            .map { c.getString(it) }
        items.add(choice("cpWheelTracks", R.string.cp_wheel_tracks, trackLabels,
            session.wheelTrackModes.indexOf(session.wheelTrackKeys(c))) { session.setWheelTrackKeys(c, session.wheelTrackModes[it]) })
        val suppressionLabels = listOf(R.string.cp_echo_suppression_strong, R.string.cp_echo_suppression_normal).map { c.getString(it) }
        items.add(choice("cpEchoSuppression", R.string.cp_echo_suppression, suppressionLabels,
            session.echoSuppressions.indexOf(session.echoSuppression(c))) { session.setEchoSuppression(c, session.echoSuppressions[it]) })

        items.add(toggle("cpMusicStart", R.string.cp_music_start, R.string.cp_music_start_desc,
            com.andrerinas.openheadunit.carplay.MusicOnConnect.enabled(c)) { on ->
            com.andrerinas.openheadunit.carplay.MusicOnConnect.setEnabled(c, on)
        })
        items.add(toggle("cpFm", R.string.cp_fm, R.string.cp_fm_desc,
            com.andrerinas.openheadunit.carplay.FmWithCarPlay.enabled(c)) { on ->
            com.andrerinas.openheadunit.carplay.FmWithCarPlay.setEnabled(c, on)
        })

        val buffers = CarPlaySettings.musicBuffers
        items.add(choice("cpMusicBuffer", R.string.cp_music_buffer,
            buffers.map { c.getString(R.string.cp_music_buffer_value, it) }, buffers.indexOf(CarPlaySettings.musicBuffer(c)),
            current = c.getString(R.string.cp_music_buffer_value, CarPlaySettings.musicBuffer(c))) {
            CarPlaySettings.setMusicBuffer(c, buffers[it])
        })
        if (CarPlaySettings.wireless(c)) {
            val wirelessBuffers = CarPlaySettings.wirelessMusicBuffers
            items.add(choice("cpwMusicBuffer", R.string.cpw_music_buffer,
                wirelessBuffers.map { c.getString(R.string.cp_music_buffer_value, it) },
                wirelessBuffers.indexOf(CarPlaySettings.wirelessMusicBuffer(c)),
                current = c.getString(R.string.cp_music_buffer_value, CarPlaySettings.wirelessMusicBuffer(c))) {
                CarPlaySettings.setWirelessMusicBuffer(c, wirelessBuffers[it])
            })
        }
        when (com.andrerinas.openheadunit.utils.AudioOutputInfo.nativeSampleRate(c)) {
            44_100 -> items.add(toggle("cpMatchRate", R.string.cpa_match_rate, R.string.cpa_match_rate_desc,
                com.andrerinas.openheadunit.carplay.CarPlaySession.matchUnitSampleRate(c)) {
                com.andrerinas.openheadunit.carplay.CarPlaySession.setMatchUnitSampleRate(c, it)
            })
            48_000 -> items.add(SettingItem.InfoBanner("cpRate48", R.string.cpa_rate_48))
            else -> Unit
        }
        items.add(toggle("cpAudioFocus", R.string.cp_audio_focus, R.string.cp_audio_focus_desc, CarPlaySettings.audioFocus(c)) {
            CarPlaySettings.setAudioFocus(c, it)
        })
        items.add(toggle("cpBufferedMusic", R.string.cp_buffered_music, R.string.cp_buffered_music_desc,
            CarPlaySettings.bufferedMusic(c)) { CarPlaySettings.setBufferedMusic(c, it) })
        items.add(toggle("cpDropBluetooth", R.string.cp_drop_bluetooth, R.string.cp_drop_bluetooth_desc,
            com.andrerinas.openheadunit.carplay.CarPlaySession.dropBluetoothDuringCarPlay(c)) {
            com.andrerinas.openheadunit.carplay.CarPlaySession.setDropBluetoothDuringCarPlay(c, it)
        })
        items.add(toggle("cpEcho", R.string.cp_echo, R.string.cp_echo_desc, CarPlaySettings.echoCancellation(c)) {
            CarPlaySettings.setEchoCancellation(c, it)
        })
        items.add(toggle("cpVoice", R.string.cp_voice, R.string.cp_voice_desc, CarPlaySettings.clearerVoices(c)) {
            CarPlaySettings.setClearerVoices(c, it)
        })

        // --- Troubleshooting ----------------------------------------------------------------
        items.add(SettingItem.CategoryHeader("cpTrouble", R.string.cp_category_trouble))
        items.add(toggle("cpFpsCounter", R.string.cp_fps_counter, R.string.cp_fps_counter_desc, CarPlaySettings.fpsCounter(c)) {
            CarPlaySettings.setFpsCounter(c, it)
        })
        items.add(toggle("cpDebugLogs", R.string.cp_debug_logs, R.string.cp_debug_logs_desc, CarPlaySettings.debugLogs(c)) {
            CarPlaySettings.setDebugLogs(c, it)
        })
        items.add(SettingItem.SettingEntry(
            stableId = "cpReport",
            nameResId = R.string.cp_report,
            value = c.getString(R.string.cp_report_desc),
            onClick = { saveReport() },
        ))
        items.add(SettingItem.SettingEntry(
            stableId = "cpCopyLogs",
            nameResId = R.string.cp_copy_logs,
            value = c.getString(R.string.cp_copy_logs_desc),
            onClick = { copyLogs() },
        ))
        // 2.6.5 experiment: root through the unit's own ADB, and Apple's device tag on the car hotspot.
        val rooted = com.andrerinas.openheadunit.carplay.RootAccess.rootWorked(c)
        items.add(SettingItem.SettingEntry(
            stableId = "cpRootCheck",
            nameResId = R.string.cp_root_check,
            value = c.getString(if (rooted) R.string.cp_root_check_ok else R.string.cp_root_check_desc),
            onClick = { rootCheck() },
        ))
        // 2.6.6: only after this app switched the unit's debugging on itself.
        if (com.andrerinas.openheadunit.carplay.RootAccess.debuggingFlagsSet(c)) items.add(SettingItem.SettingEntry(
            stableId = "cpRootUndo",
            nameResId = R.string.cp_root_undo,
            value = c.getString(R.string.cp_root_undo_desc),
            onClick = {
                Thread({
                    val out = com.andrerinas.openheadunit.carplay.RootAccess.switchOffDebuggingFlags(c)
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        refresh()
                        ToastUtils.showToast(c, c.getString(R.string.cp_root_undo_done) + " " + out.trim(), Toast.LENGTH_LONG, force = true)
                    }
                }, "oh-root-undo").start()
            },
        ))
        items.add(toggle("cpAppleTag", R.string.cp_apple_tag, R.string.cp_apple_tag_desc,
            com.andrerinas.openheadunit.carplay.RootAccess.appleTag(c)) { on ->
            com.andrerinas.openheadunit.carplay.RootAccess.setAppleTag(c, on)
            if (on) Thread({
                val answer = com.andrerinas.openheadunit.carplay.RootAccess.applyAppleTag(c)
                AppLog.i("CarPlay settings: Apple tag now: ${answer ?: "no root (Check root access first)"}")
            }, "oh-apple-tag").start()
        })
        items.add(SettingItem.SettingEntry(
            stableId = "cpConsole",
            nameResId = R.string.console_title,
            value = RemoteConsoleDialog.status(c),
            onClick = { activity()?.let { RemoteConsoleDialog.show(it) { refresh() } } },
        ))
        val showAll = com.andrerinas.openheadunit.carplay.CarPlaySession.showAllSettings(c)
        val shown = if (showAll) items else essentials(items)
        return shown + toggle("cpShowAll", R.string.cp_show_all, R.string.cp_show_all_desc, showAll) {
            com.andrerinas.openheadunit.carplay.CarPlaySession.setShowAllSettings(c, it)
        }
    }

    /**
     * Open Headunit 3XO (2.6.0): what is left once the trials are over. Everything proven in the car is now
     * the saved value (wireless route, hotspot, buffers, echo cancelling...), so only the everyday choices
     * and the two help tools stay; "Show every CarPlay setting" brings the rest back, unchanged. A section
     * header stays only when something of its section does.
     */
    private fun essentials(items: List<SettingItem>): List<SettingItem> {
        val kept = ArrayList<SettingItem>()
        var header: SettingItem? = null
        for (item in items) {
            when {
                item is SettingItem.CategoryHeader -> header = item
                item.stableId in ESSENTIAL_IDS -> {
                    header?.let { kept.add(it) }
                    header = null
                    kept.add(item)
                }
            }
        }
        return kept
    }

    private companion object {
        val ESSENTIAL_IDS = setOf(
            "cpNoIdentity", "cpwWireless",
            "cpNightMode", "cpSize",
            "cpNavVolume", "cpMicBoost", "cpMicChannel", "cpEchoSuppression", "cpWheelTracks", "cpMusicStart", "cpFm",
            "cpCopyLogs", "cpRootCheck", "cpRootUndo", "cpAppleTag", "cpConsole",
        )
    }

    /**
     * Wireless CarPlay: the switch, then (when on) the iPhone, how it joins the Wi-Fi, the car hotspot's
     * details in that mode, and starting by itself. The head-unit check is there either way, so the
     * driver can find out whether wireless can work here before turning it on.
     */
    private fun wirelessItems(items: MutableList<SettingItem>) {
        val c = context
        val wireless = CarPlaySettings.wireless(c)
        items.add(toggle("cpwWireless", R.string.cpw_wireless, R.string.cpw_wireless_desc, wireless) { on ->
            CarPlaySettings.setWireless(c, on)
            CarPlayWireless.applyRoute(c)
            CarPlayWireless.resetAutoMisses(c)
            if (on && CarPlayWireless.route(c) == CarPlayWireless.Route.ANDROID_BLUETOOTH &&
                CarPlaySettings.iphoneAddress(c) == null) {
                // The iPhone on the car's Bluetooth can be asked to pair directly (a pop-up on it);
                // otherwise search for it from here.
                val onCar = CarPlayWireless.carBluetoothPhone()
                if (onCar != null) IphoneAutoPair.offer(c, onCar) { refresh() }
                else activity()?.let { IphonePairingDialog(it, refresh).choose() }
            }
        })
        if (wireless) {
            val routes = CarPlayWireless.Route.entries
            val routeLabels = listOf(R.string.cpw_route_android, R.string.cpw_route_module).map { c.getString(it) }
            items.add(choice("cpwRoute", R.string.cpw_route, routeLabels, routes.indexOf(CarPlayWireless.route(c))) {
                CarPlayWireless.setRoute(c, routes[it])
                CarPlayWireless.resetAutoMisses(c)
            })
            if (CarPlayWireless.route(c) == CarPlayWireless.Route.CAR_MODULE) {
                items.add(SettingItem.InfoBanner("cpwRouteModule", R.string.cpw_route_module_info))
            } else {
                val address = CarPlaySettings.iphoneAddress(c)
                val iphoneValue = when {
                    address == null -> c.getString(R.string.cpw_iphone_none)
                    CarPlayWireless.chosenIphone(c) == null -> c.getString(R.string.cpw_iphone_unpaired, CarPlaySettings.iphoneName(c))
                    else -> CarPlaySettings.iphoneName(c)
                }
                items.add(SettingItem.SettingEntry(
                    stableId = "cpwIphone",
                    nameResId = R.string.cpw_iphone,
                    value = iphoneValue,
                    onClick = { activity()?.let { IphonePairingDialog(it, refresh).choose() } },
                ))
            }

            val modes = CarPlaySettings.WifiMode.entries
            val modeLabels = listOf(R.string.cpw_wifi_direct, R.string.cpw_wifi_hotspot).map { c.getString(it) }
            items.add(choice("cpwWifi", R.string.cpw_wifi, modeLabels, modes.indexOf(CarPlaySettings.wifiMode(c))) {
                CarPlaySettings.setWifiMode(c, modes[it])
                CarPlayWireless.resetAutoMisses(c)
            })
            if (CarPlaySettings.wifiMode(c) == CarPlaySettings.WifiMode.CAR_HOTSPOT) {
                val name = CarPlaySettings.hotspotName(c)
                items.add(SettingItem.SettingEntry(
                    stableId = "cpwHotspot",
                    nameResId = R.string.cpw_hotspot,
                    value = if (name.isBlank()) c.getString(R.string.cpw_hotspot_not_set) else name,
                    onClick = { editHotspot() },
                ))
                items.add(toggle("cpwHotspotStart", R.string.cpw_hotspot_start, R.string.cpw_hotspot_start_desc,
                    CarPlaySettings.startHotspot(c)) { on ->
                    CarPlaySettings.setStartHotspot(c, on)
                    if (on && !CarPlaySettings.canStartHotspot(c)) askWriteSettings()
                })
            }
            items.add(toggle("cpwAutoStart", R.string.cpw_auto_start, R.string.cpw_auto_start_desc,
                CarPlayWireless.autoStart(c)) { CarPlayWireless.setAutoStart(c, it) })
        }
        items.add(SettingItem.SettingEntry(
            stableId = "cpwCheck",
            nameResId = R.string.cpw_check,
            value = c.getString(R.string.cpw_check_desc),
            onClick = { activity()?.let { WirelessCheckDialog.show(it) { refresh() } } },
        ))
    }

    /** The car hotspot's name and password, as set in the unit's own hotspot settings. */
    private fun editHotspot() {
        val c = context
        val density = c.resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val form = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val nameField = EditText(c).apply {
            setHint(R.string.cpw_hotspot_name)
            setText(CarPlaySettings.hotspotName(c))
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine()
        }
        val passwordField = EditText(c).apply {
            setHint(R.string.cpw_hotspot_password)
            setText(CarPlaySettings.hotspotPassword(c))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setSingleLine()
        }
        form.addView(TextView(c).apply { setText(R.string.cpw_hotspot_help) })
        form.addView(nameField)
        form.addView(passwordField)
        val dialog = MaterialAlertDialogBuilder(c, R.style.DarkAlertDialog)
            .setTitle(R.string.cpw_hotspot)
            .setView(form)
            .setPositiveButton(R.string.cpw_save, null)
            .setNeutralButton(R.string.cpw_hotspot_open_settings, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = nameField.text.toString().trim()
                val error = CarPlaySettings.setHotspot(c, name, passwordField.text.toString())
                if (error != null) {
                    ToastUtils.showToast(c, error, Toast.LENGTH_LONG, force = true)
                    return@setOnClickListener
                }
                if (CarPlaySettings.hotspotNameMayNotReachIphone(name)) {
                    ToastUtils.showToast(c, c.getString(R.string.cpw_hotspot_name_warning), Toast.LENGTH_LONG, force = true)
                }
                AppLog.i("CarPlay settings: car hotspot name and password saved")
                dialog.dismiss()
                refresh()
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { openHotspotSettings() }
        }
        dialog.show()
    }

    /** The unit's own hotspot settings (Android's tethering page). */
    private fun openHotspotSettings() {
        val c = context
        val tether = Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings")
        val ok = runCatching { c.startActivity(tether.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess ||
            runCatching { c.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        if (!ok) ToastUtils.showToast(c, c.getString(R.string.cpw_hotspot_no_settings), Toast.LENGTH_LONG, force = true)
    }

    /** "Modify system settings" for this app, which lets CarPlay switch the car hotspot on. */
    private fun askWriteSettings() {
        val c = context
        ToastUtils.showToast(c, c.getString(R.string.cpw_hotspot_allow), Toast.LENGTH_LONG, force = true)
        runCatching {
            c.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${c.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { AppLog.w("CarPlay settings: no screen for Modify system settings: ${it.message}") }
    }

    private fun activity(): Activity? {
        var c: Context? = context
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return null
    }

    private fun toggle(id: String, name: Int, description: Int, checked: Boolean, save: (Boolean) -> Unit) =
        SettingItem.ToggleSettingEntry(
            stableId = id,
            nameResId = name,
            descriptionResId = description,
            isChecked = checked,
            onCheckedChanged = { value ->
                save(value)
                AppLog.i("CarPlay settings: $id = $value")
                refresh()
            },
        )

    /** A row showing the current choice; a tap lists the choices. [current] names a saved value not in the list. */
    private fun choice(id: String, name: Int, labels: List<String>, selected: Int, current: String? = null, save: (Int) -> Unit) =
        SettingItem.SettingEntry(
            stableId = id,
            nameResId = name,
            value = current ?: labels.getOrNull(selected).orEmpty(),
            searchKeywords = labels.joinToString(" "),
            onClick = {
                MaterialAlertDialogBuilder(context, R.style.DarkAlertDialog)
                    .setTitle(name)
                    .setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, index ->
                        save(index)
                        AppLog.i("CarPlay settings: $id = ${labels[index]}")
                        dialog.dismiss()
                        refresh()
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            },
        )

    private fun sizeLabel(mm: Int): String = when (CarPlaySettings.sizeName(mm)) {
        "Large" -> context.getString(R.string.cp_size_large)
        "Medium" -> context.getString(R.string.cp_size_medium)
        "Small" -> context.getString(R.string.cp_size_small)
        else -> context.getString(R.string.cp_size_custom, mm)
    }

    private fun cornerLabel(dp: Int): String =
        if (dp == 0) context.getString(R.string.cp_corners_off) else context.getString(R.string.cp_corners_value, dp)

    private fun navLabel(db: Int): String =
        if (db == 0) context.getString(R.string.cp_nav_volume_full) else context.getString(R.string.cp_nav_volume_value, db)

    /**
     * "Check root access" (2.6.5): opens the unit's ADB, has the driver approve it once, checks `su`, and
     * shows what it found. Every step also goes to the drive log.
     */
    private fun rootCheck() {
        val app = context.applicationContext
        val host = activity()
        ToastUtils.showToast(app, app.getString(R.string.cp_root_check_working), Toast.LENGTH_SHORT, force = true)
        Thread({
            val result = runCatching { com.andrerinas.openheadunit.carplay.RootAccess.check(app) }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                refresh()
                val check = result.getOrNull()
                val message = when (check) {
                    is com.andrerinas.openheadunit.carplay.RootAccess.Check.NeedsUsbDebugging -> app.getString(R.string.cp_root_needs_debugging)
                    is com.andrerinas.openheadunit.carplay.RootAccess.Check.RestartNeeded -> app.getString(R.string.cp_root_restart_needed)
                    is com.andrerinas.openheadunit.carplay.RootAccess.Check.NeedsApproval -> app.getString(R.string.cp_root_needs_approval)
                    is com.andrerinas.openheadunit.carplay.RootAccess.Check.NoAdb -> app.getString(R.string.cp_root_no_adb)
                    is com.andrerinas.openheadunit.carplay.RootAccess.Check.NoRoot -> app.getString(R.string.cp_root_no_root)
                    is com.andrerinas.openheadunit.carplay.RootAccess.Check.Root ->
                        app.getString(R.string.cp_root_ok, check.channel?.toString() ?: "?")
                    null -> app.getString(R.string.cp_root_no_adb) + " (" + result.exceptionOrNull()?.message + ")"
                } + (check?.lines?.takeIf { it.isNotEmpty() }?.let {
                    // 2.6.8: the steps themselves, so the driver can read them out without a log.
                    "\n\n" + it.takeLast(8).joinToString("\n") { line -> "• " + line.take(160) }
                } ?: "")
                if (host != null && !host.isFinishing) {
                    val dialog = android.app.AlertDialog.Builder(host).setTitle(R.string.cp_root_check)
                        .setMessage(message).setPositiveButton(android.R.string.ok, null)
                    if (check is com.andrerinas.openheadunit.carplay.RootAccess.Check.NeedsUsbDebugging) {
                        dialog.setNeutralButton(R.string.cp_root_open_developer) { _, _ ->
                            runCatching {
                                host.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                            }.onFailure {
                                runCatching { host.startActivity(android.content.Intent(android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS)) }
                            }
                        }
                    }
                    dialog.show()
                } else ToastUtils.showToast(app, message, Toast.LENGTH_LONG, force = true)
            }
        }, "oh-root-check").start()
    }

    /** "Copy logs to USB" (2.5.7): the zip goes to the pendrive, or to Download/OpenHeadunit when none is writable. */
    private fun copyLogs() {
        val app = context.applicationContext
        val host = activity()
        // On screen until the copy is checked, so nobody pulls the pendrive early or taps twice.
        val working = if (host != null && !host.isFinishing) {
            android.app.AlertDialog.Builder(host).setTitle(R.string.cp_copy_logs)
                .setMessage(R.string.cp_copy_logs_working).setCancelable(false).show()
        } else {
            ToastUtils.showToast(app, app.getString(R.string.cp_copy_logs_working), Toast.LENGTH_LONG, force = true)
            null
        }
        Thread({
            val result = runCatching { com.andrerinas.openheadunit.carplay.LogExport.export(app) }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                runCatching { working?.dismiss() }
                val message = result.fold(
                    onSuccess = { r ->
                        if (r.onUsb) app.getString(R.string.cp_copy_logs_usb, r.where, r.bytes / 1024)
                        else app.getString(R.string.cp_copy_logs_downloads, r.where)
                    },
                    onFailure = { e ->
                        AppLog.e("CarPlay settings: copy logs failed: ${e.message}")
                        app.getString(R.string.cp_copy_logs_failed, e.message ?: e.javaClass.simpleName)
                    },
                )
                if (host != null && !host.isFinishing) {
                    android.app.AlertDialog.Builder(host).setTitle(R.string.cp_copy_logs)
                        .setMessage(message).setPositiveButton(android.R.string.ok, null).show()
                } else ToastUtils.showToast(app, message, Toast.LENGTH_LONG, force = true)
            }
        }, "copy-logs").start()
    }

    private fun saveReport() {
        val app = context.applicationContext
        ToastUtils.showToast(app, app.getString(R.string.cp_report_saving), Toast.LENGTH_SHORT, force = true)
        Thread({
            val result = runCatching { CarPlaySettings.saveDiagnosticReport(app, BuildConfig.VERSION_NAME) }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                result.onSuccess { where ->
                    AppLog.i("CarPlay settings: report saved to $where")
                    ToastUtils.showToast(app, app.getString(R.string.cp_report_saved, where), Toast.LENGTH_LONG, force = true)
                }.onFailure { error ->
                    AppLog.e("CarPlay settings: report failed: ${error.message}")
                    ToastUtils.showToast(app, app.getString(R.string.cp_report_failed, error.message ?: error.javaClass.simpleName),
                        Toast.LENGTH_LONG, force = true)
                }
            }
        }, "carplay-report").start()
    }
}
