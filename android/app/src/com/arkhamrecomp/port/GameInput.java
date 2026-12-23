package com.arkhamrecomp.port;

import port.app.*;

import android.content.Context;
import android.os.Build;
import android.os.CombinedVibration;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;

/** The game's input outside the on-screen pad (TouchPad): a physical gamepad as XInput controller 0 with its
 *  rumble.
 *
 *  Not a View, on purpose: the activity routes key and motion events here (dispatchKeyEvent,
 *  dispatchGenericMotionEvent), so nothing over the game holds the focus. A focused full-screen view
 *  got Android's default focus highlight, a translucent white layer over the whole picture, as soon as a
 *  controller key took the window out of touch mode (issue 61). */
final class GameInput {
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Vibrator vibrator;
    private boolean focused=true;

    GameInput(Context context) {
        vibrator=context.getSystemService(Vibrator.class);
    }

    /** The window gained or lost the focus: without it Android sends no further edges, so input is released
     *  and the controller stops rumbling. */
    void windowFocus(boolean value) {
        focused=value;
        if(!value)release();
    }
    /** Touch input lets go; the pad's own state stays as the hand holds it. */
    void release() {
        GameActivity.nativeTouchReset();
    }
    /** The activity ends: no rumble outlives it. */
    void destroy() {
        handler.removeCallbacks(rumblePoll);rumblePolling=false;rumble(0);release();
    }

    // ---------------------------------------------------------------- gamepad
    /** The pad's XINPUT_GAMEPAD: buttons from key events and from a hat D-pad, sticks with
     *  Android's y down, analog triggers and digital L2/R2. Tracked in every context; the game reads XInput in its
     *  menus too (and shows the pad's buttons when it does), so the pad stays a pad there. */
    private static final int PAD_UP=0x0001,PAD_DOWN=0x0002,PAD_LEFT=0x0004,PAD_RIGHT=0x0008;
    private int padKeys,padHat;
    private float padX,padY,padRX,padRY,padLT,padRT,padKeyLT,padKeyRT;
    private boolean padPresent;
    static boolean gamepad(InputEvent event) {
        int source=event.getSource();
        return (source&InputDevice.SOURCE_GAMEPAD)==InputDevice.SOURCE_GAMEPAD||
            (source&InputDevice.SOURCE_JOYSTICK)==InputDevice.SOURCE_JOYSTICK;
    }
    /** An axis as Android reports it, within -1..1: the game's bindings apply their own dead zones. */
    private static float raw(MotionEvent event,int axis) {
        float value=event.getAxisValue(axis);
        return Float.isFinite(value)?Math.max(-1,Math.min(1,value)):0;
    }
    private static float deadZone(float value,float flat) {
        float dead=Math.max(.15f,flat);
        if(!Float.isFinite(value)||Math.abs(value)<dead)return 0;
        return Math.copySign(Math.min(1,(Math.abs(value)-dead)/(1-dead)),value);
    }
    static int stick16(float value) { return Math.round(Math.max(-1,Math.min(1,value))*32767); }
    /** The XINPUT_GAMEPAD wButtons bit of a gamepad key; L2 and R2 are the triggers. */
    static int padButton(int key) {
        switch(key) {
        case KeyEvent.KEYCODE_DPAD_UP:return PAD_UP;
        case KeyEvent.KEYCODE_DPAD_DOWN:return PAD_DOWN;
        case KeyEvent.KEYCODE_DPAD_LEFT:return PAD_LEFT;
        case KeyEvent.KEYCODE_DPAD_RIGHT:return PAD_RIGHT;
        case KeyEvent.KEYCODE_BUTTON_START:return 0x0010;
        case KeyEvent.KEYCODE_BUTTON_SELECT:return 0x0020;
        case KeyEvent.KEYCODE_BUTTON_THUMBL:return 0x0040;
        case KeyEvent.KEYCODE_BUTTON_THUMBR:return 0x0080;
        case KeyEvent.KEYCODE_BUTTON_L1:return 0x0100;
        case KeyEvent.KEYCODE_BUTTON_R1:return 0x0200;
        case KeyEvent.KEYCODE_BUTTON_A:return 0x1000;
        case KeyEvent.KEYCODE_BUTTON_B:return 0x2000;
        case KeyEvent.KEYCODE_BUTTON_X:return 0x4000;
        case KeyEvent.KEYCODE_BUTTON_Y:return 0x8000;
        default:return 0;
        }
    }
    /** The pad's state to input.c, which shows it to the game. */
    private void padSubmit() {
        int lt=Math.round(255*Math.max(padLT,padKeyLT)),rt=Math.round(255*Math.max(padRT,padKeyRT));
        GameActivity.nativeGamepad(padPresent,padKeys|padHat,lt,rt,stick16(padX),stick16(-padY),stick16(padRX),stick16(-padRY));
        if(padPresent&&!rumblePolling){rumblePolling=true;handler.postDelayed(rumblePoll,RUMBLE_POLL_MS);}
    }
    /** A gamepad button: true when it was the pad's (the activity then passes it on no further). */
    boolean gamepadKey(KeyEvent event) {
        if(!gamepad(event))return false;
        padDevice=event.getDeviceId();
        int key=event.getKeyCode();
        if(event.getAction()!=KeyEvent.ACTION_DOWN&&event.getAction()!=KeyEvent.ACTION_UP)return false;
        boolean down=event.getAction()==KeyEvent.ACTION_DOWN;
        int bit=padButton(key);
        boolean trigger=key==KeyEvent.KEYCODE_BUTTON_L2||key==KeyEvent.KEYCODE_BUTTON_R2;
        if(bit!=0||trigger) {
            if(key==KeyEvent.KEYCODE_BUTTON_L2)padKeyLT=down?1:0;
            else if(key==KeyEvent.KEYCODE_BUTTON_R2)padKeyRT=down?1:0;
            else padKeys=down?padKeys|bit:padKeys&~bit;
            padPresent=true;
            padSubmit();
            if(down)padUsed(event);
        }
        // A controller's centre button is taken too, as before: no view gets a click from it.
        return bit!=0||trigger||key==KeyEvent.KEYCODE_DPAD_CENTER;
    }
    /** Gamepad sticks, triggers and a D-pad reported as a hat: true when they were the pad's. */
    boolean gamepadMotion(MotionEvent event) {
        if((event.getSource()&InputDevice.SOURCE_JOYSTICK)!=InputDevice.SOURCE_JOYSTICK||event.getActionMasked()!=MotionEvent.ACTION_MOVE)return false;
        padDevice=event.getDeviceId();
        padX=raw(event,MotionEvent.AXIS_X);padY=raw(event,MotionEvent.AXIS_Y);
        padRX=raw(event,MotionEvent.AXIS_Z);padRY=raw(event,MotionEvent.AXIS_RZ);
        if(padRX==0&&padRY==0){padRX=raw(event,MotionEvent.AXIS_RX);padRY=raw(event,MotionEvent.AXIS_RY);}
        padLT=Math.max(0,Math.max(raw(event,MotionEvent.AXIS_LTRIGGER),raw(event,MotionEvent.AXIS_BRAKE)));
        padRT=Math.max(0,Math.max(raw(event,MotionEvent.AXIS_RTRIGGER),raw(event,MotionEvent.AXIS_GAS)));
        float hatX=Math.signum(deadZone(event.getAxisValue(MotionEvent.AXIS_HAT_X),.5f));
        float hatY=Math.signum(deadZone(event.getAxisValue(MotionEvent.AXIS_HAT_Y),.5f));
        padHat=(hatX<0?PAD_LEFT:hatX>0?PAD_RIGHT:0)|(hatY<0?PAD_UP:hatY>0?PAD_DOWN:0);
        padPresent=true;
        padSubmit();
        if(padMoved(padX,padY,padRX,padRY,padLT,padRT,padHat))padUsed(event);
        return true;
    }
    /** An attached controller is shown to the game before its first event: the title asks
     *  ARPlayerController.IsGamepadConnected once ("Press START", else PC's "Click to Start"), and the game
     *  polls XInput only for pads it already saw connected. */
    void announceGamepad() {
        if(!padPresent&&gamepadAttached()){padPresent=true;padSubmit();}
    }
    /** Focus, the surface or the pad itself is gone: Android sends no further edges, so neutral. */
    void releaseGamepad(boolean attached) {
        rumble(0);
        padKeys=padHat=0;padX=padY=padRX=padRY=padLT=padRT=padKeyLT=padKeyRT=0;
        if(padPresent){padPresent=attached;GameActivity.nativeGamepad(attached,0,0,0,0,0,0,0);}
    }
    /** Whether a gamepad or joystick is still attached (after a device was removed). Only for what the game is
     *  told (XInput presence, the title's prompt): some phones have built-in devices that report joystick or
     *  gamepad sources, so the touch controls follow the input actually used instead (padUse). */
    static boolean gamepadAttached() {
        for(int id:InputDevice.getDeviceIds())
            if(Gamepads.controllerDevice(InputDevice.getDevice(id)))return true;
        return false;
    }
    /** Every physical input device to the log: a diagnosis of controller detection on a player's phone. */
    static void logInputDevices() {
        for(int id:InputDevice.getDeviceIds()) {
            InputDevice device=InputDevice.getDevice(id);
            if(device==null||device.isVirtual())continue;
            android.util.Log.i("Arkham",String.format(java.util.Locale.ROOT,"input device %s (%04x:%04x) sources 0x%x%s",
                device.getName(),device.getVendorId(),device.getProductId(),device.getSources(),
                Gamepads.fullGamepad(device)?" gamepad":Gamepads.controllerDevice(device)?" controller source":""));
        }
    }

    /** Told when a controller is really used (a button pressed, a stick or trigger moved well past its rest),
     *  with the device's id. */
    interface PadUse { void used(int deviceId); }
    private PadUse padUse;
    void setPadUse(PadUse listener) { padUse=listener; }
    private void padUsed(InputEvent event) {
        if(padUse!=null&&Gamepads.controllerDevice(event.getDevice()))padUse.used(event.getDeviceId());
    }
    /** Deliberate use, not a sensor's drift or a resting trigger: half the travel, or a hat direction. */
    static boolean padMoved(float x,float y,float rx,float ry,float lt,float rt,int hat) {
        float most=Math.max(Math.max(Math.abs(x),Math.abs(y)),Math.max(Math.abs(rx),Math.abs(ry)));
        return hat!=0||most>=.5f||lt>=.5f||rt>=.5f;
    }

    // ------------------------------------------------------------------ rumble
    /** The game sets motor speeds through XInputSetState; they drive the vibrators of the gamepad in hand. A
     *  handheld's built-in controls often have none of their own (the Retroid Pocket 5's pad has no force
     *  feedback; the device's motor is a separate haptics input), and Android reports such a pad as external, so
     *  with the launcher's device_rumble (on unless set to 0) a pad without vibrators rumbles through the system
     *  vibrator, both motors mixed into one strength. A one-shot outlasts the poll and is renewed before it ends,
     *  so a steady rumble has no gaps. */
    private static final long RUMBLE_POLL_MS=40,RUMBLE_MS=1000,RUMBLE_RENEW_MS=800;
    private int padDevice=-1,rumbleMotors,rumbleLogged;
    /** The pad whose fallback to the device's vibrator was logged: once per pad, not on every rumble. */
    private String deviceRumbleLogged;
    private long rumbleSince;
    private boolean rumblePolling;
    /** The system vibrator is rumbling for built-in controls (so a stop cancels it, and only then). */
    private boolean systemRumble;
    private boolean deviceRumble=!"0".equals(android.system.Os.getenv("PORT_OPTION_DEVICE_RUMBLE"));
    /** The launcher's device_rumble, changed while the game runs. */
    void deviceRumble(boolean on) {
        if(!on)rumble(0);
        deviceRumble=on;
    }
    private final Runnable rumblePoll=new Runnable() {
        @Override public void run() {
            rumble(padPresent&&focused?GameActivity.nativeRumble():0);
            if(padPresent)handler.postDelayed(this,RUMBLE_POLL_MS);
            else rumblePolling=false;
        }
    };
    /** Left (low-frequency) motor in the high 16 bits, right in the low 16, as XInput has them. */
    private void rumble(int motors) {
        long now=SystemClock.uptimeMillis();
        if(motors==rumbleMotors&&(motors==0||now-rumbleSince<RUMBLE_RENEW_MS))return;
        boolean stop=motors==0;
        rumbleMotors=motors;rumbleSince=now;
        InputDevice device=padDevice>=0?InputDevice.getDevice(padDevice):null;
        int left=motors>>>16,right=motors&0xFFFF;
        if(!stop&&rumbleLogged<3) {
            ++rumbleLogged;
            android.util.Log.i("Arkham","gamepad rumble "+left+"/"+right+" for "+(device==null?"no device":device.getName()));
        }
        if(device==null){systemRumble(0,stop);return;}
        try {
            if(!padHasVibrator(device)) {
                if(!deviceRumble)return;
                if(!stop&&!device.getDescriptor().equals(deviceRumbleLogged)) {
                    deviceRumbleLogged=device.getDescriptor();
                    android.util.Log.i("Arkham","gamepad rumble through the device's vibrator ("+device.getName()+" has none)");
                }
                systemRumble(Math.max(left,right),stop);
                return;
            }
            if(Build.VERSION.SDK_INT>=31) {
                VibratorManager manager=device.getVibratorManager();
                int[] ids=manager.getVibratorIds();
                if(stop){manager.cancel();return;}
                CombinedVibration.ParallelCombination all=CombinedVibration.startParallel();
                if(ids.length>=2) {
                    // A rumble pad's channels: 0 its strong (left, low-frequency) motor, 1 its weak one.
                    if(left>0)all.addVibrator(ids[0],rumbleShot(left));
                    if(right>0)all.addVibrator(ids[1],rumbleShot(right));
                } else all.addVibrator(ids[0],rumbleShot(Math.max(left,right)));
                manager.vibrate(all.combine());
            } else {
                Vibrator pad=device.getVibrator();
                if(!pad.hasVibrator())return;
                if(stop)pad.cancel();
                else pad.vibrate(rumbleShot(Math.max(left,right)));
            }
        } catch(RuntimeException e) {
            android.util.Log.w("Arkham","gamepad rumble: "+e);
        }
    }
    private static boolean padHasVibrator(InputDevice device) {
        if(Build.VERSION.SDK_INT>=31)return device.getVibratorManager().getVibratorIds().length>0;
        return device.getVibrator().hasVibrator();
    }
    private void systemRumble(int speed,boolean stop) {
        if(vibrator==null||!vibrator.hasVibrator())return;
        if(stop){if(systemRumble)vibrator.cancel();systemRumble=false;return;}
        systemRumble=true;
        vibrator.vibrate(rumbleShot(speed));
    }
    private static VibrationEffect rumbleShot(int speed) {
        return VibrationEffect.createOneShot(RUMBLE_MS,Math.max(1,Math.min(255,Math.round(speed*255f/65535f))));
    }
}
