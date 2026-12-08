package com.thedynamiclinker.yhwh.files;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Insets;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

final class Gallery extends Dialog {
    private static final int BACKGROUND = 0xff141a16;
    private static final int BAR = 0xff252d32;
    private static final int INK = 0xffe0d3b5;
    private static final int MUTED = 0xffb8b2a4;

    private final Activity activity;
    private final Storage storage;
    private final Comparator<Storage.Entry> order;
    private final Consumer<Storage.Entry> viewed;
    private final Consumer<Storage.Entry> openExternally;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ImageView picture;
    private final TextView title;
    private final TextView position;
    private final Button previous;
    private final Button next;
    private final LinearLayout failure;
    private final ProgressBar progress;

    private List<Storage.Entry> images;
    private Future<?> pending;
    private int selected;
    private int revision;
    private String folderError;

    Gallery(Activity activity, Storage storage, Storage.Entry first, Comparator<Storage.Entry> order,
            Consumer<Storage.Entry> viewed, Consumer<Storage.Entry> openExternally) {
        super(activity, android.R.style.Theme_Material_NoActionBar);
        this.activity = activity;
        setOwnerActivity(activity);
        this.storage = storage;
        this.order = order;
        this.viewed = viewed;
        this.openExternally = openExternally;
        images = Collections.singletonList(first);

        LinearLayout content = new LinearLayout(getContext());
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(BACKGROUND);
        content.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return WindowInsets.CONSUMED;
            }
            return insets;
        });
        setContentView(content);

        LinearLayout header = bar();
        Button close = button("×", "Close image viewer", this::dismiss);
        header.addView(close, new LinearLayout.LayoutParams(dp(56), -1));
        title = text(17, INK);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(0, 0, dp(16), 0);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        header.addView(title, new LinearLayout.LayoutParams(0, -1, 1));
        content.addView(header, new LinearLayout.LayoutParams(-1, dp(56)));

        SwipeSurface canvas = new SwipeSurface();
        picture = new ImageView(getContext());
        picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
        canvas.addView(picture, new FrameLayout.LayoutParams(-1, -1));
        progress = new ProgressBar(getContext());
        progress.setContentDescription("Loading image");
        canvas.addView(progress, new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER));

        failure = new LinearLayout(getContext());
        failure.setOrientation(LinearLayout.VERTICAL);
        failure.setGravity(Gravity.CENTER);
        failure.setPadding(dp(16), dp(8), dp(16), dp(8));
        TextView message = text(16, INK);
        message.setText("Could not display this image.");
        failure.addView(message);
        failure.addView(button("Open with…", "Open with another app", () -> {
            Storage.Entry current = images.get(selected);
            dismiss();
            openExternally.accept(current);
        }));
        canvas.addView(failure, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        content.addView(canvas, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout footer = bar();
        previous = button("‹", "Previous image", () -> step(-1));
        next = button("›", "Next image", () -> step(1));
        position = text(14, MUTED);
        position.setGravity(Gravity.CENTER);
        position.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        footer.addView(previous, new LinearLayout.LayoutParams(dp(64), -1));
        footer.addView(position, new LinearLayout.LayoutParams(0, -1, 1));
        footer.addView(next, new LinearLayout.LayoutParams(dp(64), -1));
        content.addView(footer, new LinearLayout.LayoutParams(-1, dp(52)));
        setCanceledOnTouchOutside(false);
    }

    void open() {
        Window window = getWindow();
        if (window == null) return;
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(BACKGROUND);
        window.setNavigationBarColor(BACKGROUND);
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false);
        show();
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        decode();
        Storage.Entry first = images.get(0);
        if (first.parent() != null) worker.execute(() -> gatherSiblings(first));
    }

    private void gatherSiblings(Storage.Entry first) {
        try {
            List<Storage.Entry> siblings = new ArrayList<>();
            int index = -1;
            for (Storage.Entry entry : storage.list(first.parent())) {
                if (MediaPreview.isImage(entry)) siblings.add(entry);
            }
            siblings.sort(order);
            for (int i = 0; i < siblings.size(); i++) {
                if (siblings.get(i).key().equals(first.key())) {
                    index = i;
                    break;
                }
            }
            if (index < 0) {
                siblings.add(first);
                siblings.sort(order);
                index = siblings.indexOf(first);
            }
            int initial = index;
            activity.runOnUiThread(() -> {
                if (!isShowing()) return;
                images = siblings;
                selected = initial;
                updatePosition();
            });
        } catch (IOException | RuntimeException error) {
            activity.runOnUiThread(() -> {
                if (!isShowing()) return;
                folderError = "Other images in this folder are unavailable.";
                updatePosition();
            });
        }
    }

    private void decode() {
        Storage.Entry entry = images.get(selected);
        int request = ++revision;
        if (pending != null) pending.cancel(true);
        title.setText(entry.name());
        picture.setImageDrawable(null);
        picture.setContentDescription(entry.name());
        failure.setVisibility(View.GONE);
        progress.setVisibility(View.VISIBLE);
        updatePosition();

        int maxSide = Math.min(2400, Math.max(activity.getResources().getDisplayMetrics().widthPixels,
            activity.getResources().getDisplayMetrics().heightPixels));
        pending = worker.submit(() -> {
            Bitmap bitmap;
            try { bitmap = MediaPreview.decodeImage(activity.getContentResolver(), entry, maxSide); }
            catch (IOException | RuntimeException error) { bitmap = null; }
            Bitmap decoded = bitmap;
            activity.runOnUiThread(() -> {
                if (!isShowing() || request != revision) {
                    if (decoded != null) decoded.recycle();
                    return;
                }
                progress.setVisibility(View.GONE);
                if (decoded == null) failure.setVisibility(View.VISIBLE);
                else {
                    picture.setImageBitmap(decoded);
                    viewed.accept(entry);
                }
            });
        });
    }

    private void updatePosition() {
        position.setText(folderError != null ? folderError : (selected + 1) + " / " + images.size());
        previous.setEnabled(selected > 0);
        next.setEnabled(selected + 1 < images.size());
    }

    private void step(int by) {
        int target = selected + by;
        if (target < 0 || target >= images.size()) return;
        selected = target;
        decode();
    }

    @Override public boolean onKeyDown(int code, KeyEvent event) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT -> step(-1);
            case KeyEvent.KEYCODE_DPAD_RIGHT -> step(1);
            case KeyEvent.KEYCODE_ESCAPE -> dismiss();
            default -> { return super.onKeyDown(code, event); }
        }
        return true;
    }

    @Override protected void onStop() {
        revision++;
        worker.shutdownNow();
        picture.setImageDrawable(null);
        super.onStop();
    }

    private LinearLayout bar() {
        LinearLayout bar = new LinearLayout(getContext());
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(BAR);
        return bar;
    }

    private TextView text(int size, int color) {
        TextView text = new TextView(getContext());
        text.setTextSize(size);
        text.setTextColor(color);
        return text;
    }

    private Button button(String label, String description, Runnable action) {
        Button button = new Button(getContext(), null, android.R.attr.borderlessButtonStyle);
        button.setAllCaps(false);
        button.setText(label);
        if (label.length() == 1) button.setTextSize(26);
        button.setContentDescription(description);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private int dp(int value) { return Math.round(value * getContext().getResources().getDisplayMetrics().density); }

    private final class SwipeSurface extends FrameLayout {
        private float startX;
        private float startY;
        private boolean singleTouch;

        SwipeSurface() { super(Gallery.this.getContext()); }

        // Previous and Next buttons provide the accessible alternatives to a swipe.
        @Override @SuppressLint("ClickableViewAccessibility") public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    startX = event.getX();
                    startY = event.getY();
                    singleTouch = true;
                }
                case MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> singleTouch = false;
                case MotionEvent.ACTION_UP -> {
                    float dx = event.getX() - startX;
                    float dy = event.getY() - startY;
                    if (singleTouch && Math.abs(dx) >= dp(48) && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                        step(dx < 0 ? 1 : -1);
                    }
                    singleTouch = false;
                }
                default -> { }
            }
            return true;
        }
    }
}
