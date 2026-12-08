package com.thedynamiclinker.yhwh.files;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.util.Size;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

final class MediaPreview {
    private MediaPreview() {}

    static boolean isImage(Storage.Entry file) { return isType(file, "image/"); }

    static boolean isVideo(Storage.Entry file) { return isType(file, "video/"); }

    private static boolean isType(Storage.Entry file, String prefix) {
        return !file.folder() && (file.type().startsWith(prefix)
            || ("application/octet-stream".equals(file.type()) && Storage.mime(file.name()).startsWith(prefix)));
    }

    static Bitmap decodeImage(ContentResolver resolver, Storage.Entry file, int maxSide) throws IOException {
        if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.Source source = file.file() != null
                ? ImageDecoder.createSource(file.file()) : ImageDecoder.createSource(resolver, file.uri());
            return ImageDecoder.decodeBitmap(source, (decoder, info, origin) -> {
                int width = info.getSize().getWidth(), height = info.getSize().getHeight();
                float scale = Math.min(1, (float) maxSide / Math.max(width, height));
                decoder.setTargetSize(Math.max(1, Math.round(width * scale)), Math.max(1, Math.round(height * scale)));
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
        }

        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream input = imageStream(resolver, file)) {
            BitmapFactory.decodeStream(input, null, options);
        }
        int largest = Math.max(options.outWidth, options.outHeight);
        if (largest <= 0 || Thread.currentThread().isInterrupted()) return null;
        String mime = options.outMimeType;
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (largest / options.inSampleSize / 2 >= maxSide) options.inSampleSize *= 2;
        Bitmap bitmap;
        try (InputStream input = imageStream(resolver, file)) {
            bitmap = BitmapFactory.decodeStream(input, null, options);
        }
        if (bitmap == null || !"image/jpeg".equals(mime)) return fit(bitmap, maxSide);
        try (InputStream input = imageStream(resolver, file)) {
            int orientation = new ExifInterface(input).getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            bitmap = orient(bitmap, orientation);
        } catch (IOException ignored) {
            // A JPEG with unreadable EXIF can still be shown.
        }
        return fit(bitmap, maxSide);
    }

    private static InputStream imageStream(ContentResolver resolver, Storage.Entry file) throws IOException {
        InputStream stream = file.file() != null ? new FileInputStream(file.file())
            : resolver.openInputStream(file.uri());
        if (stream == null) throw new IOException("This image could not be read.");
        return stream;
    }

    private static Bitmap orient(Bitmap bitmap, int orientation) {
        Matrix matrix = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1, 1);
            case ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180);
            case ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1, -1);
            case ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90); matrix.postScale(-1, 1); }
            case ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90);
            case ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90); matrix.postScale(-1, 1); }
            case ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90);
            default -> { return bitmap; }
        }
        Bitmap upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), matrix, true);
        if (upright != bitmap) bitmap.recycle();
        return upright;
    }

    static Bitmap decodeVideo(Context context, Storage.Entry file, int maxSide, CancellationSignal cancel) throws IOException {
        if (file.uri() != null && Build.VERSION.SDK_INT >= 29) {
            try {
                return context.getContentResolver().loadThumbnail(file.uri(), new Size(maxSide, maxSide), cancel);
            } catch (IOException ignored) {
                // The provider may supply a readable video without its own thumbnail.
            }
        }
        cancel.throwIfCanceled();
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            if (file.file() != null) {
                retriever.setDataSource(file.file().getAbsolutePath());
                return videoFrame(retriever, maxSide, cancel);
            }
            try (ParcelFileDescriptor descriptor = context.getContentResolver().openFileDescriptor(file.uri(), "r", cancel)) {
                if (descriptor == null) return null;
                retriever.setDataSource(descriptor.getFileDescriptor());
                return videoFrame(retriever, maxSide, cancel);
            }
        } finally {
            retriever.release();
        }
    }

    private static Bitmap videoFrame(MediaMetadataRetriever retriever, int maxSide, CancellationSignal cancel) {
        cancel.throwIfCanceled();
        if (Build.VERSION.SDK_INT >= 27) {
            return retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxSide, maxSide);
        }
        return fit(retriever.getFrameAtTime(), maxSide);
    }

    private static Bitmap fit(Bitmap bitmap, int maxSide) {
        if (bitmap == null) return null;
        float scale = (float) maxSide / Math.max(bitmap.getWidth(), bitmap.getHeight());
        if (scale >= 1) return bitmap;
        Bitmap resized = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(bitmap.getWidth() * scale)),
            Math.max(1, Math.round(bitmap.getHeight() * scale)), true);
        if (resized != bitmap) bitmap.recycle();
        return resized;
    }
}
