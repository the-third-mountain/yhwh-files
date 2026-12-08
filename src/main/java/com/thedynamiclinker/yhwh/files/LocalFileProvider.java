package com.thedynamiclinker.yhwh.files;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;

public final class LocalFileProvider extends ContentProvider {
    static final String AUTHORITY = "com.thedynamiclinker.yhwh.files.open";

    static Uri uri(File file, File root, boolean phone) {
        Uri.Builder builder = new Uri.Builder().scheme("content").authority(AUTHORITY);
        if (phone) builder.appendPath("phone");
        return builder.appendPath(file.getAbsolutePath().substring(root.getAbsolutePath().length() + 1)).build();
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        try {
            List<String> segments = uri.getPathSegments();
            File root;
            if (segments.size() == 1) root = new File(getContext().getFilesDir(), "Files");
            else if (segments.size() == 2 && segments.get(0).equals("phone") && PhoneStorage.hasAccess(getContext())) {
                root = PhoneStorage.root();
            } else throw new FileNotFoundException();
            root = root.getCanonicalFile();
            String path = uri.getLastPathSegment();
            File file = new File(root, path).getCanonicalFile();
            if (!file.getPath().startsWith(root.getPath() + File.separator) || !file.isFile()) {
                throw new FileNotFoundException();
            }
            return file;
        } catch (IOException error) {
            throw new FileNotFoundException("File is unavailable.");
        }
    }

    @Override public boolean onCreate() { return true; }

    @Override public String getType(Uri uri) {
        try {
            return Storage.mime(resolve(uri).getName());
        } catch (FileNotFoundException error) {
            return null;
        }
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        String[] columns = projection == null
            ? new String[] { OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE } : projection;
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        try {
            File file = resolve(uri);
            MatrixCursor.RowBuilder row = cursor.newRow();
            for (String column : columns) {
                row.add(column.equals(OpenableColumns.DISPLAY_NAME) ? file.getName()
                    : column.equals(OpenableColumns.SIZE) ? file.length() : null);
            }
        } catch (FileNotFoundException ignored) {
            return cursor;
        }
        return cursor;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!mode.equals("r")) throw new FileNotFoundException("Read access only.");
        return ParcelFileDescriptor.open(resolve(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
