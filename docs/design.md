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
| Opening an app | `POST http://TV:8001/api/v2/applications/ID`; 200 is success |
| Is the sound off? | UPnP `GetMute` on port 9197 |
| Turning on | Wake-on-LAN, port 9 |

- Every socket passes `HomeNetwork`: private addresses inside the device's own Wi-Fi network only, tied to the Wi-Fi, never by name.
- The TV signs its own certificate. Its fingerprint is remembered at pairing and compared before anything is sent. Another one means no token and "Setup is needed".
- The `duid` is compared before every connection, so another TV at the same address is left alone.
- One connection is open while the app is in front. Every 5 seconds the TV is asked whether it is still there.

## Power

One button turns the TV on and off, and the network cannot always tell which it is. Rules, in `Engine`:

1. A press means "on" and nothing else if the line has just said that the TV is off, or for 10 seconds after a TV that was expected to be off is found on. So a TV that is slow to start is never turned off by a second press.
2. Otherwise the state is read. `on` means turn off. `standby` or silence means turn on. A wrong guess sends no key.
3. Turning on sends wake packets each second. `KEY_POWER` goes only to a TV that answered `standby` for 10 seconds without a break, once.
4. Turning off sends `KEY_POWER` once, on a reading at most 2 seconds old.
5. A change survives a restart of the app, and no change sends a second key.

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

## Known limits

- Two devices that press the power button at the same moment can undo each other.
- A TV that shows `standby` for more than 10 seconds while it is starting could be turned off again.
- No way is known to ask a streaming app whether it is playing. The Pause button remembers its own last press.
