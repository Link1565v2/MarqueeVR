# Marquee VR

Watch your Plex library in a virtual cinema. There are two versions with the same screens and features:

- **Quest**: runs on the headset by itself. Install it with SideQuest.
- **PC**: runs on Windows with SteamVR, for Valve Index and other PC headsets.

This is an unofficial app and isn't connected with Plex.

Marquee VR is free software under the [AGPL-3.0](LICENSE): if you run a changed Marquee VR for other people (a room server, say), offer them its source too.

## What it does

- Sign in with a code at plex.tv/link, then browse, search, resume and mark as watched.
- Five cinemas. Sit in any seat, or any car at the drive-in, by pointing at it:
  - **Classic**: a modern hall with padded walls and soft lighting.
  - **Palace**: a gilded 1920s picture house with balconies and a chandelier.
  - **Giant screen**: steep stadium seating in front of a curved screen 26 metres wide.
  - **Lounge**: a private screening room with leather recliners.
  - **Drive-in**: an open car under the stars, parked near a purple ute.
- **Starlight**: a screen on a hillside under the night sky.
- **Black void** and **Passthrough**: just a plain floating screen, in darkness or in your own room.
- Watch together: friends sit in the same cinema, see and hear each other, throw things at each other, and the film
  plays at the same moment for everyone. See [Watch together](#watch-together).
- Tomatoes and popcorn beside your seat: grab them with the grip button and throw. Tomatoes splat on the screen and walls, popcorn bounces and settles. Can be turned off.
- The film lights the cinema in its own colours, spills onto the curtains and reflects in shiny surfaces. The house lights go down when it starts.
- Change the screen's size and curve.
- Type in the headset: **Search** and joining a room by its code show keys to point at under the page, on Quest and in PC VR.
- **StormAmp**, from the menu (Quest and PC): your StormAmp music player and its visualisers on the big screen, with no second sign-in. Marquee VR finds every StormAmp on your home network (or type an address, such as a friend's https one), then asks once for each whether to connect as your Plex account. With several, the StormAmp item opens the one for the Plex server you have open, and lists the rest to switch to. Only after you say yes does it hand StormAmp your Plex sign-in, over https or on your home network only. StormAmp checks it as its own Plex sign-in does and keeps its own sign-in instead. **Back to Marquee VR**, B or Y, or Esc on PC comes back; the music keeps playing. **Disconnect** beside each StormAmp signs out of that one, and StormAmp's owner can sign it out under Services › Marquee VR. Its text boxes use the same keys. Needs a StormAmp from 22 December 2026 or later, with **Allow Sign-In From Marquee VR** turned on by its owner under Services › Marquee VR (it starts off).
- Choose which libraries show with **Libraries**, at the bottom of the menu beside **Change**: tick or untick each film, TV or photo library on the server. Hidden ones stay out of Home and Search too. Photo libraries start unticked and, once ticked, show their videos (not the pictures). Remembered for each server.
- Pick the menus' colour under **Menu colour** in the menu: ten swatches, or your own from a shade square, a hue bar or its #hex. Plex orange unless you pick another. Each device keeps its own.
- 3D films (side by side, over/under) and 180°/360° video, recognised from the file name.
- Audio tracks, subtitles, skip intro and credits, and next episode.
- Volume boost for quiet films. On Quest, surround sound is mixed to stereo with clear voices.
- Plays the original file when it can. Otherwise your Plex server converts only what it must.

## Install on Quest

1. Turn on developer mode for the headset in the Meta Horizon phone app.
2. Install [SideQuest](https://sidequestvr.com/setup-howto) on your computer and connect the headset by USB. Put the
   headset on and allow USB debugging.
3. In SideQuest, choose **Install APK file from folder** and pick `MarqueeVR-Quest-0.1.0.apk`.
4. On the headset, open the app library, filter by **Unknown sources**, and start **Marquee VR**.

## Install on PC

1. Run `MarqueeVR-Setup-0.1.0.exe`. It installs for your Windows user only (no administrator needed), into
   `%LOCALAPPDATA%\Programs\Marquee VR` unless you choose somewhere else. Windows may say it "protected your PC"
   because the setup isn't signed: choose **More info**, then **Run anyway**.
2. For the Index, start SteamVR and make it the active OpenXR runtime (SteamVR settings > OpenXR).
3. Open **Marquee VR** from the Start menu or the desktop.

Marquee VR lives by the clock: its icon's menu opens the cinema (so does double-clicking the icon, or starting
Marquee VR again), shows whether it's passing friends on to a room in the house, and has **Start with Windows**
and **Quit Marquee VR**. Messages go to `%APPDATA%\MarqueeVR\log.txt` and `tray-log.txt`.

If the cinema is open on the monitor and SteamVR starts (a headset switched on or plugged in), the cinema moves
into the headset by itself, unless **Use a VR headset** is unticked. Leaving the headset from SteamVR's menu
doesn't pull it back in; F5 does. Headsets that stream through Virtual Desktop's VDXR or Meta's runtime without
SteamVR still need F5.

**Sound** in the menu picks the speaker or headphones (films and voices) and the microphone (talking in
Watch together). **Automatic** uses the headset's own while it's in use, recognised by its name (Index, Oculus,
Virtual Desktop, Vive and others), and otherwise Windows' default. A device you pick is used whenever it's
plugged in, and Automatic otherwise.

### Without a headset

Marquee VR works on a plain PC with a mouse and keyboard, in the same cinemas, and can join rooms like anyone
else: friends see you in your seat, hear you, and see what you throw. Without a headset the cinema opens in a
window. To stop it looking for one at all (which starts SteamVR on PCs that have it), untick **Use a VR headset**
in the tray icon's menu.

| | |
|---|---|
| Click | Menus, buttons, and the seat markers |
| Right-drag, W A S D, or the arrow keys | Look around |
| T or P | Pick up a tomato or popcorn; click to throw it where you point |
| Esc | Show or hide the player bar, or go back |
| Space, J, L | Play or pause, skip back 10 seconds or ahead 30 |
| Middle-drag, wheel | Move and resize a floating screen |
| M | Mute or unmute your microphone in a room |
| F11 or Alt+Enter | Full screen; Home looks straight ahead |
| F5 | Look for a VR headset after all |
| F1 | Show or hide the controls card, which also appears the first time |

The microphone and speakers are Windows' default ones.

To remove it, use **Installed apps** in Windows Settings. Your Plex sign-in and settings stay in
`%APPDATA%\MarqueeVR` in case you install it again. `MarqueeVR-PC-0.1.0.zip` is the same app without an installer:
unzip it and run `MarqueeVR.exe`.

### From Steam or Virtual Desktop

The setup can add Marquee VR to Steam for you, ticked by default when Steam is installed: in the library and
the VR library, with `--play` as its launch option and artwork of its own. Steam reads its library only as it
starts, so the setup offers to restart it. Uninstalling takes it out again.

Started with `--play`, MarqueeVR.exe opens the cinema with the headset, even if **Use a VR headset** is unticked
in the tray, and keeps running until the cinema closes, so Steam shows it as playing. Once it's in Steam's
library, opening the cinema from the tray or a shortcut goes through Steam too, while Steam is running and the
headset is in use, so Steam always knows it's on. To add it by hand instead, use **Add a Non-Steam Game** on
`MarqueeVR.exe` (in `%LOCALAPPDATA%\Programs\Marquee VR`), put `--play` in its **Launch Options** and tick
**Include in VR Library**.

A Quest works through Steam Link, Virtual Desktop or Quest Link. Marquee uses whichever OpenXR runtime Windows
has active: SteamVR, Virtual Desktop's own VDXR, or Meta's, so set the one you stream with as active.

### Passthrough on Index

SteamVR doesn't give apps passthrough on Index. A free add-on does:
[OpenXR SteamVR Passthrough](https://github.com/Rectus/openxr-steamvr-passthrough). It is made by someone else and is
still a beta, so read its notes first. With it installed, **Passthrough** appears in the list of places.

## Controls

| Action | Quest and Index controllers | PC keyboard and mouse |
| --- | --- | --- |
| Select | Trigger | Left click |
| Show the player bar | A or X (hand tracking: pinch at nothing) | Middle click (again to hide it) |
| Hide the jump line, then the player bar, or go back | B or Y, or the arrow next to the × | Right click, Esc, or the arrow |
| Play or pause | Button on the player bar | Space |
| Back 10 s, forward 30 s | Buttons on the player bar | Left, right |
| Scroll menus | Point at them, stick up or down | Wheel |
| Turn the view a little | Stick left or right (10 degrees a push) | W A S D, or the arrow keys |
| Look a little higher or lower | Left stick up or down: a floating screen tilts. On PC the whole cinema tilts too (the Quest can't tilt a cinema). Over a menu it scrolls instead | W S, or up and down |
| Sit a little higher or lower | Right stick up or down | - |
| Move the screen (Black void, Passthrough) | Point at the bar under the screen, hold the grip and point | Drag with the middle button |
| Resize the screen (Black void, Passthrough) | While holding the bar, stick up or down. Or "Screen size" on the player bar | The wheel, or "Screen size" on the player bar |
| Sit somewhere else (cinemas) | Point at a seat until it's marked, then trigger. Or Front, Middle, Back in the settings | Point and click |
| Watch with friends | **Watch together** in the menu | Same |
| Throw tomatoes or popcorn (cinemas) | Reach into the bowl or tub beside you, hold the grip, let go to throw | Not with a mouse |
| Face the screen again | Quest: hold the Meta button. PC: hold B or Y | F11 |
| Look around | Turn your head | Drag with the right button |

## Watch together

One person hosts a room from their Quest or PC, and up to seven friends join it. Everyone sits in the host's
cinema and sees the others in their seats. Voices come from where each person sits. Only the host controls
playback: they pick the film, pause and skip, and guests' player bars say so. In places without seats (Starlight,
Black void, Passthrough) everyone stands in one row, the host in the middle, and everyone sees the same row. A
headset without passthrough shows a host's Passthrough as Black void. Small timing differences are fixed
by playing a touch faster or slower; bigger ones jump to the right place.

**Guests must be on the host's Plex server.** Each guest streams the film from it with their own Plex account, so
the host shares their library with each guest in Plex first (Plex settings > Manage Library Access), and guests
sign in to Marquee VR as themselves. The room checks this when someone joins: knowing the code isn't enough. The
guest's app hands the host's app its access token for that one server, the host's app asks its own Plex server
whether the token is good, and then forgets it. Anyone the server doesn't know is turned away.

### Hosting

Open **Watch together** in the menu and choose **Start a room**. You get a six-letter code. The room runs on
port 8790 on that headset or PC for as long as it's open.

- **Same house:** guests type the address shown, such as `192.168.1.20:8790`, and the code.
- **From elsewhere, without opening ports (recommended):** put the room behind nginx and Cloudflare. Guests type
  your web address, such as `marquee.example.com`, and the code.
- **From elsewhere, with a forwarded port:** forward TCP port 8790 on your router to the host, and guests type
  your internet address with the port, such as `203.0.113.5:8790`.

**Network adapter** (under Start a room) picks where the room listens. Auto, the default, listens on every
adapter. Pick one to keep the room off the others, for example a PC with Hyper-V or VPN adapters; nginx must then
send to that adapter's address. If the chosen adapter isn't connected when you host, Auto is used and you're told.

An address with a port connects directly. A name without a port connects securely on port 443, which is what
nginx and Cloudflare expect.

On PC, Windows asks the first time whether Java may accept connections. Allow it on private networks, or friends
can't get in.

### Inviting friends

Nothing to read out or type, after a friend's first visit:

- **The first time**, a friend joins with your address and the room code. Their Marquee VR then remembers your
  house (up to five houses).
- **After that**, whenever their Marquee VR is open and not in a room, it quietly checks in with the houses it
  knows. Rooms open there show under **Open now** on their Watch together page, with a **Join** button.
- **To invite someone**, press their name under **Invite** on your Watch together page while hosting. The list is
  everyone your Plex library is shared with, straight from Plex. A banner pops up in their headset wherever they
  are, even mid-film: "Sam invited you to watch together · Join · Not now". **Join** is one press.

Only people your Plex server is shared with can check in or join; anyone else is turned away. plex.tv tells you
(the server's owner) each person's own token for your server, so when someone checks in or joins, your app knows
who they really are: they appear under the name Plex gives them, whatever their app says, and an invitation only
reaches the person it's for.

### Rooms from your other devices

A PC can stand in front of every room in the house, so nginx or your router only ever points at that PC:

- When a headset (or another PC) hosts, it announces itself on your home network every couple of seconds
  (UDP broadcast on port 8791).
- The PC hears it and passes friends who reach it on port 8790 on to that room, wherever it is. The headset's
  address can change freely.
- Only rooms that watch from the PC's own Plex server are passed on, so a visitor's headset hosting its own room
  can't take over. A room's announcement is only trusted to name an address when it comes from the PC itself.
- If nobody is hosting, friends are told "Nobody is hosting a room there right now."

This runs whenever Marquee VR is by the clock on the PC, even with the cinema closed; with **Start with Windows**
it's always there. Open the cinema once and sign in first, so it knows your Plex server. If the PC hosts a room
itself, the room uses port 8792 and the tray passes friends on to it.

The first time, Windows Firewall asks whether "OpenJDK Platform binary" (Marquee VR's Java) may use the network.
Allow it, or the PC can't hear the headset and friends can't get in. Private networks are enough.

### nginx and Cloudflare

The room is a WebSocket at `/marquee`, so it passes through nginx and Cloudflare like any web socket. In nginx,
point it at the PC that passes rooms on (or straight at the device that hosts):

```nginx
location /marquee {
    proxy_pass http://192.168.1.20:8790;   # the PC that passes rooms on
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_read_timeout 1h;
}
```

Then either:

- **Cloudflare Tunnel** (no open ports at all): point a public hostname at nginx, or straight at
  `http://192.168.1.20:8790`.
- **Cloudflare proxied DNS**: leave WebSockets on (Network settings), and have Cloudflare reach nginx on 443.

Give that PC a fixed address in your router (a DHCP reservation) or in Windows.

### Talking

The microphone is on when you're in a room and can be switched off on the Watch together page. Nothing is sent
until you speak. The Quest asks for permission the first time. On PC, Marquee VR uses Windows' default microphone
and speakers; with SteamVR running that's usually the headset's own. Headphones stop others hearing the film
through your microphone.

## 3D and VR file names

The app looks for these words in the file name. You can also set the format under **Picture** while playing.

- `SBS` or `HSBS`: side by side
- `HOU`, `HTAB`, or `3D` with `OU` or `TAB`: over/under
- `VR180` or `VR360`: wraps around you

## Limits

- Quest: 4K films light the cinema with a steady glow instead of their own colours.
- 3D and 180°/360° on PC: picture-based subtitles (PGS, VobSub) don't show. Text subtitles do.
- Dolby Vision profile 5 is always converted by the server.

## Build it yourself

You need JDK 17 or newer, the Android SDK (platform 34) and NDK 27.0.12077973.

```powershell
./gradlew :core:test
```

```powershell
./gradlew :quest:assembleRelease
```

```powershell
./tools/get-libmpv.ps1
```

```powershell
./gradlew :desktop:packageApp
```

The APK ends up in `quest/build/outputs/apk/release` and the PC app in `desktop/build/MarqueeVR`. The release APK is
signed with your local debug key, so use your own key before giving it to other people. An update only installs over an
app signed with the same key.

| Folder | Contents |
| --- | --- |
| `core` | Plex, playback decisions, cinema shape, app behaviour. No headset code. |
| `ui` | Screens shared by both versions |
| `quest` | Quest app (Meta Spatial SDK, ExoPlayer) |
| `desktop` | PC app (OpenXR, OpenGL, libmpv) |
| `tools` | A stand-in Plex server and scripts for testing |

To test without a Plex account, run `python tools/fake_plex.py <folder for test films> 8799` (needs ffmpeg) and start
the PC app with `--account http://127.0.0.1:8799/api/v2 --data <settings folder>`.

### The Windows setup

After `.\gradlew :desktop:packageApp`, run `desktop\installer\make-setup.ps1`. It builds `MarqueeVR.exe` and
`dist\MarqueeVR-Setup-0.1.0.exe` with the C# compiler that comes with Windows, so nothing else is needed.

## Other people's work

The PC version plays video with [libmpv](https://mpv.io). The build used here includes GPL parts, so follow the GPL if
you pass the PC app on to others.
