package com.thedynamiclinker.yhwh.files;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;

final class Storage {
    static final String FOLDER = Document.MIME_TYPE_DIR;
    private static final String[] COLUMNS = {
        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED
    };

    record Entry(Entry parent, String name, String type, long size, long modified, File file, Uri uri, Uri tree) {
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

        boolean onPhone() {
            return PhoneStorage.root().equals(root().file);
        }

        boolean appRoot() {
            return parent == null && file != null && !onPhone();
        }

        String key() {
            if (file != null) return file.getAbsolutePath();
            String id = DocumentsContract.getDocumentId(uri);
            if ("com.android.externalstorage.documents".equals(uri.getAuthority()) && id.startsWith("primary:")) {
                String path = id.substring("primary:".length());
                return path.isEmpty() ? PhoneStorage.root().getPath() : new File(PhoneStorage.root(), path).getPath();
            }
            return uri.getAuthority() + ":" + id;
        }
    }

    private final Context context;
    private final ContentResolver resolver;
    private final File privateFiles;

    Storage(Context context) {
        this.context = context.getApplicationContext();
        resolver = context.getContentResolver();
        privateFiles = new File(context.getFilesDir(), "Files");
    }

    Entry privateRoot() throws IOException {
        if (!privateFiles.isDirectory() && !privateFiles.mkdirs()) {
            throw new IOException("Could not open app files.");
        }
        return new Entry(null, "App files", FOLDER, -1, privateFiles.lastModified(), privateFiles, null, null);
    }

    Entry phoneRoot() throws IOException {
        if (!PhoneStorage.hasAccess(context)) throw new IOException("Allow phone storage access in Places.");
        File root = PhoneStorage.root();
        if (!PhoneStorage.available() || !root.isDirectory() || !root.canRead()) {
            throw new IOException("Phone storage is unavailable.");
        }
        return new Entry(null, "Phone storage", FOLDER, -1, root.lastModified(), root, null, null);
    }

    Entry sharedRoot(Uri tree) throws IOException {
        Uri doc = DocumentsContract.buildDocumentUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree));
        return readShared(null, doc, tree);
    }

    private static Entry local(Entry parent, File file) {
        String type = file.isDirectory() ? FOLDER : mime(file.getName());
        long size = FOLDER.equals(type) ? -1 : file.length();
        return new Entry(parent, file.getName(), type, size, file.lastModified(), file, null, null);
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
            metadata(cursor, Document.COLUMN_SIZE, -1), metadata(cursor, Document.COLUMN_LAST_MODIFIED, 0),
            null, uri, tree);
    }

    private static long metadata(Cursor cursor, String column, long fallback) {
        int index = cursor.getColumnIndex(column);
        return index < 0 || cursor.isNull(index) ? fallback : cursor.getLong(index);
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

    record Search(List<Entry> entries, boolean limited, boolean incomplete) {}

    Search search(Entry folder, String query, BooleanSupplier cancelled) throws IOException {
        List<Entry> matches = new ArrayList<>();
        ArrayDeque<Entry> pending = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        pending.push(folder);
        boolean incomplete = false;
        int scanned = 0;
        while (!pending.isEmpty()) {
            if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                return new Search(matches, false, true);
            }
            Entry next = pending.pop();
            if (!visited.add(next.key())) continue;
            List<Entry> children;
            try {
                children = list(next);
            } catch (IOException | SecurityException failure) {
                if (next == folder) throw failure;
                incomplete = true;
                continue;
            }
            for (Entry child : children) {
                if (child.name.toLowerCase(Locale.ROOT).contains(query)) matches.add(child);
                if (child.folder()) pending.push(child);
                if (++scanned >= 20_000 || matches.size() >= 1_000) {
                    return new Search(matches, true, incomplete);
                }
            }
        }
        return new Search(matches, false, incomplete);
    }

    Entry restore(Locations.Location location) throws IOException {
        Entry entry;
        if (location.phone()) entry = phoneRoot();
        else entry = location.tree() == null ? privateRoot() : sharedRoot(location.tree());
        for (String name : location.path()) {
            entry = child(entry, name);
            if (entry == null) throw new IOException("This item is no longer available.");
        }
        return entry;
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

    Entry transfer(Entry item, Entry folder, String name, boolean move) throws IOException {
        if (item.parent == null) throw new IOException("Choose an item inside the folder.");
        validateName(name);
        String sourceKey = item.key();
        String targetKey = folder.key();
        if (move && item.parent.key().equals(targetKey)) {
            return rename(item, name);
        }
        if (item.folder() && sourceKey.startsWith("/") && targetKey.startsWith(sourceKey + "/")) {
            throw new IOException("A folder cannot contain itself.");
        }
        for (Entry ancestor = folder; ancestor != null; ancestor = ancestor.parent) {
            if (ancestor.key().equals(item.key())) throw new IOException("A folder cannot contain itself.");
        }
        checkFree(folder, name);
        if (move && item.file != null && folder.file != null) {
            File destination = new File(folder.file, name);
            if (item.file.renameTo(destination)) return local(folder, destination);
        }

        Entry result = copy(item, folder, name, new HashSet<>());
        if (move) {
            try {
                delete(item);
            } catch (IOException error) {
                throw new IOException("Copied " + item.name + ". The original could not be deleted.", error);
            }
        }
        return result;
    }

    private Entry copy(Entry source, Entry folder, String name, Set<String> created) throws IOException {
        if (created.contains(source.key())) throw new IOException("A folder cannot contain itself.");
        Entry target = create(folder, name, source.type);
        created.add(target.key());
        try {
            if (source.folder()) {
                for (Entry child : list(source)) copy(child, target, child.name, created);
            } else {
                try (InputStream input = openInput(source); OutputStream output = openOutput(target)) {
                    write(input, output);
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
        return target;
    }

    void importFile(Uri source, Entry destination) throws IOException {
        String name = "Imported file";
        try (Cursor cursor = resolver.query(source, new String[] { OpenableColumns.DISPLAY_NAME },
            null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) name = cursor.getString(0);
        }
        validateName(name);
        String type = resolver.getType(source);
        try (InputStream input = resolver.openInputStream(source)) {
            if (input == null) throw new IOException("Could not read " + name + ".");
            Entry target = create(destination, availableName(destination, name, false),
                type == null ? mime(name) : type);
            try (OutputStream output = openOutput(target)) {
                write(input, output);
            } catch (IOException | RuntimeException error) {
                try {
                    delete(target);
                } catch (IOException | RuntimeException cleanup) {
                    error.addSuppressed(cleanup);
                }
                throw error;
            }
        }
    }

    String availableName(Entry folder, String name, boolean directory) throws IOException {
        Set<String> names = new HashSet<>();
        for (Entry child : list(folder)) names.add(child.name);
        if (!names.contains(name)) return name;
        int extension = directory ? -1 : name.lastIndexOf('.');
        String stem = extension > 0 ? name.substring(0, extension) : name;
        String suffix = extension > 0 ? name.substring(extension) : "";
        for (int attempt = 2; ; attempt++) {
            String candidate = stem + " (" + attempt + ")" + suffix;
            if (!names.contains(candidate)) return candidate;
        }
    }

    private static void write(InputStream input, OutputStream output) throws IOException {
        byte[] bytes = new byte[64 * 1024];
        int read;
        while ((read = input.read(bytes)) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Copy cancelled.");
            output.write(bytes, 0, read);
        }
    }

    static boolean isText(Entry entry) {
        if (entry.type.startsWith("text/")) return true;
        String name = entry.name.toLowerCase(Locale.ROOT);
        return name.endsWith(".md") || name.endsWith(".markdown") || name.endsWith(".json")
            || name.endsWith(".yaml") || name.endsWith(".yml") || name.endsWith(".toml")
            || name.endsWith(".log") || name.endsWith(".csv");
    }

    String preview(Entry entry) throws IOException {
        int limit = 64 * 1024;
        try (InputStream stream = openInput(entry);
             java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            while (output.size() <= limit) {
                int read = stream.read(buffer, 0, Math.min(buffer.length, limit + 1 - output.size()));
                if (read == -1) break;
                output.write(buffer, 0, read);
            }
            byte[] bytes = output.toByteArray();
            String text = new String(bytes, 0, Math.min(bytes.length, limit), java.nio.charset.StandardCharsets.UTF_8);
            return bytes.length > limit ? text + "\n\n[Preview ends here. Use Open with to read the rest.]" : text;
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
        return item.uri != null ? item.uri : LocalFileProvider.uri(item.file, item.root().file, item.onPhone());
    }

    private void checkFree(Entry directory, String name) throws IOException {
        if (child(directory, name) != null) throw new IOException(name + " already exists.");
    }

    static void validateName(String name) throws IOException {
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
