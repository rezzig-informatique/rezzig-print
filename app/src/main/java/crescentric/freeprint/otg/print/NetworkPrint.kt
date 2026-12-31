package crescentric.freeprint.otg.print

import android.content.Context
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import java.io.File
import java.io.FileOutputStream

/** Printing over Wi-Fi goes through Android's print system (Mopria and the makers' print services do the talking). */
object NetworkPrint {
    private const val DPI = 200

    /** The laid-out sheets of the chosen pages as one PDF in the cache folder. */
    fun render(context: Context, files: List<FileSpec>, pages: List<Int>, options: PrintOptions): File {
        val out = File(context.cacheDir, "network-print.pdf")
        val paper = options.paper
        CompositeSource.open(context, files).use { all ->
            val source = SelectedPages(all, pages)
            val sheets = SheetComposer(source, options, 0.1f, 64).use { it.sheetCount }
            val document = PdfDocument()
            try {
                for (i in 0 until sheets) {
                    val bitmap = SheetRender.compose(source, options, i, paper.widthPt * DPI / 72)
                    // A landscape sheet comes back wide; the page follows it.
                    val wide = bitmap.width > bitmap.height
                    val w = if (wide) paper.heightPt else paper.widthPt
                    val h = if (wide) paper.widthPt else paper.heightPt
                    val page = document.startPage(PdfDocument.PageInfo.Builder(w, h, i + 1).create())
                    page.canvas.drawBitmap(bitmap, null, Rect(0, 0, w, h), null)
                    document.finishPage(page)
                    bitmap.recycle()
                }
                out.outputStream().use { document.writeTo(it) }
            } finally {
                document.close()
            }
        }
        return out
    }

    /** [context] must be the activity. */
    fun show(context: Context, pdf: File, options: PrintOptions) {
        val manager = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val adapter = object : PrintDocumentAdapter() {
            override fun onLayout(
                old: PrintAttributes?, new: PrintAttributes?, signal: CancellationSignal?, callback: LayoutResultCallback, extras: Bundle?,
            ) {
                callback.onLayoutFinished(
                    PrintDocumentInfo.Builder("rezzig.pdf").setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), true,
                )
            }

            override fun onWrite(
                ranges: Array<out PageRange>?, destination: ParcelFileDescriptor, signal: CancellationSignal?, callback: WriteResultCallback,
            ) {
                try {
                    pdf.inputStream().use { input -> FileOutputStream(destination.fileDescriptor).use { input.copyTo(it) } }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: java.io.IOException) {
                    callback.onWriteFailed(e.message)
                }
            }
        }
        val size = when (options.paper) {
            Paper.LETTER -> PrintAttributes.MediaSize.NA_LETTER
            Paper.A5 -> PrintAttributes.MediaSize.ISO_A5
            Paper.LEGAL -> PrintAttributes.MediaSize.NA_LEGAL
            else -> PrintAttributes.MediaSize.ISO_A4
        }
        manager.print("Rezzig Print", adapter, PrintAttributes.Builder().setMediaSize(size).build())
    }
}
