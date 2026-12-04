package com.medicinecare.app

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ArchivePairingTest {
    private val pairing = ArchivePairing(
        "https://care.example.com", "a".repeat(32), "4eaf33be-1276-4e55-aec0-237a21cfc042",
        "妈妈的档案", "a".repeat(43), 1, newArchiveKey(),
    )

    @Test
    fun qrPreservesChineseNamesAndReceiverBinding() {
        val side = 480
        val matrix = archiveQr(pairing.asQr(), side)
        val pixels = IntArray(side * side) { index ->
            if (matrix[index % side, index / side]) 0xff000000.toInt() else 0xffffffff.toInt()
        }
        val scanned = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels))))
        assertEquals(pairing, ArchivePairing.parseQr(scanned.text))
    }

    @Test
    fun qrRefusesUnencryptedOrAmbiguousServerAddresses() {
        for (unsafe in listOf("http://care.example.com", "https://user@care.example.com", "https://care.example.com?q=x")) {
            assertThrows(IllegalArgumentException::class.java) {
                ArchivePairing.parseQr(pairing.copy(address = unsafe).asQr())
            }
        }
    }
}
