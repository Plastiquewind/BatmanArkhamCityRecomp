package com.arkhamrecomp.port;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The launcher's graphics choices in [SystemSettings] of the game's settings files, and the way back.
 *
 *  Before a value is replaced for the first time, the one the game had is written to a record beside the settings
 *  folder. A key the player's choice no longer sets gets that value back, so "Game default" and a change from one
 *  preset to another leave nothing behind. The record is written before the settings and trimmed after them: a start
 *  that dies between the two still knows the original values. */
final class GraphicsRecord {
    static final String SECTION = "SystemSettings";
    /** Texture groups of the 3D world. Menu, light map, shadow map, sky and render target groups are never touched. */
    private static final Pattern TEXTURES = Pattern.compile(
        "TEXTUREGROUP_(World|WorldNormalMap|WorldSpecular|World_Hi|WorldNormalMap_Hi|WorldSpecular_Hi|Character|CharacterNormalMap"
        + "|CharacterSpecular|Weapon|WeaponNormalMap|WeaponSpecular|Vehicle|VehicleNormalMap|VehicleSpecular)");
    private static final Pattern LARGEST = Pattern.compile("MaxLODSize=(\\d+)");
    private static final Pattern SMALLEST = Pattern.compile("MinLODSize=(\\d+)");
    /** In the record: the file had no such key. */
    private static final String ABSENT = "absent", VALUE = "value:";

    private final File config, record;
    private final String main, user;
    private final Map<String, String> shipped;
    private final List<Map<String, String>> earlier;

    /** main: the file the game reads; user: the layer it merges in when it writes that file anew, or null; shipped: the
     *  game's own defaults; earlier: the presets of builds that kept no record. */
    GraphicsRecord(File config, File record, String main, String user, Map<String, String> shipped, List<Map<String, String>> earlier) {
        this.config = config;
        this.record = record;
        this.main = main;
        this.user = user;
        this.shipped = shipped;
        this.earlier = earlier;
    }

    /** Sets the wanted values and gives every other recorded key its original value back. textureDivisor: 1 leaves the
     *  texture sizes, 2 halves and 4 quarters the largest size of the world's textures. Returns how many files changed. */
    int apply(Map<String, String> wanted, int textureDivisor) throws IOException {
        Properties saved = load();
        Map<String, String> before = new LinkedHashMap<>();
        for (String name : user == null ? new String[]{main} : new String[]{main, user}) {
            File file = new File(config, name);
            if (file.isFile()) before.put(name, read(file));
            else saved.keySet().removeIf(key -> key.toString().startsWith(name + "|"));
        }
        if (!record.isFile() && before.containsKey(user)) adopt(before, saved);
        Map<String, Map<String, String>> values = new LinkedHashMap<>();
        for (Map.Entry<String, String> file : before.entrySet()) {
            Map<String, String> present = section(file.getValue()), set = new LinkedHashMap<>(wanted);
            if (file.getKey().equals(main) && textureDivisor > 1)
                for (Map.Entry<String, String> group : present.entrySet())
                    if (TEXTURES.matcher(group.getKey()).matches()) {
                        String original = saved.getProperty(main + "|" + group.getKey(), VALUE + group.getValue());
                        set.put(group.getKey(), smaller(original.substring(VALUE.length()), textureDivisor));
                    }
            values.put(file.getKey(), set);
        }
        /* The game may have written its file anew with the layer's values in it: then those are not its own. */
        for (String key : wanted.keySet())
            if (before.containsKey(main) && !saved.containsKey(main + "|" + key) && user != null
                && saved.containsKey(user + "|" + key) && shipped.containsKey(key))
                saved.setProperty(main + "|" + key, VALUE + shipped.get(key));
        for (Map.Entry<String, Map<String, String>> file : values.entrySet()) {
            Map<String, String> present = section(before.get(file.getKey()));
            for (String key : file.getValue().keySet())
                if (!saved.containsKey(file.getKey() + "|" + key))
                    saved.setProperty(file.getKey() + "|" + key, present.containsKey(key) ? VALUE + present.get(key) : ABSENT);
        }
        store(saved);
        int changed = 0;
        List<String> restored = new ArrayList<>();
        for (Map.Entry<String, String> file : before.entrySet()) {
            Map<String, String> set = new LinkedHashMap<>(values.get(file.getKey()));
            for (String entry : saved.stringPropertyNames()) {
                String key = entry.substring(entry.indexOf('|') + 1);
                if (!entry.startsWith(file.getKey() + "|") || set.containsKey(key)) continue;
                String original = saved.getProperty(entry);
                set.put(key, original.startsWith(VALUE) ? original.substring(VALUE.length()) : null);
                restored.add(entry);
            }
            String after = put(file.getValue(), set);
            if (after.equals(file.getValue())) continue;
            write(new File(config, file.getKey()), after);
            ++changed;
        }
        for (String entry : restored) saved.remove(entry);
        store(saved);
        return changed;
    }

    /** Builds without a record put a whole preset into the user layer, which otherwise has none of these keys: the
     *  values found there are the port's, so the originals are the shipped ones. */
    private void adopt(Map<String, String> before, Properties saved) {
        Map<String, String> present = section(before.get(user));
        for (Map<String, String> preset : earlier) {
            boolean same = true;
            for (Map.Entry<String, String> value : preset.entrySet())
                same &= value.getValue().equalsIgnoreCase(present.get(value.getKey()));
            if (!same) continue;
            for (String key : preset.keySet()) {
                saved.setProperty(user + "|" + key, ABSENT);
                if (before.containsKey(main) && shipped.containsKey(key)) saved.setProperty(main + "|" + key, VALUE + shipped.get(key));
            }
            return;
        }
    }

    static String smaller(String group, int divisor) {
        Matcher largest = LARGEST.matcher(group);
        if (!largest.find()) return group;
        int size = Math.max(64, Integer.parseInt(largest.group(1)) / divisor);
        size = Math.min(size, Integer.parseInt(largest.group(1)));
        String result = largest.replaceFirst("MaxLODSize=" + size);
        Matcher smallest = SMALLEST.matcher(result);
        return smallest.find() && Integer.parseInt(smallest.group(1)) > size ? smallest.replaceFirst("MinLODSize=" + size) : result;
    }

    /** Without the byte order mark, which a first line keeps. */
    private static String trim(String line) {
        return (line.startsWith("\uFEFF") ? line.substring(1) : line).trim();
    }

    /** The section's keys and values; of a key that is there twice, the last, which is the one the game uses. */
    static Map<String, String> section(String text) {
        Map<String, String> result = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        boolean active = false;
        for (String line : text.split("\r?\n")) {
            String trimmed = trim(line);
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) active = trimmed.equalsIgnoreCase("[" + SECTION + "]");
            int equals = trimmed.indexOf('=');
            if (active && equals > 0 && !trimmed.startsWith(";")) result.put(trimmed.substring(0, equals).trim(), trimmed.substring(equals + 1).trim());
        }
        return result;
    }

    /** The text with these keys set wherever the section has them, or taken out where the value is null; keys it does
     *  not have yet go to its end, and a missing section to the end of the file. */
    static String put(String text, Map<String, String> values) {
        String newline = text.contains("\r\n") ? "\r\n" : "\n";
        Map<String, String> missing = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER), all = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        all.putAll(values);
        for (Map.Entry<String, String> value : all.entrySet()) if (value.getValue() != null) missing.put(value.getKey(), value.getValue());
        List<String> lines = new ArrayList<>();
        boolean active = false;
        int end = -1;
        for (String line : text.split("\r?\n", -1)) {
            String trimmed = trim(line);
            int equals = trimmed.indexOf('=');
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) active = trimmed.equalsIgnoreCase("[" + SECTION + "]");
            else if (active && equals > 0 && all.containsKey(trimmed.substring(0, equals).trim())) {
                String key = trimmed.substring(0, equals).trim(), value = all.get(key);
                missing.remove(key);
                if (value == null) continue;
                if (!value.equals(trimmed.substring(equals + 1).trim())) line = key + "=" + value;
            }
            lines.add(line);
            if (active && !trimmed.isEmpty()) end = lines.size();
        }
        if (missing.isEmpty()) return String.join(newline, lines);
        if (end < 0) {
            while (!lines.isEmpty() && lines.get(lines.size() - 1).trim().isEmpty()) lines.remove(lines.size() - 1);
            if (!lines.isEmpty()) lines.add("");
            lines.add("[" + SECTION + "]");
            end = lines.size();
            lines.add("");
        }
        for (Map.Entry<String, String> value : missing.entrySet()) lines.add(end++, value.getKey() + "=" + value.getValue());
        return String.join(newline, lines);
    }

    private Properties load() throws IOException {
        Properties saved = new Properties();
        if (record.isFile()) try (InputStream in = Files.newInputStream(record.toPath())) { saved.load(in); }
        return saved;
    }

    private void store(Properties saved) throws IOException {
        if (record.isFile() ? load().equals(saved) : saved.isEmpty()) return;
        File temporary = new File(record.getPath() + ".tmp");
        try (OutputStream out = Files.newOutputStream(temporary.toPath())) {
            saved.store(out, "The game's own graphics settings, from before the launcher's choice replaced them");
        }
        move(temporary, record);
    }

    /** The files are UTF-16 with a mark or single-byte text; Latin-1 keeps every byte of the latter. */
    private static Charset charset(byte[] bytes) {
        return bytes.length >= 2 && bytes[0] == (byte)0xFF && bytes[1] == (byte)0xFE ? StandardCharsets.UTF_16LE : StandardCharsets.ISO_8859_1;
    }

    static String read(File file) throws IOException {
        byte[] bytes = Files.readAllBytes(file.toPath());
        return new String(bytes, charset(bytes));
    }

    private static void write(File file, String text) throws IOException {
        File temporary = new File(file.getPath() + ".port.tmp");
        Files.write(temporary.toPath(), text.getBytes(charset(Files.readAllBytes(file.toPath()))));
        move(temporary, file);
    }

    private static void move(File from, File to) throws IOException {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
