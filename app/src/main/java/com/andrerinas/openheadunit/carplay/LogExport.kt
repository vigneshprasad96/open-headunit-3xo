package com.andrerinas.openheadunit.carplay

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import com.andrerinas.openheadunit.BuildConfig
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.DriveLog
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * "Copy logs to USB" (2.5.7): every drive log, crash file and saved setting, in one zip, onto the USB
 * pendrive, for when the laptop console cannot be reached. The unit's file manager could not open
 * Android/data, where the logs live (2026-12-10).
 *
 * Where it goes, first that works: the root of a removable volume (from Android's own volume list, then
 * the usual head-unit mount points), the app's folder on that volume, and when no USB is writable,
 * Download/OpenHeadunit on the unit, which every file manager shows. The zip's info.txt lists each place
 * tried and why it failed.
 */
object LogExport {

    data class Result(val where: String, val onUsb: Boolean, val bytes: Long)

    private val MOUNT_ROOTS = listOf("/storage", "/mnt/media_rw", "/mnt", "/mnt/usb_storage", "/storage/usb")
    private val NOT_USB = setOf("emulated", "self", "sdcard", "sdcard0", "sdcard1", "runtime", "secure", "asec",
        "obb", "user", "appfuse", "expand", "pass_through", "media_rw", "vendor", "product", "installer", "data_mirror")

    fun export(context: Context): Result {
        val app = context.applicationContext
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val name = "openheadunit-logs-$stamp.zip"
        val tried = ArrayList<String>()
        // Run once even when the first place to write fails.
        val unitCheck = lazy { runCatching { UnitCheck.report(app) }.getOrElse { "unit check failed: $it" } }
        for (dir in usbCandidates(app, tried)) {
            val target = File(dir, name)
            val ok = runCatching {
                dir.mkdirs()
                java.io.FileOutputStream(target).use { out ->
                    writeZip(app, NonClosing(out), stamp, tried, unitCheck)
                    out.flush()
                    // A USB drive caches writes: without this the file was 0 bytes once unplugged (2.5.7).
                    out.fd.sync()
                }
                target.length() > 0
            }.getOrElse { tried.add("${dir.path}: ${it.javaClass.simpleName} ${it.message}"); false }
            if (ok) {
                AppLog.i("LogExport: ${target.length()} bytes to ${target.path}")
                return Result(target.path, true, target.length())
            }
            runCatching { target.delete() }
        }
        val saved = saveToDownloads(app, name) { out -> writeZip(app, out, stamp, tried, unitCheck) }
        AppLog.i("LogExport: no writable USB (${tried.size} tried); saved to $saved")
        return Result(saved, false, -1)
    }

    /** Folders on removable volumes, most likely first; each reason a place was skipped goes into [tried]. */
    private fun usbCandidates(context: Context, tried: MutableList<String>): List<File> {
        val out = LinkedHashSet<File>()
        // Android's own list of removable volumes (the path is hidden API before Android 11).
        runCatching {
            val sm = context.getSystemService(StorageManager::class.java)
            sm?.storageVolumes?.filter { it.isRemovable && it.state == Environment.MEDIA_MOUNTED }?.forEach { v ->
                val path = if (Build.VERSION.SDK_INT >= 30) v.directory?.path
                else runCatching { v.javaClass.getMethod("getPath").invoke(v) as? String }.getOrNull()
                if (path != null) out.add(File(path)) else tried.add("volume ${v.getDescription(context)}: no path")
            }
        }.onFailure { tried.add("storage volumes: ${it.message}") }
        // The app's own folder on each other volume (writable without permission where Android lists it).
        context.getExternalFilesDirs(null).drop(1).filterNotNull().forEach { appDir ->
            val root = appDir.path.substringBefore("/Android/data/")
            out.add(File(root))
            out.add(appDir)
        }
        // Head-unit firmwares mount USB in their own places.
        MOUNT_ROOTS.forEach { base ->
            File(base).listFiles()?.filter { it.isDirectory && it.name !in NOT_USB && !it.name.startsWith(".") }
                ?.forEach { out.add(it) }
        }
        val primary = runCatching { Environment.getExternalStorageDirectory().canonicalPath }.getOrNull()
        return out.filter { dir ->
            val canonical = runCatching { dir.canonicalPath }.getOrDefault(dir.path)
            when {
                primary != null && (canonical == primary || canonical.startsWith("$primary/")) -> false
                !dir.isDirectory -> { tried.add("${dir.path}: not a folder"); false }
                !dir.canWrite() -> { tried.add("${dir.path}: not writable"); false }
                else -> true
            }
        }.map { File(it, "OpenHeadunit-logs") }
    }

    /** Lets the zip finish (and close its own stream) while the file stays open for the sync. */
    private class NonClosing(out: OutputStream) : java.io.FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
        override fun close() = flush()
    }

    private fun writeZip(context: Context, out: OutputStream, stamp: String, tried: List<String>, unitCheck: Lazy<String>) {
        ZipOutputStream(out.buffered()).use { zip ->
            fun addDir(dir: File, prefix: String) {
                dir.walkTopDown().filter { it.isFile }.forEach { file ->
                    runCatching {
                        zip.putNextEntry(ZipEntry(prefix + "/" + file.relativeTo(dir).path))
                        file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            addDir(DriveLog.root(context), "drive-logs")
            addDir(File(base, "crashes"), "crashes")
            addDir(File(context.applicationInfo.dataDir, "shared_prefs"), "settings")
            // 2.6.4: the unit's own read-only check (root, boot, Wi-Fi), as the laptop console would not connect in the car.
            zip.putNextEntry(ZipEntry("unit-check.txt"))
            zip.write(unitCheck.value.toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("info.txt"))
            zip.write(buildString {
                appendLine("Open Headunit ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${BuildConfig.GIT_SHA}")
                appendLine("exported $stamp; Android ${Build.VERSION.RELEASE}; ${Build.MANUFACTURER} ${Build.MODEL}")
                appendLine("places tried before this one:")
                tried.forEach { appendLine("  $it") }
            }.toByteArray())
            zip.closeEntry()
        }
    }

    /** Download/OpenHeadunit/<name> on the unit: MediaStore on Android 10+, the folder itself before. */
    private fun saveToDownloads(context: Context, name: String, write: (OutputStream) -> Unit): String {
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/OpenHeadunit")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Downloads refused the file")
            try {
                resolver.openOutputStream(uri)?.use(write) ?: error("Downloads gave no stream")
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            return "Download/OpenHeadunit/$name"
        }
        @Suppress("DEPRECATION")
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "OpenHeadunit")
        dir.mkdirs()
        File(dir, name).outputStream().use(write)
        return "Download/OpenHeadunit/$name"
    }
}
