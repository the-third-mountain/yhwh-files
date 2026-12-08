package com.thedynamiclinker.yhwh.files;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import java.io.IOException;
import java.util.Optional;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class Thumbnails {
    record Key(String file, long modified, long bytes, int pixels) {
        static Key from(Storage.Entry file, int pixels) {
            return new Key(file.key(), file.modified(), file.size(), pixels);
        }
    }

    final class Request {
        private final CancellationSignal signal = new CancellationSignal();
        private FutureTask<Void> task;

        void cancel() {
            task.cancel(true);
            workers.remove(task);
            signal.cancel();
        }
    }

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
        2, 2, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
    private final LruCache<Key, Optional<Bitmap>> cache = new LruCache<>(12 * 1024 * 1024) {
        @Override protected int sizeOf(Key key, Optional<Bitmap> bitmap) {
            return bitmap.map(value -> Math.max(256, value.getAllocationByteCount())).orElse(256);
        }
    };
    private boolean closed;

    Thumbnails(Context context) {
        this.context = context.getApplicationContext();
    }

    Request load(Storage.Entry file, Key key, Consumer<Bitmap> result) {
        if (closed) return null;
        Optional<Bitmap> cached = cache.get(key);
        if (cached != null) {
            result.accept(cached.orElse(null));
            return null;
        }

        Request request = new Request();
        request.task = new FutureTask<>(() -> {
            Bitmap bitmap = read(file, key.pixels(), request.signal);
            main.post(() -> {
                if (closed || request.task.isCancelled()) return;
                cache.put(key, Optional.ofNullable(bitmap));
                result.accept(bitmap);
            });
            return null;
        });
        workers.execute(request.task);
        return request;
    }

    private Bitmap read(Storage.Entry file, int pixels, CancellationSignal signal) {
        try {
            if (MediaPreview.isVideo(file)) return MediaPreview.decodeVideo(context, file, pixels, signal);
            return MediaPreview.decodeImage(context.getContentResolver(), file, pixels);
        } catch (IOException | RuntimeException error) {
            // Corrupt files and unsupported codecs keep their ordinary file icon.
            return null;
        }
    }

    void close() {
        closed = true;
        workers.shutdownNow();
        cache.evictAll();
    }
}
