package cz.eet.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** QR kód z textu; vždy černobílý na bílém (i v tmavém režimu), aby ho přečetla každá banka. */
@Composable
fun QrKod(text: String, modifier: Modifier = Modifier) {
    val bitmapa = remember(text) { qrBitmapa(text) }
    Image(
        bitmap = bitmapa.asImageBitmap(),
        contentDescription = "QR kód pro platbu",
        filterQuality = FilterQuality.None,
        modifier = modifier.fillMaxWidth().aspectRatio(1f).background(Color.White).padding(8.dp),
    )
}

fun qrBitmapa(text: String): Bitmap {
    val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 2)
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
    val pixely = IntArray(m.width * m.height) { i ->
        if (m.get(i % m.width, i / m.width)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    return Bitmap.createBitmap(pixely, m.width, m.height, Bitmap.Config.ARGB_8888)
}
