# TV Remote

A simple remote for Samsung TVs, for people who find the usual ones too much. Not affiliated with Samsung.

One screen with large plain buttons, the same on every device. It talks only to the TV on your own Wi-Fi: no account, no advertisements, no analytics, no internet use.

**State:** version 0.1.0, being tried out. It is made for one household and is not on the Play Store.

## What it does

- Turns the TV on and off, changes the volume, moves around, pauses and plays.
- Opens Netflix, YouTube, JioHotstar, SonyLIV, Prime Video, Samsung TV Plus and ZEE5.
- Says in plain words what is happening, and what to do when something is wrong.
- Keeps a log on the device that can be sent to whoever helps. It never holds the TV's token.

It needs Android 10 or later and a Samsung TV on the same Wi-Fi. It was made for one TV; whether others work is not known.

## Building it

You need Java 17 or later and the Android SDK.

    ./gradlew test                  # all tests that need no device
    ./gradlew :app:assembleDebug    # app/build/outputs/apk/debug

| Folder | What is in it |
|---|---|
| `tv/` | Talks to the TV and decides what every press does. No Android in it |
| `faketv/` | A simulated TV, for tests only |
| `app/` | The screens |
| `tools/` | `check_public.py`, which keeps private things out of this repository |
| `docs/` | [How it works, and why](docs/design.md) |

To hold a finger on the empty space beside "TV on / off" for five seconds opens Setup.

## Credits

Saurabh, built with Claude. [MIT licence](LICENSE). The font is [Atkinson Hyperlegible](https://www.brailleinstitute.org/freefont/) by the Braille Institute, under the [SIL Open Font License](app/src/main/assets/atkinson-hyperlegible-OFL.txt). Names of services and companies belong to their owners.
