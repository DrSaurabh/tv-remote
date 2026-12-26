# How TV Remote works, and why

For whoever changes the code. The ranking behind every choice: simple, never lost, dependable, clear, the same everywhere.

## Shape

- `tv/` holds everything that decides or talks, without any Android class, so that it runs in plain tests. `Engine` lives on one thread; the screen only draws the `View` it is given.
- `faketv/` is a simulated TV. It behaves as we believe a real one does: tests against it show that the app does what we expect the TV to want, not that the TV wants it.
- `app/` draws one sheet of 800 by 1280 units, scaled as a whole. The device's font and display size change nothing.
- No libraries inside the app.

## Talking to the TV

| What | How |
|---|---|
| Details | `GET http://TV:8001/api/v2/`: model, `duid`, `PowerState`, MAC |
| Keys | `wss://TV:8002/api/v2/channels/samsung.remote.control`, with the token that the TV gave at pairing |
| OK | `KEY_ENTER`, `KEY_OK`, `KEY_ENTER` pressed and let go, or `KEY_SELECT`: TVs differ. The test in Setup finds the one that works, and it is kept |
| Numbers | `KEY_0` to `KEY_9`, one after the other |
| Opening an app | `POST http://TV:8001/api/v2/applications/ID`; 200 is success |
| Is the sound off? | UPnP `GetMute` on port 9197 |
| Turning on | Wake-on-LAN, port 9 |

- Every socket passes `HomeNetwork`: private addresses inside the device's own Wi-Fi network only, tied to the Wi-Fi, never by name.
- The TV signs its own certificate. Its fingerprint is remembered at pairing and compared before anything is sent. Another one means no token and "Setup is needed".
- The `duid` is compared before every connection, so another TV at the same address is left alone.
- One connection is open while the app is in front. Every 5 seconds the TV is asked whether it is still there.

## Power

One button turns the TV on and off, and the network cannot always tell which it is. Rules, in `Engine`:

1. A press means "on" and nothing else if the line has just said that the TV is off, or while a TV that has said "on" does not take buttons yet, and for 10 seconds after that. So a TV that is slow to start is never turned off by a second press.
2. Otherwise the state is read. `on` means turn off. `standby` or silence means turn on. A wrong guess sends no key.
3. Turning on sends wake packets each second. `KEY_POWER` goes only to a TV that answered `standby` for 10 seconds without a break, once: it may be waking. One exception: a TV that our own key turned off less than 20 seconds ago is not waking. It heeds no packets then, so it gets the key at once. If that brings nothing, all goes on as always.
4. Turning off sends `KEY_POWER` once, on a reading at most 2 seconds old.
5. "On" is not yet ready: a real TV took 14 seconds more before it accepted a connection. Until then, 25 seconds at most, the line goes on saying that the TV is being turned on, and presses are not taken. "The TV is on" is said when the connection stands. Whoever leaves the app and comes back meets the same.
6. A change survives a restart of the app, and no change sends a second key.

## What the line says

A passing message stands for 5 seconds. A problem stands until its cause is gone. Two lines at most, always at the same size; a test measures each in the font.

## A TV that refuses, or asks again

- Two refusals mean "Setup is needed". For 30 seconds after a TV has woken it is asked every 5 seconds instead, as it may still be starting. A press on power keeps that pace, and does not count as waking.
- A TV that takes the connection and says nothing for 8 seconds is probably showing its question: "Now choose Allow on the TV". While it is waking, the connection is made again instead.

## Taps

- Quick taps at one place are meant for what stood there at the first. Once the page has changed, the rest of them do nothing.
- After ten minutes away from an open Setup, the remote is in front again.
- Another TV replaces the known one only after a second question.

## The log

Answers of the TV are logged by named fields, never as text, so names of devices and people do not get in. Besides, `Redactor` cleans every line: tokens by value and by shape; MACs and the `duid` down to their last 4 characters.

The test version writes down more: which apps the TV says are running, and what a person saw, in their own words ("Write a note"). It also has a page that tries what is new, such as opening a programme from outside its app.

## Known limits

- Two devices that press the power button at the same moment can undo each other.
- A TV that shows `standby` for more than 10 seconds while it is starting could be turned off again. The same holds for one that somebody starts with its own remote within 20 seconds of our turning it off.
- The TV does not say what is on its screen, so the app cannot know a profile page when one is open.
- No way is known to ask a streaming app whether it is playing. The Pause button remembers its own last press.
