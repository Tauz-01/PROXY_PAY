# ProxiPay Android app (Java + XML, Material 3)

## Run it
1. Unzip, then in Android Studio choose File > Open and select the ProxiPay folder.
2. Wait for Gradle sync (first time needs internet). If Android Studio offers to update the
   Android Gradle Plugin, you can accept.
3. Plug in your phone (USB debugging on) and press Run.

## Screens (flow)
1. SplashActivity   - starlight strikes left to right, then right to left, "Tap & Pay" pops with a
                      card blended behind it, progress bar fills, then goes to sign-up
                      (or straight to Home if already signed up).
2. SignUpActivity   - Create Your Account: username, phone, age, then a short "Verifying...".
3. HomeActivity     - My Wallet: card with balance, number, name, valid thru; tiles for Add Money,
                      Pay, History, Profile; Quick Actions (spending limit, block card, tap at a
                      terminal); recent activity; bell shows the latest notifications.
4. AddMoneyActivity - type an amount or pick 50/100/150/200, then UPI, PhonePe, Google Pay,
                      BHIM UPI or Paytm.
5. FakeUpiActivity  - simulated payment app screen, then fingerprint. Money is added only after
                      the fingerprint succeeds.
6. SuccessActivity  - confetti, tick, amount, updated balance, Go to Home. Phone vibrates.
7. HistoryActivity  - All / Money In / Money Out tabs.
8. PayActivity      - Tap & Pay screen: enter the amount, confirm with fingerprint,
                      then tap the terminal; opens SuccessActivity after payment.
9. ProfileActivity  - details, daily spending limit, block card switch, log out.
10. GooptionActivity - Home > Gooption Card & Tag: Gooption logo card flips on open,
                        then the NFC reader detects a Gooption NFC card/tag placed behind
                        the phone, auto-fills merchant + amount, and pays from the wallet
                        after fingerprint (POST /api/payments/gooption).

## Rules built into the wallet (Store.java)
- Payment fails if the card is blocked, the balance is too low, or the daily limit is reached.
- Daily limit choices: 100, 500 (default), 1000, 2000 rupees.

## Backend connection (Retrofit)
The app talks to the Spring Boot backend in `..\proxipay-backend`.

1. Start the backend without PostgreSQL:
   `cd ..\proxipay-backend` then `mvn spring-boot:run "-Dspring-boot.run.profiles=h2"`
   (listens on port 8080; health: `http://localhost:8080/api/health`).
2. Base URL defaults:
   - `Store.DEFAULT_BACKEND_URL` is `http://192.168.1.22:8080/` (current PC LAN IP on `ZTE-2.4G`).
   - Physical phone: same Wi‑Fi as the PC (`ZTE-2.4G`), or change it in the app via
     Profile > Backend server to `http://<PC-LAN-IP>:8080/`
     (find the IP with `ipconfig`). Allow inbound TCP 8080 in Windows Firewall.
   - Android emulator: `http://10.0.2.2:8080/` reaches the PC host.
3. Sign up now asks for a password (8+ characters). If the phone number is
   already registered on the backend, the same password logs in instead.
4. Wired to the backend: balance, top-ups (POST /api/wallet/add-money),
   transaction history (GET /api/wallet/transactions), card controls
   (PUT /api/wallet/controls), and the Pay screen creates a single-use tap
   token (POST /api/payments/tap-tokens) after fingerprint confirmation.
5. Tap flow (fully automatic: no serial token, no card registration): put the
   terminal id/key in the ESP32 sketch/`secrets.h`; the firmware targets the
   HW-147C (Si512) reader on I2C 0x28. Open Pay in the app and confirm with
   fingerprint. The app creates a single-use tap token and starts polling the
   wallet. The ESP32 polls `GET /api/terminal/pending-tap-token` (terminal
   headers) every ~0.7 s, picks the token up automatically and shows
   "TAP PHONE NOW" on its OLED. Tap the phone on the HW-147C; the ESP32 posts
   `POST /api/terminal/payments` with that `customerToken` (the phone's NFC UID
   is just an audit hint), the backend debits the wallet, the Pay screen sees
   the new PAY transaction, refreshes wallet/history and opens the existing
   `SuccessActivity` (confetti, "Payment Successful!", amount, remaining
   balance), which returns to Home automatically after 5 seconds. Tapping a
   registered physical card (UID-only, no token) and manual `TOKEN <tapToken>`
   still work as fallbacks. See `..\esp32\README.md`.
6. My Cards (Home > My Cards or Profile > Registered cards): lists the NFC
   cards registered to the signed-in customer by a terminal (GET /api/cards).
   The list refreshes in onResume (plus a Refresh button) and keeps the last
   list cached for offline display. Each card can be enabled/disabled (PATCH
   active), renamed (PATCH label, trimmed non-empty, max 80 chars) or deleted
   (DELETE, 204). Cards are registered only at the terminal using a tap token:
   "To register a card, create a tap token and tap your card at a ProxiPay
   terminal." The phone app never calls `/api/terminal/cards` and never stores
   terminal keys.
7. Phone as card (HCE): `ProxiPayCardHceService` (HostApduService) exposes the
   phone as a ProxiPay NFC card on AID `F0010203040506`, registered in the
   `payment` category so ProxiPay is listed in Android's Default NFC app /
   default payment app settings (pick ProxiPay there if prompted). The phone
   has a persistent virtual card UID (7 bytes, uppercase hex, first byte `F0`,
   stored in its own `proxipay_hce` preferences file so logout/backend switch
   does not change it). Terminal wire protocol:
   - SELECT `00 A4 04 00 07 F0010203040506 [00]` -> `90 00` (or `6A 82` for a
     different AID)
   - READ BINARY `00 B0 <offHi> <offLo> <Le>` -> ASCII hex virtual UID + `90 00`
     (e.g. `F0A1B2C3D4E5F6`; chunked offsets supported, `Le=00` means 256)
   Register the phone by creating a tap token and tapping the phone at a
   terminal that reads this AID; the backend then treats that virtual UID like
   any other card UID (My Cards shows it unchanged; enable/disable/rename/
   delete still work through the existing endpoints). The terminal firmware
   still has to send the ISO-DEP APDUs — the existing HW-147C/Si512 sketch does
   not read APDUs. The tap-token HCE service (`TapTokenHceService`, AID
   `F050524F5849504159`) is unchanged and independent.

8. Gooption Card & Tag (Home > Gooption Card & Tag): the screen runs Android NFC
   reader mode while in the foreground. On open the Gooption card flips (front logo
   card <-> back "hold card/tag behind phone"). When an NFC tag/card is detected the
   NDEF payload is parsed and the merchant + amount fields are filled automatically,
   the card flips back, and "Pay from wallet" confirms with fingerprint then calls
   `POST /api/payments/gooption` (JWT). The backend debits the wallet atomically,
   enforces block/daily-limit/balance rules, is idempotent per `clientRequestId`,
   and records a PAY transaction with provider `GOOPTION_TAG` / "Gooption Card"
   (sub = merchant) visible in History. Success opens SuccessActivity and updates
   the cached balance/history.
   Tag payload formats accepted (any NDEF Text/URI/MIME record):
   - JSON: `{"merchant":"Cafe","amount":50,"tagId":"TAG-1"}`
   - URI: `proxipay://pay?merchant=Cafe&amount=50&tag=TAG-1` or
     `https://gooption.example/pay?merchant=Cafe&amount=50`
   - Key/value text: `merchant=Cafe&amount=50&tagId=TAG-1` (also newline separated)
   - Pipe text: `GOOPTION|Cafe|50|TAG-1`
   `pn`/`am` UPI-style keys are accepted; if `tagId`/`tag` is missing the NFC UID is
   used. A "No NFC tag? Tap to fill demo details" link fills sample data for
   emulators/NFC-less phones. The standard `NFC` permission is already declared.

## Notes
- Store.java still caches user/wallet/history in SharedPreferences for offline
  display; Sync.java refreshes it from the backend and handles writes. If the
  backend is unreachable, the app shows the cached data and reports the error.
- The Lottie dependency is already in app/build.gradle. The animations here use plain Android
  animation code, so you can add .json Lottie files later without changing the setup.
- Provider "logos" are coloured letter badges. Add the real logo images yourself if you want them.
- Phone tap (HCE) is implemented (`TapTokenHceService` / `HceTokenVault`),
  but the current HW-147C (Si512) firmware does not read ISO-DEP APDUs, so use
  the serial `TOKEN` flow with that reader. HCE tap works only with an
  ISO-DEP-capable reader (e.g. PN532).
- To replay the intro animation: Profile > Log out.
