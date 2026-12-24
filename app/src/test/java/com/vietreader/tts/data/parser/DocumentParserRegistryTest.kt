package com.vietreader.tts.data.parser

import org.junit.Assert.assertSame
import org.junit.Test

class DocumentParserRegistryTest {

    @Test
    fun resolveForImport_prefersMagicBytesOverMissingOrWrongExtension() {
        val pdfHeader = "%PDF-1.7\n".toByteArray(Charsets.US_ASCII)
        val epubHeader = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00)

        assertSame(
            PdfParserStrategy,
            DocumentParserRegistry.resolveForImport("Sach_moi", "application/octet-stream", pdfHeader, pdfHeader.size)
        )
        assertSame(
            EpubParserStrategy,
            DocumentParserRegistry.resolveForImport("TamLyChungKhoan", null, epubHeader, epubHeader.size)
        )
    }

    @Test
    fun resolveForImport_fallsBackToMimeTypeAndPlainTextWhenNoExtension() {
        val txtBytes = "Chương 1: Mở đầu\nXin chào.".toByteArray(Charsets.UTF_8)

        assertSame(
            PdfParserStrategy,
            DocumentParserRegistry.resolveForImport("no_ext_doc", "application/pdf", null, 0)
        )
        assertSame(
            TxtParserStrategy,
            DocumentParserRegistry.resolveForImport("no_ext_doc", "application/octet-stream", txtBytes, txtBytes.size)
        )
    }
}
