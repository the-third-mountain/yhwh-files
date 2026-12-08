package com.thedynamiclinker.yhwh.files;

import android.app.Activity;
import android.app.AlertDialog;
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
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class FilesActivity extends Activity {
    private static final int PICK_FOLDER = 1;
    private static final int INK = 0xffd3c6aa, MUTED = 0xffa59f8a, GREEN = 0xffa7c080;
    private static final int BACKGROUND = 0xff2d353b, BAR = 0xff252d32, TILE = 0xff343f44;
    private static final int LINE = 0xff47565b;

    @FunctionalInterface private interface Operation { void run() throws IOException; }
    @FunctionalInterface private interface ShellAction { void run(Shell shell) throws IOException; }
    @FunctionalInterface private interface Stroke { void draw(float[] shape); }
    @FunctionalInterface private interface NameAction { void save(String name); }

    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final ArrayList<Storage.Entry> files = new ArrayList<>();
    private final ArrayList<PointF> points = new ArrayList<>();
    private SharedPreferences prefs;
    private Storage storage;
    private Actions actions;
    private Storage.Entry directory;
    private Storage.Entry clipboard;
    private boolean cut;
    private boolean icons;
    private boolean busy;
    private boolean ime;
    private boolean rootGrant;
    private boolean filtered;
    private FilesFrame frame;
    private LinearLayout bottom;
    private FrameLayout glass;
    private EditText command;
    private GridView grid;
    private FilesAdapter adapter;
    private TextView pathLabel;
    private TextView folderLabel;
    private TextView empty;
    private Button up;
    private Button viewMode;
    private Stroke completeStroke;
    private Runnable cancelStroke;
    private DrawSurface drawSurface;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BAR);
        getWindow().setNavigationBarColor(BAR);
        if (Build.VERSION.SDK_INT >= 30 && getApplicationInfo().targetSdkVersion >= 35) {
            getWindow().setDecorFitsSystemWindows(false);
        }
        prefs = getSharedPreferences("files", MODE_PRIVATE);
        icons = prefs.getBoolean("icons", false);
        storage = new Storage(this);
        actions = new Actions(getFilesDir());
        buildScreen();
        String grant = prefs.getString("tree", null);
        submit(() -> {
            Storage.Entry start;
            if (grant != null) {
                try {
                    start = storage.sharedRoot(Uri.parse(grant));
                } catch (IOException | SecurityException error) {
                    prefs.edit().remove("tree").apply();
                    start = storage.privateRoot();
                    ui(() -> notice("Choose the folder again to restore access."));
                }
            } else start = storage.privateRoot();
            loadDirectory(start);
        });
    }

    private void buildScreen() {
        frame = new FilesFrame(this);
        frame.setBackgroundColor(BACKGROUND);
        LinearLayout screen = column();
        frame.addView(screen, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(6), dp(4), dp(6), dp(4));
        header.setBackgroundColor(BAR);
        screen.addView(header, new LinearLayout.LayoutParams(-1, dp(60)));
        up = control("‹", "Parent folder", () -> {
            if (directory != null && directory.parent() != null) {
                Storage.Entry parent = directory.parent();
                submit(() -> loadDirectory(parent));
            } else if (filtered && directory != null) {
                Storage.Entry folder = directory;
                submit(() -> loadDirectory(folder));
            }
        });
        up.setTextSize(31);
        header.addView(up, new LinearLayout.LayoutParams(dp(44), -1));
        LinearLayout details = column();
        details.setGravity(Gravity.CENTER_VERTICAL);
        details.setPadding(dp(5), 0, dp(8), 0);
        header.addView(details, new LinearLayout.LayoutParams(0, -1, 1));
        folderLabel = label("Files", 18, INK);
        folderLabel.setTypeface(null, Typeface.BOLD);
        folderLabel.setSingleLine();
        folderLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        details.addView(folderLabel);
        pathLabel = label("/", 12, MUTED);
        pathLabel.setSingleLine();
        pathLabel.setEllipsize(android.text.TextUtils.TruncateAt.START);
        details.addView(pathLabel);
        details.setOnClickListener(v -> chooseFolder());
        details.setContentDescription("Choose storage folder");
        viewMode = control("▦", "Icon view", this::toggleView);
        header.addView(viewMode, new LinearLayout.LayoutParams(dp(47), -1));
        Button more = control("⋮", "File options", this::options);
        header.addView(more, new LinearLayout.LayoutParams(dp(46), -1));

        FrameLayout workspace = new FrameLayout(this);
        screen.addView(workspace, new LinearLayout.LayoutParams(-1, 0, 1));
        grid = new GridView(this);
        grid.setClipToPadding(false);
        grid.setPadding(dp(4), dp(3), dp(4), dp(4));
        grid.setVerticalSpacing(dp(4));
        grid.setHorizontalSpacing(dp(4));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setDrawSelectorOnTop(false);
        grid.setSelector(ripple(0xff495851, 7));
        adapter = new FilesAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> openItem(files.get(position)));
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            itemMenu(files.get(position));
            return true;
        });
        workspace.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout emptyGroup = column();
        emptyGroup.setGravity(Gravity.CENTER);
        empty = label("Empty folder", 17, MUTED);
        emptyGroup.addView(empty);
        Button pick = control("Choose folder", "Choose folder", this::chooseFolder);
        pick.setTextColor(GREEN);
        emptyGroup.addView(pick);
        emptyGroup.setVisibility(View.GONE);
        workspace.addView(emptyGroup, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        grid.setEmptyView(emptyGroup);

        bottom = new LinearLayout(this);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setPadding(dp(6), dp(3), dp(6), dp(3));
        bottom.setBackgroundColor(BAR);
        screen.addView(bottom, new LinearLayout.LayoutParams(-1, dp(58)));
        addBottom("bin", "Actions in bin", this::showBin);
        addBottom("sh", "Type a command", this::showCommand);
        addBottom("𐤔", "Draw a gesture", () -> startDrawing(null, null, null));
        addBottom("+", "New action", () -> editAction(null, "", "", null));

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
            frame.invalidate();
            return insets;
        });
        setContentView(frame);
        setView(icons);
    }

    private void addBottom(String text, String description, Runnable action) {
        Button button = control(text, description, action);
        button.setTypeface(Typeface.MONOSPACE);
        button.setTextSize(text.equals("𐤔") || text.equals("+") ? 27 : 20);
        button.setTextColor(GREEN);
        bottom.addView(button, new LinearLayout.LayoutParams(0, -1, 1));
    }

    private void chooseFolder() {
        if (busy) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        startActivityForResult(intent, PICK_FOLDER);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_FOLDER || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri tree = data.getData();
        try {
            if ((data.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0) {
                getContentResolver().takePersistableUriPermission(tree,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } else {
                getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
        } catch (SecurityException error) {
            notice("This folder is available until you close the app.");
        }
        submit(() -> {
            Storage.Entry folder = storage.sharedRoot(tree);
            loadDirectory(folder);
            boolean persisted = getContentResolver().getPersistedUriPermissions().stream()
                .anyMatch(permission -> permission.getUri().equals(tree) && permission.isReadPermission());
            prefs.edit().putString("tree", persisted ? tree.toString() : null).apply();
        });
    }

    private void loadDirectory(Storage.Entry target) throws IOException {
        List<Storage.Entry> entries = storage.list(target);
        ui(() -> {
            directory = target;
            rootGrant = target.tree() != null;
            filtered = false;
            files.clear();
            files.addAll(entries);
            refreshLocation();
        });
    }

    private void refreshLocation() {
        folderLabel.setText(directory.parent() == null && !rootGrant ? "Files" : directory.name());
        pathLabel.setText(filtered ? directory.path() + " · results" : directory.path());
        up.setTextColor(filtered || directory.parent() != null ? GREEN : MUTED);
        empty.setText(filtered ? "No matches" : "Empty folder");
        adapter.notifyDataSetChanged();
        grid.setSelection(0);
    }

    private void setView(boolean enabled) {
        icons = enabled;
        prefs.edit().putBoolean("icons", enabled).apply();
        grid.setNumColumns(icons ? GridView.AUTO_FIT : 1);
        grid.setColumnWidth(dp(106));
        viewMode.setText(icons ? "≡" : "▦");
        viewMode.setContentDescription(icons ? "List view" : "Icon view");
        adapter.notifyDataSetChanged();
    }

    private void toggleView() { setView(!icons); }

    private void openItem(Storage.Entry file) {
        if (file.folder()) {
            submit(() -> loadDirectory(file));
            return;
        }
        Intent view = new Intent(Intent.ACTION_VIEW);
        view.setDataAndType(storage.viewUri(file), file.type());
        view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(view);
        } catch (android.content.ActivityNotFoundException error) {
            notice("No app can open " + file.name() + ".");
        }
    }

    private void options() {
        if (directory == null || busy) return;
        String[] options = { "Choose folder", "App files", "New folder", "New file", "Paste" };
        new AlertDialog.Builder(this).setItems(options, (dialog, item) -> {
            Storage.Entry here = directory;
            switch (item) {
                case 0: chooseFolder(); break;
                case 1: submit(() -> {
                    loadDirectory(storage.privateRoot());
                    prefs.edit().remove("tree").apply();
                }); break;
                case 2: askName("New folder", "", name -> submit(() -> {
                    storage.create(here, name, Storage.FOLDER);
                    loadDirectory(here);
                })); break;
                case 3: askName("New file", "", name -> submit(() -> {
                    storage.create(here, name, Storage.mime(name));
                    loadDirectory(here);
                })); break;
                case 4: paste(); break;
            }
        }).show();
    }

    private void itemMenu(Storage.Entry file) {
        if (busy) return;
        String[] options = { "Open", "Copy", "Cut", "Rename", "Delete" };
        new AlertDialog.Builder(this).setTitle(file.name()).setItems(options, (dialog, action) -> {
            switch (action) {
                case 0: openItem(file); break;
                case 1: copy(file, false); break;
                case 2: copy(file, true); break;
                case 3: askName("Rename", file.name(), name -> submit(() -> {
                    storage.rename(file, name);
                    loadDirectory(directory);
                })); break;
                case 4: submit(() -> {
                    if (confirmDelete(java.util.Collections.singletonList(file))) {
                        storage.delete(file);
                        loadDirectory(directory);
                    }
                }); break;
            }
        }).show();
    }

    private void copy(Storage.Entry file, boolean move) {
        clipboard = file;
        cut = move;
        notice(move ? "Cut " + file.name() : "Copied " + file.name());
    }

    private void paste() {
        Storage.Entry from = clipboard;
        Storage.Entry to = directory;
        boolean move = cut;
        if (from == null || to == null) {
            notice("Copy a file or folder first.");
            return;
        }
        submit(() -> {
            storage.transfer(from, to, from.name(), move);
            if (move) ui(() -> clipboard = null);
            loadDirectory(to);
        });
    }

    private void askName(String title, String value, NameAction action) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setText(value);
        field.setHint("Name");
        field.selectAll();
        FrameLayout form = new FrameLayout(this);
        form.setPadding(dp(20), dp(10), dp(20), 0);
        form.addView(field, new FrameLayout.LayoutParams(-1, -2));
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(title).setView(form).setNegativeButton("Cancel", null)
            .setPositiveButton("Save", (ignored, ignoredButton) -> action.save(field.getText().toString().trim()))
            .create();
        dialog.show();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        field.requestFocus();
    }

    private void showBin() {
        closeGlass(false);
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
                    run.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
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
                    command.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
                    command.setTypeface(Typeface.MONOSPACE);
                    list.addView(command, new LinearLayout.LayoutParams(-1, dp(44)));
                }
                dialog.show();
            });
        });
    }

    private void editAction(Actions.Action previous, String names, String script, float[] mark) {
        closeGlass(false);
        LinearLayout form = column();
        form.setPadding(dp(20), dp(2), dp(20), dp(4));
        EditText name = input(mark == null ? "Name or short aliases" : "Optional typed names", names);
        name.setSingleLine(true);
        EditText body = input("cd '/Folder'", script);
        body.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        body.setTypeface(Typeface.MONOSPACE);
        body.setGravity(Gravity.TOP | Gravity.LEFT);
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
                    () -> editAction(previous, savedNames, savedScript, mark), null);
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
        closeGlass(false);
        if (busy) return;
        glass = new FrameLayout(this);
        glass.setBackgroundColor(0x51252d32);
        glass.setClickable(true);
        frame.addView(glass, new FrameLayout.LayoutParams(-1, -1));

        Button close = control("×", "Close command", () -> closeGlass(false));
        FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(dp(46), dp(46), Gravity.TOP | Gravity.RIGHT);
        corner.setMargins(0, dp(4), dp(5), 0);
        glass.addView(close, corner);
        LinearLayout writing = column();
        writing.setPadding(dp(18), dp(14), dp(18), 0);
        FrameLayout.LayoutParams field = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        field.topMargin = dp(52);
        glass.addView(writing, field);

        LinearLayout prompt = new LinearLayout(this);
        prompt.setGravity(Gravity.CENTER_VERTICAL);
        writing.addView(prompt, new LinearLayout.LayoutParams(-1, -2));
        TextView dollar = label("$", 32, GREEN);
        dollar.setTypeface(Typeface.MONOSPACE);
        prompt.addView(dollar, new LinearLayout.LayoutParams(dp(34), -2));
        command = input("command", initial);
        command.setTypeface(Typeface.MONOSPACE);
        command.setTextSize(43);
        command.setTextColor(INK);
        command.setHintTextColor(0x99d3c6aa);
        command.setShadowLayer(dp(6), 0, 0, BACKGROUND);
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

    private void startDrawing(Stroke done, Runnable cancel, PointF start) {
        closeGlass(false);
        if (busy) return;
        completeStroke = done == null ? this::recognize : done;
        cancelStroke = cancel;
        points.clear();
        if (start != null) points.add(start);
        glass = new FrameLayout(this);
        glass.setBackgroundColor(0x34252d32);
        drawSurface = new DrawSurface(this);
        drawSurface.setContentDescription("Gesture drawing surface");
        glass.addView(drawSurface, new FrameLayout.LayoutParams(-1, -1));
        Button close = control("×", "Close gesture", () -> closeGlass(true));
        FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(dp(46), dp(46), Gravity.TOP | Gravity.RIGHT);
        corner.setMargins(0, dp(4), dp(5), 0);
        glass.addView(close, corner);
        frame.addView(glass, new FrameLayout.LayoutParams(-1, -1));
        frame.invalidate();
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
        closeGlass(false);
        next.draw(gesture);
    }

    private void recognize(float[] gesture) {
        try {
            Gesture.Match match = Gesture.match(gesture, actions.list());
            if (match.ambiguous()) notice("Two gestures match. Try again.");
            else if (match.action() == null) notice("No matching gesture. Train one with +.");
            else runShell(shell -> shell.run(match.action()));
        } catch (IOException error) {
            notice(error.getMessage());
        }
    }

    private void closeGlass(boolean cancelled) {
        if (glass == null) return;
        if (command != null) keyboard().hideSoftInputFromWindow(command.getWindowToken(), 0);
        Runnable back = cancelStroke;
        frame.removeView(glass);
        glass = null;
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
        closeGlass(false);
        Storage.Entry here = directory;
        if (here == null) return;
        Output output = new Output();
        submit(() -> action.run(new Shell(storage, actions, output, here)), output::openControl);
    }

    private boolean confirmDelete(List<Storage.Entry> items) throws IOException {
        CompletableFuture<Boolean> answer = new CompletableFuture<>();
        ui(() -> new AlertDialog.Builder(this)
            .setMessage(items.size() == 1 ? "Delete " + items.get(0).name() + "?" : "Delete " + items.size() + " items?")
            .setNegativeButton("Cancel", (dialog, which) -> answer.complete(false))
            .setPositiveButton("Delete", (dialog, which) -> answer.complete(true))
            .setOnCancelListener(dialog -> answer.complete(false)).show());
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
                filtered = true;
                files.clear();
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
                files.addAll(batch);
                adapter.notifyDataSetChanged();
            });
        }

        @Override public void output(String message) { ui(() -> notice(message)); }
        @Override public void open(Storage.Entry file) { ui(() -> openItem(file)); }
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
                    if (finished) complete.run();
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
        if (glass == null && event.getAction() == KeyEvent.ACTION_DOWN) {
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
                    copy(files.get(selected), event.getKeyCode() == KeyEvent.KEYCODE_X);
                    return true;
                }
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN && !grid.hasFocus() && !files.isEmpty()) {
                grid.requestFocus();
                grid.setSelection(0);
                return true;
            }
        }
        if (glass != null && event.getAction() == KeyEvent.ACTION_DOWN && event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE) {
            closeGlass(true);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override @SuppressWarnings("deprecation") public void onBackPressed() {
        if (glass != null) closeGlass(true);
        else if (filtered && directory != null) submit(() -> loadDirectory(directory));
        else if (directory != null && directory.parent() != null) {
            Storage.Entry parent = directory.parent();
            submit(() -> loadDirectory(parent));
        } else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        work.shutdownNow();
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
        button.setContentDescription(description);
        button.setAllCaps(false);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(5), 0, dp(5), 0);
        button.setTextColor(INK);
        button.setTextSize(15);
        button.setBackground(ripple(Color.TRANSPARENT, 8));
        button.setOnClickListener(view -> action.run());
        return button;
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
            Storage.Entry item = getItem(position);
            boolean card = icons;
            LinearLayout row = recycled instanceof LinearLayout && card == (((LinearLayout) recycled).getOrientation() == LinearLayout.VERTICAL)
                ? (LinearLayout) recycled : fileRow(card);
            FileGlyph glyph = (FileGlyph) row.getChildAt(0);
            glyph.file = item;
            glyph.invalidate();
            LinearLayout names = (LinearLayout) row.getChildAt(1);
            TextView filename = (TextView) names.getChildAt(0);
            TextView kind = (TextView) names.getChildAt(1);
            filename.setText(item.name());
            String detail = item.folder() ? "Folder" : size(item.size());
            kind.setText(detail);
            row.setContentDescription(item.name() + (item.folder() ? ", folder" : ", file"));
            return row;
        }

        private LinearLayout fileRow(boolean card) {
            LinearLayout row = new LinearLayout(FilesActivity.this);
            row.setOrientation(card ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            row.setGravity(card ? Gravity.CENTER_HORIZONTAL : Gravity.CENTER_VERTICAL);
            row.setPadding(dp(card ? 5 : 10), dp(7), dp(card ? 5 : 12), dp(7));
            row.setLayoutParams(new AbsListView.LayoutParams(-1, dp(card ? 108 : 58)));
            if (card) row.setBackground(ripple(TILE, 7));
            row.addView(new FileGlyph(FilesActivity.this),
                new LinearLayout.LayoutParams(dp(card ? 44 : 34), dp(card ? 43 : 34)));
            LinearLayout names = column();
            names.setGravity(card ? Gravity.CENTER_HORIZONTAL : Gravity.CENTER_VERTICAL);
            names.setPadding(dp(card ? 2 : 12), dp(card ? 3 : 0), 0, 0);
            row.addView(names, new LinearLayout.LayoutParams(card ? -1 : 0, -1, card ? 0 : 1));
            TextView name = label("", card ? 14 : 16, INK);
            name.setMaxLines(card ? 2 : 1);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if (card) name.setGravity(Gravity.CENTER);
            names.addView(name, new LinearLayout.LayoutParams(-1, -2));
            TextView detail = label("", 11, MUTED);
            if (card) detail.setGravity(Gravity.CENTER);
            names.addView(detail, new LinearLayout.LayoutParams(-1, -2));
            return row;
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
            if (file.folder()) {
                paint.setColor(0xff737e50);
                canvas.drawRoundRect(3, 9, 20, 22, 3, 3, paint);
                paint.setColor(GREEN);
                canvas.drawRoundRect(3, 13, 37, 33, 3, 3, paint);
                paint.setColor(0xffb2c890);
                canvas.drawRoundRect(3, 15, 37, 32, 2, 2, paint);
            } else {
                paint.setColor(0xff536966);
                canvas.drawPath(outline, paint);
                paint.setColor(0xff83c092);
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

    private final class FilesFrame extends FrameLayout {
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private PointF start;
        private boolean drawingFromCenter;

        FilesFrame(Context context) {
            super(context);
            dot.setColor(0x55a7c080);
            dot.setStyle(Paint.Style.STROKE);
            dot.setStrokeWidth(dp(1));
        }

        private float centerX() { return (getWidth() + getPaddingLeft() - getPaddingRight()) / 2f; }
        private float centerY() { return (getHeight() + getPaddingTop() - getPaddingBottom()) / 2f; }

        @Override protected void dispatchDraw(Canvas canvas) {
            super.dispatchDraw(canvas);
            if (glass == null && !ime) canvas.drawCircle(centerX(), centerY(), dp(8), dot);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            float x = event.getX(), y = event.getY();
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    start = glass == null && !ime && !busy
                        && PointF.length(x - centerX(), y - centerY()) <= dp(20)
                        ? new PointF(x, y) : null;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (start != null && PointF.length(x - start.x, y - start.y) >= dp(11)) {
                        MotionEvent cancel = MotionEvent.obtain(event);
                        cancel.setAction(MotionEvent.ACTION_CANCEL);
                        super.dispatchTouchEvent(cancel);
                        cancel.recycle();
                        startDrawing(null, null,
                            new PointF(start.x - getPaddingLeft(), start.y - getPaddingTop()));
                        drawingFromCenter = true;
                        start = null;
                    }
                    if (drawingFromCenter) {
                        trace(x - getPaddingLeft(), y - getPaddingTop());
                        return true;
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    start = null;
                    if (drawingFromCenter) {
                        drawingFromCenter = false;
                        trace(x - getPaddingLeft(), y - getPaddingTop());
                        finishStroke();
                        return true;
                    }
                    break;
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_POINTER_DOWN:
                    start = null;
                    if (drawingFromCenter) {
                        drawingFromCenter = false;
                        closeGlass(false);
                        return true;
                    }
                    break;
            }
            return super.dispatchTouchEvent(event);
        }
    }
}
