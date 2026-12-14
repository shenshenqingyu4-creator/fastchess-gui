package org.fastchess.gui;

import android.os.Bundle;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.system.Os;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;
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
     * Imports either a raw Android ARM64 ELF executable or a .tar.gz package
     * selected through the Storage Access Framework. Archives are extracted
     * privately and the actual ELF executable is returned to native code.
     */
    public String importEngineFromUri(String uriText) {
        if (uriText == null || !(uriText.startsWith("content://") || uriText.startsWith("file://")))
            return "ERROR: unsupported engine URI scheme";

        InputStream raw = null;
        File extraction = null;
        try {
            Uri uri = Uri.parse(uriText);
            String documentId = DocumentsContract.isDocumentUri(this, uri)
                    ? DocumentsContract.getDocumentId(uri) : uri.getLastPathSegment();
            String name = documentId == null ? "engine" : documentId.substring(documentId.lastIndexOf('/') + 1);
            name = name.replaceAll("[^A-Za-z0-9._-]", "_");
            if (name.isEmpty() || name.equals(".") || name.equals("..")) name = "engine";

            File directory = new File(getFilesDir(), "engines");
            if (!directory.exists() && !directory.mkdirs()) return "ERROR: cannot create private engine directory";

            raw = getContentResolver().openInputStream(uri);
            if (raw == null) return "ERROR: Android could not open the selected file";
            BufferedInputStream input = new BufferedInputStream(raw);
            input.mark(8);
            int b0 = input.read();
            int b1 = input.read();
            input.reset();

            File result;
            if (b0 == 0x1f && b1 == 0x8b) {
                extraction = new File(directory, "import-" + Long.toHexString(System.nanoTime()));
                if (!extraction.mkdirs()) return "ERROR: cannot create private extraction directory";
                result = extractTarGz(input, extraction);
                if (result == null) {
                    deleteTree(extraction);
                    return "ERROR: archive contains no Android ARM64 executable";
                }
            } else {
                File destination = new File(directory, "engine-" + Long.toHexString(System.nanoTime()));
                File temporary = new File(directory, destination.getName() + ".part");
                copyLimited(input, new FileOutputStream(temporary), 256L * 1024L * 1024L);
                if (!temporary.renameTo(destination)) {
                    temporary.delete();
                    return "ERROR: cannot finalize imported engine file";
                }
                result = destination;
            }

            Os.chmod(result.getAbsolutePath(), 0500);
            if (!result.isFile() || !result.canRead() || !result.canExecute())
                return "ERROR: imported executable is not readable and executable";
            return result.getAbsolutePath();
        } catch (Exception exception) {
            android.util.Log.e("FastChess", "Could not import engine from " + uriText, exception);
            if (extraction != null) deleteTree(extraction);
            String detail = exception.getMessage();
            return "ERROR: " + (detail == null ? exception.getClass().getSimpleName() : detail);
        } finally {
            try { if (raw != null) raw.close(); } catch (Exception ignored) {}
        }
    }

    private static void copyLimited(InputStream input, FileOutputStream output, long limit) throws IOException {
        try (FileOutputStream out = output) {
            byte[] buffer = new byte[65536];
            long total = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > limit) throw new IOException("Selected engine file exceeds the import limit");
                out.write(buffer, 0, count);
            }
            out.getFD().sync();
        }
    }

    private static long tarOctal(byte[] header, int offset, int length) throws IOException {
        long value = 0;
        int end = offset + length;
        int i = offset;
        while (i < end && (header[i] == 0 || header[i] == ' ')) i++;
        for (; i < end && header[i] >= '0' && header[i] <= '7'; i++) {
            if (value > (Long.MAX_VALUE - 7) / 8) throw new IOException("Invalid TAR entry size");
            value = value * 8 + (header[i] - '0');
        }
        return value;
    }

    private static String tarString(byte[] header, int offset, int length) {
        int end = offset;
        while (end < offset + length && header[end] != 0) end++;
        return new String(header, offset, end - offset, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static boolean isArm64Elf(File file) {
        try (InputStream in = new java.io.FileInputStream(file)) {
            byte[] h = new byte[20];
            int offset = 0;
            while (offset < h.length) {
                int n = in.read(h, offset, h.length - offset);
                if (n < 0) return false;
                offset += n;
            }
            return h[0] == 0x7f && h[1] == 'E' && h[2] == 'L' && h[3] == 'F'
                    && h[4] == 2 && h[5] == 1
                    && (h[18] & 0xff) == 183 && h[19] == 0;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static File extractTarGz(InputStream source, File root) throws IOException {
        List<File> candidates = new ArrayList<>();
        long totalExpanded = 0;
        int entries = 0;
        try (GZIPInputStream gzip = new GZIPInputStream(source)) {
            byte[] header = new byte[512];
            while (true) {
                if (!readFullyOrEof(gzip, header)) break;
                boolean zero = true;
                for (byte b : header) if (b != 0) { zero = false; break; }
                if (zero) break;
                if (++entries > 4096) throw new IOException("TAR contains too many entries");

                String name = tarString(header, 0, 100);
                String prefix = tarString(header, 345, 155);
                if (!prefix.isEmpty()) name = prefix + "/" + name;
                name = name.replace('\\', '/');
                while (name.startsWith("./")) name = name.substring(2);
                long size = tarOctal(header, 124, 12);
                int type = header[156] & 0xff;
                if (size < 0 || size > 256L * 1024L * 1024L || totalExpanded + size > 512L * 1024L * 1024L)
                    throw new IOException("TAR expanded size exceeds the import limit");
                totalExpanded += size;

                // Extract regular files only. Links and special files are deliberately ignored.
                if ((type == 0 || type == '0') && !name.isEmpty()
                        && !name.startsWith("/") && !name.matches("^[A-Za-z]:.*")) {
                    boolean safe = true;
                    for (String part : name.split("/")) if (part.equals("..")) safe = false;
                    if (safe) {
                        File out = new File(root, name);
                        String rootPath = root.getCanonicalPath() + File.separator;
                        String outPath = out.getCanonicalPath();
                        if (!outPath.startsWith(rootPath)) throw new IOException("Unsafe TAR path");
                        File parent = out.getParentFile();
                        if (parent != null && !parent.exists() && !parent.mkdirs())
                            throw new IOException("Cannot create extracted engine directory");
                        try (FileOutputStream file = new FileOutputStream(out)) {
                            copyExactly(gzip, file, size);
                            file.getFD().sync();
                        }
                        if (isArm64Elf(out)) candidates.add(out);
                    } else {
                        skipExactly(gzip, size);
                    }
                } else {
                    skipExactly(gzip, size);
                }
                long padding = (512 - (size % 512)) % 512;
                skipExactly(gzip, padding);
            }
        }
        if (candidates.isEmpty()) throw new IOException("Archive contains no AArch64 ELF executable");
        // Prefer a binary explicitly named stockfish when an archive contains helper executables too.
        File best = candidates.get(0);
        for (File candidate : candidates) {
            if (candidate.getName().toLowerCase(java.util.Locale.ROOT).contains("stockfish")) {
                best = candidate;
                break;
            }
        }
        return best;
    }

    private static boolean readFullyOrEof(InputStream in, byte[] buffer) throws IOException {
        int offset = 0;
        while (offset < buffer.length) {
            int n = in.read(buffer, offset, buffer.length - offset);
            if (n < 0) {
                if (offset == 0) return false;
                throw new IOException("Truncated TAR header");
            }
            offset += n;
        }
        return true;
    }

    private static void copyExactly(InputStream in, FileOutputStream out, long length) throws IOException {
        byte[] buffer = new byte[65536];
        long remaining = length;
        while (remaining > 0) {
            int n = in.read(buffer, 0, (int)Math.min(buffer.length, remaining));
            if (n < 0) throw new IOException("Truncated TAR file");
            out.write(buffer, 0, n);
            remaining -= n;
        }
    }

    private static void skipExactly(InputStream in, long length) throws IOException {
        long remaining = length;
        while (remaining > 0) {
            long n = in.skip(remaining);
            if (n <= 0) {
                if (in.read() < 0) throw new IOException("Truncated TAR archive");
                n = 1;
            }
            remaining -= n;
        }
    }

    private static void deleteTree(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteTree(child);
        }
        file.delete();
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
