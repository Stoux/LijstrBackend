package nl.lijstr.identity.twofactor

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** A QR code as a small SVG (one path, black on white), so the page needs no QR library. */
object QrSvg {
    private const val QUIET_ZONE = 4

    fun of(text: String): String {
        val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0)
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
        val size = matrix.width + QUIET_ZONE * 2
        val path =
            buildString {
                for (y in 0 until matrix.height) {
                    for (x in 0 until matrix.width) {
                        if (matrix[x, y]) append("M${x + QUIET_ZONE} ${y + QUIET_ZONE}h1v1h-1z")
                    }
                }
            }
        return """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $size $size" shape-rendering="crispEdges">""" +
            """<rect width="$size" height="$size" fill="#fff"/><path d="$path" fill="#000"/></svg>"""
    }
}
