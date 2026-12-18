package app.yomu

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.io.File
import javax.imageio.ImageIO
import kotlin.system.exitProcess

/**
 * Reads the QR code out of a picture of the app's "Show a code" window, the way a camera would.
 * Prints the text with the address swapped for this computer's own, so a pretend device here can join with it.
 * Run: gradlew readQr -Pfile=picture.png
 */
fun main(args: Array<String>) {
    val file = File(args.firstOrNull().orEmpty())
    val image = ImageIO.read(file) ?: run {
        println("no picture at $file")
        exitProcess(1)
    }
    val pixels = IntArray(image.width * image.height)
    image.getRGB(0, 0, image.width, image.height, pixels, 0, image.width)
    val text = runCatching {
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(image.width, image.height, pixels))), mapOf(DecodeHintType.TRY_HARDER to true)).text
    }.getOrNull()
    if (text == null || !text.startsWith("yomu:pair?c=")) {
        println("no Yomu QR code found in the picture")
        exitProcess(1)
    }
    val addresses = text.substringAfter("a=", "").split(',').count { it.isNotBlank() }
    println("QR-ADDRESSES $addresses")
    println("QR-LOCAL " + text.substringBefore("&a=") + "&a=127.0.0.1")
}
