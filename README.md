<p align="center">
  <img src="docs/tuning-icon.png" alt="Winlator Tuning" width="160">
</p>

<h1 align="center">Winlator Tuning 5</h1>

<h1 align="center">Modulated Winlator with Quality of Life Features and LAN Play.</h1>

<img src="docs/hero.gif">


<h1 align="center">Winlator with Ludashi 5 codebase and QOL Features on Modules.</h1>

<table>
<tr>
<td width="180" valign="middle">
<img src="ezgif-51c1fae20dc67c16.gif" alt="Tuning Modules" width="165">
</td>
<td valign="middle">

The new version of winlator tuning keeps winlator ludashi codebase base isolated of the Tuning Features and also now includes features of other projects or origins.
Each feature lives as a separated and upgradable module, in a new architecture of packages who gives to user and devs more control on the features and simplicity to add new ones.

Open **Tuning Modules** in the app and install the ones you want. Each module is downloaded from its own repository.
After it is installed, its controls show up where that feature lives: the library, the shortcut or container editor, or the in-game sidebar. Uninstalling the module hides those controls and remove packages.
Settings already saved on a game stay on the shortcut, and they apply again if you install the module once more.

Frame generation is one choice at a time. You can install more than one engine, then pick Tuning FG, LSFG, or WFG in the game. Only the one you pick runs. Steam Game Patches asks for Stores first.

</td>
</tr>
</table>

<h2 align="center">Tuning Frame Generation</h2>

The game keeps drawing real frames and extra interpolated frames are added in between so motion looks smoother. It follows VSYNC. Fixed and Dynamic are set from the in-game sidebar. Use the system driver in Renderer Driver.

![Frame Generation on, Dynamic, target 60 FPS. The HUD goes from 15 to 58](docs/modules/fg-tuning.jpg)

[palazos/tuning-mod-fg-tuning](https://github.com/palazos/tuning-mod-fg-tuning)

<h2 align="center">LSFG Frame Generation</h2>

Lossless Scaling frame generation. After you install it, choose LSFG in the in-game frame generation menu and turn it on there. It generates extra frames from the frames the game already drew. Mode, multiplier, and quality are in the sidebar. It is a separate engine from Tuning FG and WFG.

[palazos/tuning-mod-fg-lsfg](https://github.com/palazos/tuning-mod-fg-lsfg)

<h2 align="center">WFG Frame Generation</h2>

WFG frame generation. After you install it, choose WFG in the in-game frame generation menu and turn it on there. It generates extra frames from the frames the game already drew. Mode, multiplier, and quality are in the sidebar. It is a separate engine from Tuning FG and LSFG.

[palazos/tuning-mod-fg-wfg](https://github.com/palazos/tuning-mod-fg-wfg)

<h2 align="center">Touch Screen Simulation</h2>

Turns the screen into a mouse for games that have no touch support. A finger moves the pointer to the exact spot you touch. Autoclick, drag, box select, and a two-finger scroll sit in the Controls sidebar, under Relative Mouse.

<img src="docs/touchscreen.gif" width="650">

[palazos/tuning-mod-touchsim](https://github.com/palazos/tuning-mod-touchsim)

<h2 align="center">Stores</h2>

Adds Steam, GOG and itch.io. Sign in, browse the library, download and install games, and launch them in a container. Game shortcuts remember the store they came from. Steam can show playtime and achievements while you are signed in.

![Steam library](docs/modules/stores.jpg)

[palazos/tuning-mod-stores](https://github.com/palazos/tuning-mod-stores)

<h2 align="center">Steam Game Patches</h2>

Changes a few bytes in specific Steam games so they can run correctly here. The patch is applied when a download finishes and again on each launch. Stores must be installed. Squad Blast is included, so public matches can start. The shortcut switch Tuning Game Patch is on the General page, on by default. Turning it off puts the original files back.

<img src="docs/modules/steampatches.jpg" width="460">

[palazos/tuning-mod-steampatches](https://github.com/palazos/tuning-mod-steampatches)

<h2 align="center">Tuning Controller Improves</h2>

Multiple controllers, with hot-swap if one is disconnected while playing. A pad already connected gets a slot before the game starts, and one plugged in later is assigned right away, up to four. Vibration follows the sidebar switch, and the Dynamic Stick does not buzz. Profile, show controls, timeout, haptics and opacity are remembered for that game. Without this module, controls stay on Ludashi's behavior.

[palazos/tuning-mod-controller-improves](https://github.com/palazos/tuning-mod-controller-improves)

<h2 align="center">Gyroscope Controls</h2>

Moves the stick axes and the mouse with the phone's tilt. Each axis of the left stick, the right stick, and the mouse picks Roll, Pitch, Yaw, or none, so several can be used together. Hold keeps the stick deflected until you level the phone. Rate only has a value while the phone is rotating. Open Input Controls, pick a profile, and the Gyroscope card shows up. Recalibrate sits under the profile in the in-game Input panel.

![Gyroscope on the RTS profile, Rate mode](docs/modules/gyro.jpg)

[palazos/tuning-mod-gyro](https://github.com/palazos/tuning-mod-gyro)

<h2 align="center">Direct Audio</h2>

Bannerlator's audio driver for Proton 11. Game sound goes through AAudio, and the game can use the microphone when that switch is on. Set Audio Driver to Direct Audio on the shortcut or the container. The shortcut wins if both are set. Presets run from low latency to stable, and the in-game Audio panel can change the buffer while the game is running. It only shows up on Proton 11 arm64ec.

![Audio driver set to Direct Audio, microphone on](docs/modules/directaudio-shortcut.jpg)

![Buffer set to Auto](docs/modules/directaudio-buffer.jpg)

[palazos/tuning-mod-directaudio](https://github.com/palazos/tuning-mod-directaudio)


Winlator Tuning allows you to play with friends all across the world or on the comfort of your home by enabling LAN play on all games that support it.

<img src="docs/rooms-create.png" width="300"> <img src="docs/rooms-list.png" width="320">

Just create a room and invite friends over. You can open private rooms to invite your friends or even open public rooms so any stranger can hop and play any game you are playing and imitate an online server. Or just join any public server of anyone that is playing the same game as you.

The rooms client is not part of this source tree.

<h1 align="center">Over 2,000 games with Native LAN support and many more with mods to add support to them.</h1>
<img src="docs/lan-recording.gif" width="650" alt="App Demo">

Join us to test them...

You can check which games support LAN here
[List of games with LAN multiplayer](https://www.pcgamingwiki.com/wiki/List_of_games_with_LAN_multiplayer)

<h1 align="center">Automatically import all your games with a single tap.</h1>
<img src="docs/scan-games.jpg">

<h1 align="center">Smoother gameplay with custom Tuning Vulkan Frame Generation.</h1>

Turn Frame Generation on from the in-game overlay (Vulkan). The game keeps drawing real frames, and extra ones are interpolated in between so motion looks smoother.

This Frame Generation is oriented to VSYNC. Generated frames land on the display refreshes the game would miss, so you can leave VSYNC on and still fill the screen.

**Fixed** caps the game at a fraction of the refresh rate (X2 or X3) and generates the missing frames. Uses less power and keeps a steady pace.

<img src="docs/fixed-sample.jpg" width="490"> <img src="docs/fixed-sample-hud.jpg" width="490">

**Dynamic** lets the game run and only generates the frames the display would otherwise repeat, up to the refresh rate. Uses more power, but you keep every extra real frame the game can produce.

It allows you to play games on max graphics without losing the VSYNC, smoother and less latency if you have active cooling.

<img src="docs/dynamic-sample.jpg" width="490"> <img src="docs/dynamic-sample-hud.jpg" width="490">

Watch an uncompressed showcase [here](https://palazo.uncompressed.io/screen-20261021-143612).

<h1 align="center">Full Touch Screen Control</h1>

Winlator Tuning includes touch controls with gestures to zoom in, zoom out and drag select, and other inputs for RTS games or similar, with no need of on-screen controllers. Just as if it was a native Android game.

<img src="docs/touchscreen.gif" width="650" alt="Touch screen">

<h1 align="center">Installation</h1>

1. Download and install the latest APK from this repository's [Releases section](https://github.com/palazos/Winlator-Tuning-5-Releases/releases)
2. Allow VPN to play with friends and make rooms.
3. Open Tuning Modules and install the features you want.

<h1 align="center">Special Thanks too:</h1>
Ziad and Psycho for their trust, patience, and time.

<h1 align="center">Credits and Third-party apps</h1>

- **Original Winlator** by [brunodev85](https://github.com/brunodev85/winlator)
- **Original Winlator Bionic** by [Pipetto-crypto](https://github.com/Pipetto-crypto/winlator)
- **Winlator Ludashi** project by [StevenMX](https://github.com/StevenMXZ/Winlator-Ludashi)
- **Winlator (coffincolors fork)** by [coffincolors](https://github.com/coffincolors/winlator)
- **Ubuntu RootFs (Bionic Beaver)**: [ubuntu.com](https://ubuntu.com)
- **Wine**: [winehq.org](https://winehq.org)
- **Box86/Box64** by [ptitseb](https://github.com/ptitSeb)
- **FEX-Emu** by [FEX-Emu](https://github.com/FEX-Emu/FEX)
- **PRoot**: [proot-me.github.io](https://proot-me.github.io)
- **Mesa (Turnip/Zink/VirGL)**: [mesa3d.org](https://mesa3d.org)
- **DXVK**: [doitsujin/dxvk](https://github.com/doitsujin/dxvk)
- **VKD3D**: [gitlab.winehq.org/wine/vkd3d](https://gitlab.winehq.org/wine/vkd3d)
- **D8VK**: [AlpyneDreams/d8vk](https://github.com/AlpyneDreams/d8vk)
- **CNC DDraw**: [FunkyFr3sh/cnc-ddraw](https://github.com/FunkyFr3sh/cnc-ddraw)
- **Rust Engine & Tooling**: [rust-lang.org](https://rust-lang.org)
- **WireGuard**: [wireguard.com](https://wireguard.com)
- **MQTT**: [mqtt.org](https://mqtt.org)
