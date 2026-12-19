# ProxiPay ESP32 + HW-147C (Si512) all-in-one firmware

Single sketch (`ProxiPayTerminal/ProxiPayTerminal.ino`) for the NFC terminal
that authenticates to the Spring Boot backend, performs customer tap payments,
and writes/reads **Gooption** NDEF tags (NTAG213/215/216) without any extra
sketch.

The NFC frontend is an **HW-147C V0.0.1** board (Si512 / PN512-RC522-compatible
register set, I2C address **0x28**). It is **not** a PN532 and does not use the
Adafruit PN532 library; the sketch talks to the chip registers directly.

## What works without optional hardware

- **ESP32 + HW-147C**: ISO14443A card/phone UID read (4, 7 and 10 byte UIDs),
  ATQA/SAK.
- **Automatic phone tap payment (normal demo flow)**: after fingerprint in the
  Android app, the ESP32 automatically picks up the phone's single-use tap
  token from the backend. No serial `TOKEN`/`REGISTER` commands, no card
  registration. Works with the phone's random HCE UID because the token proves
  the customer.
- **Registered physical card fallback**: an nfcUid-only payment still works
  for cards already linked in My Cards.
- **OLED (SSD1306 128x64 I2C)**: shows the backend `displayMessage`. If no OLED
  is wired, everything still works via the serial monitor (115200 baud).
- **Audio (DFPlayer Mini)**: disabled by default (`USE_DFPLAYER 0`). The backend
  still returns `announceMessage`, which is printed to serial; enable the flag
  and add `0001.mp3` later if you add the module.

## 1. Arduino libraries (Library Manager)

- **U8g2** (by oliver)
- **ArduinoJson** (7.x)
- **DFRobotDFPlayerMini** - only if you enable audio

`Wire`, `WiFi` and `HTTPClient` ship with the ESP32 core. Do **not** install or
use a PN532 library with this board.

Board: **ESP32 Dev Module** (Arduino ESP32 core 2.x or 3.x).

## 2. Wiring

| Module | Pin | ESP32 |
| --- | --- | --- |
| HW-147C | SDA | GPIO21 |
| HW-147C | SCL | GPIO22 |
| HW-147C | VCC / GND | 3V3 / GND |
| OLED SSD1306 | SDA / SCL | GPIO21 / GPIO22 |
| OLED | VCC / GND | 3V3 / GND |

- HW-147C and OLED share the I2C bus: HW-147C = `0x28`, OLED = `0x3C`.
- The module's DIP switches are already set for I2C - **do not change them**.
  Power-cycle the module after moving the board or changing switches.
- IRQ/RSTO are not wired and not needed. Keep SDA/SCL on GPIO21/GPIO22.
- If the bus is unstable, use short wires and add 4.7k pull-ups from SDA and
  SCL to 3V3. Power the module from 3V3.

## 3. Configure

Edit the 5 values at the top of `ProxiPayTerminal/ProxiPayTerminal.ino`
(also mirrored in `ProxiPayTerminal/secrets.example.h`):

- Wi-Fi name/password (2.4 GHz only). Primary is the phone hotspot
  (`Taus`), with `ZTE-2.4G` as automatic fallback. **The hotspot must be
  2.4 GHz** (5 GHz-only hotspot cannot be joined by ESP32; set hotspot band to
  2.4 GHz or connect PC + phone + ESP32 to `ZTE-2.4G`).
- `BACKEND_URL`: PC LAN IP + port. The `h2` backend profile uses **8081**
  (Apache/XAMPP already occupies 8080). Primary example:
  `http://10.102.67.187:8081`; fallback for `ZTE-2.4G`:
  `http://192.168.1.7:8081`. The PC IP can change with Wi-Fi; update it and
  re-upload the sketch if it does.
- `TERMINAL_ID` + `TERMINAL_KEY`: register a terminal first, e.g. from Postman
  (`Terminals -> Register terminal`) or curl with a user JWT:

```bash
curl -X POST http://localhost:8081/api/terminals \
  -H "Authorization: Bearer <JWT>" \
  -H "Content-Type: application/json" \
  -d '{"name":"Bench Terminal","location":"Desk"}'
```

Save the returned `terminalId` and `apiKey` (the key is shown only once).

## 4. Run the automatic tap flow (no serial commands)

1. Start the backend on the PC (H2 profile):

   ```powershell
   cd E:\ProxiPay-Android\proxipay-backend
   mvn spring-boot:run -Dspring-boot.run.profiles=h2
   ```

   Check `http://localhost:8081/api/health` on the PC.

2. Allow inbound TCP 8081 in Windows Firewall (same Wi-Fi network only).
3. Flash `ProxiPayTerminal.ino` and open Serial Monitor at 115200 baud. Expect:

   ```
   Reader: HW-147C / Si512 on I2C 0x28
   HW-147C ready, chip version 0x82
   NFC antenna activated.
   Wi-Fi connected. ESP32 IP: 192.168.1.xx
   READY
   ```

4. Normal payment (every time):
   - Open the app's **Pay** screen, enter the amount and confirm with
     **fingerprint**. Keep the Pay screen open; it shows "Ready - tap your
     phone on the terminal".
   - The app creates a single-use tap token (`POST /api/payments/tap-tokens`,
     maxAmount = entered amount, TTL 120 s) and polls
     `GET /api/wallet/transactions?size=5` every 250 ms.
   - The ESP32 polls `GET /api/terminal/pending-tap-token` with its terminal
     headers every 150 ms. When the token appears it stores the token and the
     app-entered amount, then shows `TAP PHONE NOW / Rs.<amount> / Fingerprint
     confirmed` on the OLED.
   - Tap the phone on the HW-147C. The ESP32 reads the UID (the phone's HCE UID
     is random per tap; it is only an audit hint) and calls
     `POST /api/terminal/payments` with the picked-up `customerToken`.
   - The backend validates the token, debits the wallet and returns `SUCCESS`.
     The OLED shows the backend `displayMessage`; serial prints `announceMessage`
     and `transactionReference`.
   - The phone sees the new `PAY` transaction, refreshes the wallet cache,
     shows the existing **Payment Successful!** screen (amount + remaining
     balance), and returns to Home automatically after 5 seconds (or tap
     "Go to Home").

There is no preset amount. Phone payments use the amount entered in the app.
For a physical card-only tap, send `AMT <amount>` (1-10000), for example
`AMT 50`, in Serial Monitor once; the terminal keeps that amount until changed.

### Backend addition used by this flow

`GET /api/terminal/pending-tap-token` (terminal headers required) returns the
newest unused, unexpired tap authorization created by the phone app:
`{"token":"...","maxAmount":50.00,"expiresInSeconds":118}` or `204` when no
fingerprint confirmation is armed. `PaymentAuthorization` keeps the raw token
alongside its hash only for this demo pickup. The token is still single-use
and short-lived, and `/api/terminal/payments` still validates it against the
stored hash.

If the OLED shows `NOT READY / Open Pay on phone / Confirm fingerprint`, the
tap happened before the phone armed a token: confirm fingerprint in Pay and tap
again.

## Optional: link a physical card once (serial)

Only needed if you want to tap a physical card without the phone:

1. App: **Pay -> First time? Set up a card -> Copy token** (hidden by default
   when tokens are picked up automatically; send `CLEAR` first if using the
   old non-auto sketch).
2. Serial Monitor: `REGISTER <tapToken>` (skips auto pickup and waits for a
   card tap).
3. Tap the card once -> `POST /api/terminal/cards` links the card UID to the
   customer; OLED/serial shows `CARD REGISTERED`.

## Serial commands (all optional)

| Command | Meaning |
| --- | --- |
| `AMT <amount>` | Set sale amount for card-only taps (1-10000; no preset default) |
| `REGISTER <tapToken>` | One-time physical card link for the next tapped UID |
| `TOKEN <tapToken>` | Legacy manual token for one payment by tap or `PAY` |
| `PAY` | Bench payment without a tap (`nfcUid=MANUAL`, needs `TOKEN`) |
| `SET <merchant>\|<amount>\|<tagId>` | Set Gooption details to write/read (`amount` 1-10000; `tagId` optional) |
| `TAGSHOW` | Print the current Gooption details (also shown on OLED) |
| `TAGWRITE` | One-shot: next NTAG Type 2 tap writes the Gooption NDEF JSON record |
| `TAGWRITER` / `TAGMODE` | Continuous tag-writer mode (every NTAG tap writes/updates the record) |
| `TERMINAL` | Back to payment mode (phone-token + registered-card taps) |
| `STATUS` | Show Wi-Fi, backend URL, terminal, mode, Gooption details, reader version |
| `CLEAR` | Clear current token / registration token / pending one-shot tag write |
| `HELP` | Print command list |

## Gooption card/tag mode (all-in-one sketch)

The default mode is `TAG_MODE_TERMINAL`: phone tap payments and registered
cards work exactly as before. While no payment is armed, tapping an NTAG210/213/215/216
card shows its Gooption details on serial/OLED without charging (it never
auto-debits in terminal mode).

Gooption tag payload written by the ESP32 (NTAG Type 2, SAK `0x00`, NDEF Text
record with JSON):

```json
{"merchant":"Gooption Cafe","amount":120.50,"tagId":"TAG-001"}
```

Write a tag from Serial Monitor:

```
SET Gooption Cafe|120.50|TAG-001
TAGWRITE
```

Tap an NTAG213/215/216 on the HW-147C antenna -> serial/OLED confirms
`GOOPTION TAG WRITTEN`. To program many tags with the same details use
`TAGWRITER` (continuous mode) and send `TERMINAL` when done. `TAGSHOW` prints
the stored details. The Android **Gooption Card & Tag** screen also has its
own in-app "Write these details to card / tag" button for NDEF-writable tags.

To pay with a Gooption tag on the phone: open **Gooption Card & Tag** in the
app, hold the written tag behind the phone; the phone reads the NDEF JSON (or
URI query `proxipay://pay?merchant=...&amount=...&tag=...`, key=value text,
`GOOPTION|merchant|amount|tagId`, or falls back to the NFC UID as `tagId`),
auto-fills merchant/amount, and after fingerprint confirmation debits the
wallet through `POST /api/payments/gooption`.

## Phone HCE taps with this reader

The reader only performs ISO14443A anticollision/select (UID read), not
ISO-DEP APDU exchange, so the app's HCE token AID (`TapTokenHceService`,
`F050524F5849504159`) and virtual card AID (`ProxiPayCardHceService`,
`F0010203040506`) are not read over NFC by this sketch. The automatic token
pickup (`GET /api/terminal/pending-tap-token`) makes the phone tap work anyway:
the phone is identified by the fingerprinted tap token, and the NFC UID is
just recorded as an audit hint.

## Troubleshooting

- **`HW-147C NOT FOUND at 0x28`**: confirm SDA=21, SCL=22, 3V3, GND, and that
  the DIP switches are still in the working I2C position. Power-cycle the
  module. If it still fails, run an I2C scanner: the board must answer at
  `0x28` (not the PN532 address `0x24`).
- **Version register 0x82**: this is the expected Si512 value on this board.
- **No card/phone detected**: 13.56 MHz ISO14443A only; a 125 kHz EM4100
  keychain cannot be read. Keep the phone/card flat on the antenna.
- **`NOT READY`**: confirm fingerprint in the app Pay screen first, wait for
  the app to show "Ready - tap your phone on the terminal", then tap.
- **`CARD_DISABLED` / `CARD_NOT_REGISTERED`**: only affects the physical-card
  fallback; enable the card in My Cards or use the phone flow above.
- **Phone does not show the success screen**: keep the Pay screen open and in
  the foreground after fingerprint; leaving the screen cancels the armed tap.
  Also confirm the phone's backend URL matches the ESP32 `BACKEND_URL`.
- **Random resets / failed reads**: use short wires, add 4.7k pull-ups on SDA
  and SCL to 3V3, and keep the OLED and reader on the same common GND.

## Retry / timeout behaviour

A network timeout keeps the same `paymentReference` and token so the next tap
is idempotent. The backend returns the original `SUCCESS`/`DUPLICATE` without
double-charging. Any parsed backend response clears the payment token/reference
for the next tap.

## Not included yet

- ISO-DEP/RATS/APDU reading on the HW-147C (phone HCE token AID not read).
- MIFARE Classic sector authentication and block read/write (NDEF writing works
  for NTAG/Type 2 tags only, not MIFARE Classic).
- Real TTS audio files/AI voice service for the DFPlayer.
