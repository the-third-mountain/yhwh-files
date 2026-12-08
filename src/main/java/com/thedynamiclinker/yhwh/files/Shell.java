package com.thedynamiclinker.yhwh.files;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

final class Shell {
    static final List<String> COMMANDS = Arrays.asList(
        "bin", "sh", "#!", "pwd", "cd", "ls", "find", "grep", "list", "icon", "open",
        "mkdir", "touch", "cp", "mv", "rm", "copy", "move"
    );

    interface Display {
        void directory(Storage.Entry folder) throws IOException;
        void start(Boolean icons);
        void add(Storage.Entry file);
        void end();
        void output(String message);
        void open(Storage.Entry file) throws IOException;
        boolean confirmDelete(List<Storage.Entry> files) throws IOException;
        void controls(String action);
    }

    private interface Match {
        void accept(Storage.Entry file) throws IOException;
    }

    private interface Source {
        void stream(Match update) throws IOException;
    }

    private final Storage storage;
    private final Actions actions;
    private final Display display;
    private Storage.Entry directory;

    Shell(Storage storage, Actions actions, Display display, Storage.Entry directory) {
        this.storage = storage;
        this.actions = actions;
        this.display = display;
        this.directory = directory;
    }

    void run(String script) throws IOException {
        execute(script, actions.list(), new HashSet<>());
    }

    void run(Actions.Action action) throws IOException {
        execute(action.script(), actions.list(), new HashSet<>(Collections.singleton(action.id())));
    }

    private void execute(String script, List<Actions.Action> available, Set<String> running) throws IOException {
        for (List<List<String>> commands : parse(script)) {
            Source source = null;
            for (int i = 0; i < commands.size(); i++) {
                List<String> words = commands.get(i);
                String command = words.get(0).toLowerCase(Locale.ROOT);
                List<String> args = words.subList(1, words.size());
                boolean last = i == commands.size() - 1;
                switch (command) {
                    case "ls":
                        generator(source);
                        Storage.Entry target = args.isEmpty() ? directory : storage.resolve(directory, one(args, "ls [folder]"));
                        source = output -> {
                            if (target.folder()) {
                                for (Storage.Entry file : storage.list(target)) output.accept(file);
                            } else output.accept(target);
                        };
                        break;
                    case "find":
                        generator(source);
                        source = find(args);
                        break;
                    case "grep":
                        if (source == null) throw new IOException("Pipe file names into grep.");
                        Source incoming = source;
                        Pattern filter = grep(args);
                        source = output -> incoming.stream(file -> {
                            if (filter.matcher(file.name()).find()) output.accept(file);
                        });
                        break;
                    case "list":
                    case "icon":
                        if (!last) throw new IOException("Put " + command + " at the end of the pipe.");
                        show(source == null ? output -> {
                            for (Storage.Entry file : storage.list(directory)) output.accept(file);
                        } : source, command.equals("icon"));
                        source = null;
                        break;
                    default:
                        if (!last || source != null) throw new IOException(command + " is a separate action.");
                        executeAction(command, args, available, running);
                        break;
                }
            }
            if (source != null) show(source, null);
        }
    }

    private void executeAction(String command, List<String> args, List<Actions.Action> available,
                               Set<String> running) throws IOException {
        switch (command) {
            case "bin":
            case "sh":
            case "#!":
                display.controls(command);
                return;
            case "pwd":
                display.output(directory.path());
                return;
            case "cd":
                Storage.Entry folder = args.isEmpty() ? directory.root()
                    : storage.resolve(directory, one(args, "cd [folder]"));
                if (!folder.folder()) throw new IOException(folder.name() + " is a file.");
                directory = folder;
                display.directory(directory);
                return;
            case "open":
                Storage.Entry file = storage.resolve(directory, one(args, "open file"));
                if (file.folder()) {
                    directory = file;
                    display.directory(file);
                } else display.open(file);
                return;
            case "mkdir":
            case "touch":
                String newPath = one(args, command + " path");
                Storage.Entry parent = storage.resolve(directory, parentPath(newPath));
                String name = basename(newPath);
                storage.create(parent, name, command.equals("mkdir") ? Storage.FOLDER : Storage.mime(name));
                display.directory(directory);
                return;
            case "cp":
            case "copy":
            case "mv":
            case "move":
                transfer(command, args);
                display.directory(directory);
                return;
            case "rm":
                if (args.isEmpty()) throw new IOException("Use rm file.");
                List<Storage.Entry> matches = new ArrayList<>();
                for (String path : args) matches.addAll(expand(path));
                if (display.confirmDelete(matches)) {
                    for (Storage.Entry item : matches) storage.delete(item);
                    display.directory(directory);
                }
                return;
            default:
                Actions.Action alias = null;
                for (Actions.Action action : available) {
                    if (action.named(command)) {
                        alias = action;
                        break;
                    }
                }
                if (alias == null) throw new IOException("No action named " + command + ".");
                if (!args.isEmpty()) throw new IOException("Run " + command + " by itself.");
                if (running.size() >= 32 || !running.add(alias.id())) {
                    throw new IOException("An action calls itself: " + command);
                }
                try {
                    execute(alias.script(), available, running);
                } finally {
                    running.remove(alias.id());
                }
        }
    }

    private void transfer(String command, List<String> args) throws IOException {
        if (args.size() < 2) throw new IOException("Use " + command + " source destination.");
        List<Storage.Entry> files = new ArrayList<>();
        for (int i = 0; i < args.size() - 1; i++) files.addAll(expand(args.get(i)));
        String destination = args.get(args.size() - 1);
        Storage.Entry target;
        String newName = null;
        try {
            target = storage.resolve(directory, destination);
        } catch (IOException error) {
            if (files.size() != 1) throw new IOException("Choose an existing destination folder.");
            target = storage.resolve(directory, parentPath(destination));
            newName = basename(destination);
        }
        if (!target.folder()) throw new IOException(destination + " already exists.");
        for (Storage.Entry file : files) {
            storage.transfer(file, target, newName == null ? file.name() : newName,
                command.equals("mv") || command.equals("move"));
        }
    }

    private Source find(List<String> args) throws IOException {
        String path = ".";
        int offset = 0;
        if (!args.isEmpty() && !args.get(0).startsWith("-")) path = args.get(offset++);
        Pattern filter = null;
        if (offset < args.size()) {
            if (args.size() - offset != 2 || !args.get(offset).equals("-name")) {
                throw new IOException("Use find [folder] [-name pattern].");
            }
            filter = glob(args.get(offset + 1));
        }
        Storage.Entry start = storage.resolve(directory, path);
        Pattern selected = filter;
        return output -> walk(start, selected, output, new HashSet<>());
    }

    private void walk(Storage.Entry file, Pattern filter, Match output, Set<String> visited) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("Search stopped.");
        if (filter == null || filter.matcher(file.name()).matches()) output.accept(file);
        if (!file.folder() || !visited.add(file.key())) return;
        for (Storage.Entry child : storage.list(file)) walk(child, filter, output, visited);
    }

    private List<Storage.Entry> expand(String path) throws IOException {
        String name = basename(path);
        if (!name.contains("*") && !name.contains("?")) return Collections.singletonList(storage.resolve(directory, path));
        Pattern pattern = glob(name);
        List<Storage.Entry> result = new ArrayList<>();
        for (Storage.Entry item : storage.list(storage.resolve(directory, parentPath(path)))) {
            if (pattern.matcher(item.name()).matches()) result.add(item);
        }
        if (result.isEmpty()) throw new IOException("No files match " + path + ".");
        return result;
    }

    private void show(Source files, Boolean icons) throws IOException {
        display.start(icons);
        try {
            files.stream(display::add);
        } finally {
            display.end();
        }
    }

    private static void generator(Source source) throws IOException {
        if (source != null) throw new IOException("Start a new line to list a different folder.");
    }

    private static Pattern grep(List<String> args) throws IOException {
        boolean ignoreCase = args.size() == 2 && args.get(0).equals("-i");
        String expression = one(args.subList(ignoreCase ? 1 : 0, args.size()), "grep [-i] pattern");
        try {
            return Pattern.compile(expression, ignoreCase ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0);
        } catch (PatternSyntaxException error) {
            throw new IOException("Invalid grep pattern.", error);
        }
    }

    private static Pattern glob(String expression) {
        StringBuilder regex = new StringBuilder();
        for (char character : expression.toCharArray()) {
            if (character == '*') regex.append(".*");
            else if (character == '?') regex.append('.');
            else regex.append(Pattern.quote(String.valueOf(character)));
        }
        return Pattern.compile(regex.toString());
    }

    private static String one(List<String> args, String usage) throws IOException {
        if (args.size() != 1) throw new IOException("Use " + usage + ".");
        return args.get(0);
    }

    private static String parentPath(String path) {
        int split = path.lastIndexOf('/');
        return split < 0 ? "." : split == 0 ? "/" : path.substring(0, split);
    }

    private static String basename(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    static String quote(String text) {
        return "'" + text.replace("'", "'\\''") + "'";
    }

    static List<List<List<String>>> parse(String script) throws IOException {
        List<List<List<String>>> statements = new ArrayList<>();
        List<List<String>> pipeline = new ArrayList<>();
        List<String> command = new ArrayList<>();
        StringBuilder word = new StringBuilder();
        char quote = 0;
        boolean started = false;
        for (int i = 0; i <= script.length(); i++) {
            char ch = i == script.length() ? '\n' : script.charAt(i);
            if (i == script.length() && quote != 0) throw new IOException("Close the quote.");
            if (ch == '\\' && quote != '\'') {
                if (++i == script.length()) throw new IOException("Finish the escaped character.");
                word.append(script.charAt(i));
                started = true;
            } else if (quote != 0) {
                if (ch == quote) quote = 0;
                else word.append(ch);
            } else if (ch == '\'' || ch == '"') {
                quote = ch;
                started = true;
            } else {
                boolean comment = ch == '#' && command.isEmpty() && !started
                    && !script.startsWith("#!", i);
                if (comment) {
                    while (i < script.length() && script.charAt(i) != '\n') i++;
                    ch = '\n';
                }
                if (Character.isWhitespace(ch) || ch == '|') {
                    if (started) {
                        command.add(word.toString());
                        word.setLength(0);
                        started = false;
                    }
                    if (ch == '|' || ch == '\n') {
                        if (command.isEmpty() && (ch == '|' || !pipeline.isEmpty())) {
                            throw new IOException("Add a command on each side of a pipe.");
                        }
                        if (!command.isEmpty()) {
                            pipeline.add(command);
                            command = new ArrayList<>();
                        }
                        if (ch == '\n' && !pipeline.isEmpty()) {
                            statements.add(pipeline);
                            pipeline = new ArrayList<>();
                        }
                    }
                } else {
                    word.append(ch);
                    started = true;
                }
            }
        }
        return statements;
    }
}
