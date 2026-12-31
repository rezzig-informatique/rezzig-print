package crescentric.freeprint.otg.print

import android.content.Context
import android.hardware.usb.UsbDevice
import io.github.noble6.canonivec.UsbPrinter
import io.github.noble6.canonivec.core.IvecPrintJob
import io.github.noble6.canonivec.core.JobCancelledException
import io.github.noble6.canonivec.core.JobSettings
import io.github.noble6.canonivec.core.Model
import io.github.noble6.canonivec.core.ModelDatabase
import io.github.noble6.canonivec.core.PrinterStatus
import java.io.IOException
import java.util.UUID
import kotlin.math.roundToInt
import io.github.noble6.canonivec.core.Quality as IvecQuality

/** Canon PIXMA G inkjets over USB, using the IVEC encoder from canon-universal-driver (GPL-3.0-or-later). */
object PixmaPrinter {
    /** Same contract as [RawPrinter.run]. Two-sided jobs arrive as separate front and back passes, so each pass is one-sided. */
    fun run(
        context: Context, device: UsbDevice, source: PageSource, options: PrintOptions, copies: Int,
        sheets: List<Int>?, rotate180: Boolean, cancelled: () -> Boolean, paused: () -> Boolean, progress: (Int, Int) -> Unit,
    ): String? {
        return try {
            UsbPrinter.open(context, device).use { printer ->
                val database = ModelDatabase.parse(context.assets.open("ivec_models.json").bufferedReader().use { it.readText() })
                val id = printer.deviceId()
                val model = database.forDeviceId(id)
                if (model.generic && ModelDatabase.isBjRasterOnly(id)) {
                    return@use "This Canon model is not supported over USB yet."
                }
                val job = build(model, source, options, copies, sheets, rotate180, cancelled, paused, progress)
                    ?: return@use JobRunner.CANCELLED
                printer.startStatusReader()
                printer.ensureListening()
                try {
                    job.writeTo(printer.output(cancelled))
                    waitIdle(printer, cancelled)
                } catch (e: JobCancelledException) {
                    printer.cancelOnPrinter("print", if (model.protocol == 1) "00000001" else "00000002")
                    JobRunner.CANCELLED
                }
            }
        } catch (e: IOException) {
            "Sending to the printer failed: ${e.message}"
        }
    }

    /** Draws the chosen sheets into a finished job; null if the user cancelled meanwhile. */
    fun build(
        model: Model, source: PageSource, options: PrintOptions, copies: Int, sheets: List<Int>?, rotate180: Boolean,
        cancelled: () -> Boolean, paused: () -> Boolean, progress: (Int, Int) -> Unit,
    ): IvecPrintJob? {
        val paper = options.paper
        val size = model.sizes.firstOrNull {
            !it.borderless && kotlin.math.abs(it.widthPt - paper.widthPt) < 3 && kotlin.math.abs(it.heightPt - paper.heightPt) < 3
        } ?: throw IOException("This printer does not take ${paper.label} paper.")
        val quality = when (options.quality) {
            Quality.DRAFT -> IvecQuality.DRAFT
            Quality.NORMAL -> IvecQuality.NORMAL
            Quality.HIGH -> IvecQuality.HIGH
        }
        val job = IvecPrintJob(
            model,
            JobSettings(size, model.defaultMediaType(), gray = !options.color, quality = quality, uuid = "urn:uuid:" + UUID.randomUUID()),
        )
        val scale = job.resolution.toFloat() / PRINT_DPI
        SheetComposer(source, options, scale, BAND).use { composer ->
            // The printable area of this paper on the sheet, in pixels at the job's resolution.
            val x0 = (size.imageable[0] * job.resolution / 72).roundToInt()
            val y0 = ((size.heightPt - size.imageable[3]) * job.resolution / 72).roundToInt()
            val width = minOf(job.outWidth, composer.width - x0)
            val height = minOf(job.outHeight, composer.height - y0)
            val page = PageRenderer(composer, rotate180)
            val order = (sheets ?: (0 until composer.sheetCount).toList())
                .let { once -> List(copies.coerceAtLeast(1)) { once }.flatten() }
            for ((position, sheet) in order.withIndex()) {
                while (position > 0 && paused() && !cancelled()) Thread.sleep(150)
                if (cancelled()) return null
                progress(position + 1, order.size)
                val rows = page.cursor(sheet, x0, y0, width, height)
                try {
                    job.addPage { y, rgb ->
                        if (y < height) {
                            val pixels = rows.row(y)
                            val start = rows.offset(y)
                            for (x in 0 until width) {
                                val p = pixels[start + x]
                                rgb[x * 3] = (p shr 16).toByte(); rgb[x * 3 + 1] = (p shr 8).toByte(); rgb[x * 3 + 2] = p.toByte()
                            }
                        }
                    }
                } finally {
                    rows.close()
                }
            }
        }
        return job
    }

    /** Follows the printer until it is idle again; paper-out, jams and the like end the job with the printer's message. */
    private fun waitIdle(printer: UsbPrinter, cancelled: () -> Boolean): String? {
        val start = System.currentTimeMillis()
        var idleSince = 0L
        while (System.currentTimeMillis() - start < 10 * 60 * 1000L) {
            if (cancelled()) throw JobCancelledException()
            val status = printer.lastStatus
            if (status == null) {
                if (System.currentTimeMillis() - start > 5000) return null
            } else if (status.blocking) {
                return status.message
            } else if (status.kind == PrinterStatus.Kind.READY && System.currentTimeMillis() - start > 3000) {
                if (idleSince == 0L) idleSince = System.currentTimeMillis()
                if (System.currentTimeMillis() - idleSince > 2000) return null
            } else {
                idleSince = 0L
            }
            Thread.sleep(500)
        }
        return null
    }

    private const val BAND = 256
}
