package crescentric.freeprint.otg.print

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.min

/**
 * Printers that do not speak IPP and need their own page language. Each family is driven by an open-source CUPS filter
 * that runs as a separate program: page pixels go to its input, its output goes to the printer's USB port.
 */
enum class RawDriver(val binary: String, val label: String) {
    KYOCERA("librzkpsl.so", "Kyocera (KPSL)"),
    CANON_CAPT("librzcapt.so", "Canon CAPT (experimental)"),
    EPSON("librzescpr.so", "Epson ESC/P-R"),
    /** Encoded in Kotlin, no filter program. */
    CANON_PIXMA("", "Canon PIXMA G");

    companion object {
        private val KYOCERA_MODELS = Regex("FS-?10(20|25|40|41|60|61)|FS-?11(20|25)", RegexOption.IGNORE_CASE)
        private val CANON_MODELS = Regex("LBP.?60(00|18)", RegexOption.IGNORE_CASE)
        private val PIXMA_MODELS = Regex("\\bG\\d{4}\\b", RegexOption.IGNORE_CASE)
        private val EPSON_MODELS = Regex("\\bL(3\\d{3}|4\\d{3}|5\\d{3}|1\\d{3})\\b", RegexOption.IGNORE_CASE)

        fun of(device: UsbDevice): RawDriver? {
            val name = device.productName.orEmpty()
            return when (device.vendorId) {
                0x0482 -> KYOCERA.takeIf { KYOCERA_MODELS.containsMatchIn(name) }
                0x04a9 -> when {
                    CANON_MODELS.containsMatchIn(name) -> CANON_CAPT
                    PIXMA_MODELS.containsMatchIn(name) -> CANON_PIXMA
                    else -> null
                }
                0x04b8 -> EPSON.takeIf { EPSON_MODELS.containsMatchIn(name) }
                else -> null
            }
        }
    }
}

object RawPrinter {
    /** Same contract as [JobRunner.run]: null on success, [JobRunner.CANCELLED], or a short error message. */
    fun run(
        context: Context, driver: RawDriver, connection: UsbDeviceConnection, device: UsbDevice,
        source: PageSource, options: PrintOptions, copies: Int, sheets: List<Int>?, rotate180: Boolean,
        cancelled: () -> Boolean, paused: () -> Boolean, progress: (Int, Int) -> Unit,
    ): String? {
        if (source.pageCount == 0) return "The document has no pages."
        if (driver == RawDriver.CANON_PIXMA) {
            // The PIXMA code claims the port and reads the printer's status itself.
            return PixmaPrinter.run(context, device, source, options, copies, sheets, rotate180, cancelled, paused, progress)
        }
        val itf = printerInterface(device) ?: return "This printer has no usable USB printer port."
        val outEp = endpoint(itf, UsbConstants.USB_DIR_OUT) ?: return "This printer has no usable USB printer port."
        val inEp = endpoint(itf, UsbConstants.USB_DIR_IN)
        if (driver == RawDriver.CANON_CAPT && inEp == null) return "This printer does not answer over USB."
        if (!connection.claimInterface(itf, true)) return "Could not claim the printer's USB interface."
        if (itf.alternateSetting != 0) connection.setInterface(itf)
        val usb = UsbBulkStream(connection, itf, outEp)
        return try {
            val scale = if (driver == RawDriver.EPSON) 360f / PRINT_DPI else 1f
            SheetComposer(source, options, scale, BAND_ROWS).use { composer ->
                val order = (sheets ?: (0 until composer.sheetCount).toList())
                    .let { once -> List(copies.coerceAtLeast(1)) { once }.flatten() }
                val page = PageRenderer(composer, rotate180)
                val exe = File(context.applicationInfo.nativeLibraryDir, driver.binary).path
                val env = mapOf("RZ_DEVICE_ID" to deviceId(connection, itf), "RZ_BACKFD" to "0")
                val sheetDone: (Int) -> Boolean = { position ->
                    while (position > 0 && paused() && !cancelled()) Thread.sleep(150)
                    if (!cancelled()) progress(position + 1, order.size)
                    !cancelled()
                }
                when (driver) {
                    RawDriver.KYOCERA -> {
                        val args = listOf(exe, "1", "rezzig", "RezzigPrint", "1", "PageSize=${kyoceraName(options.paper)}")
                        filter(args, env, usb, null, null, cancelled) { input ->
                            for ((position, sheet) in order.withIndex()) {
                                if (!sheetDone(position)) break
                                kyoceraPage(page, options.paper, sheet, input)
                            }
                        }
                    }
                    RawDriver.CANON_CAPT -> {
                        // The filter talks with the printer while it works, so its input is a file and stdin carries the replies.
                        val raster = File.createTempFile("capt", ".rz", context.cacheDir)
                        try {
                            raster.outputStream().buffered().use { file ->
                                for (sheet in order) { if (cancelled()) break; captPage(page, options.paper, sheet, file) }
                            }
                            if (cancelled()) return@use JobRunner.CANCELLED
                            progress(1, order.size)
                            val args = listOf(exe, "1", "rezzig", "RezzigPrint", "1", "", raster.path)
                            filter(args, env, usb, connection, inEp, cancelled, null)
                        } finally {
                            raster.delete()
                        }
                    }
                    RawDriver.CANON_PIXMA -> null
                    RawDriver.EPSON -> {
                        var error: String? = null
                        for ((position, sheet) in order.withIndex()) {
                            if (!sheetDone(position)) break
                            error = epsonSheet(exe, env, usb, page, options, sheet, device.productName.orEmpty(), cancelled)
                            if (error != null) break
                        }
                        error
                    }
                }.let { if (cancelled()) JobRunner.CANCELLED else it }
            }
        } catch (e: IOException) {
            if (cancelled()) JobRunner.CANCELLED else "Sending to the printer failed: ${e.message}"
        } finally {
            runCatching { usb.flush() }
            connection.releaseInterface(itf)
        }
    }

    // ---- the filter process ----

    private fun filter(
        args: List<String>, env: Map<String, String>, usb: OutputStream, connection: UsbDeviceConnection?,
        replies: UsbEndpoint?, cancelled: () -> Boolean, feed: ((OutputStream) -> Unit)?,
    ): String? {
        val process = ProcessBuilder(args).apply { environment().putAll(env) }.start()
        var lastError = ""
        var usbError: IOException? = null
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val errors = thread { runCatching { process.errorStream.bufferedReader().forEachLine { if (it.startsWith("ERROR")) lastError = it } } }
        val output = thread {
            val buffer = ByteArray(16 * 1024)
            try {
                while (true) {
                    val n = process.inputStream.read(buffer)
                    if (n < 0) break
                    usb.write(buffer, 0, n)
                    // CAPT waits for an answer to what it just wrote, so nothing may sit in our buffer.
                    if (replies != null) usb.flush()
                }
                usb.flush()
            } catch (e: IOException) {
                usbError = e
                process.destroy()
            }
        }
        val back = if (replies != null && connection != null) thread {
            val buffer = ByteArray(4096)
            while (running.get()) {
                val n = connection.bulkTransfer(replies, buffer, buffer.size, 200)
                if (n > 0) runCatching { process.outputStream.write(buffer, 0, n); process.outputStream.flush() }
            }
        } else null
        val watchdog = thread {
            while (running.get()) { if (cancelled()) { process.destroy(); break }; Thread.sleep(200) }
        }
        try {
            if (feed != null) BufferedOutputStream(process.outputStream, 64 * 1024).use(feed)
        } catch (e: IOException) {
            // The filter stopped reading; its exit code and message say why.
        }
        output.join()
        val code = process.waitFor()
        running.set(false)
        back?.join(); watchdog.join(); errors.join(2000)
        usbError?.let { throw it }
        return if (code == 0 || cancelled()) null else lastError.ifEmpty { "The printer driver stopped (code $code)." }
    }

    // ---- page formats ----

    private fun header(
        out: OutputStream, widthPx: Int, heightPx: Int, bytesPerLine: Int, bits: Int, dpi: Int,
        paper: Paper, mediaType: Int, rowCount: Int, compression: Int, marginsPt: Int,
    ) {
        val v = IntArray(40)
        v[0] = dpi; v[1] = dpi; v[2] = paper.widthPt; v[3] = paper.heightPt
        v[4] = widthPx; v[5] = heightPx; v[6] = bytesPerLine; v[7] = bits; v[8] = bits
        v[9] = mediaType; v[10] = rowCount; v[11] = compression
        v[32] = marginsPt; v[33] = marginsPt
        val b = ByteBuffer.allocate(4 + 160 + 64).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RZPG".toByteArray())
        v.forEach { b.putInt(it) }
        b.put("Plain".toByteArray())
        out.write(b.array())
    }

    private fun kyoceraName(paper: Paper) = when (paper) {
        Paper.LETTER -> "Letter"
        Paper.LEGAL -> "Legal"
        Paper.A5 -> "A5"
        Paper.A6 -> "A6"
        Paper.B5 -> "ISOB5"
        Paper.EXECUTIVE -> "Executive"
        else -> "A4"
    }

    /** 8-bit black-ink values over the area the FS-10xx can print (12 pt at the sides, 10 pt top and bottom), dithered here. */
    private fun kyoceraPage(page: PageRenderer, paper: Paper, sheet: Int, out: OutputStream) {
        val x0 = 100
        val y0 = 83
        val width = paper.widthPx - 2 * x0
        val height = paper.heightPx - 2 * y0
        header(out, width, height, width, 8, PRINT_DPI, paper, 1, 0, 1, 0)
        val stride = (width + 7) / 8
        val halftone = Halftone(width)
        val line = ByteArray(width)
        page.rows(sheet, x0, y0, width, height) { pixels, rows ->
            val bits = ByteArray(stride * rows)
            halftone.convert(pixels, rows, bits, 0, stride)
            for (y in 0 until rows) {
                for (x in 0 until width) {
                    line[x] = if (bits[y * stride + (x shr 3)].toInt() and (0x80 shr (x and 7)) != 0) -1 else 0
                }
                out.write(line)
            }
        }
    }

    /** 1-bit rows over the LBP6000's printable area (13.35 pt margins). */
    private fun captPage(page: PageRenderer, paper: Paper, sheet: Int, out: OutputStream) {
        val x0 = 111
        val width = (paper.widthPx - 2 * x0) / 8 * 8
        val height = paper.heightPx - 2 * x0
        header(out, width, height, width / 8, 1, PRINT_DPI, paper, 1, 160, 2, 13)
        val halftone = Halftone(width)
        page.rows(sheet, x0, x0, width, height) { pixels, rows ->
            val bits = ByteArray(width / 8 * rows)
            halftone.convert(pixels, rows, bits, 0, width / 8)
            out.write(bits)
        }
    }

    /** One ESC/P-R job per sheet: RGB or grey rows at 360 dpi inside 3 mm margins. */
    private fun epsonSheet(
        exe: String, env: Map<String, String>, usb: OutputStream, page: PageRenderer, options: PrintOptions, sheet: Int,
        model: String, cancelled: () -> Boolean,
    ): String? {
        val margin = 42
        val width = page.width - 2 * margin
        val height = page.height - 2 * margin
        val quality = when (options.quality) {
            Quality.DRAFT -> "PLAIN_DRAFT"
            Quality.NORMAL -> "PLAIN_NORMAL"
            Quality.HIGH -> "PLAIN_HIGH"
        }
        val args = listOf(
            exe, "EPSON $model", "$width", "$height", "360", if (options.color) "COLOR" else "MONOCHROME", epsonPaper(options.paper),
            quality, "None", "Rear", "0", "0", "0", "Off",
        )
        val perPixel = if (options.color) 3 else 1
        return filter(args, env, usb, null, null, cancelled) { input ->
            input.write(byteArrayOf(1, 0))
            val line = ByteArray(width * perPixel)
            page.rows(sheet, margin, margin, width, height) { pixels, rows ->
                for (y in 0 until rows) {
                    for (x in 0 until width) {
                        val p = pixels[y * width + x]
                        val r = (p shr 16) and 0xFF
                        val g = (p shr 8) and 0xFF
                        val b = p and 0xFF
                        if (perPixel == 3) {
                            line[x * 3] = r.toByte(); line[x * 3 + 1] = g.toByte(); line[x * 3 + 2] = b.toByte()
                        } else {
                            line[x] = ((r * 77 + g * 151 + b * 28) shr 8).toByte()
                        }
                    }
                    input.write(line)
                }
            }
        }
    }

    private fun epsonPaper(paper: Paper) = when (paper) {
        Paper.LETTER -> "Letter"
        Paper.LEGAL -> "Legal"
        Paper.A5 -> "A5"
        Paper.A6 -> "A6"
        Paper.B5 -> "B5"
        Paper.INDEX_4X6 -> "4X6FULL"
        else -> "A4"
    }

    // ---- USB ----

    private fun printerInterface(device: UsbDevice): UsbInterface? =
        (0 until device.interfaceCount).map { device.getInterface(it) }
            .filter { it.interfaceClass == UsbConstants.USB_CLASS_PRINTER && it.interfaceProtocol in 1..2 }
            .maxByOrNull { it.interfaceProtocol }

    private fun endpoint(itf: UsbInterface, direction: Int): UsbEndpoint? = (0 until itf.endpointCount).map { itf.getEndpoint(it) }
        .firstOrNull { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == direction }

    /** The printer's IEEE 1284 ID ("MFG:...;MDL:...;"), read with the printer class GET_DEVICE_ID request. */
    private fun deviceId(connection: UsbDeviceConnection, itf: UsbInterface): String {
        val buffer = ByteArray(1024)
        val n = connection.controlTransfer(0xA1, 0, 0, (itf.id shl 8) or itf.alternateSetting, buffer, buffer.size, 5000)
        if (n <= 2) return ""
        val length = ((buffer[0].toInt() and 0xFF) shl 8 or (buffer[1].toInt() and 0xFF)).coerceIn(2, n)
        return String(buffer, 2, length - 2, Charsets.ISO_8859_1)
    }

    private const val BAND_ROWS = 256
}

/** Draws a sheet in strips and hands back the pixels of the wanted rectangle, white outside the page. */
internal class PageRenderer(private val composer: SheetComposer, private val rotate180: Boolean) {
    val width = composer.width
    val height = composer.height

    fun rows(sheet: Int, x0: Int, y0: Int, w: Int, h: Int, consume: (IntArray, Int) -> Unit) {
        val bitmap = Bitmap.createBitmap(width, BAND, Bitmap.Config.ARGB_8888)
        val turned = if (rotate180) Bitmap.createBitmap(width, BAND, Bitmap.Config.ARGB_8888) else null
        val pixels = IntArray(w * BAND)
        try {
            var done = 0
            while (done < h) {
                val rows = min(BAND, h - done)
                val top = y0 + done
                val band = if (turned == null) {
                    draw(sheet, top, rows, bitmap)
                    bitmap
                } else {
                    draw(sheet, height - top - rows, rows, bitmap)
                    Canvas(turned).apply { drawColor(Color.WHITE); rotate(180f, width / 2f, rows / 2f); drawBitmap(bitmap, 0f, 0f, null) }
                    turned
                }
                pixels.fill(Color.WHITE)
                band.getPixels(pixels, 0, w, x0, 0, min(w, width - x0), rows)
                consume(pixels, rows)
                done += rows
            }
        } finally {
            bitmap.recycle()
            turned?.recycle()
        }
    }

    /** Row-by-row access to the same rectangle, for encoders that pull one line at a time (top to bottom). */
    inner class Cursor(private val sheet: Int, private val x0: Int, private val y0: Int, private val w: Int, private val h: Int) : AutoCloseable {
        private val bitmap = Bitmap.createBitmap(width, BAND, Bitmap.Config.ARGB_8888)
        private val turned = if (rotate180) Bitmap.createBitmap(width, BAND, Bitmap.Config.ARGB_8888) else null
        private val pixels = IntArray(w * BAND)
        private var first = -1

        /** The buffer holding row [y]; the row starts at [offset]. */
        fun row(y: Int): IntArray {
            val start = y - y % BAND
            if (start != first) {
                first = start
                val rows = min(BAND, h - start)
                val top = y0 + start
                val band = if (turned == null) {
                    draw(sheet, top, rows, bitmap)
                    bitmap
                } else {
                    draw(sheet, height - top - rows, rows, bitmap)
                    Canvas(turned).apply { drawColor(Color.WHITE); rotate(180f, width / 2f, rows / 2f); drawBitmap(bitmap, 0f, 0f, null) }
                    turned
                }
                pixels.fill(Color.WHITE)
                band.getPixels(pixels, 0, w, x0, 0, w, rows)
            }
            return pixels
        }

        fun offset(y: Int) = (y % BAND) * w

        override fun close() {
            bitmap.recycle()
            turned?.recycle()
        }
    }

    fun cursor(sheet: Int, x0: Int, y0: Int, w: Int, h: Int) = Cursor(sheet, x0, y0, w, h)

    private fun draw(sheet: Int, top: Int, rows: Int, out: Bitmap) {
        out.eraseColor(Color.WHITE)
        if (sheet != DuplexPlan.BLANK) composer.renderRows(sheet, top, rows, out)
    }

    private companion object { const val BAND = 256 }
}
