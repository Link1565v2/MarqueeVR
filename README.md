<p align="center"><img src="branding/stormlight-logo.png" alt="StormLight" width="480"></p>

# StormLight

Watch your Plex library in a virtual cinema: on a VR headset, or on an ordinary Windows or Linux PC with a mouse and keyboard. There's an
Android phone and tablet app too, without the cinema.

StormLight is free and unofficial. It is not affiliated with Plex. To watch from Plex you need a Plex account and a
Plex server, your own or one a friend shares with you. It also plays your own files, with no Plex at all.

<p align="center"><img src="docs/images/cinema.jpg" alt="A film playing in StormLight's Classic cinema, seen from a middle row" width="800"></p>

## Which download do I need?

**[Go to the latest release](https://github.com/Link1565v2/StormLight-Public/releases/latest)** and pick one file from its
**Assets** list:

| You have | Pick the file starting with |
| --- | --- |
| A Windows PC, with or without a VR headset | `StormLight-Setup` |
| A Linux PC (early version) | `StormLight-Linux`: the `.deb` for Debian, Ubuntu or Mint, the `.pkg.tar.zst` for Arch or Manjaro, the `.tar.gz` for others |
| A Meta Quest | `StormLight-Quest` |
| Another standalone headset, such as Pico or Android XR (early version) | `StormLight-OpenXR` |
| An Android phone or tablet, Android 10 or newer (early version) | `StormLight-Phone` |

## Get started

### Windows PC

1. Run the setup file you downloaded. If Windows says it "protected your PC", choose **More info**, then **Run anyway**: the
   setup isn't signed, so Windows doesn't recognise it.
2. If you use a VR headset, connect it and start SteamVR. With no headset, skip this.
3. Open **StormLight** from the Start menu, then [sign in to Plex](#sign-in-to-plex).

No headset? Click to choose things, and hold the right mouse button and drag to look around. **F1** shows all the keys.

More help: [PC setup and VR headsets](docs/GUIDE.md#install-on-pc).

### Linux PC

This version is early: it has been tested on Debian 13, only briefly on Arch, and never with a real headset.

1. Open the file you downloaded with your system's software installer, or follow the
   [commands for your system](docs/GUIDE.md#install-on-linux).
2. Open **StormLight** from your applications menu, then [sign in to Plex](#sign-in-to-plex).

### Meta Quest

StormLight isn't in Meta's store, so you copy it over from a computer with a free program called SideQuest.

1. In the Meta Horizon app on your phone, turn on **developer mode** for your headset.
2. Install [SideQuest](https://sidequestvr.com/setup-howto) on your computer, and connect the headset with a USB cable.
3. Put the headset on and allow **USB debugging** when it asks.
4. In SideQuest, choose **Install APK file from folder** and pick the file you downloaded.
5. In the headset, open your apps, choose **Unknown sources**, and start **StormLight**. Then
   [sign in to Plex](#sign-in-to-plex).

### Other standalone headsets

This version is early, and has only been tried on a Quest 2 so far.

1. Copy the file you downloaded to the headset, usually with a USB cable. Some headsets need developer mode turned on first.
2. Open the file in the headset's file manager, and allow it to install apps if it asks.
3. Start **StormLight (OpenXR)**, then [sign in to Plex](#sign-in-to-plex).

More help: [other standalone headsets](docs/GUIDE.md#other-standalone-headsets-early).

### Android phone or tablet

This version is early too. It has the menus and plays films full screen, with no cinema.

1. On the phone, open the file you downloaded.
2. If Android asks, allow your browser or file manager to install apps, then choose **Install**.
3. Open **StormLight**, then [sign in to Plex](#sign-in-to-plex).

More help: [phones and tablets](docs/GUIDE.md#phones-and-tablets-early).

### Sign in to Plex

1. StormLight shows a short code.
2. On your phone or computer, go to [plex.tv/link](https://plex.tv/link), sign in to Plex and type the code.
3. StormLight carries on by itself and shows your library. Pick something to watch.

To watch as a managed user or anyone else in your Plex Home, pick them when StormLight asks **Who's watching?**, or later with
**Settings › Switch user**. [More](docs/GUIDE.md#more-than-one-person).

## What you can do

- **Choose your cinema:** a modern hall, a 1920s picture palace, a giant curved screen, a private lounge, a drive-in, a city rooftop, a living room with a 100-inch TV or a small music club where you stand by the stage. Sit in any seat.
- **Watch together:** up to seven friends join you, see and hear each other, and the film stays in step for everyone.
- **Throw tomatoes and popcorn** at the screen, or at your friends.
- **Watch 3D, 180° and 360° videos.**
- **Play your own files:** videos and photos from this device, a network share, FTP or DLNA. [How](docs/GUIDE.md#play-your-own-files).
- **Look at photos,** as a slideshow on the big screen.
- **Update from the menu:** StormLight tells you when there is a new version.
- **Pick up where you left off,** with subtitles, audio tracks, and skip intro and credits.
- **Play music from [StormAmp](docs/GUIDE.md#what-it-does),** if you use it, with its visuals on the big screen.

The phone app has no cinemas, seats, snacks or StormAmp.

## More

- [The full guide](docs/GUIDE.md): every feature, [controls](docs/GUIDE.md#controls),
  [hosting a room](docs/GUIDE.md#watch-together) and [known limits](docs/GUIDE.md#limits)
- [All releases](https://github.com/Link1565v2/StormLight-Public/releases), and what changed in each
- [Build it yourself](docs/GUIDE.md#build-it-yourself)
- [Licence](LICENSE): StormLight is free software under the AGPL-3.0
- [Credits](docs/GUIDE.md#other-peoples-work) for the other projects it uses
