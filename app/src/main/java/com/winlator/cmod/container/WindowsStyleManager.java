package com.winlator.cmod.container;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.util.Log;

import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.core.ImageUtils;
import com.winlator.cmod.core.MSBitmap;
import com.winlator.cmod.core.WineRegistryEditor;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class WindowsStyleManager {
    private static final String TAG = "WindowsStyleManager";
    private static final int TYPE_STRING = 0;
    private static final int TYPE_DWORD = 1;
    private static final String PERSONALIZE_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize";
    private static final String COLORS_KEY = "Control Panel\\Colors";
    private static final String DESKTOP_KEY = "Control Panel\\Desktop";
    private static final String FONT_SUBSTITUTES_KEY = "Software\\Microsoft\\Windows NT\\CurrentVersion\\FontSubstitutes";
    private static final String DWM_KEY = "Software\\Microsoft\\Windows\\Dwm";
    private static final String WALLPAPER_FILE_NAME = "windows-wallpaper.bmp";
    private static final String WALLPAPER_REGISTRY_PATH = "C:\\WinScaler\\" + WALLPAPER_FILE_NAME;
    private static final String[] COLOR_NAMES = {
        "Window", "WindowText", "Menu", "MenuText", "MenuBar", "ActiveTitle", "TitleText",
        "InactiveTitle", "InactiveTitleText", "ButtonAlternateFace", "ButtonDkShadow",
        "ButtonFace", "ButtonHighlight", "ButtonHilight", "ButtonLight", "ButtonShadow",
        "ButtonText", "GradientActiveTitle", "GradientInactiveTitle", "GrayText",
        "Highlight", "HighlightText", "Hilight", "HilightText", "HotTrackingColor",
        "InfoText", "InfoWindow", "MenuHilight", "ActiveBorder",
        "InactiveBorder", "ApplicationWorkspace", "Background", "Scrollbar", "WindowFrame"
    };
    private static final RegSpec[] SNAPSHOT_VALUES = buildSnapshotValues();

    private static final class RegSpec {
        final String key;
        final String name;
        final int type;

        RegSpec(String key, String name, int type) {
            this.key = key;
            this.name = name;
            this.type = type;
        }
    }

    private WindowsStyleManager() {}

    public static boolean apply(Context context, Container container, String style, Uri wallpaperUri) {
        style = WindowsStyle.normalize(style);
        File rootDir = container.getRootDir();
        if (rootDir == null) return false;

        File userReg = new File(rootDir, ".wine/user.reg");
        File backup = new File(rootDir, ".wine/windows-style-backup.json");

        if (style.equals(WindowsStyle.CLASSIC)) {
            if (!backup.isFile()) {
                removeOwnedWallpaperValue(userReg);
                deleteWallpaperFile(container);
                return true;
            }
            if (!userReg.isFile()) {
                backup.delete();
                deleteWallpaperFile(container);
                return true;
            }
            try (WineRegistryEditor registry = new WineRegistryEditor(userReg)) {
                restoreRegistry(registry, readBackup(backup));
                backup.delete();
                deleteWallpaperFile(container);
                return true;
            } catch (Exception e) {
                Log.e(TAG, "Unable to restore original registry values in container " + container.id, e);
                return false;
            }
        }

        if (!userReg.isFile()) return false;

        try (WineRegistryEditor registry = new WineRegistryEditor(userReg)) {
            if (!backup.isFile()) {
                JSONObject snapshot = snapshotRegistry(registry);
                if (!FileUtils.writeString(backup, snapshot.toString())) return false;
            }
            restoreRegistry(registry, readBackup(backup));

            writePersonalization(registry);
            writeColors(registry);
            writeAccent(registry, style);
            writeFontSmoothing(registry);
            writeFontSubstitutes(registry, container);

            if (WindowsStyle.isWindows11(style)) {
                File wallpaper = prepareWallpaper(context, container, wallpaperUri);
                if (wallpaper != null) {
                    registry.setStringValue(DESKTOP_KEY, "Wallpaper", WALLPAPER_REGISTRY_PATH);
                }
            } else {
                deleteWallpaperFile(container);
            }
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Unable to apply Windows style " + style + " to container " + container.id, e);
            return false;
        }
    }

    public static long wallpaperStamp(Container container) {
        if (container == null) return 0L;
        File rootDir = container.getRootDir();
        if (rootDir == null) return 0L;
        File file = getWallpaperFile(container);
        return file.isFile() ? file.lastModified() : 0L;
    }

    private static RegSpec[] buildSnapshotValues() {
        List<RegSpec> values = new ArrayList<>();
        values.add(new RegSpec(PERSONALIZE_KEY, "AppsUseLightTheme", TYPE_DWORD));
        values.add(new RegSpec(PERSONALIZE_KEY, "SystemUsesLightTheme", TYPE_DWORD));
        values.add(new RegSpec(PERSONALIZE_KEY, "EnableTransparency", TYPE_DWORD));
        values.add(new RegSpec(DWM_KEY, "ColorPrevalence", TYPE_DWORD));
        values.add(new RegSpec(DWM_KEY, "AccentColor", TYPE_DWORD));
        values.add(new RegSpec(DWM_KEY, "ColorizationColor", TYPE_DWORD));
        for (String name : COLOR_NAMES) values.add(new RegSpec(COLORS_KEY, name, TYPE_STRING));
        values.add(new RegSpec(DESKTOP_KEY, "FontSmoothing", TYPE_STRING));
        values.add(new RegSpec(DESKTOP_KEY, "FontSmoothingType", TYPE_DWORD));
        values.add(new RegSpec(DESKTOP_KEY, "FontSmoothingOrientation", TYPE_DWORD));
        values.add(new RegSpec(DESKTOP_KEY, "Wallpaper", TYPE_STRING));
        values.add(new RegSpec(FONT_SUBSTITUTES_KEY, "MS Shell Dlg", TYPE_STRING));
        values.add(new RegSpec(FONT_SUBSTITUTES_KEY, "MS Shell Dlg 2", TYPE_STRING));
        return values.toArray(new RegSpec[0]);
    }

    private static JSONObject snapshotRegistry(WineRegistryEditor registry) throws Exception {
        JSONArray entries = new JSONArray();
        for (RegSpec spec : SNAPSHOT_VALUES) {
            JSONObject entry = new JSONObject();
            entry.put("key", spec.key);
            entry.put("name", spec.name);
            entry.put("type", spec.type);
            if (spec.type == TYPE_DWORD) {
                Integer value = registry.getDwordValue(spec.key, spec.name);
                entry.put("exists", value != null);
                if (value != null) entry.put("value", value);
            } else {
                String value = registry.getStringValue(spec.key, spec.name);
                entry.put("exists", value != null);
                if (value != null) entry.put("value", value);
            }
            entries.put(entry);
        }
        JSONObject root = new JSONObject();
        root.put("entries", entries);
        return root;
    }

    private static JSONObject readBackup(File backup) throws Exception {
        String text = FileUtils.readString(backup);
        if (text == null) throw new IllegalStateException("Unable to read " + backup);
        return new JSONObject(text);
    }

    private static void restoreRegistry(WineRegistryEditor registry, JSONObject root) throws Exception {
        JSONArray entries = root.getJSONArray("entries");
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.getJSONObject(i);
            String key = entry.getString("key");
            String name = entry.getString("name");
            int type = entry.getInt("type");
            if (!entry.optBoolean("exists", false)) {
                registry.removeValue(key, name);
            } else if (type == TYPE_DWORD) {
                registry.setDwordValue(key, name, entry.getInt("value"));
            } else {
                registry.setStringValue(key, name, entry.getString("value"));
            }
        }
    }

    private static void removeOwnedWallpaperValue(File userReg) {
        if (!userReg.isFile()) return;
        try (WineRegistryEditor registry = new WineRegistryEditor(userReg)) {
            if (WALLPAPER_REGISTRY_PATH.equals(registry.getStringValue(DESKTOP_KEY, "Wallpaper"))) {
                registry.removeValue(DESKTOP_KEY, "Wallpaper");
            }
        } catch (Exception e) {
            Log.w(TAG, "Unable to clear Windows style wallpaper value", e);
        }
    }

    private static void writePersonalization(WineRegistryEditor registry) {
        registry.setDwordValue(PERSONALIZE_KEY, "AppsUseLightTheme", 0);
        registry.setDwordValue(PERSONALIZE_KEY, "SystemUsesLightTheme", 0);
        registry.setDwordValue(PERSONALIZE_KEY, "EnableTransparency", 1);
    }

    private static void writeAccent(WineRegistryEditor registry, String style) {
        if (!WindowsStyle.isWindows11(style)) return;
        registry.setDwordValue(DWM_KEY, "ColorPrevalence", 0);
        registry.setDwordValue(DWM_KEY, "AccentColor", 0xFFD47800);
        registry.setDwordValue(DWM_KEY, "ColorizationColor", 0xC40078D4);
    }

    private static void writeColors(WineRegistryEditor registry) {
        setColor(registry, "Window", "32 32 32");
        setColor(registry, "WindowText", "255 255 255");
        setColor(registry, "Menu", "32 32 32");
        setColor(registry, "MenuText", "255 255 255");
        setColor(registry, "MenuBar", "32 32 32");
        setColor(registry, "ActiveTitle", "32 32 32");
        setColor(registry, "TitleText", "255 255 255");
        setColor(registry, "InactiveTitle", "32 32 32");
        setColor(registry, "InactiveTitleText", "200 200 200");
        setColor(registry, "ButtonAlternateFace", "32 32 32");
        setColor(registry, "ButtonDkShadow", "0 0 0");
        setColor(registry, "ButtonFace", "45 45 45");
        setColor(registry, "ButtonHighlight", "64 64 64");
        setColor(registry, "ButtonHilight", "64 64 64");
        setColor(registry, "ButtonLight", "64 64 64");
        setColor(registry, "ButtonShadow", "20 20 20");
        setColor(registry, "ButtonText", "255 255 255");
        setColor(registry, "GradientActiveTitle", "32 32 32");
        setColor(registry, "GradientInactiveTitle", "32 32 32");
        setColor(registry, "GrayText", "160 160 160");
        setColor(registry, "Highlight", "0 120 212");
        setColor(registry, "HighlightText", "255 255 255");
        setColor(registry, "Hilight", "0 120 212");
        setColor(registry, "HilightText", "255 255 255");
        setColor(registry, "HotTrackingColor", "0 120 212");
        setColor(registry, "InfoText", "255 255 255");
        setColor(registry, "InfoWindow", "32 32 32");
        setColor(registry, "MenuHilight", "0 120 212");
        setColor(registry, "ActiveBorder", "69 69 69");
        setColor(registry, "InactiveBorder", "45 45 45");
        setColor(registry, "ApplicationWorkspace", "24 24 24");
        setColor(registry, "Background", "24 24 24");
        setColor(registry, "Scrollbar", "45 45 45");
        setColor(registry, "WindowFrame", "69 69 69");
    }

    private static void setColor(WineRegistryEditor registry, String name, String value) {
        registry.setStringValue(COLORS_KEY, name, value);
    }

    private static void writeFontSmoothing(WineRegistryEditor registry) {
        registry.setStringValue(DESKTOP_KEY, "FontSmoothing", "2");
        registry.setDwordValue(DESKTOP_KEY, "FontSmoothingType", 2);
        registry.setDwordValue(DESKTOP_KEY, "FontSmoothingOrientation", 1);
    }

    private static void writeFontSubstitutes(WineRegistryEditor registry, Container container) {
        String font = findSegoeFont(container);
        if (font == null) return;
        registry.setStringValue(FONT_SUBSTITUTES_KEY, "MS Shell Dlg", font);
        registry.setStringValue(FONT_SUBSTITUTES_KEY, "MS Shell Dlg 2", font);
    }

    private static File getWallpaperFile(Container container) {
        return new File(container.getRootDir(), ".wine/drive_c/WinScaler/" + WALLPAPER_FILE_NAME);
    }

    private static void deleteWallpaperFile(Container container) {
        File file = getWallpaperFile(container);
        if (file.isFile()) file.delete();
    }

    private static File prepareWallpaper(Context context, Container container, Uri wallpaperUri) {
        File target = getWallpaperFile(container);
        if (wallpaperUri == null) return target.isFile() ? target : null;
        if (context == null) return target.isFile() ? target : null;

        Bitmap bitmap = null;
        File temp = new File(target.getParentFile(), WALLPAPER_FILE_NAME + ".tmp");
        try {
            bitmap = ImageUtils.getBitmapFromUri(context, wallpaperUri, 2560);
            if (bitmap == null) return target.isFile() ? target : null;
            target.getParentFile().mkdirs();
            if (!MSBitmap.create(bitmap, temp)) return target.isFile() ? target : null;
            if (!temp.renameTo(target)) return target.isFile() ? target : null;
            return target;
        } catch (Exception e) {
            Log.w(TAG, "Unable to copy Windows style wallpaper for container " + container.id, e);
            return target.isFile() ? target : null;
        } finally {
            if (bitmap != null) bitmap.recycle();
            if (temp.exists() && !temp.equals(target)) temp.delete();
        }
    }

    private static String findSegoeFont(Container container) {
        File fontsDir = new File(container.getRootDir(), ".wine/drive_c/windows/Fonts");
        File[] files = fontsDir.listFiles();
        if (files == null) return null;

        boolean hasSegoe = false;
        boolean hasVariable = false;
        for (File file : files) {
            String name = file.getName().toLowerCase(Locale.ROOT);
            if (!name.endsWith(".ttf")) continue;
            if (name.contains("segui") || name.contains("segoe")) {
                hasSegoe = true;
                if (name.contains("segui") && name.contains("var")) hasVariable = true;
            }
        }
        if (hasVariable) return "Segoe UI Variable";
        if (hasSegoe) return "Segoe UI";
        return null;
    }
}
