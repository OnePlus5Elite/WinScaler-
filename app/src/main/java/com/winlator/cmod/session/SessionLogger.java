package com.winlator.cmod.session;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;

import androidx.preference.PreferenceManager;

import com.winlator.cmod.BuildConfig;
import com.winlator.cmod.SettingsFragment;
import com.winlator.cmod.container.Shortcut;
import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.core.WineInfo;

import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * One diagnostic folder per game launch: stdout and stderr, the launch command and environment
 * (secrets masked), the exit code and the tail of stderr. This is separate from the in-game log
 * window: it runs even when Wine's verbose logging is off, so a user can always send a ZIP of the
 * last launch.
 */
public final class SessionLogger {
    private static final String TAG = "SessionLogger";
    private static final long MAX_FILE_BYTES = 20L * 1024 * 1024;
    private static final int MAX_STREAM_PARTS = 3;
    private static final int MAX_LINE_CHARS = 1_000_000;
    private static final int TAIL_LINES = 200;
    private static final int MAX_SESSIONS = 20;
    private static final String STAMP = "yyyy-MM-dd_HH-mm-ss";
    private static final Pattern SECRET_NAME = Pattern.compile(
            "(?i).*(token|password|passwd|secret|api[_-]?key|apikey|auth|cookie|credential|private).*");
    private static final Object LOCK = new Object();
    private static Session active;

    private SessionLogger() {}

    /** Starts a per-launch folder. Returns false when diagnostics are disabled or storage failed. */
    public static boolean start(Context context, Shortcut shortcut) {
        synchronized (LOCK) {
            if (active != null) {
                active.finish(-1, "new launch");
                active = null;
            }
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
            if (!prefs.getBoolean("enable_session_logs", true)) return false;

            File root = logsRoot(context);
            if (root == null) return false;
            String game = safe(shortcut != null && shortcut.name != null && !shortcut.name.isEmpty()
                    ? shortcut.name : executableName(shortcut));
            File dir = new File(root, new SimpleDateFormat(STAMP, Locale.US).format(new Date()) + "_" + game);
            if (!dir.isDirectory() && !dir.mkdirs()) {
                Log.w(TAG, "cannot create session folder: " + dir);
                return false;
            }
            try {
                active = new Session(context.getApplicationContext(), dir, shortcut);
                active.open();
            } catch (IOException e) {
                Log.w(TAG, "cannot open session files", e);
                active = null;
                return false;
            }
            prune(root);
            return true;
        }
    }

    /** The active session folder, so the in-game log window writes console.txt next to the streams. */
    public static File currentDirectory() {
        synchronized (LOCK) {
            return active != null ? active.dir : null;
        }
    }

    /** Removes diagnostics from previous launches, keeping the newest [MAX_SESSIONS]. */
    public static void prune(Context context) {
        File root = logsRoot(context);
        if (root != null) prune(root);
    }

    /** Deletes every diagnostic session (Settings › Diagnostics › Clear logs). */
    public static void clearAll(Context context) {
        synchronized (LOCK) {
            if (active != null) {
                active.finish(-1, "logs cleared");
                active = null;
            }
        }
        File root = logsRoot(context);
        if (root == null) return;
        File[] children = root.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
    }

    public static void noteLaunch(String command, String[] envp, File workingDir, WineInfo wineInfo) {
        Session session;
        synchronized (LOCK) { session = active; }
        if (session != null) session.noteLaunch(command, envp, workingDir, wineInfo);
    }

    /** DXVK build, API and driver reported by the game, written into the session metadata. */
    public static void noteDetected(String dxvkBuild, String api, String driver) {
        Session session;
        synchronized (LOCK) { session = active; }
        if (session != null) session.noteDetected(dxvkBuild, api, driver);
    }

    public static void onLine(String line, boolean stderr) {
        Session session;
        synchronized (LOCK) { session = active; }
        if (session != null) session.line(line, stderr);
    }

    public static void finish(int exitCode) {
        finish(exitCode, null);
    }

    public static void finish(int exitCode, String reason) {
        synchronized (LOCK) {
            if (active != null) {
                active.finish(exitCode, reason);
                active = null;
            }
        }
    }

    /** "WinScaler/logs" from Settings, or the default WinScaler folder. */
    public static File logsRoot(Context context) {
        try {
            SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(context);
            String stored = sp.getString("winlator_path_uri", null);
            if (stored != null) {
                String path = FileUtils.getFilePathFromUri(context, Uri.parse(stored));
                if (!TextUtils.isEmpty(path)) return new File(path, "logs");
            }
            return new File(SettingsFragment.DEFAULT_WINLATOR_PATH, "logs");
        } catch (Throwable t) {
            Log.w(TAG, "cannot resolve logs folder", t);
            return null;
        }
    }

    public static String safe(String value) {
        if (value == null) return "game";
        String clean = value.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        clean = clean.replaceAll("\\s+", "_");
        while (clean.startsWith(".")) clean = clean.substring(1);
        if (clean.isEmpty()) clean = "game";
        return clean.length() > 60 ? clean.substring(0, 60) : clean;
    }

    public static String executableName(Shortcut shortcut) {
        if (shortcut == null || shortcut.path == null) return "wfm.exe";
        String clean = shortcut.path.replace("\"", "");
        int sep = Math.max(clean.lastIndexOf('/'), clean.lastIndexOf('\\'));
        return sep != -1 ? clean.substring(sep + 1) : clean;
    }

    private static void prune(File root) {
        File[] dirs = root.listFiles(File::isDirectory);
        if (dirs == null || dirs.length <= MAX_SESSIONS) return;
        List<File> ordered = new ArrayList<>(Arrays.asList(dirs));
        ordered.sort(Comparator.comparing(File::getName).reversed());
        for (int i = MAX_SESSIONS; i < ordered.size(); i++) deleteTree(ordered.get(i));
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        if (!file.delete()) Log.w(TAG, "cannot delete " + file);
    }

    private static String mask(String name, String value) {
        if (value == null) return "";
        if (SECRET_NAME.matcher(name == null ? "" : name).matches()) return "***";
        String v = value.replace('\n', ' ').replace('\r', ' ');
        return v.length() > 2000 ? v.substring(0, 2000) + "…" : v;
    }

    private static final class Session {
        final Context context;
        final File dir;
        final Shortcut shortcut;
        final long startedMs = System.currentTimeMillis();
        final RotatingWriter stdout;
        final RotatingWriter stderr;
        final ArrayDeque<String> stderrTail = new ArrayDeque<>();
        String dxvkBuild = "";
        String api = "";
        String driver = "";
        String reason;
        boolean finished;

        Session(Context context, File dir, Shortcut shortcut) {
            this.context = context;
            this.dir = dir;
            this.shortcut = shortcut;
            this.stdout = new RotatingWriter(dir, "stdout");
            this.stderr = new RotatingWriter(dir, "stderr");
        }

        void open() throws IOException {
            stdout.open();
            stderr.open();
            writeText("game.txt", gameInfo());
            writeText("meta.txt", metadata(null));
        }

        synchronized void noteLaunch(String command, String[] envp, File workingDir, WineInfo wineInfo) {
            StringBuilder sb = new StringBuilder();
            sb.append("Started: ").append(new Date(startedMs)).append('\n');
            sb.append("Working directory: ").append(workingDir != null ? workingDir.getPath() : "").append('\n');
            sb.append("Wine: ").append(wineInfo != null ? wineInfo.toString() + " (" + wineInfo.getArch() + ")" : "").append('\n');
            sb.append("Command: ").append(command != null ? command : "").append('\n');
            sb.append("\nEnvironment (sensitive values masked):\n");
            if (envp != null) {
                String[] sorted = envp.clone();
                Arrays.sort(sorted);
                for (String entry : sorted) {
                    int eq = entry.indexOf('=');
                    String name = eq != -1 ? entry.substring(0, eq) : entry;
                    String value = eq != -1 ? entry.substring(eq + 1) : "";
                    sb.append(name).append('=').append(mask(name, value)).append('\n');
                }
            }
            writeText("launch.txt", sb.toString());
        }

        synchronized void noteDetected(String dxvk, String apiLabel, String driverLabel) {
            if (dxvk != null && !dxvk.isEmpty()) dxvkBuild = dxvk;
            if (apiLabel != null && !apiLabel.isEmpty()) api = apiLabel;
            if (driverLabel != null && !driverLabel.isEmpty()) driver = driverLabel;
            writeText("detected.txt", "DXVK: " + dxvkBuild + "\nAPI: " + api + "\nDriver: " + driver + "\n");
        }

        synchronized void line(String line, boolean error) {
            if (finished || line == null) return;
            if (line.length() > MAX_LINE_CHARS) line = line.substring(0, MAX_LINE_CHARS) + "…";
            String stamped = "[" + new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date()) + "] " + line;
            if (error) {
                stderr.line(stamped);
                if (stderrTail.size() >= TAIL_LINES) stderrTail.removeFirst();
                stderrTail.addLast(line);
            } else {
                stdout.line(stamped);
            }
        }

        synchronized void finish(int exitCode, String finishReason) {
            if (finished) return;
            finished = true;
            reason = finishReason;
            stdout.close();
            stderr.close();
            try {
                writeText("meta.txt", metadata(exitCode));
                if (exitCode != 0 || !TextUtils.isEmpty(reason)) {
                    StringBuilder sb = new StringBuilder();
                    sb.append("WinScaler crash summary\n");
                    sb.append("Game: ").append(gameName()).append('\n');
                    sb.append("Exit code: ").append(exitCode).append('\n');
                    if (!TextUtils.isEmpty(reason)) sb.append("Finished: ").append(reason).append('\n');
                    sb.append("Ended: ").append(new Date()).append('\n');
                    sb.append("DXVK: ").append(dxvkBuild).append("  API: ").append(api)
                            .append("  Driver: ").append(driver).append("\n\n");
                    sb.append("Last ").append(TAIL_LINES).append(" stderr lines:\n");
                    for (String line : stderrTail) sb.append(line).append('\n');
                    writeText("crash_summary.txt", sb.toString());
                }
            } catch (Throwable t) {
                Log.w(TAG, "cannot write session summary", t);
            }
        }

        private String gameName() {
            return shortcut != null && shortcut.name != null ? shortcut.name : executableName(shortcut);
        }

        private String gameInfo() {
            String container = shortcut != null && shortcut.container != null
                    ? shortcut.container.getName() + " (#" + shortcut.container.id + ")" : "";
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
            return "Game: " + gameName() + "\n"
                    + "Shortcut: " + (shortcut != null && shortcut.file != null ? shortcut.file.getPath() : "") + "\n"
                    + "Executable: " + executableName(shortcut) + "\n"
                    + "Container: " + container + "\n"
                    + "Wine version: " + (shortcut != null ? shortcut.getWineVersion() : "") + "\n"
                    + "GPU: " + com.winlator.cmod.core.GPUInformation.getRenderer(null, null) + "\n"
                    + "Box64 preset: " + prefs.getString("box64_preset", "") + "\n"
                    + "FEXCore preset: " + prefs.getString("fexcore_preset", "") + "\n";
        }

        private String metadata(Integer exitCode) {
            return "WinScaler diagnostic session\n"
                    + "Game: " + gameName() + "\n"
                    + "Shortcut: " + (shortcut != null && shortcut.file != null ? shortcut.file.getPath() : "") + "\n"
                    + "Executable: " + executableName(shortcut) + "\n"
                    + "Container: " + (shortcut != null && shortcut.container != null
                        ? shortcut.container.getName() + " (#" + shortcut.container.id + ")" : "") + "\n"
                    + "Wine version: " + (shortcut != null ? shortcut.getWineVersion() : "") + "\n"
                    + "GPU: " + com.winlator.cmod.core.GPUInformation.getRenderer(null, null) + "\n"
                    + "App: " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n"
                    + "Android: " + Build.VERSION.RELEASE + " / API " + Build.VERSION.SDK_INT + "\n"
                    + "Device: " + Build.MANUFACTURER + " " + Build.MODEL + " (" + Build.DEVICE + ")\n"
                    + "Serial: ***\n"
                    + "Started: " + new Date(startedMs) + "\n"
                    + "Ended: " + new Date() + "\n"
                    + "Exit code: " + (exitCode != null ? exitCode : "not reported") + "\n"
                    + "Finished: " + (reason != null ? reason : "") + "\n"
                    + "DXVK: " + dxvkBuild + "\n"
                    + "API: " + api + "\n"
                    + "Driver: " + driver + "\n"
                    + "Console: console.txt (when the in-game log window is on)\n"
                    + "Stdout: " + describe(stdout) + "\n"
                    + "Stderr: " + describe(stderr) + "\n";
        }

        private String describe(RotatingWriter writer) {
            return writer.description();
        }

        private void writeText(String name, String text) {
            File file = new File(dir, name);
            try (BufferedWriter out = new BufferedWriter(new OutputStreamWriter(
                    new FileOutputStream(file, false), StandardCharsets.UTF_8))) {
                out.write(text);
            } catch (IOException e) {
                Log.w(TAG, "cannot write " + file, e);
            }
        }
    }

    private static final class RotatingWriter implements Closeable {
        private final File dir;
        private final String base;
        private int part = 1;
        private long bytes;
        private BufferedWriter out;
        private int unflushed;
        private long lastFlush;

        RotatingWriter(File dir, String base) {
            this.dir = dir;
            this.base = base;
        }

        File fileFor(int index) {
            return new File(dir, index == 1 ? base + ".log" : base + "." + index + ".log");
        }

        synchronized void open() throws IOException {
            out = new BufferedWriter(new OutputStreamWriter(
                    new FileOutputStream(fileFor(part), false), StandardCharsets.UTF_8));
            bytes = 0;
        }

        synchronized void line(String line) {
            if (out == null) return;
            String value = line + "\n";
            int length = value.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > 0 && bytes + length > MAX_FILE_BYTES) rotate();
            if (out == null) return;
            try {
                out.write(value);
                bytes += length;
                long now = System.currentTimeMillis();
                if (++unflushed >= 64 || now - lastFlush > 300) flush();
            } catch (IOException e) {
                Log.w(TAG, "cannot write " + base, e);
            }
        }

        synchronized void flush() {
            if (out == null) return;
            try { out.flush(); } catch (IOException ignored) {}
            unflushed = 0;
            lastFlush = System.currentTimeMillis();
        }

        private void rotate() {
            close();
            if (part >= MAX_STREAM_PARTS) {
                File first = fileFor(1);
                if (!first.delete()) Log.w(TAG, "cannot delete " + first);
                for (int i = 2; i <= MAX_STREAM_PARTS; i++) {
                    File from = fileFor(i);
                    File to = fileFor(i - 1);
                    if (from.isFile() && !from.renameTo(to)) Log.w(TAG, "cannot rotate " + from);
                }
                part = MAX_STREAM_PARTS;
            } else {
                part++;
            }
            try {
                open();
            } catch (IOException e) {
                Log.w(TAG, "cannot open next " + base + " part", e);
            }
        }

        synchronized String description() {
            List<String> files = new ArrayList<>();
            for (int i = 1; i <= MAX_STREAM_PARTS; i++) {
                File f = fileFor(i);
                if (f.isFile()) files.add(f.getName() + " (" + f.length() + " B)");
            }
            return files.isEmpty() ? "none" : String.join(", ", files);
        }

        @Override
        public synchronized void close() {
            if (out == null) return;
            try { out.flush(); } catch (IOException ignored) {}
            try { out.close(); } catch (IOException ignored) {}
            out = null;
        }
    }
}
