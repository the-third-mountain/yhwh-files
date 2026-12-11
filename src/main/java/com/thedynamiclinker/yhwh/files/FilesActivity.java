package com.thedynamiclinker.yhwh.files;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.text.DateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class FilesActivity extends Activity {
    private static final int IMPORT_FILES = 2, PHONE_STORAGE = 3;
    private static final String ASKED_PHONE_STORAGE = "asked_phone_storage";
    private static final int INK = 0xffe0d3b5, MUTED = 0xffb7b19d, GREEN = 0xffa7c080;
    private static final int BACKGROUND = 0xff2f383e, BAR = 0xff252d32, TILE = 0xff343f44;
    private static final int LINE = 0xff43534d;

    @FunctionalInterface private interface Operation { void run() throws IOException; }
    @FunctionalInterface private interface ShellAction { void run(Shell shell) throws IOException; }
    @FunctionalInterface private interface Stroke { void draw(float[] shape); }
    @FunctionalInterface private interface NameAction { void save(String name); }
    @FunctionalInterface private interface FileOperation { void run(Storage.Entry entry) throws IOException; }

    private enum Section { BROWSE, PLACES, RECENT }

    private record DirectoryState(ArrayDeque<Locations.Location> back,
                                  ArrayDeque<Locations.Location> forward, Locations.Location bookmark) {}

    private enum Sort {
        NAME("Name"),
        NEWEST("Newest"),
        SIZE("Largest");

        final String label;

        Sort(String label) { this.label = label; }

        Comparator<Storage.Entry> order() {
            Comparator<Storage.Entry> byName =
                Comparator.comparing(Storage.Entry::name, String.CASE_INSENSITIVE_ORDER);
            Comparator<Storage.Entry> byDetail = switch (this) {
                case NAME -> byName;
                case NEWEST -> Comparator.comparingLong(Storage.Entry::modified).reversed();
                case SIZE -> Comparator.comparingLong(Storage.Entry::size).reversed();
            };
            return Comparator.comparing((Storage.Entry entry) -> !entry.folder())
                .thenComparing(byDetail).thenComparing(byName);
        }
    }

    private enum ThumbnailSize {
        SMALL("Small thumbnails", 36, 60, 54, 130, 86),
        MEDIUM("Medium thumbnails", 48, 66, 78, 154, 112),
        LARGE("Large thumbnails", 70, 86, 119, 195, 151);

        final String label;
        final int listImage, listHeight, gridImage, gridHeight, columnWidth;

        ThumbnailSize(String label, int listImage, int listHeight, int gridImage, int gridHeight, int columnWidth) {
            this.label = label;
            this.listImage = listImage;
            this.listHeight = listHeight;
            this.gridImage = gridImage;
            this.gridHeight = gridHeight;
            this.columnWidth = columnWidth;
        }

        int image(boolean grid) { return grid ? gridImage : listImage; }
        int rowHeight(boolean grid) { return grid ? gridHeight : listHeight; }
    }

    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final ArrayList<Storage.Entry> folderEntries = new ArrayList<>();
    private final ArrayList<Storage.Entry> results = new ArrayList<>();
    private final ArrayList<Storage.Entry> files = new ArrayList<>();
    private final LinkedHashMap<String, Storage.Entry> selected = new LinkedHashMap<>();
    private final ArrayList<PointF> points = new ArrayList<>();
    private final ArrayDeque<Locations.Location> backFolders = new ArrayDeque<>();
    private final ArrayDeque<Locations.Location> forwardFolders = new ArrayDeque<>();
    private SharedPreferences prefs;
    private Storage storage;
    private Thumbnails thumbnails;
    private ThumbnailSize thumbnailSize;
    private Locations locations;
    private Actions actions;
    private Storage.Entry directory;
    private Locations.Location bookmark;
    private List<Storage.Entry> clipboard = Collections.emptyList();
    private Section section = Section.BROWSE;
    private Sort sort;
    private boolean cut;
    private boolean icons;
    private boolean busy;
    private boolean ime;
    private boolean shellResults;
    private boolean searching;
    private boolean deepResults;
    private String searchStatus;
    private volatile int searchVersion;
    private FrameLayout frame;
    private LinearLayout bottom;
    private FrameLayout overlay;
    private EditText command;
    private EditText search;
    private GridView grid;
    private FilesAdapter adapter;
    private TextView folderLabel;
    private TextView countLabel;
    private TextView empty;
    private Button emptyAction;
    private Button up;
    private IconButton viewMode;
    private Button sortMode;
    private Button searchMode;
    private Button more;
    private Button create;
    private Runnable pendingPickerResult;
    private LinearLayout toolbar;
    private LinearLayout directoryControls;
    private Button backFolder;
    private Button forwardFolder;
    private Button parentFolder;
    private Button homeFolder;
    private Button bookmarkFolder;
    private Button rootFolder;
    private LinearLayout crumbs;
    private HorizontalScrollView pathScroll;
    private LinearLayout searchBar;
    private LinearLayout summary;
    private LinearLayout actionBar;
    private ProgressBar progress;
    private FrameLayout workspace;
    private LinearLayout emptyGroup;
    private ScrollView collection;
    private LinearLayout collectionItems;
    private final Button[] sectionButtons = new Button[Section.values().length];
    private Stroke completeStroke;
    private Runnable cancelStroke;
    private DrawSurface drawSurface;
    private Gallery gallery;

    @Override @SuppressWarnings("deprecation") public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BAR);
        getWindow().setNavigationBarColor(BAR);
        if (Build.VERSION.SDK_INT >= 30 && getApplicationInfo().targetSdkVersion >= 35) {
            getWindow().setDecorFitsSystemWindows(false);
        }
        prefs = getSharedPreferences("files", MODE_PRIVATE);
        icons = prefs.getBoolean("icons", false);
        thumbnailSize = switch (prefs.getString("thumbnailSize", "MEDIUM")) {
            case "SMALL" -> ThumbnailSize.SMALL;
            case "LARGE" -> ThumbnailSize.LARGE;
            default -> ThumbnailSize.MEDIUM;
        };
        thumbnails = new Thumbnails(this);
        sort = Sort.values()[Math.min(Sort.values().length - 1, Math.max(0, prefs.getInt("sort", 0)))];
        storage = new Storage(this);
        locations = new Locations(prefs);
        actions = new Actions(getFilesDir());
        if (getLastNonConfigurationInstance() instanceof DirectoryState history) {
            backFolders.addAll(history.back());
            forwardFolders.addAll(history.forward());
            bookmark = history.bookmark();
        }
        buildScreen();
        submit(this::restoreStartingFolder);
    }

    @Override @SuppressWarnings("deprecation") public Object onRetainNonConfigurationInstance() {
        return new DirectoryState(backFolders, forwardFolders, bookmark);
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        if (PhoneStorage.available() && !PhoneStorage.hasAccess(this)
                && !prefs.getBoolean(ASKED_PHONE_STORAGE, false)) {
            requestPhoneStorage();
        }
    }

    private void restoreStartingFolder() throws IOException {
        Locations.Location remembered = locations.lastFolder();
        String grant = prefs.getString("tree", null);
        if (remembered != null || grant != null) {
            try {
                loadDirectory(remembered == null ? storage.sharedRoot(Uri.parse(grant)) : storage.restore(remembered));
                return;
            } catch (IOException | SecurityException error) {
                if (remembered == null) prefs.edit().remove("tree").apply();
                ui(() -> notice("The last folder is unavailable."));
            }
        }
        if (PhoneStorage.hasAccess(this) && PhoneStorage.available()) {
            try {
                loadDirectory(storage.phoneRoot());
                return;
            } catch (IOException | SecurityException ignored) {
                // Fall back to app files if storage was disconnected while starting.
            }
        }
        loadDirectory(storage.privateRoot());
    }

    private Storage.Entry homeDirectory() throws IOException {
        if (PhoneStorage.hasAccess(this) && PhoneStorage.available()) {
            try {
                return storage.phoneRoot();
            } catch (IOException | SecurityException ignored) {
                // Fall back to app files if storage was disconnected.
            }
        }
        return storage.privateRoot();
    }

    private void buildScreen() {
        frame = new FrameLayout(this);
        frame.setBackgroundColor(BAR);
        LinearLayout screen = column();
        screen.setBackgroundColor(BACKGROUND);
        frame.addView(screen, new FrameLayout.LayoutParams(-1, -1));

        toolbar = horizontal(12);
        toolbar.setBackgroundColor(BAR);
        screen.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(68)));
        up = iconButton("back", "Parent folder", this::goBack);
        toolbar.addView(up, new LinearLayout.LayoutParams(dp(48), dp(48)));
        folderLabel = label("YHWH Files", 25, INK);
        folderLabel.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        folderLabel.setSingleLine();
        folderLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        folderLabel.setPadding(dp(5), 0, dp(5), 0);
        toolbar.addView(folderLabel, new LinearLayout.LayoutParams(0, -2, 1));
        searchMode = iconButton("search", "Search files", this::startSearch);
        toolbar.addView(searchMode, new LinearLayout.LayoutParams(dp(48), dp(48)));
        more = iconButton("more", "Folder options", this::options);
        toolbar.addView(more, new LinearLayout.LayoutParams(dp(48), dp(48)));

        searchBar = horizontal(12);
        searchBar.setBackgroundColor(BAR);
        screen.addView(searchBar, new LinearLayout.LayoutParams(-1, dp(64)));
        search = input("Search this folder", "");
        search.setSingleLine(true);
        search.setTextSize(17);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setPadding(dp(12), 0, dp(12), 0);
        search.setBackground(ripple(TILE, 12));
        searchBar.addView(search, new LinearLayout.LayoutParams(0, dp(48), 1));
        searchBar.addView(iconButton("close", "Close search", this::stopSearch),
            new LinearLayout.LayoutParams(dp(48), dp(48)));
        search.setOnEditorActionListener((view, action, event) -> {
            if (event == null || event.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
                if (event == null || event.getAction() == KeyEvent.ACTION_DOWN) searchNested();
                return true;
            }
            return false;
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void afterTextChanged(Editable value) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                ++searchVersion;
                deepResults = false;
                searchStatus = null;
                results.clear();
                if (searching) refreshItems(true);
            }
        });

        directoryControls = horizontal(12);
        directoryControls.setBackgroundColor(BAR);
        screen.addView(directoryControls, new LinearLayout.LayoutParams(-1, dp(48)));
        backFolder = directoryControl("一", "Back", () -> stepDirectory(false));
        forwardFolder = directoryControl("十", "Forward", () -> stepDirectory(true));
        parentFolder = directoryControl("..", "Parent folder", this::openParentFolder);
        homeFolder = directoryControl("～", "Home folder", () -> submit(() -> loadDirectory(homeDirectory())));
        bookmarkFolder = directoryControl("＠", "Go to working bookmark", this::openBookmark);
        rootFolder = directoryControl("/", "Root folder", () -> {
            Storage.Entry here = directory;
            if (here != null) submit(() -> loadDirectory(here.root()));
        });

        pathScroll = new HorizontalScrollView(this);
        pathScroll.setHorizontalScrollBarEnabled(false);
        pathScroll.setFillViewport(true);
        pathScroll.setBackgroundColor(BAR);
        crumbs = horizontal(14);
        pathScroll.addView(crumbs, new HorizontalScrollView.LayoutParams(-2, -1));
        screen.addView(pathScroll, new LinearLayout.LayoutParams(-1, dp(49)));

        summary = horizontal(18);
        screen.addView(summary, new LinearLayout.LayoutParams(-1, dp(53)));
        countLabel = label("", 13, MUTED);
        summary.addView(countLabel, new LinearLayout.LayoutParams(0, -2, 1));
        sortMode = control("Name", "Sort files", this::sortMenu);
        sortMode.setTextColor(GREEN);
        sortMode.setPadding(dp(10), 0, dp(10), 0);
        summary.addView(sortMode, new LinearLayout.LayoutParams(-2, dp(48)));
        viewMode = iconButton("grid", "View options", this::viewOptions);
        summary.addView(viewMode, new LinearLayout.LayoutParams(dp(48), dp(48)));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setIndeterminateTintList(ColorStateList.valueOf(GREEN));
        progress.setVisibility(View.INVISIBLE);
        screen.addView(progress, new LinearLayout.LayoutParams(-1, dp(2)));

        workspace = new FrameLayout(this);
        screen.addView(workspace, new LinearLayout.LayoutParams(-1, 0, 1));
        grid = new GridView(this);
        grid.setClipToPadding(false);
        grid.setPadding(dp(12), dp(4), dp(12), dp(10));
        grid.setVerticalSpacing(dp(5));
        grid.setHorizontalSpacing(dp(8));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setDrawSelectorOnTop(false);
        grid.setSelector(ripple(0xff3e5140, 12));
        adapter = new FilesAdapter();
        grid.setAdapter(adapter);
        grid.setRecyclerListener(view -> {
            if (view instanceof FileRow row) row.clearThumbnail();
        });
        grid.setOnItemClickListener((parent, view, position, id) -> {
            if (busy) return;
            Storage.Entry entry = files.get(position);
            if (selected.isEmpty()) openItem(entry);
            else toggleSelection(entry);
        });
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            if (!busy) toggleSelection(files.get(position));
            return true;
        });
        workspace.addView(grid, new FrameLayout.LayoutParams(-1, -1));

        emptyGroup = column();
        emptyGroup.setGravity(Gravity.CENTER);
        emptyGroup.setPadding(dp(22), dp(18), dp(22), dp(18));
        empty = label("Loading files…", 18, INK);
        empty.setGravity(Gravity.CENTER);
        emptyGroup.addView(empty);
        emptyAction = control("", "", this::useEmptyAction);
        emptyAction.setTextColor(GREEN);
        LinearLayout.LayoutParams callToAction = new LinearLayout.LayoutParams(-2, dp(48));
        callToAction.topMargin = dp(8);
        emptyGroup.addView(emptyAction, callToAction);
        workspace.addView(emptyGroup, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        collection = new ScrollView(this);
        collection.setFillViewport(true);
        collectionItems = column();
        collectionItems.setPadding(dp(16), dp(9), dp(16), dp(12));
        collection.addView(collectionItems);
        workspace.addView(collection, new FrameLayout.LayoutParams(-1, -1));

        actionBar = horizontal(12);
        actionBar.setBackgroundColor(TILE);
        screen.addView(actionBar, new LinearLayout.LayoutParams(-1, dp(55)));

        bottom = horizontal(8);
        bottom.setBackgroundColor(BAR);
        screen.addView(bottom, new LinearLayout.LayoutParams(-1, dp(62)));
        addSectionButton(Section.BROWSE, "Browse");
        addSectionButton(Section.PLACES, "Places");
        addSectionButton(Section.RECENT, "Recent");
        create = control("+ New", "New or import", this::createMenu);
        create.setTextColor(GREEN);
        bottom.addView(create, new LinearLayout.LayoutParams(0, dp(48), 1));

        frame.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout());
                android.graphics.Insets keyboard = insets.getInsets(WindowInsets.Type.ime());
                frame.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, keyboard.bottom));
                ime = insets.isVisible(WindowInsets.Type.ime());
            } else {
                ime = insets.getSystemWindowInsetBottom() > dp(85);
            }
            bottom.setVisibility(ime ? View.GONE : View.VISIBLE);
            return insets;
        });
        setContentView(frame);
        setView(icons);
        refreshLocation();
    }

    private LinearLayout horizontal(int padding) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(padding), 0, dp(padding), 0);
        return row;
    }

    private Button directoryControl(String glyph, String description, Runnable action) {
        Button button = control(glyph, description, action);
        button.setTextSize(21);
        button.setPadding(0, 0, 0, 0);
        directoryControls.addView(button, new LinearLayout.LayoutParams(0, -1, 1));
        return button;
    }

    private void addSectionButton(Section target, String name) {
        Button button = control(name, name, () -> showSection(target));
        sectionButtons[target.ordinal()] = button;
        bottom.addView(button, new LinearLayout.LayoutParams(0, dp(48), 1));
    }

    private void showSection(Section target) {
        if (busy) return;
        resetSearch();
        selected.clear();
        section = target;
        refreshLocation();
    }

    private void startSearch() {
        if (directory == null || busy || !selected.isEmpty()) return;
        searching = true;
        refreshLocation();
        search.requestFocus();
        search.post(() -> {
            if (searching) keyboard().showSoftInput(search, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    private void resetSearch() {
        keyboard().hideSoftInputFromWindow(search.getWindowToken(), 0);
        clearSearchState();
    }

    private void clearSearchState() {
        searching = false;
        deepResults = false;
        searchStatus = null;
        ++searchVersion;
        search.setText("");
    }

    private void stopSearch() {
        resetSearch();
        selected.clear();
        refreshLocation();
    }

    private String query() { return search.getText().toString().trim().toLowerCase(Locale.ROOT); }

    private void searchNested() {
        String query = query();
        if (query.isEmpty() || directory == null || busy) return;
        int version = searchVersion;
        Storage.Entry here = directory;
        keyboard().hideSoftInputFromWindow(search.getWindowToken(), 0);
        submit(() -> {
            Storage.Search found = storage.search(here, query, () -> version != searchVersion);
            ui(() -> {
                if (version != searchVersion) return;
                results.clear();
                results.addAll(found.entries());
                deepResults = true;
                searchStatus = found.limited() ? "Search limit reached"
                    : found.incomplete() ? "Some folders were unavailable" : null;
                refreshItems(true);
            });
        });
    }

    private void sortMenu() {
        PopupMenu menu = new PopupMenu(this, sortMode);
        for (Sort choice : Sort.values()) {
            menu.getMenu().add(0, choice.ordinal(), 0, choice.label);
        }
        menu.setOnMenuItemClickListener(item -> {
            sort = Sort.values()[item.getItemId()];
            prefs.edit().putInt("sort", sort.ordinal()).apply();
            refreshItems(true);
            return true;
        });
        menu.show();
    }

    private void openPhoneStorage() {
        if (busy) return;
        if (!PhoneStorage.available()) {
            notice("Phone storage is unavailable.");
        } else if (PhoneStorage.hasAccess(this)) {
            submit(() -> loadDirectory(storage.phoneRoot()));
        } else {
            requestPhoneStorage();
        }
    }

    private void requestPhoneStorage() {
        prefs.edit().putBoolean(ASKED_PHONE_STORAGE, true).apply();
        if (Build.VERSION.SDK_INT < 30) {
            requestPermissions(new String[] { Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE }, PHONE_STORAGE);
        } else {
            try {
                startActivityForResult(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.fromParts("package", getPackageName(), null)), PHONE_STORAGE);
            } catch (ActivityNotFoundException error) {
                try {
                    startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
                        PHONE_STORAGE);
                } catch (ActivityNotFoundException unavailable) {
                    notice("Android's All files access screen is unavailable.");
                }
            }
        }
    }

    private void finishPhoneStorageRequest() {
        if (!PhoneStorage.hasAccess(this)) {
            notice("Allow storage access to browse phone files.");
            if (section == Section.PLACES) showCollection();
            return;
        }
        if (busy) pendingPickerResult = this::openPhoneStorage;
        else openPhoneStorage();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == PHONE_STORAGE) finishPhoneStorageRequest();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PHONE_STORAGE) {
            finishPhoneStorageRequest();
            return;
        }
        if (request != IMPORT_FILES || result != RESULT_OK || data == null) return;
        if (busy) pendingPickerResult = () -> acceptImport(data);
        else acceptImport(data);
    }

    private void acceptImport(Intent data) {
        ArrayList<Uri> incoming = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip == null) {
            if (data.getData() != null) incoming.add(data.getData());
        } else {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null && !incoming.contains(uri)) incoming.add(uri);
            }
        }
        if (!incoming.isEmpty()) importFiles(incoming);
    }

    private boolean canRemember(Storage.Entry entry) {
        return entry.tree() == null || getContentResolver().getPersistedUriPermissions().stream()
            .anyMatch(permission -> permission.getUri().equals(entry.tree()) && permission.isReadPermission());
    }

    private void loadDirectory(Storage.Entry target) throws IOException {
        loadDirectory(target, () -> {
            if (directory == null) return;
            Locations.Location current = Locations.Location.from(directory);
            if (current.samePath(Locations.Location.from(target))) return;
            backFolders.addFirst(current);
            forwardFolders.clear();
        });
    }

    private void loadDirectory(Storage.Entry target, Runnable recordVisit) throws IOException {
        List<Storage.Entry> entries = storage.list(target);
        boolean remember = canRemember(target);
        ui(() -> {
            boolean sameFolder = directory != null && directory.key().equals(target.key());
            recordVisit.run();
            directory = target;
            if (bookmark == null) bookmark = Locations.Location.from(target);
            if (!sameFolder || section != Section.BROWSE) clearSearchState();
            section = Section.BROWSE;
            shellResults = false;
            deepResults = false;
            searchStatus = null;
            results.clear();
            selected.clear();
            folderEntries.clear();
            folderEntries.addAll(entries);
            if (remember) locations.rememberFolder(Locations.Location.from(target));
            refreshLocation();
        });
    }

    private void stepDirectory(boolean forward) {
        ArrayDeque<Locations.Location> source = forward ? forwardFolders : backFolders;
        ArrayDeque<Locations.Location> destination = forward ? backFolders : forwardFolders;
        if (directory == null || source.isEmpty() || busy) return;
        Locations.Location current = Locations.Location.from(directory);
        List<Locations.Location> candidates = new ArrayList<>(source);
        submit(() -> {
            for (int index = 0; index < candidates.size(); index++) {
                Locations.Location location = candidates.get(index);
                if (location.samePath(current)) continue;
                try {
                    int crossed = index + 1;
                    loadDirectory(storage.restore(location), () -> {
                        for (int visited = 0; visited < crossed; visited++) source.removeFirst();
                        destination.addFirst(current);
                    });
                    return;
                } catch (IOException | SecurityException ignored) {
                    // The folder may have moved or lost its storage grant.
                }
            }
            ui(() -> {
                source.clear();
                notice("No available folders in that direction.");
            });
        });
    }

    private void openParentFolder() {
        Storage.Entry parent = directory == null ? null : directory.parent();
        if (parent != null) submit(() -> loadDirectory(parent));
    }

    private void openBookmark() {
        Locations.Location target = bookmark;
        if (target != null) submit(() -> loadDirectory(storage.restore(target)));
    }

    private void remapLocations(Storage.Entry from, Storage.Entry to) {
        Locations.Location original = Locations.Location.from(from);
        Locations.Location target = Locations.Location.from(to);
        locations.move(original, target);
        if (bookmark != null) bookmark = bookmark.remap(original, target);
        for (ArrayDeque<Locations.Location> history : List.of(backFolders, forwardFolders)) {
            int count = history.size();
            for (int index = 0; index < count; index++) {
                history.addLast(history.removeFirst().remap(original, target));
            }
        }
    }

    private void refreshDirectoryControls() {
        directoryControls.setVisibility(section == Section.BROWSE ? View.VISIBLE : View.GONE);
        enableDirectoryControl(backFolder, !backFolders.isEmpty());
        enableDirectoryControl(forwardFolder, !forwardFolders.isEmpty());
        enableDirectoryControl(parentFolder, directory != null && directory.parent() != null);
        enableDirectoryControl(homeFolder, directory != null);
        enableDirectoryControl(bookmarkFolder, bookmark != null);
        enableDirectoryControl(rootFolder, directory != null);
    }

    private void enableDirectoryControl(Button button, boolean available) {
        button.setEnabled(available && !busy);
        button.setAlpha(button.isEnabled() ? 1f : 0.45f);
    }

    private void refreshLocation() {
        boolean browsing = section == Section.BROWSE;
        toolbar.setVisibility(searching ? View.GONE : View.VISIBLE);
        searchBar.setVisibility(searching ? View.VISIBLE : View.GONE);
        pathScroll.setVisibility(browsing ? View.VISIBLE : View.GONE);
        summary.setVisibility(browsing ? View.VISIBLE : View.GONE);
        collection.setVisibility(browsing ? View.GONE : View.VISIBLE);
        searchMode.setVisibility(browsing ? View.VISIBLE : View.GONE);
        more.setVisibility(browsing ? View.VISIBLE : View.GONE);
        create.setVisibility(browsing ? View.VISIBLE : View.GONE);
        refreshDirectoryControls();
        up.setVisibility(browsing && directory != null
            && (directory.parent() != null || shellResults) ? View.VISIBLE : View.GONE);
        folderLabel.setText(switch (section) {
            case BROWSE -> directory == null || directory.appRoot()
                ? "YHWH Files" : directory.name();
            case PLACES -> "Places";
            case RECENT -> "Recent";
        });
        for (Section value : Section.values()) {
            Button button = sectionButtons[value.ordinal()];
            boolean current = section == value;
            button.setBackground(ripple(current ? LINE : Color.TRANSPARENT, 15));
            button.setTextColor(current ? GREEN : MUTED);
            button.setSelected(current);
        }

        crumbs.removeAllViews();
        if (browsing && directory != null) {
            ArrayList<Storage.Entry> path = new ArrayList<>();
            for (Storage.Entry folder = directory; folder != null; folder = folder.parent()) {
                path.add(0, folder);
            }
            for (Storage.Entry folder : path) {
                if (folder.parent() != null) crumbs.addView(label(" › ", 15, MUTED));
                String name = folder.name();
                Button crumb = control(name, "Open " + name, () -> submit(() -> loadDirectory(folder)));
                crumb.setSingleLine();
                crumb.setPadding(dp(9), 0, dp(9), 0);
                crumb.setMaxWidth(dp(200));
                crumb.setEllipsize(android.text.TextUtils.TruncateAt.END);
                crumb.setTextColor(folder == directory ? GREEN : MUTED);
                crumb.setBackground(ripple(folder == directory ? TILE : Color.TRANSPARENT, 10));
                crumbs.addView(crumb, new LinearLayout.LayoutParams(-2, dp(48)));
            }
            pathScroll.post(() -> pathScroll.scrollTo(crumbs.getWidth(), 0));
        }

        if (!browsing) showCollection();
        refreshItems(true);
        refreshActionBar();
    }

    private void refreshItems(boolean resetPosition) {
        files.clear();
        List<Storage.Entry> source = shellResults || deepResults ? results : folderEntries;
        String query = searching && !deepResults ? query() : "";
        for (Storage.Entry entry : source) {
            if (query.isEmpty() || entry.name().toLowerCase(Locale.ROOT).contains(query)) files.add(entry);
        }
        if (!shellResults) files.sort(sort.order());
        boolean browsing = section == Section.BROWSE;
        boolean matching = searching && !query().isEmpty();
        countLabel.setText(searchStatus == null
            ? quantity(files.size(), matching || shellResults ? "match" : "item",
                matching || shellResults ? "matches" : "items")
            : files.size() + " · " + searchStatus);
        sortMode.setText(sort.label);
        sortMode.setVisibility(searching && !deepResults && matching ? View.GONE : View.VISIBLE);
        viewMode.setVisibility(searching && !deepResults && matching ? View.GONE : View.VISIBLE);
        if (searching && !deepResults && matching) {
            if (summary.getChildCount() == 3) {
                Button nested = control("Include subfolders", "Search in all subfolders", this::searchNested);
                nested.setTextColor(GREEN);
                summary.addView(nested, new LinearLayout.LayoutParams(-2, dp(48)));
            }
            summary.getChildAt(3).setVisibility(View.VISIBLE);
        } else if (summary.getChildCount() > 3) {
            summary.getChildAt(3).setVisibility(View.GONE);
        }
        grid.setVisibility(browsing && !files.isEmpty() ? View.VISIBLE : View.GONE);
        emptyGroup.setVisibility(browsing && files.isEmpty() ? View.VISIBLE : View.GONE);
        empty.setText(directory == null ? busy ? "Loading files…" : "Files are unavailable"
            : matching || shellResults ? "No matching files" : "This folder is empty");
        emptyAction.setVisibility(busy || shellResults || searching ? View.GONE : View.VISIBLE);
        String action = directory == null || directory.appRoot()
            ? "Open phone storage" : "Create or import";
        emptyAction.setText(action);
        emptyAction.setContentDescription(action);
        adapter.notifyDataSetChanged();
        if (resetPosition) grid.setSelection(0);
    }

    private void useEmptyAction() {
        if (directory == null || directory.appRoot()) openPhoneStorage();
        else createMenu();
    }

    private void showCollection() {
        collectionItems.removeAllViews();
        if (section == Section.PLACES) {
            addPlaceRow("Phone storage", PhoneStorage.hasAccess(this)
                    ? "Browse internal shared storage" : "Allow access to browse your folders",
                "folder", this::openPhoneStorage, null);
            addPlaceRow("App files", "Local storage managed by YHWH Files", "folder",
                () -> submit(() -> loadDirectory(storage.privateRoot())), null);
        }
        String key = section == Section.PLACES ? Locations.SAVED : Locations.RECENT;
        List<Locations.Location> saved = locations.read(key);
        if (saved.isEmpty() && section == Section.RECENT) {
            TextView message = label("Files you open appear here.", 17, MUTED);
            message.setPadding(dp(6), dp(24), dp(6), 0);
            collectionItems.addView(message);
        }
        for (Locations.Location value : saved) {
            addPlaceRow(value.name(), value.detail(), section == Section.PLACES ? "folder" : "recent",
                () -> openLocation(value, key),
                () -> new AlertDialog.Builder(this).setTitle(value.name())
                    .setItems(new String[] {section == Section.PLACES ? "Remove from Places" : "Remove from Recent"},
                        (dialog, which) -> {
                            locations.remove(key, value);
                            showCollection();
                        }).show());
        }
    }

    private void addPlaceRow(String name, String detail, String glyph, Runnable open, Runnable menu) {
        LinearLayout row = horizontal(12);
        row.setBackground(ripple(TILE, 14));
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, dp(69));
        layout.bottomMargin = dp(8);
        collectionItems.addView(row, layout);
        row.addView(new Icon(FilesActivity.this, glyph), new LinearLayout.LayoutParams(dp(32), dp(36)));
        LinearLayout title = column();
        title.setPadding(dp(13), 0, dp(8), 0);
        title.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(title, new LinearLayout.LayoutParams(0, -1, 1));
        TextView main = label(name, 16, INK);
        main.setSingleLine();
        main.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.addView(main);
        TextView sub = label(detail, 12, MUTED);
        sub.setSingleLine();
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.addView(sub);
        row.setOnClickListener(view -> open.run());
        row.setFocusable(true);
        if (menu != null) row.addView(iconButton("more", "Options for " + name, menu),
            new LinearLayout.LayoutParams(dp(48), dp(48)));
    }

    private void openLocation(Locations.Location location, String key) {
        submit(() -> {
            try {
                Storage.Entry item = storage.restore(location);
                if (item.folder()) loadDirectory(item);
                else if (Storage.isText(item)) {
                    String contents = storage.preview(item);
                    ui(() -> showPreview(item, contents));
                } else ui(() -> openMediaOrExternal(item));
            } catch (IOException | SecurityException error) {
                ui(() -> new AlertDialog.Builder(this).setTitle("Item unavailable")
                    .setMessage(location.name() + " may have moved, been renamed, or lost access.")
                    .setNegativeButton("Close", null)
                    .setPositiveButton("Remove shortcut", (dialog, which) -> {
                        locations.remove(key, location);
                        showCollection();
                    }).show());
            }
        });
    }

    private void setView(boolean enabled) {
        icons = enabled;
        prefs.edit().putBoolean("icons", enabled).apply();
        grid.setNumColumns(icons ? GridView.AUTO_FIT : 1);
        grid.setColumnWidth(dp(thumbnailSize.columnWidth));
        viewMode.glyph = icons ? "grid" : "list";
        viewMode.invalidate();
        adapter.notifyDataSetChanged();
    }

    private void viewOptions() {
        PopupMenu choices = new PopupMenu(this, viewMode);
        choices.getMenu().add(1, 1, 0, "List view").setChecked(!icons)
            .setOnMenuItemClickListener(item -> { setView(false); return true; });
        choices.getMenu().add(1, 2, 1, "Icon view").setChecked(icons)
            .setOnMenuItemClickListener(item -> { setView(true); return true; });
        choices.getMenu().setGroupCheckable(1, true, true);

        for (ThumbnailSize size : ThumbnailSize.values()) {
            choices.getMenu().add(2, 3 + size.ordinal(), 2 + size.ordinal(), size.label)
                .setChecked(size == thumbnailSize)
                .setOnMenuItemClickListener(item -> {
                    thumbnailSize = size;
                    prefs.edit().putString("thumbnailSize", size.name()).apply();
                    setView(icons);
                    return true;
                });
        }
        choices.getMenu().setGroupCheckable(2, true, true);
        if (Build.VERSION.SDK_INT >= 28) choices.getMenu().setGroupDividerEnabled(true);
        choices.show();
    }

    private void openItem(Storage.Entry file) {
        if (file.folder()) {
            submit(() -> loadDirectory(file));
            return;
        }
        if (Storage.isText(file)) {
            submit(() -> {
                String contents = storage.preview(file);
                ui(() -> showPreview(file, contents));
            });
        } else openMediaOrExternal(file);
    }

    private void openMediaOrExternal(Storage.Entry file) {
        if (!MediaPreview.isImage(file)) {
            openExternally(file, false);
            return;
        }
        if (gallery != null) gallery.dismiss();
        gallery = new Gallery(this, storage, file, sort.order(), this::rememberFile,
            entry -> openExternally(entry, true));
        gallery.setOnDismissListener(dialog -> {
            if (gallery == dialog) gallery = null;
        });
        gallery.open();
    }

    private void showPreview(Storage.Entry file, String contents) {
        rememberFile(file);
        TextView text = label(contents.isEmpty() ? "Empty file" : contents, 14, INK);
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextIsSelectable(true);
        text.setPadding(dp(20), dp(12), dp(20), dp(16));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(text);
        new AlertDialog.Builder(this).setTitle(file.name()).setView(scroll)
            .setNegativeButton("Close", null)
            .setPositiveButton("Open with…", (dialog, which) -> openExternally(file, true))
            .show();
    }

    private void rememberFile(Storage.Entry file) {
        if (canRemember(file)) locations.add(Locations.RECENT, Locations.Location.from(file));
        if (section == Section.RECENT) showCollection();
    }

    private void openExternally(Storage.Entry file, boolean chooser) {
        Intent view = new Intent(Intent.ACTION_VIEW);
        view.setDataAndType(storage.viewUri(file), file.type());
        view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(chooser ? Intent.createChooser(view, "Open with") : view);
            rememberFile(file);
        } catch (android.content.ActivityNotFoundException error) {
            notice("No app can open " + file.name() + ".");
        } catch (SecurityException error) {
            notice("Access to " + file.name() + " is unavailable.");
        }
    }

    private void options() {
        if (directory == null || busy) return;
        Storage.Entry here = directory;
        Locations.Location place = Locations.Location.from(here);
        boolean saved = locations.read(Locations.SAVED).stream().anyMatch(place::samePath);
        String saveLabel = saved ? "Remove from Places" : "Save folder to Places";
        boolean showPlaces = here.appRoot() || (here.parent() == null && here.onPhone())
            || (!saved && !canRemember(here));
        String[] options = { showPlaces ? "Places" : saveLabel, "Phone storage", "Refresh", "Tools",
            "Set @ to this folder" };
        new AlertDialog.Builder(this).setTitle(here.name()).setItems(options, (dialog, item) -> {
                switch (item) {
                    case 0:
                        if (showPlaces) {
                            showSection(Section.PLACES);
                            break;
                        }
                        if (saved) locations.remove(Locations.SAVED, place);
                        else locations.add(Locations.SAVED, place);
                        notice(saved ? "Removed from Places." : "Saved to Places.");
                        break;
                    case 1: openPhoneStorage(); break;
                    case 2: submit(() -> loadDirectory(here)); break;
                    case 3: toolsMenu(); break;
                    case 4:
                        bookmark = place;
                        refreshDirectoryControls();
                        notice("Working bookmark set to " + here.name() + ".");
                        break;
                }
            }).show();
    }

    private void toolsMenu() {
        String[] options = { "Saved actions (bin)", "Run a command", "Draw a gesture", "New action" };
        new AlertDialog.Builder(this).setTitle("Tools").setItems(options, (dialog, choice) -> {
            switch (choice) {
                case 0: showBin(); break;
                case 1: showCommand(); break;
                case 2: startDrawing(null, null); break;
                case 3: editAction(null, "", "", null); break;
            }
        }).show();
    }

    private void createMenu() {
        if (directory == null || busy) return;
        Storage.Entry here = directory;
        String[] options = { "New folder", "New file", "Import files" };
        new AlertDialog.Builder(this).setTitle("Add to " + Locations.Location.from(here).name())
            .setItems(options, (dialog, item) -> {
                if (item == 2) {
                    Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    picker.addCategory(Intent.CATEGORY_OPENABLE);
                    picker.setType("*/*");
                    picker.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    startActivityForResult(picker, IMPORT_FILES);
                    return;
                }
                askName(options[item], "", name -> submit(() -> {
                    storage.create(here, name, item == 0 ? Storage.FOLDER : Storage.mime(name));
                    loadDirectory(here);
                }));
            }).show();
    }

    private void importFiles(List<Uri> incoming) {
        Storage.Entry here = directory;
        if (here == null) return;
        submit(() -> {
            int complete = 0;
            String failure = null;
            for (Uri source : incoming) {
                try {
                    storage.importFile(source, here);
                    complete++;
                } catch (IOException | RuntimeException error) {
                    if (failure == null) failure = error.getMessage() == null ? "Could not read the file." : error.getMessage();
                }
            }
            loadDirectory(here);
            int count = complete;
            String error = failure;
            ui(() -> batchNotice("Imported", count, incoming.size(), error));
        });
    }

    private void itemMenu(Storage.Entry file) {
        if (busy) return;
        ArrayList<String> labels = new ArrayList<>();
        ArrayList<Runnable> tasks = new ArrayList<>();
        labels.add("Open"); tasks.add(() -> openItem(file));
        labels.add("Select"); tasks.add(() -> toggleSelection(file));
        labels.add("Copy"); tasks.add(() -> copy(Collections.singletonList(file), false));
        labels.add("Move"); tasks.add(() -> copy(Collections.singletonList(file), true));
        if (!file.folder()) {
            labels.add("Share"); tasks.add(() -> share(Collections.singletonList(file)));
        }
        labels.add("Rename"); tasks.add(() -> rename(file));
        labels.add("Details"); tasks.add(() -> showDetails(file));
        labels.add("Delete"); tasks.add(() -> deleteFiles(Collections.singletonList(file)));
        new AlertDialog.Builder(this).setTitle(file.name())
            .setItems(labels.toArray(new String[0]), (dialog, choice) -> tasks.get(choice).run()).show();
    }

    private void rename(Storage.Entry file) {
        Storage.Entry here = directory;
        askName("Rename", file.name(), name -> submit(() -> {
            Storage.Entry renamed = storage.rename(file, name);
            loadDirectory(here);
            ui(() -> remapLocations(file, renamed));
        }));
    }

    private void showDetails(Storage.Entry file) {
        String modified = file.modified() > 0
            ? "Modified  " + DateFormat.getDateTimeInstance().format(new Date(file.modified())) + "\n"
            : "";
        new AlertDialog.Builder(this).setTitle(file.name())
            .setMessage((file.folder() ? "Folder" : file.type() + " · " + size(file.size())) + "\n"
                + modified + "Location  " + Locations.Location.from(file).detail())
            .setPositiveButton("Close", null).show();
    }

    private void toggleSelection(Storage.Entry file) {
        if (selected.remove(file.key()) == null) selected.put(file.key(), file);
        adapter.notifyDataSetChanged();
        refreshActionBar();
    }

    private void selectionMenu() {
        ArrayList<Storage.Entry> items = new ArrayList<>(selected.values());
        if (items.isEmpty() || busy) return;
        ArrayList<String> labels = new ArrayList<>();
        ArrayList<Runnable> tasks = new ArrayList<>();
        if (items.stream().noneMatch(Storage.Entry::folder)) {
            labels.add("Share"); tasks.add(() -> share(items));
        }
        if (items.size() == 1) {
            Storage.Entry file = items.get(0);
            labels.add("Rename"); tasks.add(() -> rename(file));
            labels.add("Details"); tasks.add(() -> showDetails(file));
        }
        labels.add("Select all"); tasks.add(() -> {
            for (Storage.Entry file : files) selected.put(file.key(), file);
            adapter.notifyDataSetChanged();
            refreshActionBar();
        });
        labels.add("Delete"); tasks.add(() -> deleteFiles(items));
        new AlertDialog.Builder(this).setTitle(quantity(items.size(), "item selected", "items selected"))
            .setItems(labels.toArray(new String[0]), (dialog, choice) -> tasks.get(choice).run()).show();
    }

    private void clearSelection() {
        selected.clear();
        adapter.notifyDataSetChanged();
        refreshActionBar();
    }

    private void refreshActionBar() {
        actionBar.removeAllViews();
        boolean selecting = !selected.isEmpty();
        boolean showClipboard = !clipboard.isEmpty() && section == Section.BROWSE;
        actionBar.setVisibility(selecting || showClipboard ? View.VISIBLE : View.GONE);
        if (!selecting && !showClipboard) return;
        Button close = iconButton("close", selecting ? "Clear selection" : "Clear clipboard", () -> {
            if (selecting) clearSelection();
            else {
                clipboard = Collections.emptyList();
                refreshActionBar();
            }
        });
        actionBar.addView(close, new LinearLayout.LayoutParams(dp(48), dp(48)));
        int count = selecting ? selected.size() : clipboard.size();
        String caption = selecting ? count + " selected" : quantity(count, "item", "items")
            + (cut ? " to move" : " to copy");
        TextView status = label(caption, 14, INK);
        actionBar.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        if (selecting) {
            addActionButton("Copy", () -> copy(new ArrayList<>(selected.values()), false));
            addActionButton("Move", () -> copy(new ArrayList<>(selected.values()), true));
            actionBar.addView(iconButton("more", "Selected file options", this::selectionMenu),
                new LinearLayout.LayoutParams(dp(48), dp(48)));
        } else addActionButton(cut ? "Move here" : "Paste here", this::paste);
    }

    private void addActionButton(String text, Runnable task) {
        Button button = control(text, text, task);
        button.setTextColor(GREEN);
        button.setPadding(dp(11), 0, dp(11), 0);
        actionBar.addView(button, new LinearLayout.LayoutParams(-2, dp(48)));
    }

    private void share(List<Storage.Entry> sources) {
        if (sources.isEmpty()) return;
        try {
            ArrayList<Uri> uris = new ArrayList<>();
            for (Storage.Entry entry : sources) uris.add(storage.viewUri(entry));
            String mime = sources.get(0).type();
            for (Storage.Entry entry : sources) {
                if (entry.type().equals(mime)) continue;
                int slash = mime.indexOf('/');
                if (slash > 0 && entry.type().startsWith(mime.substring(0, slash + 1))) {
                    mime = mime.substring(0, slash + 1) + "*";
                } else mime = "*/*";
            }
            Intent intent = new Intent(uris.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE);
            intent.setType(mime);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ClipData clip = ClipData.newRawUri(sources.get(0).name(), uris.get(0));
            for (int i = 1; i < uris.size(); i++) clip.addItem(new ClipData.Item(uris.get(i)));
            intent.setClipData(clip);
            if (uris.size() == 1) intent.putExtra(Intent.EXTRA_STREAM, uris.get(0));
            else intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
            startActivity(Intent.createChooser(intent, "Share files"));
        } catch (SecurityException | IllegalArgumentException error) {
            notice("One or more selected files could not be shared.");
        }
    }

    private void copy(List<Storage.Entry> entries, boolean move) {
        if (entries.isEmpty() || busy) return;
        clipboard = outermostEntries(entries);
        cut = move;
        clearSelection();
    }

    private void paste() {
        List<Storage.Entry> entries = clipboard;
        Storage.Entry here = directory;
        boolean move = cut;
        if (entries.isEmpty() || here == null) {
            notice("Copy or select files to move first.");
            return;
        }
        runFileBatch(entries, here, move ? "Moved" : "Copied", entry -> {
            boolean sameFolder = here.key().equals(entry.parent().key());
            String name = move && sameFolder ? entry.name()
                : storage.availableName(here, entry.name(), entry.folder());
            Storage.Entry relocated = storage.transfer(entry, here, name, move);
            if (move) ui(() -> remapLocations(entry, relocated));
        }, move);
    }

    private List<Storage.Entry> outermostEntries(List<Storage.Entry> entries) {
        Set<String> keys = new HashSet<>();
        for (Storage.Entry item : entries) keys.add(item.key());
        List<Storage.Entry> outermost = new ArrayList<>();
        for (Storage.Entry item : entries) {
            Storage.Entry ancestor = item.parent();
            while (ancestor != null && !keys.contains(ancestor.key())) ancestor = ancestor.parent();
            if (ancestor == null) outermost.add(item);
        }
        return outermost;
    }

    private void deleteFiles(List<Storage.Entry> items) {
        Storage.Entry here = directory;
        List<Storage.Entry> targets = outermostEntries(items);
        confirmDeleteDialog(targets, () -> runFileBatch(targets, here, "Deleted", item -> {
            storage.delete(item);
            Locations.Location removed = Locations.Location.from(item);
            ui(() -> locations.removeTree(removed));
        }, false), () -> {});
    }

    private void runFileBatch(List<Storage.Entry> items, Storage.Entry here, String verb,
                              FileOperation operation, boolean clearMoved) {
        submit(() -> {
            ArrayList<Storage.Entry> failed = new ArrayList<>();
            String problem = null;
            for (Storage.Entry item : items) {
                try {
                    operation.run(item);
                } catch (IOException | RuntimeException error) {
                    failed.add(item);
                    if (problem == null) problem = error.getMessage() == null
                        ? "Could not finish the operation." : error.getMessage();
                }
            }
            if (clearMoved) ui(() -> {
                clipboard = failed;
                refreshActionBar();
            });
            loadDirectory(here);
            String error = problem;
            ui(() -> batchNotice(verb, items.size() - failed.size(), items.size(), error));
        });
    }

    private void batchNotice(String verb, int finished, int total, String failure) {
        if (failure == null) notice(verb + " " + quantity(finished, "item", "items") + ".");
        else new AlertDialog.Builder(this)
            .setTitle(verb + " " + finished + " of " + total)
            .setMessage(failure).setPositiveButton("Close", null).show();
    }

    private String quantity(int count, String singular, String plural) {
        return count + " " + (count == 1 ? singular : plural);
    }

    private void askName(String title, String value, NameAction action) {
        EditText field = input("Name", value);
        field.setSingleLine(true);
        int suffix = value.lastIndexOf('.');
        field.setSelection(0, suffix > 0 ? suffix : value.length());
        FrameLayout form = new FrameLayout(this);
        form.setPadding(dp(20), dp(10), dp(20), 0);
        form.addView(field, new FrameLayout.LayoutParams(-1, -2));
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(title).setView(form).setNegativeButton("Cancel", null)
            .setPositiveButton(title.equals("Rename") ? "Rename" : "Create", null)
            .create();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        field.requestFocus();
        dialog.show();
        Runnable save = () -> {
            String name = field.getText().toString();
            try {
                Storage.validateName(name);
                action.save(name);
                dialog.dismiss();
            } catch (IOException error) {
                field.setError(error.getMessage());
            }
        };
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> save.run());
        field.setImeOptions(EditorInfo.IME_ACTION_DONE);
        field.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId != EditorInfo.IME_ACTION_DONE) return false;
            save.run();
            return true;
        });
    }

    private void showBin() {
        closeOverlay(false);
        if (busy) return;
        submit(() -> {
            List<Actions.Action> saved = actions.list();
            ui(() -> {
                LinearLayout list = column();
                list.setPadding(dp(14), 0, dp(14), 0);
                ScrollView scroll = new ScrollView(this);
                scroll.addView(list);
                AlertDialog dialog = new AlertDialog.Builder(this).setTitle("bin").setView(scroll)
                    .setNegativeButton("Close", null)
                    .setPositiveButton("+", (ignored, which) -> editAction(null, "", "", null))
                    .create();
                for (Actions.Action action : saved) {
                    LinearLayout row = new LinearLayout(this);
                    String label = action.label();
                    Button run = control(label, "Run " + label, () -> {
                        dialog.dismiss();
                        runShell(shell -> shell.run(action));
                    });
                    run.setSingleLine(true);
                    run.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    run.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
                    row.addView(run, new LinearLayout.LayoutParams(0, dp(48), 1));
                    row.addView(control("Edit", "Edit " + label, () -> {
                        dialog.dismiss();
                        editAction(action, String.join(" ", action.names()), action.script(), action.mark());
                    }), new LinearLayout.LayoutParams(dp(70), dp(48)));
                    list.addView(row);
                }
                for (String name : Shell.COMMANDS) {
                    if (name.equals("bin") || name.equals("sh") || name.equals("copy") || name.equals("move")) continue;
                    Button command = control(name, name, () -> {
                        dialog.dismiss();
                        if (name.equals("#!")) editAction(null, "", "", null);
                        else showCommand(name + " ");
                    });
                    command.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
                    command.setTypeface(Typeface.MONOSPACE);
                    list.addView(command, new LinearLayout.LayoutParams(-1, dp(44)));
                }
                dialog.show();
            });
        });
    }

    private void editAction(Actions.Action previous, String names, String script, float[] mark) {
        closeOverlay(false);
        LinearLayout form = column();
        form.setPadding(dp(20), dp(2), dp(20), dp(4));
        EditText name = input(mark == null ? "Name or short aliases" : "Optional typed names", names);
        name.setSingleLine(true);
        EditText body = input("cd '/Folder'", script);
        body.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        body.setTypeface(Typeface.MONOSPACE);
        body.setGravity(Gravity.TOP | Gravity.START);
        body.setMinLines(4);
        body.setMaxLines(8);
        body.setHorizontallyScrolling(false);
        form.addView(name);
        form.addView(body);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
            .setTitle("#!").setView(scroll).setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null);
        if (previous != null) builder.setNeutralButton("Delete", (dialog, index) ->
            new AlertDialog.Builder(this).setMessage("Delete " + previous.label() + " from bin?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (confirm, option) -> submit(() -> actions.remove(previous.id())))
                .show());
        AlertDialog dialog = builder.create();
        Button remember = control(mark == null ? "𐤔  Train gesture" : "𐤔  Retrain gesture",
            "Train gesture for action", () -> {
                String savedNames = name.getText().toString();
                String savedScript = body.getText().toString();
                dialog.dismiss();
                startDrawing(shape -> editAction(previous, savedNames, savedScript, shape),
                    () -> editAction(previous, savedNames, savedScript, mark));
            });
        form.addView(remember, new LinearLayout.LayoutParams(-1, dp(48)));
        if (mark != null) form.addView(control("Clear gesture", "Clear gesture", () -> {
            String savedNames = name.getText().toString(), savedScript = body.getText().toString();
            dialog.dismiss();
            editAction(previous, savedNames, savedScript, null);
        }), new LinearLayout.LayoutParams(-1, dp(42)));
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String savedNames = name.getText().toString(), savedScript = body.getText().toString();
            submit(() -> {
                try {
                    actions.save(previous == null ? null : previous.id(), savedNames, savedScript, mark);
                    ui(() -> {
                        dialog.dismiss();
                        notice("Saved in bin.");
                    });
                } catch (IOException error) {
                    ui(() -> name.setError(error.getMessage()));
                }
            });
        });
    }

    private void showCommand() { showCommand(""); }

    private void showCommand(String initial) {
        closeOverlay(false);
        if (busy) return;
        overlay = new FrameLayout(this);
        overlay.setBackgroundColor(BACKGROUND);
        overlay.setClickable(true);
        frame.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        Button close = control("×", "Close command", () -> closeOverlay(false));
        FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(dp(46), dp(46), Gravity.TOP | Gravity.END);
        corner.setMargins(0, dp(4), dp(5), 0);
        overlay.addView(close, corner);
        LinearLayout writing = column();
        writing.setPadding(dp(18), dp(14), dp(18), 0);
        FrameLayout.LayoutParams field = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        field.topMargin = dp(52);
        overlay.addView(writing, field);

        LinearLayout prompt = new LinearLayout(this);
        prompt.setGravity(Gravity.CENTER_VERTICAL);
        writing.addView(prompt, new LinearLayout.LayoutParams(-1, -2));
        TextView dollar = label("$", 32, GREEN);
        dollar.setTypeface(Typeface.MONOSPACE);
        prompt.addView(dollar, new LinearLayout.LayoutParams(dp(34), -2));
        command = input("command", initial);
        command.setTypeface(Typeface.MONOSPACE);
        command.setTextSize(24);
        command.setTextColor(INK);
        command.setHintTextColor(MUTED);
        command.setSingleLine(true);
        command.setPadding(0, 0, 0, 0);
        command.setBackgroundColor(Color.TRANSPARENT);
        command.setImeOptions(EditorInfo.IME_ACTION_GO);
        prompt.addView(command, new LinearLayout.LayoutParams(0, -2, 1));
        Button run = control("↵", "Run command", () -> runAction(command.getText().toString()));
        run.setTextColor(GREEN);
        prompt.addView(run, new LinearLayout.LayoutParams(dp(46), dp(48)));
        LinearLayout suggestions = new LinearLayout(this);
        writing.addView(suggestions);
        List<String> known = new ArrayList<>(Shell.COMMANDS);
        try {
            for (Actions.Action action : actions.list()) known.addAll(action.names());
        } catch (IOException error) {
            notice(error.getMessage());
        }
        Runnable update = () -> {
            suggestions.removeAllViews();
            String value = command.getText().toString().trim().toLowerCase(Locale.ROOT);
            if (value.isEmpty() || value.contains(" ")) return;
            int count = 0;
            for (String candidate : known) {
                if (!candidate.startsWith(value) || candidate.equals(value)) continue;
                Button match = control(candidate, "Complete " + candidate, () -> {
                    command.setText(candidate);
                    command.setSelection(command.length());
                });
                match.setTypeface(Typeface.MONOSPACE);
                match.setTextSize(14);
                GradientDrawable background = new GradientDrawable();
                background.setColor(0x99343f44);
                background.setCornerRadius(dp(6));
                match.setBackground(background);
                LinearLayout.LayoutParams item = new LinearLayout.LayoutParams(0, dp(44), 1);
                item.setMargins(dp(2), dp(6), dp(2), 0);
                suggestions.addView(match, item);
                if (++count == 4) break;
            }
        };
        command.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) { update.run(); }
            @Override public void afterTextChanged(Editable value) {}
        });
        command.setOnEditorActionListener((view, action, event) -> {
            if (event != null && event.getKeyCode() != KeyEvent.KEYCODE_ENTER) return false;
            if (event == null || event.getAction() == KeyEvent.ACTION_DOWN) runAction(view.getText().toString());
            return true;
        });
        command.setOnKeyListener((view, code, event) -> {
            if (code != KeyEvent.KEYCODE_TAB || event.getAction() != KeyEvent.ACTION_DOWN
                || suggestions.getChildCount() == 0) return false;
            suggestions.getChildAt(0).performClick();
            return true;
        });
        update.run();
        command.requestFocus();
        command.setSelection(command.length());
        EditText focused = command;
        focused.post(() -> {
            if (command == focused) keyboard().showSoftInput(focused, InputMethodManager.SHOW_IMPLICIT);
        });
        frame.invalidate();
    }

    private void startDrawing(Stroke done, Runnable cancel) {
        closeOverlay(false);
        if (busy) return;
        completeStroke = done == null ? this::recognize : done;
        cancelStroke = cancel;
        points.clear();
        overlay = new FrameLayout(this);
        overlay.setBackgroundColor(BACKGROUND);
        drawSurface = new DrawSurface(this);
        drawSurface.setContentDescription("Gesture drawing surface");
        overlay.addView(drawSurface, new FrameLayout.LayoutParams(-1, -1));
        Button close = control("×", "Close gesture", () -> closeOverlay(true));
        FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(dp(46), dp(46), Gravity.TOP | Gravity.END);
        corner.setMargins(0, dp(4), dp(5), 0);
        overlay.addView(close, corner);
        TextView hint = label(done == null ? "Draw a saved gesture" : "Draw the gesture to train", 17, INK);
        FrameLayout.LayoutParams title = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        title.setMargins(dp(19), dp(16), dp(52), 0);
        overlay.addView(hint, title);
        frame.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
    }

    private void trace(float x, float y) {
        PointF last = points.isEmpty() ? null : points.get(points.size() - 1);
        if (last != null && PointF.length(x - last.x, y - last.y) < dp(2)) return;
        points.add(new PointF(x, y));
        drawSurface.invalidate();
    }

    private void finishStroke() {
        float length = 0;
        for (int i = 1; i < points.size(); i++) {
            PointF a = points.get(i - 1), b = points.get(i);
            length += PointF.length(a.x - b.x, a.y - b.y);
        }
        float[] gesture = length < dp(20) ? null : Gesture.normalize(points);
        if (gesture == null) {
            points.clear();
            drawSurface.invalidate();
            return;
        }
        Stroke next = completeStroke;
        closeOverlay(false);
        next.draw(gesture);
    }

    private void recognize(float[] gesture) {
        try {
            Gesture.Match match = Gesture.match(gesture, actions.list());
            if (match.ambiguous()) notice("Two gestures match. Try again.");
            else if (match.action() == null) notice("No matching gesture. Train one in Tools.");
            else runShell(shell -> shell.run(match.action()));
        } catch (IOException error) {
            notice(error.getMessage());
        }
    }

    private void closeOverlay(boolean cancelled) {
        if (overlay == null) return;
        if (command != null) keyboard().hideSoftInputFromWindow(command.getWindowToken(), 0);
        Runnable back = cancelStroke;
        frame.removeView(overlay);
        overlay = null;
        command = null;
        completeStroke = null;
        cancelStroke = null;
        drawSurface = null;
        points.clear();
        frame.invalidate();
        if (cancelled && back != null) back.run();
    }

    private void runAction(String text) {
        String script = text.trim();
        if (script.isEmpty()) return;
        runShell(shell -> shell.run(script));
    }

    private void runShell(ShellAction action) {
        closeOverlay(false);
        Storage.Entry here = directory;
        if (here == null) return;
        Output output = new Output();
        submit(() -> action.run(new Shell(storage, actions, output, here)), output::openControl);
    }

    private void confirmDeleteDialog(List<Storage.Entry> items, Runnable accept, Runnable cancel) {
        String description = items.size() == 1 ? items.get(0).name()
            : quantity(items.size(), "item", "items");
        String message = items.stream().anyMatch(Storage.Entry::folder)
            ? "Folders and their contents will be permanently deleted."
            : "The selected files will be permanently deleted.";
        new AlertDialog.Builder(this)
            .setTitle("Delete " + description + "?")
            .setMessage(message)
            .setNegativeButton("Cancel", (dialog, which) -> cancel.run())
            .setPositiveButton("Delete", (dialog, which) -> accept.run())
            .setOnCancelListener(dialog -> cancel.run()).show();
    }

    private boolean confirmDelete(List<Storage.Entry> items) throws IOException {
        CompletableFuture<Boolean> answer = new CompletableFuture<>();
        ui(() -> confirmDeleteDialog(items, () -> answer.complete(true), () -> answer.complete(false)));
        try {
            return answer.get();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("Delete cancelled.", error);
        } catch (ExecutionException error) {
            throw new IOException("Delete cancelled.", error);
        }
    }

    private final class Output implements Shell.Display {
        private final List<Storage.Entry> pending = new ArrayList<>();
        private boolean outputIcons = icons;
        private long lastUpdate;
        private String menu;

        @Override public void directory(Storage.Entry folder) throws IOException { loadDirectory(folder); }

        @Override public void start(Boolean chosenIcons) {
            pending.clear();
            lastUpdate = 0;
            if (chosenIcons != null) outputIcons = chosenIcons;
            boolean useIcons = outputIcons;
            ui(() -> {
                clearSearchState();
                selected.clear();
                shellResults = true;
                results.clear();
                setView(useIcons);
                refreshLocation();
            });
        }

        @Override public void add(Storage.Entry item) {
            pending.add(item);
            if (pending.size() >= 32 || android.os.SystemClock.uptimeMillis() - lastUpdate > 75) flush();
        }

        @Override public void end() { flush(); }

        private void flush() {
            if (pending.isEmpty()) return;
            List<Storage.Entry> batch = new ArrayList<>(pending);
            pending.clear();
            lastUpdate = android.os.SystemClock.uptimeMillis();
            ui(() -> {
                results.addAll(batch);
                refreshItems(false);
            });
        }

        @Override public void output(String message) { ui(() -> notice(message)); }
        @Override public void open(Storage.Entry file) throws IOException {
            if (Storage.isText(file)) {
                String contents = storage.preview(file);
                ui(() -> showPreview(file, contents));
            } else ui(() -> openMediaOrExternal(file));
        }
        @Override public boolean confirmDelete(List<Storage.Entry> files) throws IOException {
            return FilesActivity.this.confirmDelete(files);
        }
        @Override public void controls(String action) {
            menu = action;
        }

        private void openControl() {
            if ("bin".equals(menu)) showBin();
            else if ("sh".equals(menu)) showCommand();
            else if ("#!".equals(menu)) editAction(null, "", "", null);
        }
    }

    private void submit(Operation operation) {
        submit(operation, () -> {});
    }

    private void submit(Operation operation, Runnable complete) {
        if (busy || isFinishing()) return;
        busy = true;
        progress.setVisibility(View.VISIBLE);
        refreshDirectoryControls();
        work.execute(() -> {
            boolean success = false;
            try {
                operation.run();
                success = true;
            } catch (IOException | RuntimeException error) {
                ui(() -> notice(error.getMessage() != null ? error.getMessage() : "Could not finish that action."));
            } finally {
                boolean finished = success;
                ui(() -> {
                    busy = false;
                    progress.setVisibility(View.INVISIBLE);
                    refreshDirectoryControls();
                    refreshItems(false);
                    Runnable pickerResult = pendingPickerResult;
                    pendingPickerResult = null;
                    if (pickerResult != null) pickerResult.run();
                    else if (finished) complete.run();
                });
            }
        });
    }

    private void ui(Runnable action) {
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) action.run();
        });
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (overlay == null && event.getAction() == KeyEvent.ACTION_DOWN) {
            if (handleDirectoryShortcut(event)) return true;
            if (searching && search.hasFocus()) return super.dispatchKeyEvent(event);
            if (section == Section.BROWSE && event.isCtrlPressed() && event.getKeyCode() == KeyEvent.KEYCODE_F) {
                startSearch();
                return true;
            }
            if (event.isCtrlPressed() && event.isAltPressed() && event.getKeyCode() == KeyEvent.KEYCODE_I) {
                showCommand();
                return true;
            }
            if (event.isCtrlPressed() && event.getKeyCode() == KeyEvent.KEYCODE_V) {
                paste();
                return true;
            }
            if (event.isCtrlPressed() && (event.getKeyCode() == KeyEvent.KEYCODE_C || event.getKeyCode() == KeyEvent.KEYCODE_X)) {
                int selected = grid.getSelectedItemPosition();
                if (selected >= 0 && selected < files.size()) {
                    copy(Collections.singletonList(files.get(selected)), event.getKeyCode() == KeyEvent.KEYCODE_X);
                    return true;
                }
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN && !grid.hasFocus() && !files.isEmpty()) {
                grid.requestFocus();
                grid.setSelection(0);
                return true;
            }
        }
        if (overlay != null && event.getAction() == KeyEvent.ACTION_DOWN && event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE) {
            closeOverlay(true);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private boolean handleDirectoryShortcut(KeyEvent event) {
        if (section != Section.BROWSE || directory == null) return false;
        int key = event.getKeyCode();
        if (event.hasNoModifiers() && key == KeyEvent.KEYCODE_DEL && !(getCurrentFocus() instanceof EditText)) {
            stepDirectory(false);
            return true;
        }
        if (event.hasModifiers(KeyEvent.META_CTRL_ON) && key == KeyEvent.KEYCODE_L) {
            editLocation();
            return true;
        }
        if (!event.hasModifiers(KeyEvent.META_ALT_ON)) return false;
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT -> stepDirectory(false);
            case KeyEvent.KEYCODE_DPAD_RIGHT -> stepDirectory(true);
            case KeyEvent.KEYCODE_DPAD_UP -> openParentFolder();
            case KeyEvent.KEYCODE_DPAD_DOWN -> openSelectedFolder();
            case KeyEvent.KEYCODE_MOVE_HOME -> submit(() -> loadDirectory(homeDirectory()));
            default -> { return false; }
        }
        return true;
    }

    private void openSelectedFolder() {
        Storage.Entry target = null;
        if (selected.size() == 1) target = selected.values().iterator().next();
        else if (selected.isEmpty()) {
            int position = grid.getSelectedItemPosition();
            if (position >= 0 && position < files.size()) target = files.get(position);
        }
        if (target != null && target.folder() && !busy) openItem(target);
    }

    private void editLocation() {
        if (busy) return;
        Storage.Entry here = directory;
        Locations.Location anchor = bookmark;
        EditText field = input("Folder path", here.path());
        field.setSingleLine();
        field.setSelectAllOnFocus(true);
        field.setImeOptions(EditorInfo.IME_ACTION_GO);
        Runnable open = () -> {
            String value = field.getText().toString();
            if (value.isEmpty()) return;
            submit(() -> {
                Storage.Entry base = here;
                String path = value;
                if (value.equals("~") || value.startsWith("~/")) {
                    base = homeDirectory();
                    path = value.substring(1);
                } else if (value.equals("@") || value.startsWith("@/")) {
                    base = storage.restore(anchor);
                    path = value.equals("@") ? "" : value.substring(2);
                }
                loadDirectory(storage.resolve(base, path));
            });
        };
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Go to folder").setView(field)
            .setNegativeButton("Cancel", null).setPositiveButton("Go", (view, choice) -> open.run()).create();
        field.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_GO && (event == null || event.getKeyCode() != KeyEvent.KEYCODE_ENTER)) {
                return false;
            }
            if (event == null || event.getAction() == KeyEvent.ACTION_DOWN) {
                open.run();
                dialog.dismiss();
            }
            return true;
        });
        field.requestFocus();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
    }

    private boolean goBack() {
        if (overlay != null) closeOverlay(true);
        else if (!selected.isEmpty()) clearSelection();
        else if (searching) stopSearch();
        else if (busy) return true;
        else if (section != Section.BROWSE) showSection(Section.BROWSE);
        else if (shellResults && directory != null) submit(() -> loadDirectory(directory));
        else if (directory != null && directory.parent() != null) {
            Storage.Entry parent = directory.parent();
            submit(() -> loadDirectory(parent));
        } else return false;
        return true;
    }

    @Override @SuppressWarnings("deprecation") public void onBackPressed() {
        if (!goBack()) super.onBackPressed();
    }

    @Override protected void onDestroy() {
        if (gallery != null) gallery.dismiss();
        work.shutdownNow();
        thumbnails.close();
        super.onDestroy();
    }

    private void notice(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private InputMethodManager keyboard() {
        return (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView label(String value, int size, int color) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextColor(color);
        text.setTextSize(size);
        return text;
    }

    private EditText input(String hint, String value) {
        EditText text = new EditText(this);
        text.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        text.setHint(hint);
        text.setText(value);
        text.setTextColor(INK);
        text.setHintTextColor(MUTED);
        return text;
    }

    private Button control(String label, String description, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(15);
        return configureButton(button, description, action);
    }

    private <T extends Button> T configureButton(T button, String description, Runnable action) {
        button.setContentDescription(description);
        button.setAllCaps(false);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(5), 0, dp(5), 0);
        button.setTextColor(INK);
        button.setBackground(ripple(Color.TRANSPARENT, 10));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private IconButton iconButton(String glyph, String description, Runnable action) {
        return configureButton(new IconButton(glyph), description, action);
    }

    private final class IconButton extends Button {
        private String glyph;

        IconButton(String glyph) {
            super(FilesActivity.this);
            this.glyph = glyph;
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            drawIcon(canvas, glyph, getWidth(), getHeight());
        }
    }

    private final class Icon extends View {
        private final String glyph;

        Icon(Context context, String glyph) {
            super(context);
            this.glyph = glyph;
        }

        @Override protected void onDraw(Canvas canvas) {
            drawIcon(canvas, glyph, getWidth(), getHeight());
        }
    }

    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private void drawIcon(Canvas canvas, String glyph, int width, int height) {
        canvas.save();
        canvas.translate((width - dp(24)) / 2f, (height - dp(24)) / 2f);
        canvas.scale(dp(24) / 24f, dp(24) / 24f);
        Paint paint = iconPaint;
        paint.setColor(GREEN);
        paint.setStrokeWidth(1.85f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStyle(Paint.Style.STROKE);
        switch (glyph) {
            case "back":
                canvas.drawLine(20, 12, 5, 12, paint);
                canvas.drawLine(5, 12, 11, 6, paint);
                canvas.drawLine(5, 12, 11, 18, paint);
                break;
            case "search":
                canvas.drawCircle(10.5f, 10.5f, 6.3f, paint);
                canvas.drawLine(15.3f, 15.3f, 20, 20, paint);
                break;
            case "close":
                canvas.drawLine(6, 6, 18, 18, paint);
                canvas.drawLine(6, 18, 18, 6, paint);
                break;
            case "more":
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(12, 5, 1.65f, paint);
                canvas.drawCircle(12, 12, 1.65f, paint);
                canvas.drawCircle(12, 19, 1.65f, paint);
                break;
            case "grid":
                canvas.drawRoundRect(4, 4, 10, 10, 1, 1, paint);
                canvas.drawRoundRect(14, 4, 20, 10, 1, 1, paint);
                canvas.drawRoundRect(4, 14, 10, 20, 1, 1, paint);
                canvas.drawRoundRect(14, 14, 20, 20, 1, 1, paint);
                break;
            case "list":
                for (int y = 6; y <= 18; y += 6) {
                    canvas.drawPoint(4, y, paint);
                    canvas.drawLine(8, y, 20, y, paint);
                }
                break;
            case "folder":
                canvas.drawRoundRect(3, 7, 21, 19, 2, 2, paint);
                canvas.drawLine(5, 4, 10, 4, paint);
                canvas.drawLine(10, 4, 13, 7, paint);
                break;
            case "plus":
                canvas.drawLine(12, 5, 12, 19, paint);
                canvas.drawLine(5, 12, 19, 12, paint);
                break;
            case "recent":
                canvas.drawCircle(12, 12, 8, paint);
                canvas.drawLine(12, 7, 12, 12, paint);
                canvas.drawLine(12, 12, 15, 14, paint);
                break;
        }
        canvas.restore();
    }

    private RippleDrawable ripple(int color, int radius) {
        GradientDrawable fill = new GradientDrawable();
        fill.setColor(color);
        fill.setCornerRadius(dp(radius));
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(radius));
        return new RippleDrawable(ColorStateList.valueOf(0x337caa78), fill, mask);
    }

    private final class FilesAdapter extends BaseAdapter {
        @Override public int getCount() { return files.size(); }
        @Override public Storage.Entry getItem(int position) { return files.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            FileRow row = recycled instanceof FileRow prior && prior.card == icons && prior.tileSize == thumbnailSize
                ? prior : new FileRow(icons, thumbnailSize);
            row.bind(getItem(position));
            return row;
        }
    }

    private final class FileRow extends LinearLayout {
        final boolean card;
        final ThumbnailSize tileSize;
        final FileGlyph glyph;
        final ImageView thumbnail;
        final TextView videoMark;
        final TextView name;
        final TextView details;
        final Button menu;
        Storage.Entry file;
        Thumbnails.Key thumbnailKey;
        Thumbnails.Request thumbnailRequest;

        FileRow(boolean card, ThumbnailSize tileSize) {
            super(FilesActivity.this);
            this.card = card;
            this.tileSize = tileSize;
            setOrientation(card ? VERTICAL : HORIZONTAL);
            setGravity(card ? Gravity.CENTER_HORIZONTAL : Gravity.CENTER_VERTICAL);
            setPadding(dp(card ? 7 : 11), dp(8), dp(card ? 7 : 0), dp(8));
            float textScale = getResources().getConfiguration().fontScale;
            int extraHeight = Math.round(Math.max(0, textScale - 1) * (card ? 50 : 31));
            setLayoutParams(new AbsListView.LayoutParams(-1, dp(tileSize.rowHeight(card) + extraHeight)));
            int imageSide = dp(tileSize.image(card));
            FrameLayout preview = new FrameLayout(FilesActivity.this);
            preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            addView(preview, new LinearLayout.LayoutParams(imageSide, imageSide));
            glyph = new FileGlyph(FilesActivity.this);
            int glyphSide = Math.min(dp(card ? 46 : 39), imageSide);
            preview.addView(glyph, new FrameLayout.LayoutParams(glyphSide, glyphSide, Gravity.CENTER));
            thumbnail = new ImageView(FilesActivity.this);
            thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumbnail.setBackground(ripple(TILE, card ? 8 : 6));
            thumbnail.setClipToOutline(true);
            thumbnail.setVisibility(View.INVISIBLE);
            preview.addView(thumbnail, new FrameLayout.LayoutParams(-1, -1));
            videoMark = label("▶", 10, Color.WHITE);
            videoMark.setGravity(Gravity.CENTER);
            videoMark.setBackground(ripple(0xd9000000, 5));
            videoMark.setVisibility(View.INVISIBLE);
            FrameLayout.LayoutParams badge = new FrameLayout.LayoutParams(dp(19), dp(16),
                Gravity.BOTTOM | Gravity.END);
            badge.setMargins(dp(3), dp(3), dp(3), dp(3));
            preview.addView(videoMark, badge);
            LinearLayout names = column();
            names.setGravity(card ? Gravity.CENTER_HORIZONTAL : Gravity.CENTER_VERTICAL);
            names.setPadding(dp(card ? 0 : 12), dp(card ? 4 : 0), dp(card ? 0 : 6), 0);
            addView(names, new LinearLayout.LayoutParams(card ? -1 : 0, card ? -2 : -1, card ? 0 : 1));
            name = label("", card ? 14 : 16, INK);
            name.setMaxLines(card ? 2 : 1);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if (card) name.setGravity(Gravity.CENTER);
            names.addView(name, new LinearLayout.LayoutParams(-1, -2));
            details = label("", 11, MUTED);
            details.setSingleLine(true);
            details.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if (card) details.setGravity(Gravity.CENTER);
            names.addView(details, new LinearLayout.LayoutParams(-1, -2));
            if (card) menu = null;
            else {
                menu = iconButton("more", "File actions", () -> {
                    if (busy) return;
                    if (selected.isEmpty()) itemMenu(file);
                    else toggleSelection(file);
                });
                menu.setFocusable(false);
                addView(menu, new LinearLayout.LayoutParams(dp(48), dp(48)));
            }
        }

        void bind(Storage.Entry entry) {
            file = entry;
            boolean marked = selected.containsKey(entry.key());
            glyph.file = entry;
            glyph.marked = marked;
            glyph.invalidate();
            bindThumbnail(entry, marked);
            name.setText(entry.name());
            String subtitle = entry.folder() ? "Folder" : size(entry.size());
            if ((deepResults || shellResults) && !card) {
                subtitle += " · " + Locations.Location.from(entry).detail();
            }
            details.setText(subtitle);
            setActivated(marked);
            setBackground(ripple(marked ? LINE : card ? TILE : Color.TRANSPARENT, 13));
            setContentDescription(entry.name() + ", " + subtitle + (marked ? ", selected" : ""));
            if (menu != null) {
                menu.setContentDescription(selected.isEmpty() ? "Actions for " + entry.name()
                    : (marked ? "Deselect " : "Select ") + entry.name());
            }
        }

        void clearThumbnail() {
            if (thumbnailRequest != null) thumbnailRequest.cancel();
            thumbnailRequest = null;
            thumbnailKey = null;
            thumbnail.setImageDrawable(null);
            thumbnail.setVisibility(View.INVISIBLE);
            videoMark.setVisibility(View.INVISIBLE);
            glyph.setVisibility(View.VISIBLE);
        }

        void bindThumbnail(Storage.Entry entry, boolean marked) {
            boolean video = MediaPreview.isVideo(entry);
            if (marked || !video && !MediaPreview.isImage(entry)) {
                clearThumbnail();
                return;
            }
            Thumbnails.Key key = Thumbnails.Key.from(entry, dp(tileSize.image(card)));
            if (key.equals(thumbnailKey)) return;
            clearThumbnail();
            thumbnailKey = key;
            thumbnailRequest = thumbnails.load(entry, key, bitmap -> {
                if (bitmap == null || !key.equals(thumbnailKey)) return;
                thumbnail.setImageBitmap(bitmap);
                thumbnail.setVisibility(View.VISIBLE);
                glyph.setVisibility(View.INVISIBLE);
                videoMark.setVisibility(video ? View.VISIBLE : View.INVISIBLE);
            });
        }
    }

    private static String size(long bytes) {
        if (bytes < 0) return "File";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024));
        return String.format(Locale.getDefault(), "%.1f GB", bytes / (1024.0 * 1024 * 1024));
    }

    private final class FileGlyph extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path outline = new Path();
        private Storage.Entry file;
        private boolean marked;

        FileGlyph(Context context) {
            super(context);
            outline.moveTo(8, 4);
            outline.lineTo(23, 4);
            outline.lineTo(32, 13);
            outline.lineTo(32, 36);
            outline.lineTo(8, 36);
            outline.close();
        }

        @Override protected void onDraw(Canvas canvas) {
            if (file == null) return;
            canvas.save();
            canvas.scale(getWidth() / 40f, getHeight() / 40f);
            if (marked) {
                paint.setColor(GREEN);
                canvas.drawCircle(20, 20, 14, paint);
                paint.setColor(BACKGROUND);
                paint.setStrokeWidth(2.7f);
                paint.setStrokeCap(Paint.Cap.ROUND);
                canvas.drawLine(14, 20, 18, 24, paint);
                canvas.drawLine(18, 24, 26, 16, paint);
            } else if (file.folder()) {
                paint.setColor(0xff8da76d);
                canvas.drawRoundRect(3, 9, 20, 22, 3, 3, paint);
                paint.setColor(GREEN);
                canvas.drawRoundRect(3, 13, 37, 33, 3, 3, paint);
            } else {
                paint.setColor(TILE);
                canvas.drawPath(outline, paint);
                paint.setColor(fileColor(file.type()));
                paint.setStrokeWidth(1.45f);
                paint.setStyle(Paint.Style.STROKE);
                canvas.drawPath(outline, paint);
                canvas.drawLine(23, 4, 23, 13, paint);
                canvas.drawLine(23, 13, 32, 13, paint);
                paint.setStyle(Paint.Style.FILL);
                String name = file.name();
                int dot = name.lastIndexOf('.');
                String extension = dot < 1 ? "" : name.substring(dot + 1).toUpperCase(Locale.ROOT);
                if (extension.length() > 4) extension = extension.substring(0, 4);
                paint.setTextSize(7);
                paint.setTypeface(Typeface.MONOSPACE);
                paint.setTextAlign(Paint.Align.CENTER);
                canvas.drawText(extension, 20, 28, paint);
            }
            canvas.restore();
        }
    }

    private int fileColor(String type) {
        if (type.startsWith("image/")) return 0xffe2b888;
        if (type.startsWith("audio/")) return 0xffc1afe6;
        if (type.startsWith("video/")) return 0xfff0aba7;
        if (type.startsWith("text/")) return 0xffabd5d0;
        return GREEN;
    }

    private final class DrawSurface extends View {
        private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path trail = new Path();

        DrawSurface(Context context) {
            super(context);
            brush.setColor(GREEN);
            brush.setStrokeWidth(dp(5));
            brush.setStrokeCap(Paint.Cap.ROUND);
            brush.setStrokeJoin(Paint.Join.ROUND);
            brush.setStyle(Paint.Style.STROKE);
        }

        @Override protected void onDraw(Canvas canvas) {
            if (points.isEmpty()) return;
            trail.rewind();
            trail.moveTo(points.get(0).x, points.get(0).y);
            for (int i = 1; i < points.size(); i++) trail.lineTo(points.get(i).x, points.get(i).y);
            canvas.drawPath(trail, brush);
        }

        @Override public boolean performClick() {
            return super.performClick();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    points.clear();
                    trace(event.getX(), event.getY());
                    return true;
                case MotionEvent.ACTION_MOVE:
                    for (int i = 0; i < event.getHistorySize(); i++) {
                        trace(event.getHistoricalX(i), event.getHistoricalY(i));
                    }
                    trace(event.getX(), event.getY());
                    return true;
                case MotionEvent.ACTION_UP:
                    trace(event.getX(), event.getY());
                    if (points.size() < 2) performClick();
                    finishStroke();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    points.clear();
                    invalidate();
                    return true;
                default: return true;
            }
        }
    }

}
