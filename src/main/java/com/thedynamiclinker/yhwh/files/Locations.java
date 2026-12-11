package com.thedynamiclinker.yhwh.files;

import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

final class Locations {
    static final String SAVED = "saved_places";
    static final String RECENT = "recent_files";
    private static final String LAST = "last_folder";

    record Location(Uri tree, List<String> path, String title, boolean phone) {
        static Location from(Storage.Entry entry) {
            ArrayDeque<String> path = new ArrayDeque<>();
            for (Storage.Entry next = entry; next.parent() != null; next = next.parent()) {
                path.addFirst(next.name());
            }
            return new Location(entry.tree(), new ArrayList<>(path), entry.root().name(),
                entry.onPhone());
        }

        String name() { return path.isEmpty() ? title : path.get(path.size() - 1); }

        String detail() {
            if (path.size() < 2) return title;
            return title + " / " + String.join(" / ", path.subList(0, path.size() - 1));
        }

        boolean samePath(Location other) {
            return phone == other.phone && java.util.Objects.equals(tree, other.tree) && path.equals(other.path);
        }

        boolean inside(Location folder) {
            return phone == folder.phone && java.util.Objects.equals(tree, folder.tree)
                && path.size() >= folder.path.size() && path.subList(0, folder.path.size()).equals(folder.path);
        }

        Location remap(Location original, Location target) {
            if (!inside(original)) return this;
            List<String> destination = new ArrayList<>(target.path);
            destination.addAll(path.subList(original.path.size(), path.size()));
            return new Location(target.tree, destination, target.title, target.phone);
        }

        JSONObject toJson() throws JSONException {
            JSONObject json = new JSONObject();
            if (tree != null) json.put("tree", tree.toString());
            if (phone) json.put("phone", true);
            json.put("path", new JSONArray(path));
            json.put("title", title);
            return json;
        }

        static Location fromJson(JSONObject json) throws JSONException {
            JSONArray input = json.getJSONArray("path");
            List<String> path = new ArrayList<>();
            for (int i = 0; i < input.length(); i++) path.add(input.getString(i));
            return new Location(json.has("tree") ? Uri.parse(json.getString("tree")) : null,
                path, json.getString("title"), json.optBoolean("phone"));
        }
    }

    private final SharedPreferences prefs;

    Locations(SharedPreferences prefs) { this.prefs = prefs; }

    Location lastFolder() {
        try {
            return Location.fromJson(new JSONObject(prefs.getString(LAST, "")));
        } catch (JSONException error) {
            return null;
        }
    }

    void rememberFolder(Location entry) {
        try {
            prefs.edit().putString(LAST, entry.toJson().toString()).apply();
        } catch (JSONException error) {
            throw new IllegalStateException(error);
        }
    }

    List<Location> read(String key) {
        List<Location> result = new ArrayList<>();
        try {
            JSONArray input = new JSONArray(prefs.getString(key, "[]"));
            for (int i = 0; i < input.length(); i++) result.add(Location.fromJson(input.getJSONObject(i)));
        } catch (JSONException ignored) {
            // Keep any entries already decoded.
        }
        return result;
    }

    void add(String key, Location value) {
        List<Location> locations = read(key);
        locations.removeIf(value::samePath);
        locations.add(0, value);
        if (key.equals(RECENT) && locations.size() > 30) locations.remove(locations.size() - 1);
        save(key, locations);
    }

    void remove(String key, Location value) {
        List<Location> locations = read(key);
        locations.removeIf(value::samePath);
        save(key, locations);
    }

    void move(Location original, Location target) {
        for (String key : new String[] { SAVED, RECENT }) {
            List<Location> entries = read(key);
            for (int i = 0; i < entries.size(); i++) {
                entries.set(i, entries.get(i).remap(original, target));
            }
            save(key, entries);
        }
    }

    void removeTree(Location deleted) {
        for (String key : new String[] { SAVED, RECENT }) {
            List<Location> entries = read(key);
            entries.removeIf(current -> current.inside(deleted));
            save(key, entries);
        }
    }

    private void save(String key, List<Location> locations) {
        try {
            JSONArray output = new JSONArray();
            for (Location location : locations) output.put(location.toJson());
            prefs.edit().putString(key, output.toString()).apply();
        } catch (JSONException error) {
            throw new IllegalStateException(error);
        }
    }
}
