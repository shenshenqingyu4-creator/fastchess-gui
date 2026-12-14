package org.fastchess.gui;

import android.os.Bundle;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.system.Os;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.UUID;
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
        File temporary = null;
        File destination = null;
        try {
            Uri uri = Uri.parse(uriText);

            // Prefer the provider's display name. Document IDs are provider-specific
            // (for example "msf:1234") and are not reliable filenames.
            String name = null;
            try (Cursor cursor = getContentResolver().query(uri,
                    new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (column >= 0) name = cursor.getString(column);
                }
            }
            if (name == null || name.trim().isEmpty()) {
                String documentId = DocumentsContract.isDocumentUri(this, uri)
                        ? DocumentsContract.getDocumentId(uri) : uri.getLastPathSegment();
                name = documentId == null ? "engine" :
                        documentId.substring(documentId.lastIndexOf('/') + 1);
            }

            // Never use a provider-supplied name as a path. Keep the original
            // filename (including any extension) because some engines locate
            // companion NNUE files by their exact names in the working directory.
            name = name.replaceAll("[^A-Za-z0-9._-]", "_");
            if (name.isEmpty() || name.equals(".") || name.equals("..")) name = "engine";

            File directory = new File(getFilesDir(), "engines");
            if (!directory.exists() && !directory.mkdirs()) {
                throw new java.io.IOException("Could not create private engine directory");
            }
            // Isolate every import without changing the executable's basename or
            // extension. This also gives companion assets a predictable location.
            File engineDirectory = new File(directory, UUID.randomUUID().toString());
            if (!engineDirectory.mkdirs()) {
                throw new java.io.IOException("Could not create private engine subdirectory");
            }
            destination = new File(engineDirectory, name);
            temporary = new File(engineDirectory, name + ".part");

            input = getContentResolver().openInputStream(uri);
            if (input == null) throw new java.io.IOException("The selected document could not be opened");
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

            if (temporary.length() <= 0) {
                throw new java.io.IOException("The selected engine file is empty");
            }
            if (!temporary.renameTo(destination)) {
                throw new java.io.IOException("Could not move the imported engine into private storage");
            }

            // Android's W^X policy requires dynamically executed files to be
            // non-writable. The app retains read/execute access only.
            Os.chmod(destination.getAbsolutePath(), 0500);
            if (!destination.isFile() || !destination.canRead() || !destination.canExecute()) {
                throw new java.io.IOException("The imported file is not readable and executable");
            }
            return destination.getAbsolutePath();
        } catch (Exception exception) {
            android.util.Log.e("FastChess", "Could not import engine from " + uriText, exception);
            if (temporary != null && temporary.exists()) temporary.delete();
            if (destination != null && destination.exists()) destination.delete();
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
