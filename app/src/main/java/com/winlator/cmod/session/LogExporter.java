package com.winlator.cmod.session;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;

import androidx.core.content.FileProvider;

import com.winlator.cmod.R;
import com.winlator.cmod.container.Shortcut;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Packs diagnostic sessions into one ZIP and opens Android's share sheet (no network). */
public final class LogExporter {
    private LogExporter() {}

    public static File exportGame(Context context, Shortcut shortcut) {
        List<File> dirs = sessionDirs(context);
        if (dirs.isEmpty() || shortcut == null) return null;
        String game = SessionLogger.safe(shortcut.name != null && !shortcut.name.isEmpty()
                ? shortcut.name : SessionLogger.executableName(shortcut));
        File latest = null;
        for (File dir : dirs) {
            if (dir.getName().endsWith("_" + game)) {
                latest = dir;
                break;
            }
        }
        if (latest == null) return null;
        return writeZip(context, "WinScaler-logs-" + game, Arrays.asList(latest));
    }

    public static File exportAll(Context context) {
        List<File> dirs = sessionDirs(context);
        if (dirs.isEmpty()) return null;
        return writeZip(context, "WinScaler-logs-all", dirs);
    }

    /** Android's share sheet; the file lives in Download when possible, else the app's own folder. */
    public static void share(Context context, File zip) {
        if (context == null || zip == null || !zip.isFile()) return;
        try {
            Uri uri = FileProvider.getUriForFile(context,
                    context.getPackageName() + ".tileprovider", zip);
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType("application/zip")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(send, context.getString(R.string.diag_export_game));
            if (!(context instanceof android.app.Activity))
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(chooser);
        } catch (Throwable ignored) {
            // The archive is already saved; a missing share target must not crash the app.
        }
    }

    private static File writeZip(Context context, String baseName, List<File> dirs) {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String serial = serial();
        for (File outDir : exportDirs(context)) {
            File zip = new File(outDir, baseName + "-" + stamp + ".zip");
            try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(zip)))) {
                addText(zos, "README.txt", "WinScaler diagnostic logs\n"
                        + "Created: " + new Date() + "\n"
                        + "The archive contains the last launches (stdout/stderr, launch environment, "
                        + "device metadata, detected graphics API and driver, and crash summaries).\n"
                        + "User paths and the device serial were masked before packing.\n");
                for (File dir : dirs) addDirectory(zos, dir, dir.getName() + "/", serial);
                return zip;
            } catch (Throwable t) {
                if (zip.exists() && !zip.delete()) zip.deleteOnExit();
            }
        }
        return null;
    }

    private static void addDirectory(ZipOutputStream zos, File root, String prefix, String serial) {
        File[] children = root.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) {
                addDirectory(zos, child, prefix + child.getName() + "/", serial);
            } else if (child.isFile()) {
                addFile(zos, child, prefix + child.getName(), serial);
            }
        }
    }

    private static void addFile(ZipOutputStream zos, File file, String entryName, String serial) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new BufferedInputStream(new FileInputStream(file)), StandardCharsets.UTF_8));
             BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                     new ZipEntryWriter(zos, entryName), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                writer.write(mask(line, serial));
                writer.newLine();
            }
        } catch (Throwable ignored) {
            // A single unreadable file must not lose the rest of the archive.
        }
    }

    private static void addText(ZipOutputStream zos, String entryName, String text) {
        try {
            zos.putNextEntry(new ZipEntry(entryName));
            zos.write(text.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        } catch (IOException ignored) {}
    }

    private static String mask(String value, String serial) {
        String text = value;
        if (serial != null && !serial.isEmpty() && !"unknown".equals(serial))
            text = text.replace(serial, "***");
        text = text.replaceAll("(?i)(/home/)[^/\\\\\\s:;\"'<>]+", "$1<user>");
        text = text.replaceAll("(?i)(/data/(?:user|data)/)[^/\\\\\\s:;\"'<>]+", "$1<user>");
        text = text.replaceAll("(?i)(/storage/emulated/)[^/\\\\\\s:;\"'<>]+", "$1<user>");
        text = text.replaceAll("(?i)(/sdcard/)[^/\\\\\\s:;\"'<>]+", "$1<user>");
        text = text.replaceAll("(?i)([A-Z]:\\\\Users\\\\)[^\\\\\\s:;\"'<>]+", "$1<user>");
        text = text.replaceAll("(?i)(--user=)[^\\s]+", "$1<user>");
        return text;
    }

    private static List<File> sessionDirs(Context context) {
        List<File> result = new ArrayList<>();
        File root = SessionLogger.logsRoot(context);
        File[] files = root != null ? root.listFiles(File::isDirectory) : null;
        if (files != null) result.addAll(Arrays.asList(files));
        result.sort(Comparator.comparing(File::getName).reversed());
        return result;
    }

    private static List<File> exportDirs(Context context) {
        List<File> result = new ArrayList<>();
        try {
            File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (downloads != null && (downloads.isDirectory() || downloads.mkdirs())) result.add(downloads);
        } catch (Throwable ignored) {}
        try {
            File fallback = context.getExternalFilesDir("exports");
            if (fallback != null && (fallback.isDirectory() || fallback.mkdirs())
                    && !result.contains(fallback)) result.add(fallback);
        } catch (Throwable ignored) {}
        return result;
    }

    private static String serial() {
        try {
            return Build.VERSION.SDK_INT >= 26 ? Build.getSerial() : Build.SERIAL;
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** Creates the ZIP entry lazily so the text writer can stream into it. */
    private static final class ZipEntryWriter extends OutputStream {
        private final ZipOutputStream zos;
        private boolean closed;

        ZipEntryWriter(ZipOutputStream zos, String name) throws IOException {
            this.zos = zos;
            zos.putNextEntry(new ZipEntry(name));
        }

        @Override public void write(int b) throws IOException { zos.write(b); }
        @Override public void write(byte[] b, int off, int len) throws IOException { zos.write(b, off, len); }

        @Override
        public void close() throws IOException {
            if (closed) return;
            closed = true;
            zos.closeEntry();
        }
    }
}
