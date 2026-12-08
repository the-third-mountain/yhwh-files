package com.thedynamiclinker.yhwh.files;

import android.util.AtomicFile;
import org.json.JSONArray;
import org.json.JSONException;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class Actions {
    private static final String NAMES = "# names ";
    private static final String MARK = "# mark ";

    record Action(String name, List<String> names, String script, float[] mark) {
        boolean named(String value) {
            return names.contains(value.toLowerCase(Locale.ROOT));
        }
    }

    private final File bin;

    Actions(File appDirectory) {
        bin = new File(appDirectory, "bin");
    }

    List<Action> list() throws IOException {
        if (!bin.isDirectory() && !bin.mkdirs()) throw new IOException("Could not open bin.");
        File[] scripts = bin.listFiles(file -> file.isFile() && validName(file.getName()));
        if (scripts == null) throw new IOException("Could not open bin.");
        Arrays.sort(scripts, Comparator.comparing(File::getName));
        List<Action> result = new ArrayList<>();
        for (File file : scripts) result.add(read(file.getName()));
        return result;
    }

    Action read(String name) throws IOException {
        String content = new String(new AtomicFile(new File(bin, name)).readFully(), StandardCharsets.UTF_8);
        if (!content.startsWith(NAMES)) return new Action(name, java.util.Collections.singletonList(name), content, null);
        String[] lines = content.split("\n", 3);
        if (lines.length != 3 || !lines[1].startsWith(MARK)) {
            throw new IOException("Invalid action file in bin: " + name);
        }
        float[] mark = null;
        try {
            JSONArray values = new JSONArray(lines[1].substring(MARK.length()));
            if (values.length() == Gesture.SAMPLES * 2) {
                mark = new float[values.length()];
                for (int i = 0; i < mark.length; i++) mark[i] = (float) values.getDouble(i);
            }
        } catch (JSONException error) {
            throw new IOException("Invalid gesture in bin: " + name, error);
        }
        return new Action(name, Arrays.asList(lines[0].substring(NAMES.length()).split(" ")), lines[2], mark);
    }

    void save(String previousName, String namesText, String script, float[] mark) throws IOException {
        Set<String> names = new LinkedHashSet<>();
        for (String part : namesText.trim().split("[,\\s]+")) {
            String name = part.toLowerCase(Locale.ROOT);
            if (!validName(name)) throw new IOException("Use one word for each name, like go or movies.");
            if (Shell.COMMANDS.contains(name)) throw new IOException(name + " is already a command.");
            names.add(name);
        }
        if (script.trim().isEmpty()) throw new IOException("Enter an action.");
        Shell.parse(script);
        for (Action item : list()) {
            if (item.name.equals(previousName)) continue;
            for (String name : names) if (item.named(name)) throw new IOException(name + " is already in bin.");
        }
        JSONArray gesture = new JSONArray();
        if (mark != null) {
            for (float value : mark) {
                try {
                    gesture.put((double) value);
                } catch (JSONException error) {
                    throw new IOException("Invalid gesture.", error);
                }
            }
        }
        String name = names.iterator().next();
        AtomicFile file = new AtomicFile(new File(bin, name));
        byte[] content = (NAMES + String.join(" ", names) + "\n" + MARK + gesture + "\n"
            + script.trim() + "\n").getBytes(StandardCharsets.UTF_8);
        FileOutputStream out = file.startWrite();
        try {
            out.write(content);
            file.finishWrite(out);
        } catch (IOException | RuntimeException error) {
            file.failWrite(out);
            throw error;
        }
        if (previousName != null && !previousName.equals(name)) remove(previousName);
    }

    void remove(String name) {
        if (validName(name)) new AtomicFile(new File(bin, name)).delete();
    }

    static boolean validName(String name) {
        return name.matches("[\\p{L}\\p{N}][\\p{L}\\p{N}_-]{0,63}");
    }
}
