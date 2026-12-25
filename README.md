# Rigware Controller

Android foot-switch controller for the Livtra NanoCore, over Bluetooth or USB MIDI. Android 8 or newer. Made by [Rigware](https://saadman97.github.io/rigware-store/).

## What it does
- **Pedalboard on one screen**: every effect with its knobs, type and on/off switch. Tap an effect's name to switch it on or off, and the arrow beside it to fill the screen with it.
- **Fully editable layouts**: buttons (press on/off, or only while held), knobs, faders, XY pads, spring wheels, tilt, metronome, input meter, preset display, frames and labels. Move, resize and turn them on a grid.
- **Motion on any knob or button**: hold a knob to add one. 15 shapes, from sine to your own drawn or recorded moves, phone tilt and how hard you play. They can follow the tempo, stack, and change each other's speed and depth.
- **Scenes** save the whole sound and bring it back with one tap. **Layouts** can be saved to a file and shared.
- **Cabs**: load a WAV impulse response, or a ZIP from TONE3000, into one of the 30 cab slots.
- **Three skins**: Stage, White and Black.
- **Works with** volume keys, page-turners and keyboards. Every control has a label and actions for screen readers such as TalkBack.

## What the pedal doesn't allow
- It doesn't send its battery level or a live level meter. The status box shows the phone's battery, and the meter listens to the pedal by USB or to the phone's microphone.
- Amp captures (NAM files) have to go through Livtra's ToneCommand app.
- Only one app can be connected at a time. Now and then the pedal stops announcing itself over Bluetooth; turning its Bluetooth off and on fixes that.

## Build and install
```
export JAVA_HOME=$(brew --prefix openjdk@17)/libexec/openjdk.jdk/Contents/Home
./gradlew :app:testDebugUnitTest :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Code (app/src/main/java/com/rigware/controller)
- `Nano.kt` the pedal's effects, parameters and CC numbers
- `Protocol.kt` reading the pedal's state, and MIDI over Bluetooth packets
- `Link.kt` connection. Its comments record two quirks measured on a real pedal: ask one question at a time, and re-request the fast Bluetooth mode after connecting
- `Engine.kt` what buttons, knobs, motion and scenes do (no Android code, fully unit tested)
- `Model.kt` layouts and the default pages
- `Surface.kt`, `MainActivity.kt` the playing surface, the editor and the menus
- `Skin.kt` colours and corners of each skin. `SkinTest` fails if any text is harder to read than WCAG AA allows
- `Access.kt` makes the drawn surface usable with a screen reader
- `Cabs.kt` turning WAV files into cabs and loading them, `Sound.kt` metronome and input level

Detailed connection log: `adb shell setprop log.tag.RigLink DEBUG`, then `adb logcat -s RigLink`.

The app never writes to saved presets. The one thing it writes permanently is a cab slot, when you load a cab. It asks first and keeps a copy of the old cab.

Credits: see NOTICE.md.
