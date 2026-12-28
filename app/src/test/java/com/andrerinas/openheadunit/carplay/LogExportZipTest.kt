package com.andrerinas.openheadunit.carplay

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LogExportZipTest {
    @get:Rule val folder = TemporaryFolder()

    private fun zip(vararg names: String): File = folder.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            names.forEach { zip.putNextEntry(ZipEntry(it)); zip.write(ByteArray(50_000) { i -> (i * 31 % 251).toByte() }); zip.closeEntry() }
        }
    }

    private fun refused(file: File) = runCatching { LogExport.checkZip(file) }.isFailure

    @Test fun aWholeZipPasses() = LogExport.checkZip(zip("drive-logs/a", LogExport.LAST_ENTRY))

    @Test fun aCutZipIsRefused() {
        val file = zip("drive-logs/a", LogExport.LAST_ENTRY)
        file.writeBytes(file.readBytes().let { it.copyOf(it.size / 2) })
        assertTrue(refused(file))
    }

    @Test fun aDamagedZipIsRefused() {
        val file = zip("drive-logs/a", LogExport.LAST_ENTRY)
        file.writeBytes(file.readBytes().also { it[120] = (it[120] + 1).toByte() })
        assertTrue(refused(file))
    }

    @Test fun aZipWithoutItsLastEntryIsRefused() = assertTrue(refused(zip("drive-logs/a")))
}
