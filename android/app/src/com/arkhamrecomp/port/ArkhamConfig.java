package com.arkhamrecomp.port;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.UnaryOperator;

/** The launcher's game options (port.json "resolution", "graphics" and "game_language") applied to Arkham
 *  City's own settings before each start: BmEngine.ini (what the game reads) and UserEngine.ini (the layer
 *  the game merges in when it regenerates BmEngine.ini); video in [SystemSettings], the language in
 *  [Engine.Engine] Language (the Steam build reads it there, not from Steam). "game" leaves the game's
 *  resolution and gives the graphics settings their original values back (GraphicsRecord). When the game has no settings yet, a starting UserEngine.ini is
 *  written first (seed). Each file keeps its encoding. */
final class ArkhamConfig {
    static final String CONFIG = "Documents/WB Games/Batman Arkham City GOTY/BmGame/Config";

    private ArkhamConfig() {}

    /** [SystemSettings] values for the resolution; empty for "game". shape: the launcher's picture_shape; all but "16x9" give the frame the display's shape at the chosen
     *  height. displayWidth/displayHeight are the render size passed to the host (VOID_RENDER_*), whose mode list
     *  holds the same shaped sizes, computed the same way. */
    static Map<String, String> settings(String resolution, String shape, int displayWidth, int displayHeight) {
        LinkedHashMap<String, String> values = new LinkedHashMap<>();
        int[] size = resolution(resolution, shape, displayWidth, displayHeight);
        if (size != null) {
            values.put("ResX", Integer.toString(size[0]));
            values.put("ResY", Integer.toString(size[1]));
            /* Below 100 the upscale samples the whole buffer and the frame nests inside itself. */
            values.put("ScreenPercentage", "100.000000");
            values.put("Fullscreen", "True");   /* False crashes at startup */
        }
        return values;
    }

    static int[] resolution(String value) {
        if (value == null) return null;
        switch (value) {
            case "540": return new int[]{960, 540};
            case "720": return new int[]{1280, 720};
            case "900": return new int[]{1600, 900};
            case "1080": return new int[]{1920, 1080};
            default: return null;
        }
    }

    static int[] resolution(String value, String shape, int displayWidth, int displayHeight) {
        int[] size = resolution(value);
        if (size == null || !fills(shape) || displayWidth < displayHeight || displayHeight <= 0) return size;
        return new int[]{GameSettings.renderWidth(displayWidth, displayHeight, size[1]), size[1]};
    }

    /** Every shape but "16x9" fills the screen. The launcher hides the option on screens that are not wider than 16:9
     *  and passes an empty value there; a narrower one gets a frame in its own shape, and 16:9 sizes stay as they are. */
    static boolean fills(String shape) {
        return !"16x9".equals(shape);
    }

    /** The game's own setting, kept for every shape: it holds the horizontal field of view, so a frame that fills
     *  a wider screen shows the 16:9 view larger, with a strip cut off the top and bottom. Written back so that an
     *  earlier build's AspectRatio_MaintainYFOV (more at the sides, but a small Batman when running) is undone. */
    static String axisConstraint(String shape) {
        return "AspectRatio_MaintainXFOV";
    }

    static Map<String, String> graphics(String preset) {
        if (preset == null) return Collections.emptyMap();
        LinkedHashMap<String, String> v = new LinkedHashMap<>();
        switch (preset) {
            case "low":
                v.put("DetailMode", "0");
                v.put("DynamicShadows", "False");
                v.put("LightEnvironmentShadows", "False");
                v.put("MotionBlur", "False");
                v.put("DepthOfField", "True");
                v.put("AmbientOcclusion", "False");
                v.put("bAllowLightShafts", "False");
                v.put("LensFlares", "False");
                v.put("Distortion", "False");
                v.put("Reflections", "False");
                v.put("MaxShadowResolution", "256");
                v.put("MaxAnisotropy", "2");
                break;
            case "medium":
                v.put("DetailMode", "1");
                v.put("DynamicShadows", "True");
                v.put("LightEnvironmentShadows", "True");
                v.put("MotionBlur", "False");
                v.put("DepthOfField", "True");
                v.put("AmbientOcclusion", "False");
                v.put("bAllowLightShafts", "True");
                v.put("LensFlares", "True");
                v.put("Distortion", "True");
                v.put("Reflections", "False");
                v.put("MaxShadowResolution", "512");
                v.put("MaxAnisotropy", "4");
                break;
            case "high":
                v.put("DetailMode", "2");
                v.put("DynamicShadows", "True");
                v.put("LightEnvironmentShadows", "True");
                v.put("MotionBlur", "True");
                v.put("DepthOfField", "True");
                v.put("AmbientOcclusion", "True");
                v.put("bAllowLightShafts", "True");
                v.put("LensFlares", "True");
                v.put("Distortion", "True");
                v.put("Reflections", "True");
                v.put("MaxShadowResolution", "1024");
                v.put("MaxAnisotropy", "8");
                break;
            default:
                break;
        }
        return v;
    }

    /** The launcher's own settings ("graphics" = custom), each from its option; a value it does not offer counts as the
     *  Medium one, which is also where every option starts. */
    static Map<String, String> custom(UnaryOperator<String> option) {
        LinkedHashMap<String, String> v = new LinkedHashMap<>();
        String shadows = one(option, "gfx_shadows", "medium", "off", "low", "high");
        boolean lit = !"off".equals(shadows);
        v.put("DynamicShadows", lit ? "True" : "False");
        v.put("LightEnvironmentShadows", lit ? "True" : "False");
        v.put("MaxShadowResolution", "high".equals(shadows) ? "1024" : "medium".equals(shadows) ? "512" : "256");
        v.put("DetailMode", one(option, "gfx_detail", "1", "0", "2"));
        v.put("MaxAnisotropy", one(option, "gfx_anisotropy", "4", "2", "8", "16"));
        v.put("AmbientOcclusion", on(option, "gfx_ambient_occlusion", false));
        v.put("Bloom", on(option, "gfx_bloom", true));
        v.put("DepthOfField", on(option, "gfx_depth_of_field", true));
        v.put("MotionBlur", on(option, "gfx_motion_blur", false));
        v.put("LensFlares", on(option, "gfx_lens_flares", true));
        v.put("Distortion", on(option, "gfx_distortion", true));
        v.put("bAllowLightShafts", on(option, "gfx_light_shafts", true));
        v.put("Reflections", on(option, "gfx_reflections", false));
        /* One key for both kinds: the game derives MaxMultisamples and PostProcessAAType from it. */
        v.put("MultisampleMode", one(option, "gfx_antialiasing", "FXAA-HI", "1xMSAA", "FXAA-LO", "FXAA-MED", "2xMSAA", "4xMSAA"));
        return v;
    }

    /** How much smaller the world's textures are: 1, 2 or 4. Only with custom settings. */
    static int textureDivisor(UnaryOperator<String> option) {
        if (!"custom".equals(option.apply("graphics"))) return 1;
        String textures = one(option, "gfx_textures", "game", "medium", "low");
        return "low".equals(textures) ? 4 : "medium".equals(textures) ? 2 : 1;
    }

    private static String one(UnaryOperator<String> option, String key, String normal, String... others) {
        String value = option.apply(key);
        return value != null && Arrays.asList(others).contains(value) ? value : normal;
    }

    private static String on(UnaryOperator<String> option, String key, boolean normal) {
        String value = option.apply(key);
        return (value == null || value.isEmpty() ? normal : "1".equals(value) || "true".equals(value)) ? "True" : "False";
    }

    /** The low preset as builds up to 0.2.0 wrote it, without depth of field. That also switched off the game's colour
     *  grading, so the preset keeps it on now; installs that still carry the old values have to be recognised. */
    static Map<String, String> earlierLow() {
        LinkedHashMap<String, String> v = new LinkedHashMap<>(graphics("low"));
        v.put("DepthOfField", "False");
        return v;
    }

    /** The graphics choice, a preset or the player's own settings, into both files; "game" gives them their original
     *  values back. option reads a launcher option by key. Returns how many files changed. */
    static int graphics(File userdata, UnaryOperator<String> option) throws IOException {
        String choice = option.apply("graphics");
        Map<String, String> wanted = "custom".equals(choice) ? custom(option) : graphics(choice);
        return new GraphicsRecord(new File(userdata, CONFIG), new File(userdata, "graphics-originals.properties"),
            "BmEngine.ini", "UserEngine.ini", shipped(), Arrays.asList(earlierLow(), graphics("medium"), graphics("high")))
            .apply(wanted, textureDivisor(option));
    }

    /** What the game's DefaultEngine.ini and BaseEngine.ini give these keys, and the anti-aliasing this port starts
     *  with (seed). */
    static Map<String, String> shipped() {
        LinkedHashMap<String, String> v = new LinkedHashMap<>(graphics("high"));
        v.put("MaxAnisotropy", "4");
        v.put("Bloom", "True");
        v.put("MaxShadowResolution", "1120");
        v.put("MultisampleMode", "FXAA-HI");
        return v;
    }

    /** The localization folders of BmGame/Localization the launcher offers (port.json "game_language"). */
    static final String[] LANGUAGES = {"INT", "FRA", "DEU", "ITA", "ESN", "ESM", "POR", "POL", "RUS", "JPN", "KOR"};

    /** Applies the options to both files under userdata; returns how many files changed. fps: the port's frame cap; above 60 the game's own smoother (MaxSmoothedFrameRate 62) would stop it
     *  first, so its ceiling goes to the cap + 2 (62 at or below 60, the game's value). 0 leaves it. */
    static int apply(File userdata, String resolution, String language, int fps,
                     String shape, int displayWidth, int displayHeight) throws IOException {
        Map<String, Map<String, String>> sections = new LinkedHashMap<>();
        Map<String, String> video = settings(resolution, shape, displayWidth, displayHeight);
        if (!video.isEmpty()) sections.put("SystemSettings", video);
        if (shape != null && resolution(resolution) != null)
            sections.put("Engine.LocalPlayer", Collections.singletonMap("AspectRatioAxisConstraint", axisConstraint(shape)));
        if (language != null && Arrays.asList(LANGUAGES).contains(language))
            sections.put("Engine.Engine", Collections.singletonMap("Language", language));
        if (fps > 0) {
            Map<String, String> smooth = Collections.singletonMap("MaxSmoothedFrameRate", Integer.toString(Math.max(62, fps + 2)));
            sections.put("Engine.Engine", merged(sections.get("Engine.Engine"), smooth));
            sections.put("Engine.GameEngine", smooth);
        }
        int changed = seed(new File(userdata, CONFIG)) ? 1 : 0;
        if (sections.isEmpty()) return changed;
        for (String name : new String[]{"BmEngine.ini", "UserEngine.ini"})
            if (apply(new File(userdata, CONFIG + "/" + name), sections)) changed++;
        return changed;
    }

    /* What Steam's BmLauncher.exe writes into UserEngine.ini before the game's first start. Without it the game
       builds its settings from the defaults alone, then runs its one-time PhysX step, writes bPhysXPatched=True
       and quits (ExitProcess(0) right after its window opens), so the first start ends in nothing. The game
       merges UserEngine.ini in when it writes BmEngine.ini. Fullscreen=False crashes at startup. */
    static final String USER_ENGINE = String.join("\r\n",
        "[Configuration]",
        "BasedOn=..\\BmGame\\Config\\DefaultEngine.ini",
        "",
        "[SystemSettings]",
        "UseVsync=True",
        "AllowD3D10=False",
        "AllowD3D11=False",
        "EffectsLevel=3",
        "MultisampleMode=FXAA-HI",
        "DynamicLights=True",
        "IniVersion=6.9",
        "TessellationAdaptivePixelsPerTriangle=0",
        "Fullscreen=True",
        "",
        "[Engine.Engine]",
        "PhysXLevel=0",
        "bPhysXPatched=True",
        "",
        "[DevOptions.Shaders]",
        "bAllowMultiThreadedShaderCompile=False",
        "");

    /** Writes the launcher's UserEngine.ini (UTF-16 with a BOM, like the game's files) when the game has no
     *  settings yet; an existing set is left as the game keeps it. True when it wrote one. */
    static boolean seed(File config) throws IOException {
        File user = new File(config, "UserEngine.ini");
        if (user.exists() || new File(config, "BmEngine.ini").exists()) return false;
        if (!config.isDirectory() && !config.mkdirs()) throw new IOException("Cannot create " + config);
        byte[] body = USER_ENGINE.getBytes(StandardCharsets.UTF_16LE);
        byte[] bytes = new byte[body.length + 2];
        bytes[0] = (byte)0xFF; bytes[1] = (byte)0xFE;
        System.arraycopy(body, 0, bytes, 2, body.length);
        Files.write(user.toPath(), bytes);
        return true;
    }

    static boolean apply(File file, Map<String, Map<String, String>> sections) throws IOException {
        if (!file.isFile()) return false;
        byte[] original = Files.readAllBytes(file.toPath());
        boolean utf16 = original.length >= 2 && (original[0] & 255) == 0xFF && (original[1] & 255) == 0xFE;
        String text = GameSettings.decode(original);
        String result = text;
        for (Map.Entry<String, Map<String, String>> section : sections.entrySet())
            if (!current(result, section.getKey(), section.getValue()))
                result = GameSettings.section(result, section.getKey(), section.getValue());
        if (result.equals(text)) return false;
        return write(file, original, result, utf16);
    }

    private static boolean write(File file, byte[] original, String result, boolean utf16) throws IOException {
        byte[] bytes;
        if (utf16) {
            byte[] body = result.getBytes(StandardCharsets.UTF_16LE);
            bytes = new byte[body.length + 2];
            bytes[0] = (byte)0xFF; bytes[1] = (byte)0xFE;
            System.arraycopy(body, 0, bytes, 2, body.length);
        } else bytes = result.getBytes(StandardCharsets.UTF_8);
        if (Arrays.equals(bytes, original)) return false;
        File temporary = new File(file.getParentFile(), file.getName() + ".port.tmp");
        Files.write(temporary.toPath(), bytes);
        try {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return true;
    }

    /** The right stick's camera speed for every controller, percent of the game's own (camera_sensitivity).
     *  The game turns at most at full stick tilt, at the Speed of its aTurn/aLookup bindings in
     *  [Engine.PlayerInput] of BmInput.ini; those become the shipped values (aTurn 1.0; aLookup 0.8, or 1.0 in
     *  the binding that also feeds aRawRHJoyUp) times the percent. The file exists after the first start.
     *  True when it changed. */
    static boolean cameraSpeed(File userdata, int percent) throws IOException {
        File file = new File(userdata, CONFIG + "/BmInput.ini");
        if (percent <= 0 || !file.isFile()) return false;
        byte[] original = Files.readAllBytes(file.toPath());
        boolean utf16 = original.length >= 2 && (original[0] & 255) == 0xFF && (original[1] & 255) == 0xFE;
        String text = GameSettings.decode(original);
        /* At most the game's own speed: faster turns badly, and the on-screen virtual right stick is a stick too
           (swipes turn by mouse-like deltas, untouched by this). A value from
           an older launcher above that becomes 100. */
        String result = cameraSpeed(text, Math.max(50, Math.min(100, percent)) / 100f);
        if (result.equals(text)) return false;
        write(file, original, result, utf16);
        return true;
    }

    private static final java.util.regex.Pattern RIGHT_STICK = java.util.regex.Pattern.compile(
        "(Bindings=\\(Name=\"XboxTypeS_Right[XY]\",Command=\"Axis (aTurn|aLookup) Speed=)[-+]?[0-9.]+([^\\r\\n]*)");

    static String cameraSpeed(String text, float scale) {
        StringBuilder out = new StringBuilder();
        boolean active = false;
        for (String line : text.split("(?<=\\n)")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) active = trimmed.equalsIgnoreCase("[Engine.PlayerInput]");
            java.util.regex.Matcher m = active ? RIGHT_STICK.matcher(line) : null;
            if (m != null && m.find()) {
                float base = "aTurn".equals(m.group(2)) || m.group(3).contains("aRawRHJoyUp") ? 1.0f : 0.8f;
                line = line.substring(0, m.start()) + m.group(1) + String.format(java.util.Locale.ROOT, "%.2f", base * scale)
                    + m.group(3) + line.substring(m.end());
            }
            out.append(line);
        }
        return out.toString();
    }

    private static Map<String, String> merged(Map<String, String> a, Map<String, String> b) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        if (a != null) out.putAll(a);
        out.putAll(b);
        return out;
    }

    /** Whether every section of that name already holds exactly these values (the game reads the
     *  last occurrence of a key, so all of them must agree). */
    static boolean current(String text, String name, Map<String, String> values) {
        boolean active = false;
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (String line : text.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                active = trimmed.equalsIgnoreCase("[" + name + "]");
                continue;
            }
            int equals = trimmed.indexOf('=');
            if (!active || equals <= 0) continue;
            String key = trimmed.substring(0, equals).trim(), value = trimmed.substring(equals + 1).trim();
            for (Map.Entry<String, String> wanted : values.entrySet())
                if (wanted.getKey().equalsIgnoreCase(key)) {
                    if (!wanted.getValue().equalsIgnoreCase(value)) return false;
                    seen.put(wanted.getKey(), true);
                }
        }
        return seen.size() == values.size();
    }
}
