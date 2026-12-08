<p align="center">
  <img src="docs/tuning-icon.png" alt="Winlator Tuning" width="160">
</p>

<h1 align="center">Winlator Tuning 5</h1>

<h2 align="center">Winlator Ludashi 5.0 codebase and QOL Features with Modules.</h1>


The new version of Winlator Tuning keeps the Winlator Ludashi codebase isolated from the Tuning features, which allows us to implement Modules; features that you can install or delete as you wish to reduce bloat and only keep what you want. This also includes features from other forks and the ability to update these features without needing to update the app, as each module pulls updates from its own repository.

Open **Tuning Modules** in the app and install the ones you want.
After installing them, the interface related to such modules will seemingly combine with the general UI. Uninstalling them will clean the UI and remove the unnecessary files.
For simplicity, previously saved module settings on any game shortcut will be saved even after removing the module, so you can recover everything after reinstalling it.

<p align="center">
  <img src="ezgif-51c1fae20dc67c16.gif" alt="Tuning Modules" width="300">

</td>
</tr>
</table>

<h1 align="center">Modules Available</h1>

<h2 align="center">Tuning Frame Generation</h2>

Extra interpolated frames are added in between so motion looks smoother. It follows VSync, and it is one of the least resource-hungry implementations. It offers Fixed and Dynamic modes, which can be set from the in-container sidebar. Use the system driver in Renderer Driver.

![Frame Generation on, Dynamic, target 60 FPS. The HUD goes from 15 to 58](docs/modules/fg-tuning.jpg)

[palazos/tuning-mod-fg-tuning](https://github.com/palazos/tuning-mod-fg-tuning)

<h2 align="center">LSFG Frame Generation</h2>

Lossless Scaling frame generation. It generates extra frames from the frames the game already rendered. It has the best quality amongst FG implementations, but it is resource-heavy. "Ultra Performance" quality mode is recommended to avoid high energy draw and lower performance. It requires lossless.dll from Lossless Scaling.

[palazos/tuning-mod-fg-lsfg](https://github.com/palazos/tuning-mod-fg-lsfg)

<h2 align="center">WFG Frame Generation</h2>

Another frame generation implementation with Fixed and Dynamic modes, and it's also easy on hardware.

[palazos/tuning-mod-fg-wfg](https://github.com/palazos/tuning-mod-fg-wfg)

<h2 align="center">Touch Screen Simulation</h2>

It imitates native touch support. Tap on something and it'll be selected. Drag, zoom in and out, and even drag-select are supported. Enable two-finger scroll in the Controls sidebar, under Relative Mouse.

<img src="docs/touchscreen.gif" width="650">

[palazos/tuning-mod-touchsim](https://github.com/palazos/tuning-mod-touchsim)

<h2 align="center">Stores</h2>

Adds Steam, GOG and itch.io support. Sign in, browse your library and install games.
Steam playtime, cloud saves and online are supported.

![Steam library](docs/modules/stores.jpg)

[palazos/tuning-mod-stores](https://github.com/palazos/tuning-mod-stores)

<h2 align="center">Steam Game Patches</h2>

It patches specific Steam games. The patches are applied automatically when you install a game that supports these patches.
"Squad Blast" is, as of now, the only game being patched. It fixes online play, allowing the game to join public matches.
Disabling the module or the feature will revert the game files to their original state.

<img src="docs/modules/steampatches.jpg" width="460">

[palazos/tuning-mod-steampatches](https://github.com/palazos/tuning-mod-steampatches)

<h2 align="center">Tuning Controller Improvents</h2>

Multiple controllers support, with hot-swap if one is disconnected so you can connect any controller back on and it'll behave just as if it was a console. Up to four gamepads can be connected simultaneously.
Vibration support with the ability to disable it in-container side menu.
All settings related to gamepads are saved for each specific game so you don't have to set them up each time.

[palazos/tuning-mod-controller-improves](https://github.com/palazos/tuning-mod-controller-improves)

<h2 align="center">Gyroscope Controls</h2>

You can set up your device's gyroscope to work as a gamepad left joystick, right joystick, or as mouse movement. You can set it up and recalibrate it on the in-container side menu.

![Gyroscope on the RTS profile, Rate mode](docs/modules/gyro.jpg)

[palazos/tuning-mod-gyro](https://github.com/palazos/tuning-mod-gyro)

<h2 align="center">Direct Audio</h2>

Bannerlator's audio driver for Proton 11. Game sound goes through your device audio driver. It adds support for the microphone and has multiple performance profiles. Requires to set Direct Audio as the audio driver in the game shortcut and Proton 11 arm64ec.

![Audio driver set to Direct Audio, microphone on](docs/modules/directaudio-shortcut.jpg)

![Buffer set to Auto](docs/modules/directaudio-buffer.jpg)

[palazos/tuning-mod-directaudio](https://github.com/palazos/tuning-mod-directaudio)


<h2 align="center">VPN Rooms</h2>

It adds LAN capabilities on any game that supports it. the VPN feature allows you to create rooms where anyone can join even from different networks so you can play with friends all across the world.

<img src="docs/hero.gif">

<img src="docs/rooms-create.png" width="300"> <img src="docs/rooms-list.png" width="320">

Just create a room and invite friends over. You can open private rooms to invite your friends or even open public rooms so any stranger can hop in and play any game you are playing and imitate an online server. Or just join any public server of anyone that is playing the same game as you.

The rooms client is not part of this source tree.

<h1 align="center">Over 2,000 games with Native LAN support and many more with mods to add support to them.</h1>
<img src="docs/lan-recording.gif" width="650" alt="App Demo">

You can check which games support LAN here
[List of games with LAN multiplayer](https://www.pcgamingwiki.com/wiki/List_of_games_with_LAN_multiplayer)

<h3 align="center">Those are all the modules available as of now. I hope you like them and give us feedback to improve them and add many more!</h3>

<h1 align="center">Automatically import all your games with a single tap.</h1>
<img src="docs/scan-games.jpg">

<h1 align="center">Further details on the new tuning frame generation</h1>

This frame generation is oriented to VSync. Generated frames land on the display refreshes, so you can leave VSync on and still match the screen.

**Fixed** Caps the game at a fraction of the refresh rate (x2 or x3) and generates the missing frames. Uses less power and keeps a steady pace.

<img src="docs/fixed-sample.jpg" width="490"> <img src="docs/fixed-sample-hud.jpg" width="490">

**Dynamic** Lets the game run and only generates the frames the display would otherwise repeat, up to the refresh rate. Uses more power, but you keep every extra real frame the game can produce.

It allows you to play games on max graphics without losing VSync, smoother and with less latency if you have active cooling.

<img src="docs/dynamic-sample.jpg" width="490"> <img src="docs/dynamic-sample-hud.jpg" width="490">

Watch an uncompressed showcase [here](https://palazo.uncompressed.io/screen-20261021-143612).


<h1 align="center">Installation</h1>

1. Download and install the latest APK from this repository's [Releases section](https://github.com/palazos/Winlator-Tuning-5-Releases/releases)
2. Allow VPN to play with friends and make rooms.
3. Open Tuning Modules and install the features you want.

<h1 align="center">Special Thanks too:</h1>

<p align="center">
  Psycho_Ch and Ziad. For their help, testing, insights, time, and trust.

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
