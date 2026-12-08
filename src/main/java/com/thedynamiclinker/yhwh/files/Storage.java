package com.thedynamiclinker.yhwh.files;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class Storage {
    static final String FOLDER = Document.MIME_TYPE_DIR;
    private static final String[] COLUMNS = {
        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE
    };

    record Entry(Entry parent, String name, String type, long size, File file, Uri uri, Uri tree) {
        boolean folder() {
            return FOLDER.equals(type);
        }

        Entry root() {
            Entry result = this;
            while (result.parent != null) result = result.parent;
            return result;
        }

        String path() {
            if (parent == null) return "/";
            return parent.parent == null ? "/" + name : parent.path() + "/" + name;
        }

        String key() {
            return file != null ? file.getAbsolutePath()
                : uri.getAuthority() + ":" + DocumentsContract.getDocumentId(uri);
        }
    }

    private final ContentResolver resolver;
    private final File privateFiles;

    Storage(Context context) {
        resolver = context.getContentResolver();
        privateFiles = new File(context.getFilesDir(), "Files");
    }

    Entry privateRoot() throws IOException {
        if (!privateFiles.isDirectory() && !privateFiles.mkdirs()) {
            throw new IOException("Could not open app files.");
        }
        return local(null, privateFiles);
    }

    Entry sharedRoot(Uri tree) throws IOException {
        Uri doc = DocumentsContract.buildDocumentUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree));
        return readShared(null, doc, tree);
    }

    private static Entry local(Entry parent, File file) {
        String type = file.isDirectory() ? FOLDER : mime(file.getName());
        return new Entry(parent, file.getName(), type, file.length(), file, null, null);
    }

    private Entry readShared(Entry parent, Uri document, Uri tree) throws IOException {
        try (Cursor cursor = resolver.query(document, COLUMNS, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) throw new IOException("Folder access expired.");
            return fromRow(parent, cursor, tree);
        }
    }

    private static Entry fromRow(Entry parent, Cursor cursor, Uri tree) {
        Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0));
        String name = cursor.getString(1);
        String type = cursor.getString(2);
        return new Entry(parent, name != null ? name : "Unnamed", type != null ? type : "application/octet-stream",
            cursor.isNull(3) ? -1 : cursor.getLong(3), null, uri, tree);
    }

    List<Entry> list(Entry directory) throws IOException {
        if (!directory.folder()) throw new IOException(directory.name + " is a file.");
        List<Entry> result = new ArrayList<>();
        if (directory.file != null) {
            File[] children = directory.file.listFiles();
            if (children == null) throw new IOException("Could not read " + directory.name + ".");
            for (File child : children) result.add(local(directory, child));
        } else {
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(directory.tree,
                DocumentsContract.getDocumentId(directory.uri));
            try (Cursor cursor = resolver.query(children, COLUMNS, null, null, null)) {
                if (cursor == null) throw new IOException("Could not read " + directory.name + ".");
                while (cursor.moveToNext()) result.add(fromRow(directory, cursor, directory.tree));
            }
        }
        result.sort(Comparator.comparing((Entry file) -> !file.folder())
            .thenComparing(Entry::name, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    Entry resolve(Entry current, String path) throws IOException {
        Entry result = path.startsWith("/") || path.equals("~") || path.startsWith("~/")
            ? current.root() : current;
        if (path.equals("~")) return result;
        if (path.startsWith("~/")) path = path.substring(2);
        for (String name : path.split("/")) {
            if (name.isEmpty() || name.equals(".")) continue;
            if (name.equals("..")) {
                if (result.parent != null) result = result.parent;
                continue;
            }
            Entry child = child(result, name);
            if (child == null) throw new IOException("No such file or folder: " + path);
            result = child;
        }
        return result;
    }

    private Entry child(Entry directory, String name) throws IOException {
        for (Entry item : list(directory)) {
            if (item.name.equals(name)) return item;
        }
        return null;
    }

    Entry create(Entry directory, String name, String type) throws IOException {
        validateName(name);
        checkFree(directory, name);
        if (directory.file != null) {
            File file = new File(directory.file, name);
            if (!(FOLDER.equals(type) ? file.mkdir() : file.createNewFile())) {
                throw new IOException("Could not create " + name + ".");
            }
            return local(directory, file);
        }
        Uri uri = DocumentsContract.createDocument(resolver, directory.uri, type, name);
        if (uri == null) throw new IOException("Could not create " + name + ".");
        return readShared(directory, uri, directory.tree);
    }

    Entry rename(Entry item, String name) throws IOException {
        validateName(name);
        if (item.parent == null) throw new IOException("Choose an item inside the folder.");
        if (item.name.equals(name)) return item;
        checkFree(item.parent, name);
        if (item.file != null) {
            File destination = new File(item.parent.file, name);
            if (!item.file.renameTo(destination)) throw new IOException("Could not rename " + item.name + ".");
            return local(item.parent, destination);
        }
        Uri uri = DocumentsContract.renameDocument(resolver, item.uri, name);
        if (uri == null) throw new IOException("Could not rename " + item.name + ".");
        return readShared(item.parent, uri, item.tree);
    }

    void delete(Entry item) throws IOException {
        if (item.parent == null) throw new IOException("Choose an item inside the folder.");
        if (item.file != null) {
            if (item.folder()) for (Entry child : list(item)) delete(child);
            if (!item.file.delete()) throw new IOException("Could not delete " + item.name + ".");
        } else if (!DocumentsContract.deleteDocument(resolver, item.uri)) {
            throw new IOException("Could not delete " + item.name + ".");
        }
    }

    void transfer(Entry item, Entry folder, String name, boolean move) throws IOException {
        if (item.parent == null) throw new IOException("Choose an item inside the folder.");
        validateName(name);
        if (move && item.parent.key().equals(folder.key())) {
            rename(item, name);
            return;
        }
        for (Entry ancestor = folder; ancestor != null; ancestor = ancestor.parent) {
            if (ancestor.key().equals(item.key())) throw new IOException("A folder cannot contain itself.");
        }
        checkFree(folder, name);
        if (move && item.file != null && folder.file != null
            && item.file.renameTo(new File(folder.file, name))) return;

        copy(item, folder, name);
        if (move) {
            try {
                delete(item);
            } catch (IOException error) {
                throw new IOException("Copied " + item.name + ". The original could not be deleted.", error);
            }
        }
    }

    private void copy(Entry source, Entry folder, String name) throws IOException {
        Entry target = create(folder, name, source.type);
        try {
            if (source.folder()) {
                for (Entry child : list(source)) copy(child, target, child.name);
            } else {
                try (InputStream input = openInput(source); OutputStream output = openOutput(target)) {
                    byte[] bytes = new byte[64 * 1024];
                    int read;
                    while ((read = input.read(bytes)) != -1) output.write(bytes, 0, read);
                }
            }
        } catch (IOException | RuntimeException error) {
            try {
                delete(target);
            } catch (IOException | RuntimeException cleanup) {
                error.addSuppressed(cleanup);
            }
            throw error;
        }
    }

    private InputStream openInput(Entry file) throws IOException {
        InputStream input = file.file != null ? new FileInputStream(file.file) : resolver.openInputStream(file.uri);
        if (input == null) throw new IOException("Could not read " + file.name + ".");
        return input;
    }

    private OutputStream openOutput(Entry file) throws IOException {
        OutputStream output = file.file != null
            ? new FileOutputStream(file.file)
            : resolver.openOutputStream(file.uri, "wt");
        if (output == null) throw new IOException("Could not write " + file.name + ".");
        return output;
    }

    Uri viewUri(Entry item) {
        return item.uri != null ? item.uri : LocalFileProvider.uri(item.file, privateFiles);
    }

    private void checkFree(Entry directory, String name) throws IOException {
        if (child(directory, name) != null) throw new IOException(name + " already exists.");
    }

    private static void validateName(String name) throws IOException {
        if (name.trim().isEmpty() || name.contains("/") || name.indexOf(0) >= 0
            || name.equals(".") || name.equals("..")) {
            throw new IOException("Enter a single file name.");
        }
    }

    static String mime(String name) {
        int dot = name.lastIndexOf('.');
        String type = dot < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(
            name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT));
        return type != null ? type : "application/octet-stream";
    }
}
