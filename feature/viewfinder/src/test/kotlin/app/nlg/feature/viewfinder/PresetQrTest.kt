package app.nlg.feature.viewfinder

import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder
import app.nlg.core.presets.LookFile
import app.nlg.core.presets.PresetShare
import app.nlg.core.presets.UserPreset
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.junit.Assert.assertEquals
import org.junit.Test

/** QR code of a full preset: generated as in the app (error correction M) and read again with ZXing. */
class PresetQrTest {
    @Test
    fun fullPresetQrDecodes() {
        val p = UserPreset(id = "u-x", name = "Kino Abend Marc", film = "cinemaday200", output = "cinema",
            settings = RecipeSettings.toNamed(Viewfinder.FilmSettings(ev = 0.33f, filtrationCc = listOf(2f, -1f, 10.5f),
                lateralCa = 1.37f, vignetteEv = -1f, fringe = 0.5f, splitShadow = 0.3f, bloom = 1.2f)),
            unknown = LookFile.Unknown(settings = (0 until 40).associate { "film_exposure.param$it" to it * 0.123 }))
        val text = PresetShare.toQr(p)
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 900, 900,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 2))
        val px = IntArray(m.width * m.height) { i -> if (m.get(i % m.width, i / m.width)) 0xff000000.toInt() else -1 }
        val read = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(m.width, m.height, px))),
            mapOf(DecodeHintType.PURE_BARCODE to true)).text
        println("QR: ${text.length} Zeichen, ${m.width} px")
        assertEquals(text, read)
    }
}
