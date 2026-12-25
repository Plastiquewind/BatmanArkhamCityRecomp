package com.arkhamrecomp.port;

import port.app.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import com.arkhamrecomp.port.launcher.Launch;

public final class GameActivity extends Activity implements SurfaceHolder.Callback {
    private boolean nativeLoaded;
    private static boolean crashHandlerInstalled;
    static native void nativeSurface(Surface surface);
    static native int nativeStart(String userdata, String renderer, boolean fixedSeed, int renderWidth, int renderHeight, int executionMode);
    static native int nativePostfx(boolean fsr1, boolean antialias);
    static native int nativeStatus();
    static native void nativePause(boolean paused);
    /** Stops the game after its current frame, for the settings menu over it. */
    static native void nativeHold(boolean hold);
    /** The frame limit from the next frame on. */
    static native void nativeFpsLimit(int fps);
    /** The right stick's camera speed, percent of the game's own (android/game/ac_objects.c). */
    static native void nativeCameraSpeed(int percent);
    /** The size of the game's button prompts, 100 to 120 percent (android/game/ac_objects.c). */
    static native void nativeButtonBar(int percent);
    static native void nativeKey(int vk, boolean down);
    static native boolean nativePointer(float x, float y, boolean relative);
    static native void nativeButton(boolean down);
    static native void nativePower(int plugged, int present, int level, int scale, int status);
    /** The game's rumble for the gamepad: left motor speed in the high 16 bits, right in the low, 0-65535. */
    static native int nativeRumble();
    /** The physical gamepad's XINPUT_GAMEPAD (sticks up positive, triggers 0-255): the game's
     *  controller 0 during play. True while play shows it. */
    static native boolean nativeGamepad(boolean present, int buttons, int leftTrigger, int rightTrigger,
                                        int leftX, int leftY, int rightX, int rightY);
    static native void nativeTouchReset();
    /** The player's situation from the game's objects (host ac_objects.c): bit 0 set while the player
     *  controls the character; -1 before the game can be read. */
    static native int nativeTouchPadState();
    /** The on-screen pad's XINPUT_GAMEPAD (TouchPad): merged into controller 0 while active. */
    static native boolean nativeTouchPad(boolean active, int buttons, int leftTrigger, int rightTrigger,
                                         int leftX, int leftY, int rightX, int rightY);
    /** The mouse wheel (WHEEL_DELTA 120 a notch, positive away from the user): menu swipes (TouchPad). */
    static native void nativeMouseWheel(int delta);
    static native int nativeConfigure(int fps, int queryWaitUs, int precacheWaitUs, boolean benchmark);
    /** The newest intervals between presented frames in microseconds, oldest first; returns how many
     *  intervals were recorded so far (frames presented minus one). */
    static native long nativeFrameTimes(int[] intervalsUs);
    /** "GL_RENDERER\nGL_VERSION" of the OpenGL ES renderer once its context exists, else "\n". */
    static native String nativeGpuStrings();

    private final Handler handler = new Handler();
    private TextView status;
    private android.widget.ImageView splash;
    private GameInput input;
    private TouchPad touchPad;
    private TouchPad.Options padOptions;
    private OverlayMenu overlay;
    private int fpsLimit;
    private String fpsCounter;
    private final BitSet keysDown = new BitSet();
    /* Test switch touchControls=always: play as without a controller, so an attached one is not announced
       to the game before its first input. */
    private boolean touchOnly;
    private PortPreferences portPreferences;
    private boolean surfaceReady, started;
    private String renderer;
    private int powerTicks;
    private int displayWidth, displayHeight;
    /* The launcher's record of this start (first frame, exit) and its update notice; null when the
       APK carries no launcher. */
    private Launch launch;
    private FrameLayout root;
    private FpsOverlay fpsOverlay;

    /** The activity's own messages in the launcher's language (English without the launcher). */
    private String say(String english, String russian, String german, String polish) {
        String language = launch != null ? launch.language() : java.util.Locale.getDefault().getLanguage();
        switch (language) {
        case "ru": case "uk": case "be": return russian;
        case "de": return german;
        case "pl": return polish;
        default: return english;
        }
    }

    /** The game data folder: the launcher's part, else the port's fixed folder. The native loader
     *  makes the PE images from its Binaries. */
    private File gameFolder() {
        File folder = launch != null ? launch.folder("game") : null;
        return folder != null ? folder : new File("/sdcard/ArkhamCity/game");
    }

    private android.os.ParcelFileDescriptor archive;

    /** The game part played straight from a stored ZIP (PORT_MOUNT_GAME): Java's reads of it go through
     *  the archive, like the native file layer's. */
    private void attachArchive() {
        String index = android.system.Os.getenv("PORT_MOUNT_GAME"), descriptor = android.system.Os.getenv("PORT_MOUNT_FD_GAME");
        if (index == null || index.isEmpty() || descriptor == null || descriptor.isEmpty()) return;
        try {
            archive = android.os.ParcelFileDescriptor.fromFd(Integer.parseInt(descriptor));
            GameFiles.mount(new File(index), new java.io.FileInputStream(archive.getFileDescriptor()).getChannel());
        } catch (IOException | RuntimeException e) {
            android.util.Log.w("Arkham", "game archive: " + e);
        }
    }

    /** A start the game refuses before native code: shown here and on the launcher's card. */
    private void refuse(String message) {
        status.setText(message);
        status.setVisibility(View.VISIBLE);
        if (launch != null) launch.failed(message);
    }

    private byte[] asset(String name) throws IOException {
        try (InputStream in = getAssets().open(name); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            for (int count; (count = in.read(buffer)) != -1;) out.write(buffer, 0, count);
            return out.toByteArray();
        }
    }

    /** Writes the settings now, so backgrounding or killing the app loses nothing. PortPreferences is
     *  synchronized, and a save with nothing left to write does nothing. */
    private void flushPortSettings() {
        if (portPreferences == null) return;
        try {
            portPreferences.save();
        } catch (IOException error) {
            android.util.Log.w("Arkham", "settings: " + error);
        }
    }

    /** A phone starts with the largest interface size: the original menus and HUD are drawn for a
     *  monitor. Phone means a screen under 7 inches across, by the display's physical dpi (or, where
     *  a device reports no usable dpi, its smallest width under 600 dp). Only before the player chose. */
    private void phoneInterface() {
        /* Once: the game saved its 100% default before this build, which the player did not choose. */
        if (portPreferences.getBoolean("touchInterfaceDefault", false)) return;
        portPreferences.put("touchInterfaceDefault", "1");
        String current = portPreferences.getString("uiScale", null);
        if (current != null && Math.abs(portPreferences.getFloat("uiScale", 1) - 1) > .001f) { save(); return; }
        android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(metrics);
        boolean known = metrics.xdpi > 50 && metrics.ydpi > 50;
        double inches = known ? Math.hypot(metrics.widthPixels / metrics.xdpi, metrics.heightPixels / metrics.ydpi) : 0;
        boolean phone = known ? inches < 7.0 : getResources().getConfiguration().smallestScreenWidthDp < 600;
        android.util.Log.i("Arkham", String.format(java.util.Locale.ROOT, "screen %.1f in (%dx%d, dpi %.0fx%.0f): %s",
            inches, metrics.widthPixels, metrics.heightPixels, metrics.xdpi, metrics.ydpi, phone ? "phone, interface 150%" : "tablet"));
        if (phone) portPreferences.put("uiScale", "1.5");
        save();
    }

    private void save() {
        try {
            portPreferences.save();
        } catch (IOException error) {
            android.util.Log.w("Arkham", "settings: " + error);
        }
    }

    /** The frame cap: the launcher's "fps_limit" (a number, or "display" for the screen's highest rate),
     *  never above the screen's highest rate; without the launcher 60 (or the nearest screen rate). The host
     *  limits frames to it with every renderer (VOID_FPS_LIMIT, DXVK_FRAME_RATE). */
    private static String option(String key) {
        return android.system.Os.getenv("PORT_OPTION_" + key.toUpperCase(java.util.Locale.ROOT));
    }

    private int fpsLimit() { return fpsLimit(android.system.Os.getenv("PORT_OPTION_FPS_LIMIT")); }

    private int fpsLimit(String chosen) {
        int[] rates = displayRates();
        int highest = rates.length > 0 ? rates[rates.length - 1] : 60;
        if ("display".equals(chosen)) return highest;
        if (chosen != null && chosen.matches("[0-9]{1,3}")) return Math.max(10, Math.min(Integer.parseInt(chosen), highest));
        return GameSettings.nearestRate(60, rates);
    }

    /** The screen rate to ask for: the lowest one at or above the cap, so a 30 or 40 fps cap keeps 60 Hz. */
    private int displayRateFor(int cap) {
        int[] rates = displayRates();
        for (int rate : rates) if (rate >= cap) return rate;
        return rates.length > 0 ? rates[rates.length - 1] : 60;
    }
    /** Asks the screen for the rate that suits the cap. */
    private void screenRate(int cap) {
        WindowManager.LayoutParams window = getWindow().getAttributes();
        window.preferredRefreshRate = displayRateFor(cap);
        getWindow().setAttributes(window);
    }

    private int[] displayRates() {
        android.view.Display display = getWindowManager().getDefaultDisplay();
        android.view.Display.Mode current = display.getMode();
        java.util.ArrayList<Float> modes = new java.util.ArrayList<>();
        for (android.view.Display.Mode mode : display.getSupportedModes())
            if (mode.getPhysicalWidth() == current.getPhysicalWidth() && mode.getPhysicalHeight() == current.getPhysicalHeight())
                modes.add(mode.getRefreshRate());
        if (modes.isEmpty()) modes.add(display.getRefreshRate());
        float[] rates = new float[modes.size()];
        for (int i = 0; i < rates.length; i++) rates[i] = modes.get(i);
        return GameSettings.displayRates(rates);
    }
    /** The FPS counter in one of its modes (fps_counter), in place of the one that shows. */
    private void showCounter(String option) {
        if (fpsOverlay != null) {
            fpsOverlay.stop();
            root.removeView(fpsOverlay);
            fpsOverlay = null;
        }
        fpsCounter = option;
        int counter = FpsCounter.mode(option, FpsCounter.FRAME_TIMES);   /* started without the launcher: on */
        if (counter != FpsCounter.OFF) {
            float scale = FpsCounter.hudScale(getResources().getDisplayMetrics().density);
            if (counter == FpsCounter.FRAME_RATE) fpsOverlay = FpsOverlay.frameRateOnly(this, scale, GameActivity::nativeFrameTimes);
            else fpsOverlay = new FpsOverlay(this, scale, GameActivity::nativeFrameTimes, counter == FpsCounter.SYSTEM
                ? new SystemInfo(this, renderer, displayWidth, displayHeight, fpsLimit,
                    getDisplay() != null ? getDisplay().getRefreshRate() : 0) : null);
            root.addView(fpsOverlay, 1, new FrameLayout.LayoutParams(-1, -1));
            fpsOverlay.start();
        }
    }

    /** The settings menu over the running game (port.json: app.overlayMenu), from the game's first frame on. */
    private void addOverlay() {
        List<MenuOption> entries = new ArrayList<>();
        for (Map<String, Object> option : launch.overlayOptions()) entries.add(MenuOption.of(option));
        overlay = new OverlayMenu(this, launch.language(), launch.overlayStyle(), entries, new OverlayMenu.Host() {
            @Override public boolean opened(boolean open) {
                if (open) {
                    releaseKeys();
                    input.windowFocus(false);
                    input.releaseGamepad(true);
                    touchPad.stop();
                    if (fpsOverlay != null) fpsOverlay.stop();   // the pause is no frame rate
                    /* Held before it is paused: a frame between the two would find no surface to draw into. */
                    nativeHold(true);
                    nativePause(true);
                } else {
                    touchPad.start();
                    input.windowFocus(true);
                    if (fpsOverlay != null) fpsOverlay.start();
                    nativePause(false);
                    nativeHold(false);
                }
                return true;
            }
            @Override public boolean live(String key) {
                switch (key) {
                    case "touch_controls": case "touch_controls_alpha": case "touch_camera": case "device_rumble":
                    case "fps_limit": case "fps_counter":
                    case "camera_sensitivity": case "button_bar_scale": return true;
                    default: return false;
                }
            }
            @Override public void apply(String key, String value) {
                switch (key) {
                    case "touch_controls": padOptions.mode = value; break;
                    case "touch_controls_alpha": padOptions.alphaPercent = Integer.parseInt(value); break;
                    case "touch_camera": padOptions.camera = TouchPad.Options.camera(value); break;
                    case "device_rumble": input.deviceRumble("1".equals(value)); return;
                    case "camera_sensitivity": nativeCameraSpeed(Integer.parseInt(value)); return;
                    case "button_bar_scale": nativeButtonBar(Integer.parseInt(value)); return;
                    case "fps_counter": showCounter(value); return;
                    case "fps_limit":
                        fpsLimit = fpsLimit(value);
                        screenRate(fpsLimit);
                        nativeFpsLimit(fpsLimit);
                        if (FpsCounter.mode(fpsCounter, FpsCounter.OFF) == FpsCounter.SYSTEM) showCounter(fpsCounter);   // it names the limit
                        return;
                    default: return;
                }
                touchPad.apply(padOptions);
            }
            @Override public void save(String key, String value) { launch.setOption(key, value); }
            @Override public boolean preview(String key, boolean on) {
                if (!key.equals("touch_controls_alpha")) return false;
                touchPad.preview(on);
                return true;
            }
            @Override public TouchPad pad() { return touchPad; }
            @Override public void gameKey(KeyEvent event) { GameActivity.this.gameKey(event); }
            @Override public boolean free(int left, int top, int right, int bottom) { return touchPad.free(left, top, right, bottom); }
        });
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
    }

    private boolean menuOpen() { return overlay != null && overlay.isOpen(); }

    /** Lets go of the keyboard's keys: one lifted while the menu is open never reaches the game. */
    private void releaseKeys() {
        for (int vk = keysDown.nextSetBit(0); vk >= 0; vk = keysDown.nextSetBit(vk + 1)) nativeKey(vk, false);
        keysDown.clear();
    }

    private final Runnable progress = new Runnable() {
        @Override public void run() {
            if (!started) return;
            if (powerTicks++ % 60 == 0) updatePowerSnapshot();
            int result = nativeStatus();
            if (result == Integer.MAX_VALUE) {
                status.setVisibility(View.GONE);
                if (splash != null) {
                    android.widget.ImageView shown = splash;
                    splash = null;
                    shown.animate().alpha(0f).setDuration(250).withEndAction(() -> root.removeView(shown)).start();
                }
                if (launch != null) launch.firstFrame(root);
                if (overlay == null && launch != null && launch.overlayMenu()) addOverlay();
            } else if (result != Integer.MIN_VALUE) {
                if (result != 0 && getIntent().getBooleanExtra("crash.watched", false)) {
                    /* The crash monitor (GameWatchActivity) shows the report; without it the message below stays. */
                    setResult(RESULT_FIRST_USER, new Intent().putExtra("crash.exitCode", result));
                    finish();
                    android.os.Process.killProcess(android.os.Process.myPid());
                    return;
                }
                /* A clean exit returns to the launcher; another code stays on screen. */
                if (launch != null) launch.exited(result);
                status.setText(String.format(java.util.Locale.ROOT, say("The game stopped: code %d. Log: userdata/arkham.log",
                    "Игра остановилась: код %d. Журнал: userdata/arkham.log", "Das Spiel wurde beendet: Code %d. Protokoll: userdata/arkham.log",
                    "Gra zatrzymała się: kod %d. Dziennik: userdata/arkham.log"), result));
                status.setVisibility(View.VISIBLE);
                return;
            }
            handler.postDelayed(this, 500);
        }
    };

    private void updatePowerSnapshot() {
        Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery == null) { nativePower(-1, -1, -1, -1, 1); return; }
        nativePower(battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1),
            battery.hasExtra(BatteryManager.EXTRA_PRESENT) ?
                (battery.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false) ? 1 : 0) : -1,
            battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
            battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
            battery.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN));
    }

    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN |
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY |
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) immersive();
        if (input != null) { input.windowFocus(focused && !menuOpen()); if (!focused) input.releaseGamepad(true); }
    }

    /* A gamepad that goes away mid-press sends no further edges. */
    private final android.hardware.input.InputManager.InputDeviceListener gamepads =
        new android.hardware.input.InputManager.InputDeviceListener() {
            @Override public void onInputDeviceAdded(int id) {
                if (touchPad != null) touchPad.deviceAdded(id);
                if (input != null && !touchOnly) input.announceGamepad();
            }
            @Override public void onInputDeviceChanged(int id) { }
            @Override public void onInputDeviceRemoved(int id) {
                if (touchPad != null) touchPad.deviceRemoved();
                if (input != null) input.releaseGamepad(GameInput.gamepadAttached());
            }
        };

    /** The launcher's "crash_monitor" option (port.json) as the player set it. Read from the launcher's
     *  choices file: the launcher runs in its own process, and Launch.attach() exports options to this
     *  process's environment only later in onCreate. */
    private boolean crashMonitorWanted() {
        java.util.Properties choices = new java.util.Properties();
        try (java.io.FileInputStream in = new java.io.FileInputStream(new File(getFilesDir(), "launcher/choices.properties"))) {
            choices.load(in);
        } catch (IOException | IllegalArgumentException unreadable) {
            return false;
        }
        String monitor = choices.getProperty("option.crash_monitor", "0");
        return "1".equals(monitor) || "true".equals(monitor);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        /* The launcher's crash monitor option: GameWatchActivity, in a second process that stays for the
           whole game, starts the game and shows the reason after a crash. Off, the game starts here. */
        if (!getIntent().getBooleanExtra("crash.watched", false) && crashMonitorWanted()) {
            Intent watch = new Intent(this, GameWatchActivity.class);
            if (getIntent().getExtras() != null) watch.putExtras(getIntent().getExtras());
            startActivity(watch);
            finish();
            return;
        }
        setResult(RESULT_OK);
        if (!crashHandlerInstalled) {
            Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
                try {
                    java.io.StringWriter text = new java.io.StringWriter();
                    error.printStackTrace(new java.io.PrintWriter(text));
                    CrashReport.write(new File(getExternalFilesDir(null), "userdata/arkham-crash.txt"),
                        "Java crash on " + thread.getName() + ":\n" + text);
                } catch (Throwable storageError) { android.util.Log.e("Arkham", "Java crash journal", storageError); }
                if (previous != null) previous.uncaughtException(thread, error);
            });
            crashHandlerInstalled = true;
        }
        System.loadLibrary("arkham");
        nativeLoaded = true;
        try {
            launch = Launch.attach(this);
        } catch (RuntimeException noLauncher) {
            android.util.Log.w("Arkham", "launcher: " + noLauncher);
        }
        attachArchive();
        try {
            PortCrypto.init(getExternalFilesDir(null));
            SystemInfo.gpuStrings = GameActivity::nativeGpuStrings;
            portPreferences = new PortPreferences(getExternalFilesDir(null));
        }
        catch (IOException error) {
            if (launch != null) launch.failed(error.getMessage());
            new AlertDialog.Builder(this).setTitle(say("Game storage", "Хранилище игры", "Spielspeicher", "Pamięć gry")).setMessage(error.getMessage())
                .setPositiveButton(say("Close", "Закрыть", "Schließen", "Zamknij"), (dialog, which) -> {
                    if (launch != null) Launch.openLauncher(this, launch.distribution());
                    finish();
                }).setCancelable(false).show();
            return;
        }
        phoneInterface();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowManager.LayoutParams windowOptions = getWindow().getAttributes();
        windowOptions.preferredRefreshRate = displayRateFor(fpsLimit());
        windowOptions.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        getWindow().setAttributes(windowOptions);
        immersive();
        /* Target SDK 36+: the system's back is no longer a key or onBackPressed() on Android 16+. */
        if (Build.VERSION.SDK_INT >= 33)
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
        root = new FrameLayout(this);
        SurfaceView surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        root.addView(surface);
        /* No view over the game takes the focus: keys and controller motion come through dispatchKeyEvent and
           dispatchGenericMotionEvent (issue 61). */
        input = new GameInput(this);
        touchOnly = "always".equals(getIntent().getStringExtra("touchControls"));
        if (!touchOnly) input.announceGamepad();
        /* The on-screen pad (port.json: touch_controls, touch_controls_alpha) shows only without a controller in
           "auto"; for tests the intent extra "touchControls" set to "always" shows it with one too and wins over
           the option (am start ... --es touchControls always). */
        String touchOption = getIntent().getStringExtra("touchControls");
        if (touchOption == null) touchOption = android.system.Os.getenv("PORT_OPTION_TOUCH_CONTROLS");
        int touchAlpha = 100;
        try {
            String alphaOption = android.system.Os.getenv("PORT_OPTION_TOUCH_CONTROLS_ALPHA");
            if (alphaOption != null) touchAlpha = Integer.parseInt(alphaOption);
        } catch (NumberFormatException ignored) { }
        TouchPad.Options pad = new TouchPad.Options();
        pad.mode = touchOption != null ? touchOption : "auto";
        pad.alphaPercent = touchAlpha;
        /* Crouch is RT held and the game has no crouch toggle: a double tap on RT keeps it held until RT is tapped
           again, except while LT aims (RT throws then, and quick throws must not latch). */
        pad.latch = TouchPad.RT;
        pad.latchBlockedBy = TouchPad.LT;
        /* touch_camera: the right stick where the finger lands ("stick") or the finger's swipe ("swipe") */
        pad.camera = TouchPad.Options.camera(android.system.Os.getenv("PORT_OPTION_TOUCH_CAMERA"));
        /* Swipes deflect the right stick (TouchPad's default), not the mouse: while the mouse moves the game ignores
           the controller's sticks, so walking stopped whenever a swipe turned the camera. */
        /* The player's own layout, next to the saves in userdata, so a copy of that folder has it too. */
        pad.layouts = new PadLayouts(new File(getExternalFilesDir(null), "userdata/touch-layout.txt"));
        padOptions = pad;
        touchPad = new TouchPad(this, new TouchPad.Host() {
            @Override public int gameState() { return nativeTouchPadState(); }
            @Override public void pad(boolean active, int buttons, int leftTrigger, int rightTrigger, int lx, int ly, int rx, int ry) {
                nativeTouchPad(active, buttons, leftTrigger, rightTrigger, lx, ly, rx, ry);
            }
            @Override public void pointer(float x, float y) { nativePointer(x, y, false); }
            @Override public void mouseButton(boolean down) { nativeButton(down); }
            @Override public void mouseWheel(int delta) { nativeMouseWheel(delta); }
        }, pad);
        root.addView(touchPad, new FrameLayout.LayoutParams(-1, -1));
        input.setPadUse(touchPad::padUsed);
        GameInput.logInputDevices();
        /* The PC game's splash (BmGame/Splash/PC/Splash.bmp, composed at build time by tools/launcher_art.py)
           from Play until the game's first frame, over the surface and the touch controls. */
        int splashImage = getResources().getIdentifier("game_splash", "drawable", getPackageName());
        if (splashImage != 0) {
            splash = new android.widget.ImageView(this);
            splash.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            splash.setImageResource(splashImage);
            splash.setBackgroundColor(0xFF000000);
            root.addView(splash, new FrameLayout.LayoutParams(-1, -1));
        }
        status = new TextView(this);
        status.setTextColor(0xFFFFFFFF);
        status.setBackgroundColor(0xC0000000);
        status.setTextSize(18);
        status.setPadding(24, 16, 24, 16);
        status.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams label = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        root.addView(status, label);
        status.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                           Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            }
        });
        setContentView(root);
        String requested = getIntent().getStringExtra("renderer");
        if ("gles".equals(requested) || "dxvk".equals(requested) || "dxvk-turnip".equals(requested) || "dxvk-panvk".equals(requested)) {
            renderer = requested;
        } else {
            String saved = portPreferences.getString("renderer", "dxvk-turnip");
            renderer = "dxvk".equals(saved) || "gles".equals(saved) || "dxvk-panvk".equals(saved) ? saved : "dxvk-turnip";
            startIfReady();
        }
    }

    private void startIfReady() {
        if (started || !surfaceReady || renderer == null || displayWidth <= 0 || displayHeight <= 0 || displayWidth < displayHeight) return;
        File game = gameFolder();
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            refuse(String.format(say("The game needs access to its files. Tap to allow access to %s.",
                "Игре нужен доступ к её файлам. Нажмите, чтобы разрешить доступ к %s.",
                "Das Spiel braucht Zugriff auf seine Dateien. Tippen Sie, um den Zugriff auf %s zu erlauben.",
                "Gra potrzebuje dostępu do swoich plików. Dotknij, aby zezwolić na dostęp do %s."), game.getParent()));
            return;
        }
        if (Build.VERSION.SDK_INT == 29 && checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE") != 0) {
            requestPermissions(new String[]{"android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE"}, 1);
            return;
        }
        if (!GameFiles.isDirectory(game, "BmGame")) {
            refuse(String.format(say("Game data not found: %s.", "Не найдены данные игры: %s.",
                "Spieldaten nicht gefunden: %s.", "Nie znaleziono danych gry: %s."), game));
            return;
        }
        File external = getExternalFilesDir(null);
        if (external == null) {
            refuse(say("The app's storage is unavailable.", "Хранилище приложения недоступно.",
                "Der Speicher der App ist nicht verfügbar.", "Pamięć aplikacji jest niedostępna."));
            return;
        }
        File userdata = new File(external, "userdata");
        if (!userdata.isDirectory() && !userdata.mkdirs()) {
            refuse(say("Could not create the userdata folder.", "Не удалось создать папку userdata.",
                "Der Ordner userdata konnte nicht angelegt werden.", "Nie udało się utworzyć folderu userdata."));
            return;
        }
        int renderWidth, renderHeight;
        try {
            if (portPreferences.getString("language", null) == null) {
                portPreferences.put("language", GameSettings.defaultLanguage(game, java.util.Locale.getDefault()));
                portPreferences.save();
            }
            if ("dxvk-turnip".equals(renderer)) {
                File debug = new File(userdata, "tu-debug.txt");
                if (!debug.exists() && !debug.createNewFile()) throw new IOException("Cannot create driver diagnostics file");
            }
            /* DXVK on PanVK: this game draws its shadow volumes the way the shared code's box needs
               (panvk_tuning.h). userdata/env.txt can still say otherwise. */
            if ("dxvk-panvk".equals(renderer)) {
                try { android.system.Os.setenv("VOID_SHADOW_VOLUME_BOXES", "1", true); }
                catch (android.system.ErrnoException error) { android.util.Log.w("Arkham", "PanVK setting: " + error); }
            }
            /* The display's resolution: the render scale lowers only the 3D scene, never the interface. */
            renderHeight = displayHeight;
            renderWidth = GameSettings.renderWidth(displayWidth, displayHeight, renderHeight);
            /* Arkham City keeps its own settings (userdata/Documents/WB Games/...). The launcher's resolution,
               graphics and language options go into them here; "game" (or a start without the launcher) leaves the
               game's resolution and restores its graphics settings: the game has no menu for them. */
            int written = ArkhamConfig.apply(userdata, android.system.Os.getenv("PORT_OPTION_RESOLUTION"),
                android.system.Os.getenv("PORT_OPTION_GAME_LANGUAGE"),
                /* The menu can raise the cap while the game runs: its own smoother then allows the display's rate. */
                launch != null && launch.overlayMenu() ? fpsLimit("display") : fpsLimit(),
                android.system.Os.getenv("PORT_OPTION_PICTURE_SHAPE"), renderWidth, renderHeight);
            int graphics = ArkhamConfig.graphics(userdata, GameActivity::option);
            android.util.Log.i("Arkham", "graphics " + option("graphics") + ": " + graphics + " settings file(s) changed");
            String camera = android.system.Os.getenv("PORT_OPTION_CAMERA_SENSITIVITY");
            try {
                if (camera != null && !camera.trim().isEmpty() && ArkhamConfig.cameraSpeed(userdata, Integer.parseInt(camera.trim()))) ++written;
            } catch (NumberFormatException ignored) { }
            if (written > 0) android.util.Log.i("Arkham", "launcher options written to " + written + " settings file(s)");
        } catch (IOException | IllegalArgumentException error) {
            refuse(say("Could not prepare the game's settings: ", "Не удалось подготовить настройки игры: ",
                "Die Spieleinstellungen konnten nicht vorbereitet werden: ", "Nie udało się przygotować ustawień gry: ") + error.getMessage());
            return;
        }
        fpsLimit = fpsLimit();
        int error = nativePostfx(portPreferences.getBoolean("fsr1",false),portPreferences.getBoolean("antialias",false));
        if (error == 0) error = nativeConfigure(fpsLimit, getIntent().getIntExtra("queryWaitUs", 0),
            getIntent().getIntExtra("precacheWaitUs", 50), getIntent().getBooleanExtra("benchmark", false));
        if (error == 0) error = nativeStart(userdata.getAbsolutePath(), renderer, getIntent().getBooleanExtra("fixedSeed", false), renderWidth, renderHeight,
            portPreferences.getInt("executionMode", 0) == 1 ? 1 : 0);
        if (error != 0) {
            refuse(say("Could not start the game thread: ", "Не удалось запустить игровой поток: ",
                "Der Spiel-Thread konnte nicht gestartet werden: ", "Nie udało się uruchomić wątku gry: ") + error);
            return;
        }
        started = true;
        /* The launcher's FPS counter (1: DXVK's fps and frametimes items, 2: with the system lines, 3: the frame
           rate alone), the same overlay with every renderer. DXVK's own HUD stays available through userdata/dxvk.conf. */
        showCounter(android.system.Os.getenv("PORT_OPTION_FPS_COUNTER"));
        if (launch != null) launch.starting();
        touchPad.start();
        status.setClickable(false);
        /* The splash says the game is loading; the label stays for messages (errors, the game's exit code). */
        if (splash != null) status.setVisibility(View.GONE);
        else status.setText(say("Loading Batman: Arkham City — ", "Загрузка Batman: Arkham City — ", "Batman: Arkham City wird geladen — ",
            "Wczytywanie Batman: Arkham City — ") + ("dxvk-turnip".equals(renderer) ? "DXVK (Turnip)" : "dxvk-panvk".equals(renderer) ? "DXVK (PanVK)" : renderer.startsWith("dxvk") ? "DXVK (Vulkan)" : "OpenGL ES") + "…");
        handler.post(progress);
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        nativeSurface(holder.getSurface());
        surfaceReady = true;
        startIfReady();
    }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        displayWidth = width;
        displayHeight = height;
        nativeSurface(holder.getSurface());
        startIfReady();
    }
    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        input.release();
        input.releaseGamepad(true);
        nativeSurface(null);
    }
    @Override protected void onResume() {
        super.onResume();
        if (portPreferences != null) {
            ((android.hardware.input.InputManager) getSystemService(INPUT_SERVICE)).registerInputDeviceListener(gamepads, handler);
            updatePowerSnapshot(); nativePause(menuOpen()); startIfReady();
        }
        if (fpsOverlay != null && !menuOpen()) fpsOverlay.start();
        if (touchPad != null && started && !menuOpen()) touchPad.start();
    }
    @Override protected void onPause() {
        if (touchPad != null) touchPad.stop();
        if (portPreferences != null)
            ((android.hardware.input.InputManager) getSystemService(INPUT_SERVICE)).unregisterInputDeviceListener(gamepads);
        if (input != null) { input.release(); input.releaseGamepad(true); }
        if (fpsOverlay != null) fpsOverlay.stop();
        if (nativeLoaded) nativePause(true);
        flushPortSettings();
        super.onPause();
    }
    @Override protected void onStop() {
        flushPortSettings();
        super.onStop();
    }
    @Override protected void onDestroy() {
        handler.removeCallbacks(progress);
        if (overlay != null) nativeHold(false);
        if (fpsOverlay != null) fpsOverlay.stop();
        if (input != null) input.destroy();
        flushPortSettings();
        super.onDestroy();
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == 1 && results.length > 0 && results[0] == 0) startIfReady();
    }
    @Override public void onBackPressed() { back(); }

    /** Back before the game started (files or access missing) leads to the launcher; in the game it is the
     *  game's Escape until the settings menu is there, which takes it from then on. */
    private void back() {
        if (!started) {
            if (launch != null) {
                Launch.openLauncher(this, launch.distribution());
                finish();
            } else {
                super.onBackPressed();
            }
            return;
        }
        nativeKey(27, true);
        nativeKey(27, false);
    }
    private long backDownTime = -1;
    /** A touch no view took: the on-screen pad hidden in play. It does nothing; it was the left mouse button
     *  once, which the game takes as an attack. Menus take touches through the pad even while it is hidden. */
    @Override public boolean onTouchEvent(MotionEvent event) {
        return started || super.onTouchEvent(event);
    }
    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (overlay != null && overlay.motion(event)) return true;
        if (started && input != null && input.gamepadMotion(event)) return true;
        return super.dispatchGenericMotionEvent(event);
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (overlay != null && overlay.key(event)) return true;
        return gameKey(event) || super.dispatchKeyEvent(event);
    }

    private boolean gameKey(KeyEvent event) {
        int key = event.getKeyCode(), vk = 0;
        if (started && input != null && key != KeyEvent.KEYCODE_BACK && input.gamepadKey(event)) return true;
        if (key == KeyEvent.KEYCODE_BACK) {
            if (!started) {
                if (event.getAction() == KeyEvent.ACTION_UP) back();
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                backDownTime = event.getDownTime();
                keysDown.set(27);   // released with the rest should the menu take the UP
                nativeKey(27, true);
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_UP) {
                if (backDownTime == event.getDownTime()) {
                    keysDown.clear(27);
                    nativeKey(27, false);
                    backDownTime = -1;
                }
                return true;
            }
        }
        if (key >= KeyEvent.KEYCODE_A && key <= KeyEvent.KEYCODE_Z) vk = 'A' + key - KeyEvent.KEYCODE_A;
        else if (key >= KeyEvent.KEYCODE_0 && key <= KeyEvent.KEYCODE_9) vk = '0' + key - KeyEvent.KEYCODE_0;
        else if (key >= KeyEvent.KEYCODE_F1 && key <= KeyEvent.KEYCODE_F12) vk = 0x70 + key - KeyEvent.KEYCODE_F1;
        else if (key == KeyEvent.KEYCODE_SPACE) vk = 32;
        else if (key == KeyEvent.KEYCODE_ENTER) vk = 13;
        else if (key == KeyEvent.KEYCODE_GRAVE) vk = 0xC0;
        else if (key == KeyEvent.KEYCODE_MINUS) vk = 0xBD;
        else if (key == KeyEvent.KEYCODE_PERIOD) vk = 0xBE;
        else if (key == KeyEvent.KEYCODE_DEL) vk = 8;
        else if (key == KeyEvent.KEYCODE_ESCAPE) vk = 27;
        else if (key == KeyEvent.KEYCODE_DPAD_UP) vk = 0x26;
        else if (key == KeyEvent.KEYCODE_DPAD_DOWN) vk = 0x28;
        else if (key == KeyEvent.KEYCODE_DPAD_LEFT) vk = 0x25;
        else if (key == KeyEvent.KEYCODE_DPAD_RIGHT) vk = 0x27;
        else if (key == KeyEvent.KEYCODE_TAB) vk = 9;
        if (vk != 0 && (event.getAction() == KeyEvent.ACTION_DOWN || event.getAction() == KeyEvent.ACTION_UP)) {
            boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
            keysDown.set(vk, down);
            nativeKey(vk, down);
            return true;
        }
        return false;
    }
}
