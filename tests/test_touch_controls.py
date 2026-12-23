"""Exercise the game's input outside the on-screen pad (GameInput, GameActivity) without Android or JNI."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / 'android/app/src/com/arkhamrecomp/port'


def run_java(test, program, main):
    """Compiles program (one source; main names its class, with its package if it declares one) and runs it."""
    if 'JAVA_HOME' not in os.environ:
        test.skipTest('JAVA_HOME is not set')
    java = Path(os.environ['JAVA_HOME']) / 'bin'
    with tempfile.TemporaryDirectory() as temporary:
        path = Path(temporary) / (main.rsplit('.', 1)[-1] + '.java')
        path.write_text(program, encoding='utf-8')
        for command in ([java / 'javac.exe', '--release', '8', '-d', temporary, path],
                        [java / 'java.exe', '-ea', '-cp', temporary, main]):
            result = subprocess.run(list(map(str, command)), capture_output=True, text=True)
            test.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        print(result.stdout.strip())


class TouchControlsTest(unittest.TestCase):
    @staticmethod
    def _method(source, signature):
        begin = source.index(signature)
        end = source.index("{", begin) + 1
        depth = 1
        while depth:
            depth += (source[end] == "{") - (source[end] == "}")
            end += 1
        return source[begin:end]

    def test_no_focusable_view_over_the_game(self):
        # A controller key leaves touch mode, and Android then draws its default focus highlight over the focused
        # view: over a full-screen one, the whole picture looked washed out (issue 61). The game's input is a plain
        # class that the activity feeds, and no view of the game's own takes the focus.
        source = (APP / 'GameInput.java').read_text(encoding='utf-8')
        self.assertRegex(source, r'\nfinal class GameInput \{')
        for path in APP.glob('*.java'):
            text = path.read_text(encoding='utf-8')
            self.assertNotRegex(text, r'setFocusable(InTouchMode)?\(true\)', path.name)
            self.assertNotRegex(text, r'requestFocus\(\)', path.name)
        activity = (APP / 'GameActivity.java').read_text(encoding='utf-8')
        for call in ('input.gamepadKey(event)', 'input.gamepadMotion(event)'):
            self.assertIn(call, activity)
        # Swipes stay on the right stick (TouchPad's default): mouse movement makes the game ignore the sticks, so
        # walking stopped while a swipe turned the camera.
        self.assertNotRegex(activity, r'boolean look\(')
        # A touch no view takes (the pad hidden in play) does nothing: it was a left click, an attack in play.
        touch = self._method(activity, '@Override public boolean onTouchEvent')
        self.assertNotRegex(touch, r'native(Touch|Button|Pointer)\(')

    def test_gamepad_buttons_and_sticks(self):
        source = (APP / 'GameInput.java').read_text(encoding='utf-8')
        methods = '\n'.join(self._method(source, name) for name in ('static int padButton(', 'static int stick16('))
        constants = re.search(r'    private static final int PAD_UP=[^;]*;', source).group(0)
        program = r'''
class KeyEvent {
    static final int KEYCODE_DPAD_UP=19,KEYCODE_DPAD_DOWN=20,KEYCODE_DPAD_LEFT=21,KEYCODE_DPAD_RIGHT=22,KEYCODE_BUTTON_START=108,
        KEYCODE_BUTTON_SELECT=109,KEYCODE_BUTTON_THUMBL=106,KEYCODE_BUTTON_THUMBR=107,KEYCODE_BUTTON_L1=102,KEYCODE_BUTTON_R1=103,
        KEYCODE_BUTTON_A=96,KEYCODE_BUTTON_B=97,KEYCODE_BUTTON_X=99,KEYCODE_BUTTON_Y=100,KEYCODE_BUTTON_L2=104,KEYCODE_BUTTON_R2=105;
}
public class PadCheck {
''' + constants + '\n' + methods + r'''
    public static void main(String[] args){
        // XINPUT_GAMEPAD wButtons.
        int[][] map={{19,0x1},{20,0x2},{21,0x4},{22,0x8},{108,0x10},{109,0x20},{106,0x40},{107,0x80},{102,0x100},{103,0x200},
            {96,0x1000},{97,0x2000},{99,0x4000},{100,0x8000}};
        int all=0;for(int[] m:map){assert padButton(m[0])==m[1]:m[0];all|=m[1];}
        assert all==0xF3FF&&padButton(104)==0&&padButton(105)==0&&padButton(0)==0;
        assert stick16(1)==32767&&stick16(-1)==-32767&&stick16(2)==32767&&stick16(0)==0&&stick16(.5f)==16384;
        System.out.println("PASS gamepad keys map to XINPUT_GAMEPAD buttons (L2/R2 are triggers); sticks clamp to 16 bits");
    }
}
'''
        run_java(self, program, 'PadCheck')

    def test_activity_back_edge_ownership(self):
        activity = (APP / 'GameActivity.java').read_text(encoding='utf-8')
        dispatch = '\n'.join(self._method(activity, name) for name in (
            '@Override public boolean dispatchKeyEvent', 'private boolean gameKey', 'private void releaseKeys'))
        program = r'''
class KeyEvent {
    static final int ACTION_DOWN=0,ACTION_UP=1,KEYCODE_BACK=4,KEYCODE_ESCAPE=111,KEYCODE_A=29,KEYCODE_Z=54,
        KEYCODE_0=7,KEYCODE_9=16,KEYCODE_F1=131,KEYCODE_F12=142,KEYCODE_SPACE=62,KEYCODE_ENTER=66,
        KEYCODE_GRAVE=68,KEYCODE_MINUS=69,KEYCODE_PERIOD=56,KEYCODE_DEL=67,KEYCODE_DPAD_UP=19,KEYCODE_DPAD_DOWN=20,
        KEYCODE_DPAD_LEFT=21,KEYCODE_DPAD_RIGHT=22,KEYCODE_TAB=61,KEYCODE_BUTTON_A=96;
    final int action,key;final long downTime;
    KeyEvent(int action,int key,long downTime){this.action=action;this.key=key;this.downTime=downTime;}
    int getAction(){return action;}int getKeyCode(){return key;}long getDownTime(){return downTime;}
}
class ActivityBase { public boolean dispatchKeyEvent(KeyEvent event){return false;} }
class Input {
    int pads;boolean gamepadKey(KeyEvent event){if(event.getKeyCode()!=KeyEvent.KEYCODE_BUTTON_A)return false;++pads;return true;}
}
/* The settings menu over the game: takes Back, and everything while it is open. */
class Menu {
    boolean open;
    boolean key(KeyEvent event){if(event.getKeyCode()==KeyEvent.KEYCODE_BACK){if(event.getAction()==1)open=!open;return true;}return open;}
}
public class ActivityBackCheck extends ActivityBase {
    Menu overlay;final java.util.BitSet keysDown=new java.util.BitSet();
    Input input=new Input();long backDownTime=-1;boolean started=true;int launcher;
    void back(){++launcher;}
    final java.util.ArrayList<Integer> nativeEdges=new java.util.ArrayList<>();
    void nativeKey(int vk,boolean down){nativeEdges.add(down?vk:-vk);}
''' + dispatch + r'''
    boolean deliver(int action,int key,long time){return dispatchKeyEvent(new KeyEvent(action,key,time));}
    public static void main(String[] args) {
        ActivityBackCheck view=new ActivityBackCheck();
        // Back is the game's Escape: DOWN (and its repeats) press, the matching UP releases once.
        assert view.deliver(0,4,100)&&view.deliver(0,4,100)&&view.deliver(1,4,100)&&view.deliver(1,4,100);
        assert view.nativeEdges.equals(java.util.Arrays.asList(27,27,-27)):view.nativeEdges;
        // An orphan UP (its DOWN went elsewhere) reaches no game.
        view.nativeEdges.clear();assert view.deliver(1,4,150)&&view.nativeEdges.isEmpty();
        assert view.dispatchKeyEvent(new KeyEvent(0,111,500))&&view.dispatchKeyEvent(new KeyEvent(1,111,500));
        assert view.nativeEdges.equals(java.util.Arrays.asList(27,-27));
        // Keyboard arrows and Tab reach the original UI; a gamepad button goes to the pad.
        view.nativeEdges.clear();
        assert view.dispatchKeyEvent(new KeyEvent(0,19,700))&&view.dispatchKeyEvent(new KeyEvent(1,19,700))&&view.dispatchKeyEvent(new KeyEvent(0,61,701));
        assert view.nativeEdges.equals(java.util.Arrays.asList(0x26,-0x26,9));
        view.nativeEdges.clear();assert view.dispatchKeyEvent(new KeyEvent(0,96,702))&&view.input.pads==1&&view.nativeEdges.isEmpty();
        // Back and A held while the settings menu appears: let go once, and nothing reaches the game behind it.
        view.releaseKeys();view.nativeEdges.clear();view.deliver(0,4,750);view.deliver(0,29,751);
        view.overlay=new Menu();assert view.deliver(1,4,750)&&view.overlay.open;view.releaseKeys();
        assert view.nativeEdges.equals(java.util.Arrays.asList(27,65,-27,-65)):view.nativeEdges;
        view.nativeEdges.clear();view.releaseKeys();assert view.deliver(1,29,751)&&view.deliver(0,111,760)&&view.nativeEdges.isEmpty();
        // Closed again, a keyboard's Escape is the game's and Back is not.
        assert view.deliver(0,4,770)&&view.deliver(1,4,770)&&!view.overlay.open&&view.nativeEdges.isEmpty();
        assert view.deliver(0,111,780)&&view.deliver(1,111,780)&&view.nativeEdges.equals(java.util.Arrays.asList(27,-27));
        view.overlay=null;view.backDownTime=-1;view.nativeEdges.clear();
        // Before the game started, Back (UP) leads to the launcher once and reaches no game.
        view.started=false;assert view.dispatchKeyEvent(new KeyEvent(0,4,800))&&view.launcher==0;
        assert view.dispatchKeyEvent(new KeyEvent(1,4,800))&&view.launcher==1&&view.nativeEdges.isEmpty();
        assert !view.dispatchKeyEvent(new KeyEvent(0,96,801))&&view.input.pads==1;
        System.out.println("PASS Activity key routing: Back is Escape with matched edges, orphan UP neutral; arrows/Tab; gamepad to the pad; back before the start opens the launcher");
    }
}
'''
        run_java(self, program, 'ActivityBackCheck')

    def test_external_device_detection(self):
        shared = (ROOT / 'ext/android-port-app/src/port/app/Gamepads.java').read_text(encoding='utf-8')
        source = (APP / 'GameInput.java').read_text(encoding='utf-8')
        gamepads = '\n'.join(self._method(shared, name) for name in (
            'public static boolean controllerDevice', 'public static boolean fullGamepad', 'public static int fullGamepadId'))
        methods = '\n'.join(self._method(source, name) for name in ('static boolean gamepadAttached', 'static boolean padMoved'))
        program = r'''
package com.arkhamrecomp.port;
class KeyEvent { static final int KEYCODE_BUTTON_A=96,KEYCODE_BUTTON_B=97; }
class MotionEvent { static final int AXIS_X=0,AXIS_Y=1; }
class InputDevice {
    static final int SOURCE_GAMEPAD=0x401,SOURCE_JOYSTICK=0x1000010,SOURCE_MOUSE=0x2002,KEYBOARD_TYPE_ALPHABETIC=2;
    static InputDevice[] devices={}; int sources,keyboard; boolean virtual,buttons,stick;
    InputDevice(int sources,int keyboard,boolean virtual){this.sources=sources;this.keyboard=keyboard;this.virtual=virtual;}
    InputDevice pad(boolean buttons,boolean stick){this.buttons=buttons;this.stick=stick;return this;}
    boolean[] hasKeys(int... keys){boolean[] has=new boolean[keys.length];java.util.Arrays.fill(has,buttons);return has;}
    Object getMotionRange(int axis,int source){return stick&&source==SOURCE_JOYSTICK?new Object():null;}
    static int[] getDeviceIds(){int[] ids=new int[devices.length];for(int i=0;i<ids.length;i++)ids[i]=i;return ids;}
    static InputDevice getDevice(int id){return devices[id];}
    int getSources(){return sources;} int getKeyboardType(){return keyboard;} boolean isVirtual(){return virtual;}
    String name=""; String getName(){return name;}
    InputDevice named(String name){this.name=name;return this;}
}
class Gamepads {
''' + gamepads + r'''
}
public class DeviceCheck {
''' + methods + r'''
    static boolean fullGamepad(InputDevice device){return Gamepads.fullGamepad(device);}
    static boolean controllerDevice(InputDevice device){return Gamepads.controllerDevice(device);}
    public static void main(String[] ignored){
        assert !gamepadAttached();
        InputDevice.devices=new InputDevice[]{new InputDevice(0x101,2,false),new InputDevice(0x2002,0,false)};assert !gamepadAttached();
        InputDevice.devices=new InputDevice[]{new InputDevice(0x401,0,false)};assert gamepadAttached();
        InputDevice.devices=new InputDevice[]{new InputDevice(0x1000010,0,false)};assert gamepadAttached();
        InputDevice.devices=new InputDevice[]{new InputDevice(0x1000411,2,true)};assert !gamepadAttached();
        InputDevice.devices=new InputDevice[]{new InputDevice(0x5103,1,false)};assert !gamepadAttached();
        InputDevice.devices=new InputDevice[]{new InputDevice(0x1000411,0,false).named("uinput-fpc")};assert !gamepadAttached();
        InputDevice.devices=new InputDevice[]{new InputDevice(0x401,0,false).named("uinput-goodix")};assert !gamepadAttached();
        InputDevice.devices=new InputDevice[]{new InputDevice(0x1000411,0,false).named("gf_input fingerprint")};assert !gamepadAttached();
        InputDevice.devices=new InputDevice[]{new InputDevice(0x1000411,0,false).named("uinput-gamesir")};assert gamepadAttached();
        InputDevice.devices=new InputDevice[]{new InputDevice(0x401,0,false).named(null)};assert gamepadAttached();
        assert controllerDevice(new InputDevice(0x1000411,0,false))&&!controllerDevice(null)&&!controllerDevice(new InputDevice(0x401,0,true));
        // Real use hides the touch pad; drift, a resting trigger or a small nudge does not.
        assert !padMoved(0,0,0,0,0,0,0)&&!padMoved(.3f,-.4f,.2f,0,.1f,.49f,0);
        assert padMoved(.5f,0,0,0,0,0,0)&&padMoved(0,0,0,-.7f,0,0,0)&&padMoved(0,0,0,0,0,.9f,0)&&padMoved(0,0,0,0,0,0,4);
        // A real gamepad (A/B and a stick: a handheld's built-in pad) for the log's "gamepad" mark.
        InputDevice handheld=new InputDevice(0x1000511,0,false).pad(true,true).named("Xbox Wireless Controller");
        assert fullGamepad(handheld)&&!fullGamepad(null);
        assert !fullGamepad(new InputDevice(0x1000010,0,false).pad(true,true).named("vendor-helper"));
        assert !fullGamepad(new InputDevice(0x1000411,0,false).pad(false,true))&&!fullGamepad(new InputDevice(0x1000411,0,false).pad(true,false));
        InputDevice.devices=new InputDevice[]{new InputDevice(0x1000010,0,false).named("vendor-helper"),handheld};assert Gamepads.fullGamepadId()==1;
        System.out.println("PASS device detection: physical pad or joystick; virtual devices and fingerprint sensors excluded, other uinput pads kept; use means half travel or a hat");
    }
}
'''
        run_java(self, program, 'com.arkhamrecomp.port.DeviceCheck')


if __name__ == "__main__":
    unittest.main()
