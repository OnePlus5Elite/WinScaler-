package com.winlator.cmod;

import com.winlator.cmod.ui.UiStrings;
import com.winlator.cmod.R;
import static androidx.core.content.ContextCompat.getSystemService;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.SubMenu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SearchView;
import androidx.documentfile.provider.DocumentFile;
import androidx.fragment.app.Fragment;
import androidx.preference.PreferenceManager;

import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.ContainerManager;
import com.winlator.cmod.container.Shortcut;
import com.winlator.cmod.contentdialog.ContentDialog;
import com.winlator.cmod.ui.shortcut.ShortcutSettingsComposeDialog;
import com.winlator.cmod.ui.knownissues.KnownIssuesDialog;
import com.winlator.cmod.core.CoverPipeline;
import com.winlator.cmod.core.ExeIconExtractor;
import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.ui.library.LibraryCallbacks;
import com.winlator.cmod.ui.library.LibraryComposeBinding;
import com.winlator.cmod.ui.library.LibraryComposeController;
import com.winlator.cmod.ui.library.LibraryComposeHost;
import com.winlator.cmod.ui.library.LibraryItem;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ShortcutsFragment extends Fragment {
    private static final String TAG = "ShortcutsFragment";
    private static final int MENU_VIEW_MODE = 1;
    private static final int MENU_SEARCH = 2;
    private static final int MENU_FILE_MANAGER = 3;
    private static final int MENU_MORE = 4;
    private static final int MENU_LOCK_ORIENTATION = 5;
    private static final int MENU_VERTICAL_MODE = 6;
    private static final int MENU_HORIZONTAL_MODE = 7;
    private static final int MENU_GROUP_LOCK = 8;
    private static final int MENU_GROUP_ORIENTATION_MODE = 9;
    private ContainerManager manager;
    private SharedPreferences preferences;
    private LibraryComposeController libraryController;
    
    private boolean isGridView = false;
    private final ArrayList<Shortcut> allShortcuts = new ArrayList<>();

    private Shortcut shortcutForIconUpdate;
    private ActivityResultLauncher<String> iconPickerLauncher;
    private ActivityResultLauncher<String> contentPickerLauncher;
    private com.winlator.cmod.core.Callback<Uri> pendingContentPickerCallback;

    public static final int IMPORT_SHORTCUT = 1005;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);

        iconPickerLauncher = registerForActivityResult(new ActivityResultContracts.GetContent(), uri -> {
            if (uri != null && shortcutForIconUpdate != null) {
                updateShortcutIcon(uri, shortcutForIconUpdate);
            }
        });
        contentPickerLauncher = registerForActivityResult(new ActivityResultContracts.GetContent(), uri -> {
            com.winlator.cmod.core.Callback<Uri> cb = pendingContentPickerCallback;
            pendingContentPickerCallback = null;
            if (cb != null) cb.call(uri);
        });
    }

    public void pickContentArchive(com.winlator.cmod.core.Callback<Uri> callback) {
        pendingContentPickerCallback = callback;
        contentPickerLauncher.launch("*/*");
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        manager = new ContainerManager(getContext());
        loadShortcutsList();
        if (getActivity() != null && ((AppCompatActivity) getActivity()).getSupportActionBar() != null) {
            ((AppCompatActivity) getActivity()).getSupportActionBar().setTitle(R.string.library);
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        preferences = PreferenceManager.getDefaultSharedPreferences(getContext());
        if (!preferences.getBoolean("enhanced_library_migrated", false)) {
            isGridView = false;
            preferences.edit()
                    .putBoolean("shortcuts_grid_view", false)
                    .putBoolean("enhanced_library_migrated", true)
                    .apply();
        } else {
            isGridView = preferences.getBoolean("shortcuts_grid_view", false);
        }

        LibraryComposeBinding binding = LibraryComposeHost.create(
                requireContext(),
                isGridView,
                new LibraryCallbacks() {
                    @Override
                    public void onOpen(@NonNull String shortcutPath) {
                        Shortcut shortcut = findShortcut(shortcutPath);
                        if (shortcut != null) openGameDetails(shortcut);
                    }

                    @Override
                    public void onRun(@NonNull String shortcutPath) {
                        Shortcut shortcut = findShortcut(shortcutPath);
                        if (shortcut != null) runFromShortcut(shortcut);
                    }

                    @Override
                    public void onGridViewChanged(boolean gridView) {
                        setGridView(gridView);
                    }

                    @Override
                    public void onAction(@NonNull String shortcutPath, @NonNull String action) {
                        Shortcut shortcut = findShortcut(shortcutPath);
                        if (shortcut != null) handleShortcutAction(shortcut, action);
                    }

                    @Override
                    public void onArtworkNeeded(@NonNull String shortcutPath, @NonNull String kind) {
                        Shortcut shortcut = findShortcut(shortcutPath);
                        if (shortcut != null) requestArtwork(shortcut, kind);
                    }
                }
        );
        libraryController = binding.getController();
        return binding.getView();
    }

    @Override
    public void onCreateOptionsMenu(@NonNull Menu menu, @NonNull MenuInflater inflater) {
        super.onCreateOptionsMenu(menu, inflater);

        MenuItem viewItem = menu.add(0, MENU_VIEW_MODE, 0, isGridView ? UiStrings.get(R.string.l_sc_list_view) : UiStrings.get(R.string.l_sc_grid_view));
        viewMenuItem = viewItem;
        viewItem.setIcon(R.drawable.ui_ic_view);
        viewItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);

        MenuItem searchItem = menu.add(0, MENU_SEARCH, 1, UiStrings.get(R.string.l_sc_search));
        searchItem.setIcon(R.drawable.ui_ic_search);
        searchItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS |
                MenuItem.SHOW_AS_ACTION_COLLAPSE_ACTION_VIEW);
        SearchView searchView = new SearchView(requireContext());
        searchView.setQueryHint(UiStrings.get(R.string.l_sc_search_games));
        searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String query) {
                if (libraryController != null) libraryController.setSearchQuery(query);
                return true;
            }

            @Override
            public boolean onQueryTextChange(String query) {
                if (libraryController != null) libraryController.setSearchQuery(query);
                return true;
            }
        });
        searchItem.setActionView(searchView);

        // Adding games is the floating + button at the bottom of the library (as on the containers tab).

        // No ⋮ menu: its only items (orientation lock / modes) were removed from the library.
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == MENU_VIEW_MODE) {
            setGridView(!isGridView);
            return true;
        }
        if (item.getItemId() == MENU_FILE_MANAGER) {
            getParentFragmentManager().beginTransaction()
                    .setCustomAnimations(R.anim.push_enter, R.anim.push_exit, R.anim.pop_enter, R.anim.pop_exit)
                    .addToBackStack(null)
                    .replace(R.id.FLFragmentContainer, new FileManagerFragment())
                    .commit();
            return true;
        }
        MainActivity activity = (MainActivity) requireActivity();
        if (item.getItemId() == MENU_LOCK_ORIENTATION) {
            activity.toggleOrientationLock();
            return true;
        }
        if (item.getItemId() == MENU_VERTICAL_MODE) {
            activity.toggleVerticalMode();
            return true;
        }
        if (item.getItemId() == MENU_HORIZONTAL_MODE) {
            activity.toggleHorizontalMode();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /** The grid / list item of the top bar (its title says what a tap switches to). */
    private MenuItem viewMenuItem;

    private void setGridView(boolean gridView) {
        isGridView = gridView;
        preferences.edit().putBoolean("shortcuts_grid_view", isGridView).apply();
        if (libraryController != null) libraryController.setGridView(isGridView);
        // Only the item's title changes: rebuilding the whole menu (invalidateOptionsMenu) showed
        // the top bar's buttons in another order for a moment.
        if (viewMenuItem != null) {
            viewMenuItem.setTitle(isGridView ? UiStrings.get(R.string.l_sc_list_view) : UiStrings.get(R.string.l_sc_grid_view));
        } else {
            requireActivity().invalidateOptionsMenu();
        }
    }

    /** Old library artwork from earlier versions carries a ".match" marker: still show it. */
    private static File artworkMarker(File artwork) {
        return new File(artwork.getPath() + ".match");
    }

    private static boolean artworkChecked(File artwork) {
        return artworkMarker(artwork).isFile();
    }

    private File getImagesDir(boolean isCover) {
        File targetDir = new File(SettingsFragment.DEFAULT_WINLATOR_PATH, isCover ? "covers" : "icons");
        if (!targetDir.exists()) targetDir.mkdirs();
        
        File nomedia = new File(targetDir, ".nomedia");
        if (!nomedia.exists()) {
            try { nomedia.createNewFile(); } catch (IOException e) {}
        }
        return targetDir;
    }

    private File getBannerDir() {
        File targetDir = new File(SettingsFragment.DEFAULT_WINLATOR_PATH, "banners");
        if (!targetDir.exists()) targetDir.mkdirs();
        File nomedia = new File(targetDir, ".nomedia");
        if (!nomedia.exists()) {
            try { nomedia.createNewFile(); } catch (IOException ignored) {}
        }
        return targetDir;
    }

    public void loadShortcutsList() {
        ArrayList<Shortcut> shortcuts = manager.loadShortcuts();
        allShortcuts.clear();
        if (shortcuts != null) {
            shortcuts.removeIf(shortcut -> shortcut == null || shortcut.file == null || shortcut.file.getName().isEmpty());
            Bitmap defaultIcon = BitmapFactory.decodeResource(getResources(), R.drawable.icon_wine);
            for (Shortcut shortcut : shortcuts) {
                if (shortcut.icon == null) shortcut.icon = defaultIcon;
            }
            allShortcuts.addAll(shortcuts);
        }
        publishLibraryItems();
    }

    private Shortcut findShortcut(String shortcutPath) {
        for (Shortcut shortcut : allShortcuts) {
            if (shortcut.file != null && shortcut.file.getPath().equals(shortcutPath)) return shortcut;
        }
        return null;
    }

    private void publishLibraryItems() {
        if (libraryController == null) return;
        Context context = requireContext();
        boolean automatic = !"manual".equals(CoverPipeline.source(context));
        ArrayList<LibraryItem> items = new ArrayList<>();
        for (Shortcut shortcut : allShortcuts) {
            String baseName = FileUtils.getBasename(shortcut.file.getPath());
            File userIcon = new File(getImagesDir(false), baseName + ".user.png");
            File autoIcon = new File(getImagesDir(false), baseName + ".png");
            File legacyCover = new File(getImagesDir(true), baseName + ".png");
            File legacyBanner = new File(getBannerDir(), baseName + ".png");
            String iconPath = userIcon.exists() ? userIcon.getPath() :
                    (autoIcon.exists() ? autoIcon.getPath() : null);

            File cover = CoverPipeline.cached(context, shortcut, CoverPipeline.KIND_COVER);
            File banner = CoverPipeline.cached(context, shortcut, CoverPipeline.KIND_BANNER);
            String coverPath = cover != null ? cover.getPath()
                    : (automatic && legacyCover.exists() && artworkChecked(legacyCover) ? legacyCover.getPath() : null);
            String bannerPath = banner != null ? banner.getPath()
                    : (automatic && legacyBanner.exists() && artworkChecked(legacyBanner) ? legacyBanner.getPath() : null);

            items.add(new LibraryItem(
                    shortcut.getRecordId(),
                    shortcut.file.getPath(),
                    com.winlator.cmod.store.GameMetadata.displayName(context, shortcut),
                    shortcut.container != null ? shortcut.container.getName() : "",
                    coverPath,
                    bannerPath,
                    iconPath,
                    shortcut.icon,
                    "1".equals(shortcut.getExtra("favorite", "0")),
                    com.winlator.cmod.store.StoreOrigin.of(shortcut)
            ));
        }
        libraryController.setItems(items);
    }

    private void requestArtwork(Shortcut shortcut, String kind) {
        Context context = getContext();
        if (context == null) return;
        if (CoverPipeline.cached(context, shortcut, kind) != null) return;
        String baseName = FileUtils.getBasename(shortcut.file.getPath());
        File autoIcon = new File(getImagesDir(false), baseName + ".png");
        CoverPipeline.request(context, shortcut, kind, false, file -> {
            if (getActivity() != null) getActivity().runOnUiThread(this::publishLibraryItems);
            if (file == null && "cover".equals(kind)) {
                File exeFile = resolveExeFile(shortcut);
                if (exeFile != null && !autoIcon.exists()) {
                    ExeIconExtractor.extractAsync(exeFile, autoIcon, false, () -> {
                        if (getActivity() != null) getActivity().runOnUiThread(this::publishLibraryItems);
                    });
                }
            }
        });
    }

    private void updateCover(Shortcut shortcut) {
        Context context = getContext();
        if (context == null) return;
        CoverPipeline.invalidate(context, shortcut);
        String baseName = FileUtils.getBasename(shortcut.file.getPath());
        File legacyCover = new File(getImagesDir(true), baseName + ".png");
        File legacyBanner = new File(getBannerDir(), baseName + ".png");
        legacyCover.delete();
        legacyBanner.delete();
        artworkMarker(legacyCover).delete();
        artworkMarker(legacyBanner).delete();

        CoverPipeline.request(context, shortcut, CoverPipeline.KIND_COVER, true, file -> {
            if (getActivity() != null) {
                getActivity().runOnUiThread(() -> {
                    Toast.makeText(context, UiStrings.get(file != null
                            ? R.string.l_cov_updated : R.string.l_cov_failed), Toast.LENGTH_SHORT).show();
                    publishLibraryItems();
                });
            }
        });
        CoverPipeline.request(context, shortcut, CoverPipeline.KIND_BANNER, true, file -> {
            if (getActivity() != null) getActivity().runOnUiThread(this::publishLibraryItems);
        });
    }

    private void openGameDetails(Shortcut shortcut) {
        boolean landscape = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        if (landscape) {
            // Landscape screens draw their own chrome: the page replaces the library as before.
            getParentFragmentManager().beginTransaction()
                    .setCustomAnimations(R.anim.nav_enter, R.anim.nav_exit, R.anim.nav_enter, R.anim.nav_exit)
                    .addToBackStack(null)
                    .replace(R.id.FLFragmentContainer, new GameDetailFragment(shortcut.file.getPath()))
                    .commit();
            return;
        }
        // Portrait: the page is a layer over the library and its top bar (artwork up to the top),
        // sliding in from the right and back out the same way. The library underneath stays as
        // it is: nothing resizes or is rebuilt, so neither way through can jump or flash.
        getParentFragmentManager().beginTransaction()
                .setReorderingAllowed(true)
                .setCustomAnimations(R.anim.push_enter, 0, 0, R.anim.pop_exit)
                .addToBackStack(null)
                .add(R.id.FLOverlayContainer, new GameDetailFragment(shortcut.file.getPath()))
                .commit();
    }

    private void updateShortcutIcon(Uri sourceUri, Shortcut shortcut) {
        try {
            File targetDir = getImagesDir(false);
            String baseName = FileUtils.getBasename(shortcut.file.getPath());
            File destFile = new File(targetDir, baseName + ".user.png");

            try (InputStream is = getContext().getContentResolver().openInputStream(sourceUri);
                 OutputStream os = new FileOutputStream(destFile)) {
                byte[] buffer = new byte[1024];
                int length;
                while ((length = is.read(buffer)) > 0) os.write(buffer, 0, length);
            }

            Toast.makeText(getContext(), UiStrings.get(R.string.l_sc_icon_updated), Toast.LENGTH_SHORT).show();
            loadShortcutsList();

        } catch (Exception e) {
            Toast.makeText(getContext(), UiStrings.get(R.string.l_sc_error_saving_icon), Toast.LENGTH_SHORT).show();
        }
    }

    
    private File resolveExeFile(Shortcut item) {
        return com.winlator.cmod.core.GameFiles.executable(item);
    }

    private void runFromShortcut(Shortcut shortcut) {
        runFromShortcut(shortcut, false);
    }

    private void runFromShortcut(Shortcut shortcut, boolean asAdmin) {
        Activity activity = getActivity();
        if (activity == null) return;
        if (libraryController != null) {
            libraryController.setSelectedShortcutPath(shortcut.file.getPath());
        }
        if (!XrActivity.isEnabled(getContext())) {
            Intent intent = new Intent(activity, XServerDisplayActivity.class);
            intent.putExtra("container_id", shortcut.container.id);
            intent.putExtra("shortcut_path", shortcut.file.getPath());
            intent.putExtra("shortcut_name", shortcut.name);
            intent.putExtra("disableXinput", shortcut.getExtra("disableXinput", "0"));
            intent.putExtra("native_rendering", shortcut.getRendererNative());
            if (asAdmin) intent.putExtra(com.winlator.cmod.session.AdminRun.EXTRA, true);
            activity.startActivity(intent);
        } else {
            XrActivity.openIntent(activity, shortcut.container.id, shortcut.file.getPath());
        }
    }

    private void handleShortcutAction(Shortcut shortcut, String action) {
        Context context = getContext();
        if (context == null) return;

        if (LibraryComposeHost.ACTION_FAVORITE.equals(action)) {
            boolean favorite = "1".equals(shortcut.getExtra("favorite", "0"));
            shortcut.putExtra("favorite", favorite ? "0" : "1");
            shortcut.saveData();
            loadShortcutsList();
        }
        else if (LibraryComposeHost.ACTION_SETTINGS.equals(action)) {
            ShortcutSettingsComposeDialog.show(this, shortcut);
        }
        else if (LibraryComposeHost.ACTION_ICON.equals(action)) {
            shortcutForIconUpdate = shortcut;
            iconPickerLauncher.launch("image/*");
        }
        else if (LibraryComposeHost.ACTION_RUN_ADMIN.equals(action)) {
            runFromShortcut(shortcut, true);
        }
        else if (LibraryComposeHost.ACTION_INSTALL_OPTISCALER.equals(action)) {
            OptiScalerUi.showInstallDialog(this, shortcut);
        }
        else if (LibraryComposeHost.ACTION_REMOVE.equals(action)) {
            com.winlator.cmod.store.ShortcutRemoval.ask(context, shortcut, () -> {
                disableShortcutOnScreen(context, shortcut);
                if (isAdded()) loadShortcutsList();
            });
        }
        else if (LibraryComposeHost.ACTION_CLONE.equals(action)) {
            ContainerManager containerManager = new ContainerManager(context);
            ArrayList<Container> containers = containerManager.getContainers();
            AlertDialog.Builder builder = new AlertDialog.Builder(context);
            builder.setTitle(UiStrings.get(R.string.l_sc_select_a_container));
            String[] containerNames = new String[containers.size()];
            for (int i = 0; i < containers.size(); i++) {
                containerNames[i] = containers.get(i).getName();
            }
            builder.setItems(containerNames, (dialog, which) -> {
                if (shortcut.cloneToContainer(containers.get(which))) {
                    Toast.makeText(context, UiStrings.get(R.string.l_sc_cloned_successfully), Toast.LENGTH_SHORT).show();
                    loadShortcutsList();
                }
            });
            builder.show();
        }
        else if (LibraryComposeHost.ACTION_HOME.equals(action)) {
            if (shortcut.getExtra("uuid").equals("")) shortcut.genUUID();
            addShortcutToScreen(shortcut);
        }
        else if (LibraryComposeHost.ACTION_EXPORT.equals(action)) {
            exportShortcut(shortcut);
        }
        else if (LibraryComposeHost.ACTION_EXPORT_LOGS.equals(action)) {
            Context appContext = context.getApplicationContext();
            java.util.concurrent.Executors.newSingleThreadExecutor().execute(() -> {
                File zip = com.winlator.cmod.session.LogExporter.exportGame(appContext, shortcut);
                if (getActivity() == null) return;
                getActivity().runOnUiThread(() -> {
                    if (zip == null) {
                        Toast.makeText(context, R.string.diag_export_empty, Toast.LENGTH_SHORT).show();
                    } else {
                        com.winlator.cmod.session.LogExporter.share(context, zip);
                        Toast.makeText(context, getString(R.string.diag_export_done, zip.getName()), Toast.LENGTH_LONG).show();
                    }
                });
            });
        }
        else if (LibraryComposeHost.ACTION_PRESETS.equals(action)) {
            com.winlator.cmod.ui.presets.CommunityPresetsDialog.show(context, shortcut);
        }
        else if (LibraryComposeHost.ACTION_KNOWN_ISSUES.equals(action)) {
            KnownIssuesDialog.show(context, shortcut);
        }
        else if (LibraryComposeHost.ACTION_UPDATE_COVER.equals(action)) {
            updateCover(shortcut);
        }
        else if (LibraryComposeHost.ACTION_SHARE_PRESET.equals(action)) {
            com.winlator.cmod.ui.presets.PresetShareDialog.show(context, shortcut);
        }
    }

    private void exportShortcut(Shortcut shortcut) {
        SharedPreferences sharedPreferences =
                PreferenceManager.getDefaultSharedPreferences(getContext());
        String uriString = sharedPreferences.getString("shortcuts_export_path_uri", null);
        File shortcutsDir;

        if (uriString != null) {
            Uri folderUri = Uri.parse(uriString);
            DocumentFile pickedDir = DocumentFile.fromTreeUri(requireContext(), folderUri);
            if (pickedDir == null || !pickedDir.canWrite()) return;
            shortcutsDir = new File(FileUtils.getFilePathFromUri(requireContext(), folderUri));
        } else {
            shortcutsDir = new File(SettingsFragment.DEFAULT_SHORTCUT_EXPORT_PATH);
        }

        if (!shortcutsDir.exists() && !shortcutsDir.mkdirs()) return;
        File exportFile = new File(shortcutsDir, shortcut.file.getName());
        boolean containerIdFound = false;

        try {
            List<String> lines = new ArrayList<>();
            try (BufferedReader reader = new BufferedReader(new FileReader(shortcut.file))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("container_id:")) {
                        lines.add("container_id:" + shortcut.container.id);
                        containerIdFound = true;
                    } else {
                        lines.add(line);
                    }
                }
            }
            if (!containerIdFound) lines.add("container_id:" + shortcut.container.id);
            try (FileWriter writer = new FileWriter(exportFile, false)) {
                for (String line : lines) writer.write(line + "\n");
                writer.flush();
            }
            Toast.makeText(getContext(), exportFile.getAbsolutePath(), Toast.LENGTH_LONG).show();
        } catch (IOException ignored) {}
    }

    private ShortcutInfo buildScreenShortCut(String shortLabel, String longLabel, int containerId, String shortcutPath, Icon icon, String uuid) {
        Intent intent = new Intent(getActivity(), XServerDisplayActivity.class);
        intent.setAction(Intent.ACTION_VIEW);
        intent.putExtra("container_id", containerId);
        intent.putExtra("shortcut_path", shortcutPath);
        return new ShortcutInfo.Builder(getActivity(), uuid)
                .setShortLabel(shortLabel)
                .setLongLabel(longLabel)
                .setIcon(icon)
                .setIntent(intent)
                .build();
    }

    private void addShortcutToScreen(Shortcut shortcut) {
        ShortcutManager shortcutManager = getSystemService(requireContext(), ShortcutManager.class);
        if (shortcutManager != null && shortcutManager.isRequestPinShortcutSupported()) {
            File iconDir = getImagesDir(false);
            File imgFile = new File(iconDir, FileUtils.getBasename(shortcut.file.getPath()) + ".png");
            Bitmap bmp = imgFile.exists() ? BitmapFactory.decodeFile(imgFile.getPath()) : shortcut.icon;
            if (bmp == null) bmp = BitmapFactory.decodeResource(getResources(), R.drawable.icon_wine);
            
            String title = com.winlator.cmod.store.GameMetadata.displayName(requireContext(), shortcut);
            shortcutManager.requestPinShortcut(buildScreenShortCut(title, title, shortcut.container.id,
                    shortcut.file.getPath(), Icon.createWithBitmap(bmp), shortcut.getExtra("uuid")), null);
        }
    }

    public static void disableShortcutOnScreen(Context context, Shortcut shortcut) {
        ShortcutManager shortcutManager = getSystemService(context, ShortcutManager.class);
        try {
            shortcutManager.disableShortcuts(Collections.singletonList(shortcut.getExtra("uuid")), context.getString(R.string.shortcut_not_available));
        } catch (Exception e) {}
    }

    public void updateShortcutOnScreen(String shortLabel, String longLabel, int containerId, String shortcutPath, Icon icon, String uuid) {
        ShortcutManager shortcutManager = getSystemService(requireContext(), ShortcutManager.class);
        try {
            for (ShortcutInfo shortcutInfo : shortcutManager.getPinnedShortcuts()) {
                if (shortcutInfo.getId().equals(uuid)) {
                    shortcutManager.updateShortcuts(Collections.singletonList(
                            buildScreenShortCut(shortLabel, longLabel, containerId, shortcutPath, icon, uuid)));
                    break;
                }
            }
        } catch (Exception e) {}
    }
}
