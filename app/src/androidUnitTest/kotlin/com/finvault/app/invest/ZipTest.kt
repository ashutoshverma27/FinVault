package com.finvault.app.invest

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

class ZipTest {

    private fun zip(vararg entries: Pair<String, ByteArray>, method: Int = ZipEntry.DEFLATED): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { z ->
            z.setMethod(method)
            entries.forEach { (name, data) ->
                val e = ZipEntry(name)
                if (method == ZipEntry.STORED) {
                    e.size = data.size.toLong(); e.compressedSize = data.size.toLong()
                    e.crc = java.util.zip.CRC32().apply { update(data) }.value
                }
                z.putNextEntry(e); z.write(data); z.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private val csv = buildString {
        append("TradDt,ISIN,ClsPric,SctySrs\n")
        repeat(20_000) { append("2026-12-02,INE00${it % 997}A0101${it % 10},${Random(it).nextInt(1, 99999)}.${it % 100},EQ\n") }
    }.encodeToByteArray()

    @Test fun deflatedCsvMatchesJavaZip() =
        assertArrayEquals(csv, Zip.firstEntry(zip("readme.txt" to "hi".encodeToByteArray(), "bhav.csv" to csv)) { it.endsWith(".csv") })

    @Test fun randomBinaryRoundTrips() {
        val data = Random(7).nextBytes(70_000)
        assertArrayEquals(data, Zip.firstEntry(zip("x.bin" to data)) { true })
    }

    @Test fun storedEntry() =
        assertArrayEquals(csv, Zip.firstEntry(zip("a.csv" to csv, method = ZipEntry.STORED)) { true })

    @Test fun missingEntry() = assertNull(Zip.firstEntry(zip("a.txt" to csv)) { it.endsWith(".csv") })
}
