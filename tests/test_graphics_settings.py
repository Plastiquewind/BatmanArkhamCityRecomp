"""The launcher's graphics choices in the game's settings files, and the way back (GraphicsRecord, ArkhamConfig)."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / 'android/app/src/com/arkhamrecomp/port'

PROGRAM = r"""
package com.arkhamrecomp.port;
import java.io.File;
import java.nio.charset.*;
import java.nio.file.Files;
import java.util.*;
public class GraphicsCheck {
    static final Map<String, String> options = new HashMap<>();
    static File data, main, user;
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
    static String get(File file, String key) throws Exception { return GraphicsRecord.section(GraphicsRecord.read(file)).get(key); }
    static int start(String... pairs) throws Exception {
        options.clear();
        for (int i = 0; i < pairs.length; i += 2) options.put(pairs[i], pairs[i + 1]);
        return ArkhamConfig.graphics(data, options::get);
    }
    static void write(File file, String text, boolean wide) throws Exception {
        Files.write(file.toPath(), wide ? ("\uFEFF" + text).getBytes(StandardCharsets.UTF_16LE) : text.getBytes(StandardCharsets.ISO_8859_1));
    }
    static final String MAIN = "[Engine.Engine]\r\nBloom=keep\r\n[SystemSettings]\r\nDynamicShadows=True\r\nBloom=True\r\nDetailMode=2\r\n"
        + "MaxShadowResolution=777\r\nTEXTUREGROUP_World=(MinLODSize=256,MaxLODSize=1024,LODBias=0)\r\n"
        + "TEXTUREGROUP_UI=(MinLODSize=1,MaxLODSize=4096,LODBias=0)\r\n\r\n[Other]\r\nA=\u00e9\r\n";
    static final String USER = "[SystemSettings]\r\nFullscreen=True\r\n\r\n[Last]\r\nB=1\r\n";
    /** A preset as builds up to 0.2.0 wrote it: low had no depth of field. */
    static Map<String, String> earlier(String preset) {
        Map<String, String> v = new HashMap<>(ArkhamConfig.graphics(preset));
        if ("low".equals(preset)) v.put("DepthOfField", "False");
        return v;
    }
    /** The frame for a choice, as "WxH"; shape as the launcher passes it, empty where it hides the option. */
    static String frame(String resolution, String shape, int width, int height) {
        Map<String, String> v = ArkhamConfig.settings(resolution, shape, width, height);
        return v.get("ResX") + "x" + v.get("ResY");
    }
    static void shapes() {
        for (String shape : new String[]{"", null, "wide"}) {
            check("1080x720".equals(frame("720", shape, 3200, 2136)), "3:2 fills the screen: " + shape);
            check("1624x1080".equals(frame("1080", shape, 3200, 2136)), "3:2 tablet: " + shape);
            check("1152x720".equals(frame("720", shape, 1920, 1200)), "16:10 fills the screen: " + shape);
            check("960x720".equals(frame("720", shape, 1440, 1080)), "4:3 fills the screen: " + shape);
            check("960x540".equals(frame("540", shape, 1920, 1080)) && "1280x720".equals(frame("720", shape, 1920, 1080))
                && "1600x900".equals(frame("900", shape, 1920, 1080)) && "1920x1080".equals(frame("1080", shape, 1920, 1080)),
                "16:9 stays as it was: " + shape);
        }
        check("1600x720".equals(frame("720", "wide", 2400, 1080)), "20:9 fills the screen");
        check("1280x720".equals(frame("720", "16x9", 2400, 1080)), "20:9 with bars when chosen");
        check(ArkhamConfig.settings("game", "", 1624, 1080).isEmpty(), "the game's own resolution is left alone");
    }
    static void fresh() throws Exception {
        new File(data, "graphics-originals.properties").delete();
        write(main, MAIN, false);
        write(user, USER, true);
    }
    public static void main(String[] args) throws Exception {
        data = new File(args[0]);
        File config = new File(data, ArkhamConfig.CONFIG);
        config.mkdirs();
        main = new File(config, "BmEngine.ini");
        user = new File(config, "UserEngine.ini");
        shapes();
        fresh();
        byte[] before = Files.readAllBytes(main.toPath()), layer = Files.readAllBytes(user.toPath());
        check(start("graphics", "game") == 0 && start() == 0, "the game's default touches nothing");
        check(!new File(data, "graphics-originals.properties").exists(), "and writes no record");
        check(start("graphics", "low") == 2, "a preset goes into both files");
        check("256".equals(get(main, "MaxShadowResolution")) && "0".equals(get(user, "DetailMode")), "low values");
        check(GraphicsRecord.read(main).contains("[Engine.Engine]\r\nBloom=keep"), "other sections stay");
        check("True".equals(get(main, "DepthOfField")), "low keeps the colour grading, which goes with depth of field");
        check(start("graphics", "low") == 0, "the second start changes nothing");
        start("graphics", "custom", "gfx_shadows", "off", "gfx_bloom", "0", "gfx_textures", "low", "gfx_detail", "bogus");
        check("False".equals(get(main, "DynamicShadows")) && "False".equals(get(user, "Bloom")), "custom values");
        check("1".equals(get(main, "DetailMode")), "an unknown value counts as Medium");
        check("(MinLODSize=256,MaxLODSize=256,LODBias=0)".equals(get(main, "TEXTUREGROUP_World")), "a quarter: " + get(main, "TEXTUREGROUP_World"));
        check("(MinLODSize=1,MaxLODSize=4096,LODBias=0)".equals(get(main, "TEXTUREGROUP_UI")), "menu textures stay");
        check(get(user, "TEXTUREGROUP_World") == null, "texture sizes go into the game's file only");
        start("graphics", "custom", "gfx_textures", "low");
        start("graphics", "custom", "gfx_textures", "medium");
        check("(MinLODSize=256,MaxLODSize=512,LODBias=0)".equals(get(main, "TEXTUREGROUP_World")), "sizes come from the original, not the last choice");
        start("graphics", "medium");
        check("True".equals(get(main, "Bloom")) && get(user, "Bloom") == null, "a preset undoes what only Custom sets");
        check("(MinLODSize=256,MaxLODSize=1024,LODBias=0)".equals(get(main, "TEXTUREGROUP_World")), "textures too");
        start("graphics", "game");
        for (String key : ArkhamConfig.shipped().keySet())
            check(Objects.equals(get(main, key), new HashMap<>(GraphicsRecord.section(MAIN)).get(key)), key + " is back in the game's file");
        check(Arrays.equals(layer, Files.readAllBytes(user.toPath())), "the user layer is as it was, byte for byte");
        check(Arrays.equals(before, Files.readAllBytes(main.toPath())), "and so is the game's file");
        /* The game writes its file anew from the layer: a preset's value there is not the original. */
        start("graphics", "low");
        main.delete();
        start("graphics", "low");
        write(main, GraphicsRecord.put(MAIN, ArkhamConfig.graphics("low")), false);
        start("graphics", "low");
        start("graphics", "game");
        check(ArkhamConfig.shipped().get("MaxShadowResolution").equals(get(main, "MaxShadowResolution")), "the shipped value after a new file");
        /* An update from a build that kept no record. */
        for (String old : new String[]{"low", "medium", "high"}) {
            fresh();
            write(main, GraphicsRecord.put(MAIN, earlier(old)), false);
            write(user, GraphicsRecord.put(USER, earlier(old)), true);
            start("graphics", "game");
            check(ArkhamConfig.shipped().get("MaxAnisotropy").equals(get(main, "MaxAnisotropy")), old + " of an older build becomes the shipped value");
            check("True".equals(get(main, "DepthOfField")) && get(user, "DepthOfField") == null, "depth of field is back after " + old);
            check(get(user, "MaxAnisotropy") == null && "True".equals(get(user, "Fullscreen")), "and leaves the user layer");
        }
        System.out.println("graphics settings: presets, custom, record and restore work");
    }
}
"""


class GraphicsSettingsTest(unittest.TestCase):
    def test_apply_and_restore(self):
        home = os.environ.get('JAVA_HOME')
        if not home:
            self.skipTest('JAVA_HOME is not set')
        with tempfile.TemporaryDirectory() as temporary:
            folder = Path(temporary)
            source = folder / 'GraphicsCheck.java'
            source.write_text(PROGRAM, encoding='utf-8')
            sources = [APP / name for name in ('GraphicsRecord.java', 'ArkhamConfig.java', 'GameSettings.java')] + [ROOT / 'ext/android-port-app/src/port/app/GameFiles.java']
            classes, data = folder / 'classes', folder / 'data'
            classes.mkdir()
            data.mkdir()
            for command in ([Path(home) / 'bin/javac', '--release', '8', '-encoding', 'UTF-8', '-d', classes, source, *sources],
                            [Path(home) / 'bin/java', '-ea', '-cp', classes, 'com.arkhamrecomp.port.GraphicsCheck', data]):
                result = subprocess.run(list(map(str, command)), capture_output=True, text=True)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_every_option_is_read(self):
        import json
        options = json.loads((ROOT / 'android/port.json').read_text(encoding='utf-8'))['options']
        offered = {o['key'] for o in options if o['key'].startswith('gfx_')}
        read = set(re.findall(r'"(gfx_[a-z_]+)"', (APP / 'ArkhamConfig.java').read_text(encoding='utf-8')))
        self.assertEqual(offered, read)


if __name__ == '__main__':
    unittest.main()
