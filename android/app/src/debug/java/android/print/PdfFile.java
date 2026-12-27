package android.print;

import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import java.io.File;

/** TEST BUILD ONLY: writes what would be printed into a PDF file, without the print screen. */
public final class PdfFile {
    public static void write(PrintDocumentAdapter ad, PrintAttributes at, File f) {
        ad.onStart();
        ad.onLayout(null, at, new CancellationSignal(), new PrintDocumentAdapter.LayoutResultCallback() {
            @Override public void onLayoutFinished(PrintDocumentInfo i, boolean ch) {
                try {
                    ParcelFileDescriptor d = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_READ_WRITE | ParcelFileDescriptor.MODE_TRUNCATE);
                    ad.onWrite(new PageRange[]{PageRange.ALL_PAGES}, d, new CancellationSignal(), new PrintDocumentAdapter.WriteResultCallback() {
                        @Override public void onWriteFinished(PageRange[] p) { try { d.close(); } catch (Exception ignored) { } ad.onFinish(); Log.i("nexus-test", "pdf " + f.getName()); }
                        @Override public void onWriteFailed(CharSequence e) { ad.onFinish(); Log.e("nexus-test", "pdf failed " + e); }
                    });
                } catch (Exception e) { Log.e("nexus-test", "pdf", e); }
            }
            @Override public void onLayoutFailed(CharSequence e) { Log.e("nexus-test", "pdf layout failed " + e); }
        }, null);
    }
}
