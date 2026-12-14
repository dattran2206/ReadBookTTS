package com.vietreader.tts.data.tts.vieneu

import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SeaG2pDictTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test(expected = IOException::class)
    fun `rejects SEAP file whose header offsets exceed file length`() {
        val file = tempFolder.newFile("corrupt_seap.bin")
        val header = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN).apply {
            put('S'.code.toByte())
            put('E'.code.toByte())
            put('A'.code.toByte())
            put('P'.code.toByte())
            putInt(2) // version
            putInt(1000) // stringCount exceeds 48-byte file
            putInt(0)
            putInt(0)
            putInt(48)
            putInt(48)
            putInt(48)
        }.array()
        file.writeBytes(header)

        SeaG2pDict(file).use { }
    }
}
