package org.fastchess.gui;

import android.os.Bundle;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.system.Os;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

import org.libsdl.app.SDLActivity;

/**
 * Runs SDL in immersive full-screen mode, hiding Android status and navigation bars.
 * A swipe from a screen edge can temporarily reveal system bars.
 */
public class ChessActivity extends SDLActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        hideSystemBars();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemBars();
        }
    }

    /**
     * Copies an engine selected through Android's Storage Access Framework into
     * this app's private, executable storage. Native code cannot exec a content:// URI.
     *
     * @return an absolute filesystem path, or null if the import failed.
     */
    public String importEngineFromUri(String uriText) {
        if (uriText == null || !uriText.startsWith("content://")) return null;

        InputStream input = null;
        FileOutputStream output = null;
        try {
            Uri uri = Uri.parse(uriText);
            String documentId = DocumentsContract.isDocumentUri(this, uri)
                    ? DocumentsContract.getDocumentId(uri) : uri.getLastPathSegment();
            String name = documentId == null ? "engine" : documentId.substring(documentId.lastIndexOf('/') + 1);
            name = name.replaceAll("[^A-Za-z0-9._-]", "_");
            if (name.isEmpty() || name.equals(".") || name.equals("..")) name = "engine";

            File directory = new File(getFilesDir(), "engines");
            if (!directory.exists() && !directory.mkdirs()) return null;
            File destination = new File(directory, name);
            File temporary = new File(directory, name + ".part");

            input = getContentResolver().openInputStream(uri);
            if (input == null) return null;
            output = new FileOutputStream(temporary, false);
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            output.getFD().sync();
            output.close();
            output = null;
            input.close();
            input = null;

            if (destination.exists() && !destination.delete()) {
                temporary.delete();
                return null;
            }
            if (!temporary.renameTo(destination)) {
                temporary.delete();
                return null;
            }
            // Android 10+ enforces W^X for dynamically executed code: an app-private
            // file must not remain writable when it is executed. Keep the imported engine
            // readable/executable by this app, but remove its write bit after the copy.
            Os.chmod(destination.getAbsolutePath(), 0500);
            if (!destination.canExecute()) return null;
            return destination.getAbsolutePath();
        } catch (Exception exception) {
            android.util.Log.e("FastChess", "Could not import engine from " + uriText, exception);
            return null;
        } finally {
            try { if (input != null) input.close(); } catch (Exception ignored) {}
            try { if (output != null) output.close(); } catch (Exception ignored) {}
        }
    }

    private void hideSystemBars() {
        WindowInsetsController controller = getWindow().getInsetsController();
        if (controller != null) {
            controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            controller.setSystemBarsBehavior(
                WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            );
        }
    }
}
