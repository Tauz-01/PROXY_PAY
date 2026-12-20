/*
  ProxiPay ESP32 + HW-147C (Si512) ALL-IN-ONE firmware
  ----------------------------------------------------
  One sketch for phone NFC payments, physical-card payments and Gooption NFC
  card/tag writing + reading.

  The HW-147C V0.0.1 is NOT a PN532. It is an Si512 / PN512-RC522-compatible
  frontend that answers on I2C address 0x28. This sketch talks to its registers
  directly (no PN532 library, no MFRC522 library).

  FLOW A - Phone NFC payment (automatic, no serial token, no card registration):
    1. Connect to Wi-Fi.
    2. In the Android app: Pay -> Confirm with fingerprint. The app creates
       a short-lived single-use tap token and watches the wallet for the new
       payment.
    3. The ESP32 polls GET /api/terminal/pending-tap-token (terminal headers)
       every 150 ms. As soon as the fingerprint is confirmed it picks up the
       token automatically; the OLED shows TAP PHONE NOW.
    4. Tap the phone (or any ISO14443A card) on the HW-147C. The ESP32 reads
       the UID and calls POST /api/terminal/payments with the picked-up
       customerToken. The backend debits the wallet.
    5. Show the backend displayMessage on the OLED, print announceMessage on
       serial and (if enabled) play track 1 on a DFPlayer Mini. The phone
       detects the new PAY transaction and opens the success screen.
    6. No preset amount: enter the amount in the app (phone flow) or send
       AMT <amount> over Serial for card-only taps.

  FLOW B - Physical registered cards (no phone needed once linked):
    Tap a registered card without a pending phone token -> nfcUid-only
    registered-card payment.

  One-time physical card setup (optional):
    1. In the app: Pay -> First time? Set up a card -> Copy token.
    2. Serial Monitor: REGISTER <tapToken>
    3. Tap the card once on the HW-147C -> POST /api/terminal/cards.

  FLOW C - Gooption NFC card/tag writer + reader (NTAG213/215/216, Type 2):
    Write merchant/amount/tagId as NDEF JSON onto a tag; the phone app
    (Home -> Gooption Card & Tag) reads the tag, auto-fills the details and
    pays from the wallet.
      SET <merchant>|<amount>|<tagId>   e.g. SET Gooption Cafe|125.50|TAG-001
      TAGWRITE                          one-shot: next NTAG tap is written
      TAGWRITER                         enter continuous tag-writer mode
      TERMINAL                          back to terminal payment mode
      TAGSHOW                           print current Gooption payload
    In terminal mode, tapping an NTAG tag (when no phone token is armed) just
    reads and shows its Gooption details on OLED/serial; it never charges it.

  Legacy/manual token flow (still supported):
    TOKEN <tapToken>   then tap a card (or send PAY).

  Phone HCE note:
    The Android app can still emit the tap token over NFC/HCE, but reading
    ISO-DEP APDUs needs RATS + ISO 7816-4 support that this driver does not
    implement (the Si512/RC522 register set is used here only for ISO14443A
    UID selection). Use the registered-card flow with this reader.

  Libraries (Arduino IDE -> Library Manager):
    - U8g2 (by oliver)
    - ArduinoJson (v7.x)
    - DFRobotDFPlayerMini (optional, only if USE_DFPLAYER is 1)
    (Wire and WiFi/HTTPClient ship with the ESP32 core. Gooption tag
     read/write uses only Wire + this register driver.)

  Wiring (ESP32 DevKit V1 / classic ESP32):
    HW-147C (I2C mode): SDA -> GPIO21, SCL -> GPIO22, VCC -> 3V3, GND -> GND
                        DIP switches already set for I2C (do not change them).
                        The board answers at 0x28; IRQ/RSTO are not wired.
    SSD1306 OLED:       SDA -> GPIO21, SCL -> GPIO22, VCC -> 3V3, GND -> GND (0x3C)
    DFPlayer Mini (optional, USE_DFPLAYER 1): RX<-GPIO17, TX->GPIO16, VCC per module
    Note: HW-147C and OLED share the I2C bus (addresses 0x28 and 0x3C).

  Copy secrets.example.h to secrets.h in this sketch folder and fill in your
  Wi-Fi, PC LAN IP/port and terminal credentials.
*/

#include <WiFi.h>
#include <HTTPClient.h>
#include <Wire.h>
#include <U8g2lib.h>
#include <ArduinoJson.h>

// BLE payment link (token in, receipt out). Set to 0 to save flash space.
// If the build overflows, select Tools -> Partition Scheme -> "Huge APP".
#ifndef USE_BLE
#define USE_BLE 0
#endif

#if USE_BLE
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>
#endif

// ======================= EDIT THESE 5 VALUES =======================
// Primary network (the PC and phone hotspot). ESP32 needs a 2.4 GHz SSID.
#define WIFI_SSID     "DESKTOP-C5UM7L5 1122"
#define WIFI_PASS     "0H2}9d25"
#define BACKEND_URL   "http://192.168.137.1:8081"  // PC LAN IP + port, no trailing slash
#define TERMINAL_ID   "TML-41C5D4C5C22B"
#define TERMINAL_KEY  "JJ232gdgapsQYftWjLg2VBVrOvS--QoptLKf0h6bJTE"
// Fallback 2.4 GHz router used previously (tried automatically if primary fails).
#define WIFI_SSID_2   "DESKTOP-C5UM7L5 1122"
#define WIFI_PASS_2   "0H2}9d25"
#define BACKEND_URL_2 "http://192.168.137.1:8081"
// ===================================================================

// Set to 1 after connecting a DFPlayer Mini (track 0001.mp3 = success announcement).
#ifndef USE_DFPLAYER
#define USE_DFPLAYER 0
#endif

// ---- HW-147C / Si512 wiring ----
#define I2C_SDA_PIN 21
#define I2C_SCL_PIN 22
#define I2C_FREQ_HZ 100000UL
#define HW147C_ADDR 0x28

#if USE_DFPLAYER
#include <DFRobotDFPlayerMini.h>
#include <HardwareSerial.h>
HardwareSerial dfSerial(2);
DFRobotDFPlayerMini dfPlayer;
#endif

U8G2_SSD1306_128X64_NONAME_F_HW_I2C u8g2(U8G2_R0, /* reset=*/U8X8_PIN_NONE);

bool readerReady = false;
uint8_t readerVersion = 0;
bool paymentInProgress = false;

String customerToken = "";
String registrationToken = "";
String paymentReference = "";
// Preset amount for direct instant card taps without fingerprint
double saleAmount = 50.0;
// True when saleAmount came from the phone tap token (cleared after payment)
// rather than from a serial AMT command (kept for card-only taps).
bool amountFromToken = false;

// Auto pickup of the tap token created by the phone app after fingerprint.
// Fast polling keeps the tap-to-payment delay low.
const unsigned long TOKEN_POLL_INTERVAL_MS = 100UL;
unsigned long customerTokenExpiresAt = 0;
// A phone in HCE mode has a random UID per tap, so it cannot be looked up as
// a card. Remember the tap briefly and pay as soon as a token is armed.
String pendingPhoneUid = "";
unsigned long pendingPhoneAt = 0;
const unsigned long PHONE_TAP_WAIT_MS = 20000UL;
unsigned long lastTokenPollAt = 0;
unsigned long suppressIdleDisplayUntil = 0;
bool tokenWaitShown = false;

// Echoed back in the BLE receipt so the phone can reject stale notifications.
String bleClientNonce = "";

#if USE_BLE
BLEServer *bleServer = nullptr;
BLECharacteristic *bleReceiptChar = nullptr;
volatile bool bleDeviceConnected = false;
volatile bool bleTokenPending = false;
String blePendingToken = "";
double blePendingAmount = 0.0;
String blePendingRequestId = "";
// Approval handshake: a hardware card tap asks the phone before charging.
volatile bool approvalPending = false;
String approvalUid = "";
String approvalRequestId = "";
unsigned long approvalDeadline = 0;
#define BLE_DEVICE_NAME  "ProxiPay-Terminal"
#define BLE_SERVICE_UUID "a1b2c3d4-0001-4a5b-8c9d-000000000001"
#define BLE_TOKEN_UUID   "a1b2c3d4-0002-4a5b-8c9d-000000000001"
#define BLE_RECEIPT_UUID "a1b2c3d4-0003-4a5b-8c9d-000000000001"
#endif

// Backend discovery: first try the configured URLs, then (if the PC IP
// changed) scan the local /24 subnet on TCP port 8081 for /api/health.
String resolvedBackendUrl = "";
unsigned long lastWifiAttemptAt = 0;
unsigned long lastDiscoveryAt = 0;
int consecutiveBackendFailures = 0;
const uint16_t BACKEND_PORT = 8081;

// ---- Gooption tag writer / reader state ----
enum TagMode {
  TAG_MODE_TERMINAL = 0,  // phone / card payments + idle Gooption tag reading
  TAG_MODE_WRITER = 1     // every NTAG/Ultralight tap gets the Gooption payload
};
TagMode tagMode = TAG_MODE_TERMINAL;
bool tagWriteOnce = false;   // one-shot write armed by TAGWRITE

String gooptionMerchant = "Gooption Cafe";
String gooptionAmount = "50.00";
String gooptionTagId = "GOOPTION-001";

String newPaymentReference();
void bleNotifyReceipt(const String &json);

// ---------- OLED helpers ----------
String clip(const String &s, size_t maxLen) {
  String t = s;
  t.trim();
  if (t.length() > maxLen) return t.substring(0, maxLen);
  return t;
}

void showDisplayMessage(const String &message) {
  // Backend displayMessage is ASCII and newline separated (max 3 lines for 128x64).
  String lines[3] = {"", "", ""};
  int line = 0;
  for (size_t i = 0; i < message.length() && line < 3; i++) {
    char c = message[i];
    if (c == '\n') {
      line++;
    } else if (c != '\r') {
      lines[line] += c;
    }
  }
  u8g2.clearBuffer();
  u8g2.setFont(u8g2_font_6x10_tf);
  int y = 12;
  for (int i = 0; i < 3; i++) {
    if (lines[i].length() > 0) {
      u8g2.drawStr(0, y, clip(lines[i], 21).c_str());
    }
    y += 16;
  }
  u8g2.sendBuffer();
}

// ---------- Wi-Fi ----------
// Plain-language reason for a failed join, so the serial log distinguishes
// "hotspot is 5 GHz / out of range" from "wrong password".
const char *wifiStatusHint(wl_status_t status) {
  switch (status) {
    case WL_NO_SSID_AVAIL:   return " (SSID not found - ESP32 sees 2.4 GHz only)";
    case WL_CONNECT_FAILED:  return " (wrong password or WPA3-only network)";
    case WL_CONNECTION_LOST: return " (connection lost - weak signal)";
    case WL_DISCONNECTED:    return " (disconnected - hotspot off or out of range)";
    default:                return "";
  }
}

bool connectWiFi(const char *ssid, const char *pass, uint32_t timeoutMs) {
  Serial.print("Connecting to Wi-Fi ");
  Serial.println(ssid);
  WiFi.disconnect(true);
  delay(150);
  WiFi.begin(ssid, pass);
  uint32_t start = millis();
  while (WiFi.status() != WL_CONNECTED && millis() - start < timeoutMs) {
    delay(300);
    Serial.print(".");
  }
  Serial.println();
  if (WiFi.status() != WL_CONNECTED) {
    Serial.print("  join failed: status=");
    Serial.print((int)WiFi.status());
    Serial.println(wifiStatusHint(WiFi.status()));
  }
  return WiFi.status() == WL_CONNECTED;
}

bool backendHealthy(const String &base) {
  if (WiFi.status() != WL_CONNECTED) return false;
  WiFiClient client;
  HTTPClient http;
  http.setTimeout(700);
  if (!http.begin(client, base + "/api/health")) return false;
  int code = http.GET();
  http.end();
  return code == 200;
}

String configuredBackendUrl() {
  String connected = WiFi.SSID();
  String base = (connected == String(WIFI_SSID)) ? String(BACKEND_URL) : String(BACKEND_URL_2);
  while (base.endsWith("/")) base.remove(base.length() - 1);
  return base;
}

String backendBaseUrl() {
  if (resolvedBackendUrl.length() > 0) return resolvedBackendUrl;
  return configuredBackendUrl();
}

// Finds the PC backend on the current Wi-Fi network. Configured URLs are tried
// first (fast); if the PC's DHCP address changed, scan the local /24 subnet.
void resolveBackend(bool force) {
  if (!force && resolvedBackendUrl.length() > 0) return;
  resolvedBackendUrl = "";
  if (WiFi.status() != WL_CONNECTED) return;
  lastDiscoveryAt = millis();

  String candidates[3] = {
    configuredBackendUrl(),
    String(BACKEND_URL),
    String(BACKEND_URL_2)
  };
  for (uint8_t i = 0; i < 3; i++) {
    String base = candidates[i];
    while (base.endsWith("/")) base.remove(base.length() - 1);
    bool duplicate = false;
    for (uint8_t j = 0; j < i; j++) {
      if (candidates[j] == base) duplicate = true;
    }
    if (duplicate || base.length() == 0) continue;
    if (backendHealthy(base)) {
      resolvedBackendUrl = base;
      Serial.print("Backend found: ");
      Serial.println(resolvedBackendUrl);
      return;
    }
  }

  // Configured IPs did not answer (PC IP changed). Scan this subnet on 8081.
  Serial.println("Configured backend unreachable. Scanning local network for PC...");
  showDisplayMessage("SEARCHING PC\nSame Wi-Fi needed\n2.4 GHz only");
  IPAddress local = WiFi.localIP();
  for (int host = 1; host <= 254; host++) {
    if (host == local[3]) continue;
    IPAddress candidate(local[0], local[1], local[2], host);
    WiFiClient probe;
    if (!probe.connect(candidate, BACKEND_PORT, 60)) {
      probe.stop();
      continue;
    }
    probe.stop();
    String base = "http://" + candidate.toString() + ":" + String(BACKEND_PORT);
    if (backendHealthy(base)) {
      resolvedBackendUrl = base;
      Serial.print("Backend discovered on LAN: ");
      Serial.println(resolvedBackendUrl);
      return;
    }
  }
  Serial.println("Backend NOT found on this Wi-Fi. ESP32, PC and phone must be on the same 2.4 GHz network.");
}

void ensureWiFi() {
  if (WiFi.status() == WL_CONNECTED) {
    if (resolvedBackendUrl.length() == 0 && millis() - lastDiscoveryAt > 10000UL) {
      resolveBackend(true);
    }
    return;
  }
  // Avoid blocking the reader/serial for 30 s on every loop iteration while
  // the configured Wi-Fi is unavailable.
  if (lastWifiAttemptAt != 0 && millis() - lastWifiAttemptAt < 5000UL) return;
  lastWifiAttemptAt = millis();
  WiFi.mode(WIFI_STA);
  showDisplayMessage("CONNECTING WIFI\n" + clip(String(WIFI_SSID), 21));
  bool ok = connectWiFi(WIFI_SSID, WIFI_PASS, 8000);
  if (!ok) {
    showDisplayMessage("TRYING WIFI\n" + clip(String(WIFI_SSID_2), 21));
    ok = connectWiFi(WIFI_SSID_2, WIFI_PASS_2, 8000);
  }
  if (ok) {
    WiFi.setSleep(false); // keep the radio hot for low-latency payment requests
    lastWifiAttemptAt = 0;
    Serial.print("Wi-Fi connected: ");
    Serial.print(WiFi.SSID());
    Serial.print("  ESP32 IP: ");
    Serial.println(WiFi.localIP());
    resolvedBackendUrl = "";
    resolveBackend(true);
    if (resolvedBackendUrl.length() > 0) {
      Serial.print("PC backend ready at ");
      Serial.println(resolvedBackendUrl);
      showDisplayMessage("WIFI OK\n" + WiFi.localIP().toString() + "\nPC: " + clip(resolvedBackendUrl, 21));
    } else {
      showDisplayMessage("WIFI OK\n" + WiFi.localIP().toString() + "\nPC NOT FOUND");
    }
  } else {
    Serial.println("Wi-Fi FAILED. ESP32 needs a 2.4 GHz network matching the PC/phone (Taus hotspot must be 2.4 GHz or connect all to ZTE-2.4G).");
    showDisplayMessage("WIFI FAILED\nNeed 2.4 GHz\nCheck SSID/IP");
  }
}

// ---------- Auto pickup of the phone-approved tap token ----------
// The app creates a single-use tap token right after fingerprint. The ESP32
// fetches it automatically (no serial copying) and uses it on the next tap.
void pollPendingTapToken() {
  if (paymentInProgress) return;
  if (registrationToken.length() > 0) return;
  // Do not let phone-token polling take over OLED while writing tags.
  if (tagMode == TAG_MODE_WRITER || tagWriteOnce) return;

  unsigned long now = millis();
  if (now - lastTokenPollAt < TOKEN_POLL_INTERVAL_MS) return;
  lastTokenPollAt = now;
  if (WiFi.status() != WL_CONNECTED) return;

  // Drop an expired token so we never post a stale one.
  if (customerToken.length() > 0 && customerTokenExpiresAt != 0
      && (long)(now - customerTokenExpiresAt) >= 0) {
    Serial.println("Tap token expired. Confirm fingerprint in the app again.");
    customerToken = "";
    customerTokenExpiresAt = 0;
    paymentReference = "";
  }

  HTTPClient http;
  String url = backendBaseUrl() + "/api/terminal/pending-tap-token";
  http.setTimeout(500);
  http.setReuse(true);
  if (!http.begin(url)) return;
  http.addHeader("Accept", "application/json");
  http.addHeader("X-Terminal-Id", TERMINAL_ID);
  http.addHeader("X-Terminal-Key", TERMINAL_KEY);
  int code = http.GET();

  if (code <= 0) {
    http.end();
    consecutiveBackendFailures++;
    // PC IP may have changed; re-discover after repeated network failures.
    if (consecutiveBackendFailures >= 8 && millis() - lastDiscoveryAt > 8000UL) {
      consecutiveBackendFailures = 0;
      Serial.println("Backend unreachable. Re-discovering PC on this Wi-Fi...");
      resolveBackend(true);
    }
    return;
  }
  consecutiveBackendFailures = 0;

  if (code == 200) {
    String payload = http.getString();
    http.end();
    JsonDocument doc;
    if (deserializeJson(doc, payload)) return;
    const char *tok = doc["token"] | "";
    long expires = doc["expiresInSeconds"] | 0;
    double maxAmount = doc["maxAmount"] | 0.0;
    if (strlen(tok) < 20 || expires <= 0) return;
    String newToken = String(tok);
    if (newToken != customerToken) {
      customerToken = newToken;
      customerTokenExpiresAt = millis() + (unsigned long)expires * 1000UL;
      // The amount entered in the app is the sale amount for this tap.
      if (maxAmount >= 1.0 && maxAmount <= 10000.0) {
        saleAmount = maxAmount;
        amountFromToken = true;
      }
      paymentReference = newPaymentReference();
      tokenWaitShown = false;
      Serial.print("Phone confirmed. Tap token picked up, expires in ");
      Serial.print(expires);
      Serial.println("s. Tap the phone on the reader now.");
      if (millis() > suppressIdleDisplayUntil) {
        showDisplayMessage("TAP PHONE NOW\nRs." + String(saleAmount, 2) + "\nFingerprint confirmed");
      }
    }
    return;
  }
  http.end();

  // 204/404: nothing armed on the phone right now.
  if ((code == 204 || code == 404 || code == 200) && customerToken.length() == 0
      && !tokenWaitShown && millis() > suppressIdleDisplayUntil) {
    showDisplayMessage("READY\nOpen Pay on phone\nor AMT <amount>");
    tokenWaitShown = true;
  }
}

// ---------- Payment ----------
void handlePaymentResponse(int httpCode, const String &payload) {
  bool hadToken = customerToken.length() > 0;
  Serial.print("HTTP ");
  Serial.println(httpCode);

  JsonDocument resp;
  DeserializationError err = deserializeJson(resp, payload);
  if (err) {
    Serial.print("Unparseable response: ");
    Serial.println(payload);
    showDisplayMessage("BAD RESPONSE\nHTTP " + String(httpCode) + "\nTap again to retry");
    bleNotifyReceipt("{\"status\":\"FAILED\",\"message\":\"bad terminal response\",\"nonce\":\""
                     + escapeJson(bleClientNonce) + "\"}");
    return; // keep token + reference so retry is idempotent
  }

  const char *status = resp["status"] | "UNKNOWN";
  const char *reason = resp["reason"] | "";
  const char *message = resp["message"] | "";
  const char *display = resp["displayMessage"] | "";
  const char *announce = resp["announceMessage"] | "";
  const char *txnRef = resp["transactionReference"] | "";
  const char *payeeName = resp["terminalName"] | "";
  double balance = resp["balance"] | 0.0;
  double amount = resp["amount"] | 0.0;

  Serial.print("STATUS: ");
  Serial.println(status);
  Serial.print("REASON: ");
  Serial.println(reason);
  Serial.print("MESSAGE: ");
  Serial.println(message);
  Serial.print("CARD / PAYEE NAME: ");
  Serial.println(payeeName);
  Serial.print("TRANSACTION: ");
  Serial.println(txnRef);

  if (strlen(display) > 0) {
    showDisplayMessage(String(display));
  } else {
    showDisplayMessage(String(status) + "\n" + clip(String(reason), 21));
  }
  if (strlen(announce) > 0) {
    Serial.print("ANNOUNCE: ");
    Serial.println(announce);
  }

  if (httpCode <= 0) {
    // No HTTP response at all: network timeout. Keep reference for retry.
    showDisplayMessage("NETWORK ERROR\nTap again to retry\nsame reference");
    bleNotifyReceipt("{\"status\":\"FAILED\",\"message\":\"terminal network error\",\"nonce\":\""
                     + escapeJson(bleClientNonce) + "\"}");
    return;
  }

  // Compact receipt for the phone (must fit in one BLE notification).
  String receipt = "{\"status\":\"" + escapeJson(String(status)) + "\""
                   + ",\"message\":\"" + escapeJson(clip(String(message), 60)) + "\""
                   + ",\"amount\":" + String(amount, 2)
                   + ",\"balance\":" + String(balance, 2)
                   + ",\"terminal\":\"" + escapeJson(clip(String(payeeName), 40)) + "\""
                   + ",\"reference\":\"" + escapeJson(String(txnRef)) + "\""
                   + ",\"nonce\":\"" + escapeJson(bleClientNonce) + "\"}";
  bleNotifyReceipt(receipt);

  if (strcmp(status, "SUCCESS") == 0) {
    Serial.print("New balance: Rs.");
    Serial.println(balance, 2);
#if USE_DFPLAYER
    dfPlayer.play(1); // 0001.mp3 = success announcement
#endif
  } else if (!hadToken && strcmp(reason, "CARD_NOT_REGISTERED") == 0) {
    Serial.println("Nothing armed. Open Pay in the app, confirm with fingerprint, then tap the phone again.");
    showDisplayMessage("NOT READY\nOpen Pay on phone\nConfirm fingerprint");
  }

  // Any parsed backend response consumes or invalidates this tap attempt.
  // Status business outcomes are HTTP 200; auth/validation errors are 400/401.
  customerToken = "";
  customerTokenExpiresAt = 0;
  paymentReference = "";
  tokenWaitShown = false;
  suppressIdleDisplayUntil = millis() + 5000UL;
  if (amountFromToken) {
    // Phone-token amount is single use; card-only AMT stays until changed.
    saleAmount = 0.0;
    amountFromToken = false;
  }
}

void processPayment(const String &uidHex) {
  if (paymentInProgress) return;

  if (saleAmount < 1.0 || saleAmount > 10000.0) {
    saleAmount = 50.0; // Default amount for instant tap
  }

  ensureWiFi();
  if (WiFi.status() != WL_CONNECTED) {
    showDisplayMessage("NO WIFI\nCannot reach backend");
    bleNotifyReceipt("{\"status\":\"FAILED\",\"message\":\"terminal has no network\",\"nonce\":\""
                     + escapeJson(bleClientNonce) + "\"}");
    return;
  }

  if (paymentReference.length() == 0) paymentReference = newPaymentReference();

  paymentInProgress = true;
  showDisplayMessage("PROCESSING...\nRs." + String(saleAmount, 2) + "\n" + clip(paymentReference, 21));

  HTTPClient http;
  String url = backendBaseUrl() + "/api/terminal/payments";
  http.setTimeout(15000);
  http.setReuse(true);
  if (!http.begin(url)) {
    Serial.println("http.begin() failed for " + url);
    showDisplayMessage("HTTP ERROR\nCheck BACKEND_URL");
    paymentInProgress = false;
    return;
  }
  http.addHeader("Content-Type", "application/json");
  http.addHeader("Accept", "application/json");
  http.addHeader("X-Terminal-Id", TERMINAL_ID);
  http.addHeader("X-Terminal-Key", TERMINAL_KEY);

  JsonDocument body;
  body["terminalId"] = TERMINAL_ID;
  body["paymentReference"] = paymentReference;
  body["amount"] = saleAmount;
  // No token = registered-card flow: backend resolves the owner from nfcUid.
  // With token = original single-use customer-tap-token flow.
  if (customerToken.length() > 0) body["customerToken"] = customerToken;
  if (uidHex.length() > 0) body["nfcUid"] = uidHex;

  String payload;
  serializeJson(body, payload);
  Serial.print("POST ");
  Serial.println(url);
  Serial.print("paymentReference=");
  Serial.print(paymentReference);
  Serial.print(" amount=");
  Serial.print(saleAmount, 2);
  Serial.print(" nfcUid=");
  Serial.print(uidHex);
  Serial.print(" mode=");
  Serial.println(customerToken.length() > 0 ? "token" : "registered-card");

  int code = http.POST(payload);
  if (code > 0) {
    payload = http.getString();
  } else {
    payload = "";
    Serial.print("HTTP request failed: ");
    Serial.println(http.errorToString(code));
  }
  http.end();

  handlePaymentResponse(code, payload);
  paymentInProgress = false;
}

// Pays a held ISO-DEP phone tap as soon as the app has armed a token.
void pollPendingPhoneTap() {
  if (pendingPhoneUid.length() == 0) return;
  if (customerToken.length() > 0) {
    String uid = pendingPhoneUid;
    pendingPhoneUid = "";
    showDisplayMessage("TOKEN READY\nRs." + String(saleAmount, 2) + "\nProcessing...");
    processPayment(uid);
    return;
  }
  if (millis() - pendingPhoneAt > PHONE_TAP_WAIT_MS) {
    pendingPhoneUid = "";
    showDisplayMessage("TAP TIMEOUT\nOpen Pay\nConfirm fingerprint");
    suppressIdleDisplayUntil = millis() + 3000UL;
  }
}

// ---------- One-time card registration (REGISTER <tapToken>) ----------
void handleRegisterResponse(int httpCode, const String &payload) {
  Serial.print("HTTP ");
  Serial.println(httpCode);

  JsonDocument resp;
  DeserializationError err = deserializeJson(resp, payload);
  if (err) {
    Serial.print("Unparseable response: ");
    Serial.println(payload);
    showDisplayMessage("REGISTER FAILED\nHTTP " + String(httpCode) + "\nTry again");
    return;
  }

  if (httpCode == 200) {
    const char *uid = resp["uid"] | "";
    const char *label = resp["label"] | "";
    bool already = resp["alreadyRegistered"] | false;
    Serial.print("CARD REGISTERED: uid=");
    Serial.print(uid);
    Serial.print(" label=");
    Serial.println(strlen(label) > 0 ? label : "(none)");
    Serial.println(already ? "Card was already linked to this account."
                           : "Card linked to your account.");
    Serial.println("Now open Pay -> fingerprint and tap this card to pay (no token needed).");
    showDisplayMessage(String(already ? "ALREADY REGISTERED" : "CARD REGISTERED") + "\n"
                       + clip(String(uid), 21) + "\nTap again to pay");
    return;
  }

  const char *message = resp["message"] | "";
  Serial.print("REGISTER FAILED: ");
  Serial.println(strlen(message) > 0 ? message : payload);
  showDisplayMessage("REGISTER FAILED\nHTTP " + String(httpCode) + "\n"
                     + clip(String(message), 21));
}

void registerCard(const String &uidHex) {
  if (paymentInProgress || registrationToken.length() == 0) return;

  ensureWiFi();
  if (WiFi.status() != WL_CONNECTED) {
    showDisplayMessage("NO WIFI\nCannot register card");
    Serial.println("No Wi-Fi; REGISTER token kept. Tap again after Wi-Fi connects.");
    return;
  }

  String tokenToUse = registrationToken;
  registrationToken = ""; // single attempt
  paymentInProgress = true;
  showDisplayMessage("REGISTERING CARD...\n" + clip(uidHex, 21));

  HTTPClient http;
  String url = backendBaseUrl() + "/api/terminal/cards";
  http.setTimeout(15000);
  if (!http.begin(url)) {
    Serial.println("http.begin() failed for " + url);
    showDisplayMessage("HTTP ERROR\nCheck BACKEND_URL");
    paymentInProgress = false;
    return;
  }
  http.addHeader("Content-Type", "application/json");
  http.addHeader("Accept", "application/json");
  http.addHeader("X-Terminal-Id", TERMINAL_ID);
  http.addHeader("X-Terminal-Key", TERMINAL_KEY);

  JsonDocument body;
  body["customerToken"] = tokenToUse;
  body["nfcUid"] = uidHex;
  body["label"] = "My NFC card";

  String payload;
  serializeJson(body, payload);
  Serial.print("POST ");
  Serial.println(url);
  Serial.print("nfcUid=");
  Serial.println(uidHex);

  int code = http.POST(payload);
  if (code > 0) {
    payload = http.getString();
  } else {
    payload = "";
    Serial.print("HTTP request failed: ");
    Serial.println(http.errorToString(code));
  }
  http.end();

  handleRegisterResponse(code, payload);
  paymentInProgress = false;
}

// ---------- Serial console ----------
String newPaymentReference() {
  return "ORDER-" + String((uint32_t)esp_random()) + "-" + String((uint32_t)millis());
}

// ---------- Gooption tag payload helpers ----------
bool validAmount(const String &raw) {
  String s = raw;
  s.trim();
  if (s.length() == 0) return false;
  bool dot = false;
  for (size_t i = 0; i < s.length(); i++) {
    char c = s[i];
    if (c == '.') {
      if (dot) return false;
      dot = true;
    } else if (c < '0' || c > '9') {
      return false;
    }
  }
  float v = s.toFloat();
  return v >= 1.0 && v <= 10000.0;
}

String escapeJson(const String &in) {
  String out = "";
  for (size_t i = 0; i < in.length(); i++) {
    char c = in[i];
    if (c == '"' || c == '\\') {
      out += '\\';
      out += c;
    } else if (c == '\n') {
      out += "\\n";
    } else if (c == '\r') {
      out += "\\r";
    } else if (c == '\t') {
      out += "\\t";
    } else if ((uint8_t)c >= 0x20) {
      out += c;
    }
  }
  return out;
}

String buildGooptionPayloadJson() {
  String amountClean = gooptionAmount;
  amountClean.trim();
  float value = amountClean.toFloat();
  return "{\"merchant\":\"" + escapeJson(gooptionMerchant)
         + "\",\"amount\":" + String(value, 2)
         + ",\"tagId\":\"" + escapeJson(gooptionTagId) + "\"}";
}

void printTagShow() {
  Serial.println("---- GOOPTION TAG DATA ----");
  Serial.print("Merchant: "); Serial.println(gooptionMerchant);
  Serial.print("Amount:   Rs."); Serial.println(gooptionAmount);
  Serial.print("Tag ID:   "); Serial.println(gooptionTagId);
  Serial.print("NDEF JSON:"); Serial.println(buildGooptionPayloadJson());
  Serial.println("---------------------------");
}

void printHelp() {
  Serial.println();
  Serial.println("ProxiPay all-in-one commands:");
  Serial.println("  App Pay -> fingerprint -> tap phone: automatic (ESP32 picks up token)");
  Serial.println("  Tap a REGISTERED physical card directly: also works (no token needed)");
  Serial.println("  AMT <amount>         set sale amount for card-only taps, e.g. AMT 50");
  Serial.println("  REGISTER <tapToken>  optional one-time physical card link");
  Serial.println("  TOKEN <tapToken>     legacy manual token for one payment");
  Serial.println("  PAY                  bench test without a card tap (needs TOKEN)");
  Serial.println("  SET <merchant>|<amount>|<tagId>  set Gooption tag data");
  Serial.println("  TAGSHOW              print current Gooption tag payload");
  Serial.println("  TAGWRITE             one-shot: next NTAG213/215/216 tap is written");
  Serial.println("  TAGWRITER            enter continuous Gooption tag-writer mode");
  Serial.println("  TERMINAL             back to phone/card payment mode");
  Serial.println("  CLEAR                clear token / registration / one-shot tag write");
  Serial.println("  STATUS               show configuration, mode and Gooption data");
  Serial.println();
}

void printStatus() {
  Serial.println("---- STATUS ----");
  Serial.print("Wi-Fi:      "); Serial.println(WiFi.status() == WL_CONNECTED ? WiFi.localIP().toString() : "not connected");
  Serial.print("Network:    "); Serial.println(WiFi.status() == WL_CONNECTED ? WiFi.SSID() : "-");
  Serial.print("Backend:    "); Serial.print(backendBaseUrl());
  Serial.println(resolvedBackendUrl.length() > 0 ? " (reachable)" : " (not confirmed)");
  Serial.print("Terminal:   "); Serial.println(TERMINAL_ID);
  Serial.print("Amount:     ");
  if (saleAmount >= 1.0) {
    Serial.print("Rs.");
    Serial.println(saleAmount, 2);
  } else {
    Serial.println("not set (use AMT <amount> or confirm in app)");
  }
  if (tagMode == TAG_MODE_WRITER) {
    Serial.println("Mode:       Gooption tag-writer (tap NTAG to write, TERMINAL to exit)");
  } else if (tagWriteOnce) {
    Serial.println("Mode:       one-shot Gooption tag write armed (tap NTAG)");
  } else {
    Serial.print("Mode:       ");
    Serial.println(customerToken.length() > 0 ? "token armed (tap phone/card)" : "waiting for phone fingerprint");
  }
  Serial.print("Register:   "); Serial.println(registrationToken.length() > 0 ? "waiting for card tap" : "-");
  Serial.print("Reference:  "); Serial.println(paymentReference.length() > 0 ? paymentReference : "-");
  Serial.print("Tag data:   ");
  Serial.print(gooptionMerchant);
  Serial.print(" | Rs.");
  Serial.print(gooptionAmount);
  Serial.print(" | ");
  Serial.println(gooptionTagId);
  Serial.print("Reader:     HW-147C @0x28");
  if (readerReady) {
    Serial.print(" ready (v0x");
    Serial.print(readerVersion, HEX);
    Serial.println(")");
  } else {
    Serial.println(" not detected");
  }
  Serial.println("----------------");
}

void handleCommand(String line) {
  line.trim();
  if (line.length() == 0) return;

  if (line.equalsIgnoreCase("HELP")) {
    printHelp();
  } else if (line.equalsIgnoreCase("STATUS")) {
    printStatus();
  } else if (line.equalsIgnoreCase("CLEAR")) {
    customerToken = "";
    customerTokenExpiresAt = 0;
    registrationToken = "";
    paymentReference = "";
    tagWriteOnce = false;
    tokenWaitShown = true;
    if (amountFromToken) {
      saleAmount = 0.0;
      amountFromToken = false;
    }
    Serial.println("Tokens and one-shot tag write cleared.");
    showDisplayMessage("CLEARED\nOpen Pay on phone\nConfirm fingerprint");
  } else if (line.startsWith("SET ") || line.startsWith("set ")) {
    String body = line.substring(4);
    int p1 = body.indexOf('|');
    int p2 = (p1 >= 0) ? body.indexOf('|', p1 + 1) : -1;
    if (p1 <= 0 || p2 <= p1 + 1 || p2 >= (int)body.length() - 1) {
      Serial.println("Usage: SET <merchant>|<amount>|<tagId>  e.g. SET Gooption Cafe|125.50|TAG-001");
      return;
    }
    String merchant = body.substring(0, p1);
    String amount = body.substring(p1 + 1, p2);
    String tag = body.substring(p2 + 1);
    merchant.trim();
    amount.trim();
    tag.trim();
    if (merchant.length() == 0 || merchant.length() > 70) {
      Serial.println("Merchant must be 1-70 characters.");
      return;
    }
    if (!validAmount(amount)) {
      Serial.println("Amount must be a number between 1.00 and 10000.00.");
      return;
    }
    if (tag.length() == 0 || tag.length() > 48) {
      Serial.println("Tag id must be 1-48 characters.");
      return;
    }
    gooptionMerchant = merchant;
    gooptionAmount = amount;
    gooptionTagId = tag;
    Serial.println("Updated Gooption tag data:");
    printTagShow();
  } else if (line.equalsIgnoreCase("TAGSHOW")) {
    printTagShow();
  } else if (line.equalsIgnoreCase("TAGWRITE")) {
    if (!readerReady) {
      Serial.println("Reader not detected; cannot write tags.");
      return;
    }
    tagMode = TAG_MODE_TERMINAL;
    tagWriteOnce = true;
    Serial.println("One-shot Gooption tag write armed. Tap an NTAG213/215/216 tag on the reader now.");
    Serial.print("Payload: ");
    Serial.println(buildGooptionPayloadJson());
    showDisplayMessage("TAG WRITE READY\nTap NTAG tag now\nRs." + clip(gooptionAmount, 21));
  } else if (line.equalsIgnoreCase("TAGWRITER") || line.equalsIgnoreCase("TAGMODE")) {
    if (!readerReady) {
      Serial.println("Reader not detected; cannot write tags.");
      return;
    }
    tagMode = TAG_MODE_WRITER;
    tagWriteOnce = false;
    Serial.println("Gooption tag-writer mode ON. Tap NTAG213/215/216 tags to write. Send TERMINAL to return to payments.");
    showDisplayMessage("TAG WRITER MODE\nTap NTAG to write\nSend TERMINAL");
  } else if (line.equalsIgnoreCase("TERMINAL")) {
    tagMode = TAG_MODE_TERMINAL;
    tagWriteOnce = false;
    tokenWaitShown = true;
    suppressIdleDisplayUntil = 0;
    Serial.println("Terminal payment mode ON.");
    showDisplayMessage("READY\nOpen Pay on phone\nor AMT <amount>");
  } else if (line.startsWith("AMT ")) {
    double value = line.substring(4).toFloat();
    if (value >= 1.0 && value <= 10000.0) {
      saleAmount = value;
      amountFromToken = false;
      Serial.print("Amount set to Rs.");
      Serial.println(saleAmount, 2);
      if (customerToken.length() == 0 && registrationToken.length() == 0) {
        showDisplayMessage("AMOUNT SET\nRs." + String(saleAmount, 2) + "\nTap card or phone");
      }
    } else {
      Serial.println("AMT must be between 1 and 10000");
    }
  } else if (line.startsWith("REGISTER ")) {
    String token = line.substring(9);
    token.trim();
    if (token.length() < 20) {
      Serial.println("Token looks too short. Usage: REGISTER <tapToken>");
      return;
    }
    registrationToken = token;
    customerToken = "";
    paymentReference = "";
    Serial.println("Registration token accepted. Tap the card on the HW-147C once within token expiry.");
    showDisplayMessage("REGISTER MODE\nTap card to link\nOne-time setup");
  } else if (line.startsWith("TOKEN ")) {
    String token = line.substring(6);
    token.trim();
    if (token.length() < 20) {
      Serial.println("Token looks too short. Usage: TOKEN <tapToken>");
      return;
    }
    customerToken = token;
    customerTokenExpiresAt = millis() + 300000UL;
    registrationToken = "";
    paymentReference = newPaymentReference();
    Serial.print("Token accepted. paymentReference=");
    Serial.println(paymentReference);
    Serial.println("Tap the card on the HW-147C (or send PAY) within the token expiry.");
    showDisplayMessage("TOKEN READY\nRs." + String(saleAmount, 2) + "\nTap card");
  } else if (line.equalsIgnoreCase("PAY")) {
    processPayment("MANUAL");
  } else {
    Serial.println("Unknown command. Send HELP for the list.");
  }
}

void handleSerial() {
  static String buffer = "";
  while (Serial.available()) {
    char c = (char)Serial.read();
    if (c == '\r') continue;
    if (c == '\n') {
      handleCommand(buffer);
      buffer = "";
    } else if (buffer.length() < 512) {
      buffer += c;
    }
  }
}

// =====================================================================
//  HW-147C / Si512 register-level driver (I2C, address 0x28)
//  Register map follows the MFRC522/PN512 family. No external NFC library.
// =====================================================================

// ---- Registers ----
#define CommandReg    0x01
#define ComIrqReg     0x04
#define ErrorReg      0x06
#define FIFODataReg   0x09
#define FIFOLevelReg  0x0A
#define ControlReg    0x0C
#define BitFramingReg 0x0D
#define CollReg       0x0E
#define ModeReg       0x11
#define TxModeReg     0x12
#define RxModeReg     0x13
#define TxControlReg  0x14
#define TxASKReg      0x15
#define ModWidthReg   0x24
#define RFCfgReg      0x26
#define TModeReg      0x2A
#define TPrescalerReg 0x2B
#define TReloadRegH   0x2C
#define TReloadRegL   0x2D
#define VersionReg    0x37

// ---- Chip commands ----
#define CMD_IDLE      0x00
#define CMD_TRANSCEIVE 0x0C
#define CMD_SOFTRESET 0x0F

// ---- Card commands ----
#define PICC_REQA     0x26
#define PICC_HLTA     0x50

// ---- NTAG / MIFARE Ultralight (Type 2) commands ----
#define UL_READ       0x30  // READ page  -> 16 data bytes + 2 CRC
#define UL_WRITE      0xA2  // WRITE page + 4 bytes -> ACK (0xA)

// ---- Transceive results ----
#define ST_OK         0
#define ST_TIMEOUT    1
#define ST_COLLISION  2
#define ST_ERROR      3

// ---- Low-level register access (direct register address on the Si512) ----
void writeReg(uint8_t reg, uint8_t val) {
  Wire.beginTransmission(HW147C_ADDR);
  Wire.write(reg);
  Wire.write(val);
  Wire.endTransmission();
}

uint8_t readReg(uint8_t reg) {
  Wire.beginTransmission(HW147C_ADDR);
  Wire.write(reg);
  if (Wire.endTransmission() != 0) return 0xFF;
  if (Wire.requestFrom((int)HW147C_ADDR, 1) != 1) return 0xFF;
  return Wire.read();
}

void setBits(uint8_t reg, uint8_t mask) { writeReg(reg, readReg(reg) | mask); }
void clearBits(uint8_t reg, uint8_t mask) { writeReg(reg, readReg(reg) & ~mask); }

// ---- ISO14443A CRC_A (software) ----
void crcA(const uint8_t *data, uint8_t len, uint8_t *out) {
  uint16_t crc = 0x6363;
  for (uint8_t i = 0; i < len; i++) {
    uint8_t b = data[i] ^ (uint8_t)(crc & 0xFF);
    b ^= (uint8_t)(b << 4);
    crc = (crc >> 8) ^ ((uint16_t)b << 8) ^ ((uint16_t)b << 3) ^ ((uint16_t)b >> 4);
  }
  out[0] = crc & 0xFF;
  out[1] = crc >> 8;
}

// ---- Send a frame to the card and read the reply ----
// rxLen: in = buffer size, out = bytes received. txLastBits=7 for REQA.
uint8_t transceive(const uint8_t *tx, uint8_t txLen, uint8_t *rx, uint8_t *rxLen,
                   uint8_t txLastBits) {
  writeReg(CommandReg, CMD_IDLE);
  writeReg(ComIrqReg, 0x7F);     // clear all IRQ flags
  writeReg(FIFOLevelReg, 0x80);  // flush FIFO
  for (uint8_t i = 0; i < txLen; i++) writeReg(FIFODataReg, tx[i]);
  writeReg(BitFramingReg, txLastBits);
  writeReg(CommandReg, CMD_TRANSCEIVE);
  setBits(BitFramingReg, 0x80);  // StartSend

  unsigned long deadline = millis() + 60;
  bool done = false;
  while (millis() < deadline) {
    uint8_t irq = readReg(ComIrqReg);
    if (irq & 0x30) { done = true; break; }  // RxIRq or IdleIRq
    if (irq & 0x01) break;                   // timer expired: no card answer
  }
  clearBits(BitFramingReg, 0x80);

  if (!done) {
    *rxLen = 0;
    return ST_TIMEOUT;
  }

  uint8_t err = readReg(ErrorReg);
  if (err & 0x13) {  // buffer overflow / parity / protocol error
    *rxLen = 0;
    return ST_ERROR;
  }

  uint8_t n = readReg(FIFOLevelReg);
  uint8_t cap = *rxLen;
  uint8_t count = 0;
  for (uint8_t i = 0; i < n; i++) {
    uint8_t b = readReg(FIFODataReg);
    if (count < cap) rx[count++] = b;
  }
  *rxLen = count;

  if (err & 0x08) return ST_COLLISION;
  return ST_OK;
}

// ---- REQA: is a card in the field? ----
bool cardPresent(uint8_t *atqa) {
  writeReg(TxModeReg, 0x00);
  writeReg(RxModeReg, 0x00);
  writeReg(ModWidthReg, 0x26);
  clearBits(CollReg, 0x80);

  uint8_t cmd = PICC_REQA;
  uint8_t len = 2;
  uint8_t st = transceive(&cmd, 1, atqa, &len, 7);  // REQA is a 7-bit frame
  return (st == ST_OK || st == ST_COLLISION) && len == 2;
}

// ---- Anticollision + select through all cascade levels ----
bool selectCard(uint8_t *uid, uint8_t *uidLen, uint8_t *sak) {
  static const uint8_t SEL[3] = {0x93, 0x95, 0x97};
  *uidLen = 0;

  for (uint8_t lvl = 0; lvl < 3; lvl++) {
    clearBits(CollReg, 0x80);

    // Anticollision: ask for the UID bytes of this level
    uint8_t ac[2] = {SEL[lvl], 0x20};
    uint8_t part[5];
    uint8_t n = sizeof(part);
    if (transceive(ac, 2, part, &n, 0) != ST_OK || n != 5) return false;
    if ((uint8_t)(part[0] ^ part[1] ^ part[2] ^ part[3]) != part[4]) return false;  // BCC

    // Select
    uint8_t sel[9];
    sel[0] = SEL[lvl];
    sel[1] = 0x70;
    memcpy(&sel[2], part, 5);
    crcA(sel, 7, &sel[7]);
    uint8_t resp[3];
    n = sizeof(resp);
    if (transceive(sel, 9, resp, &n, 0) != ST_OK || n != 3) return false;
    uint8_t crc[2];
    crcA(resp, 1, crc);
    if (crc[0] != resp[1] || crc[1] != resp[2]) return false;

    *sak = resp[0];
    if (resp[0] & 0x04) {
      // UID not complete: first byte is the cascade tag (0x88)
      if (part[0] != 0x88) return false;
      memcpy(&uid[*uidLen], &part[1], 3);
      *uidLen += 3;
    } else {
      memcpy(&uid[*uidLen], part, 4);
      *uidLen += 4;
      return true;
    }
  }
  return false;
}

// ---- Put the card to sleep so it is reported once per tap ----
void haltCard() {
  uint8_t cmd[4] = {PICC_HLTA, 0x00, 0, 0};
  crcA(cmd, 2, &cmd[2]);
  uint8_t dummy[2];
  uint8_t n = sizeof(dummy);
  transceive(cmd, 4, dummy, &n, 0);  // no answer expected
}

String uidToHex(const uint8_t *uid, uint8_t length) {
  String out = "";
  for (uint8_t i = 0; i < length; i++) {
    char b[3];
    snprintf(b, sizeof(b), "%02X", uid[i]);
    out += b;
  }
  return out;
}

// ---- Reader setup ----
// The DIP switches are already set to I2C; do not change them.
bool initReader() {
  Wire.beginTransmission(HW147C_ADDR);
  if (Wire.endTransmission() != 0) {
    readerVersion = 0;
    return false;
  }

  uint8_t version = readReg(VersionReg);
  if (version == 0x00 || version == 0xFF) {
    // Some Si512 boards need a software reset before the version register
    // answers reliably.
    writeReg(CommandReg, CMD_SOFTRESET);
    delay(50);
    version = readReg(VersionReg);
  }
  if (version == 0x00 || version == 0xFF) {
    readerVersion = 0;
    return false;
  }
  readerVersion = version;

  writeReg(CommandReg, CMD_SOFTRESET);
  delay(50);

  writeReg(TxModeReg, 0x00);
  writeReg(RxModeReg, 0x00);
  writeReg(ModWidthReg, 0x26);

  // Timeout timer: about 25 ms, starts automatically after transmission
  writeReg(TModeReg, 0x80);
  writeReg(TPrescalerReg, 0xA9);
  writeReg(TReloadRegH, 0x03);
  writeReg(TReloadRegL, 0xE8);

  writeReg(TxASKReg, 0x40);    // 100% ASK modulation
  writeReg(ModeReg, 0x3D);     // CRC preset 0x6363
  writeReg(ControlReg, 0x10);  // Si512 / PN512: act as initiator (reader)
  writeReg(RFCfgReg, 0x70);    // maximum receiver gain
  setBits(TxControlReg, 0x03); // antenna on
  delay(5);

  return true;
}

// =====================================================================
//  Gooption NFC tag read / write (NTAG213/215/216, Type 2 NDEF)
//  Written payload is an NDEF Text record (UTF-8, JSON):
//    {"merchant":"Gooption Cafe","amount":50.00,"tagId":"GOOPTION-001"}
// =====================================================================

// ---- Method 1: Stored-Value Offline Memory Balance (Page 8) ----
const uint8_t BALANCE_PAGE = 8;
const uint32_t SECRET_MASK = 0xA5B4C3D2;

int32_t readOfflineCardBalance() {
  uint8_t pageData[16];
  if (!readPages(BALANCE_PAGE, pageData)) {
    return -1;
  }
  uint32_t rawMasked = ((uint32_t)pageData[0] << 24) |
                      ((uint32_t)pageData[1] << 16) |
                      ((uint32_t)pageData[2] << 8)  |
                       (uint32_t)pageData[3];
  return (int32_t)(rawMasked ^ SECRET_MASK);
}

bool writeOfflineCardBalance(int32_t newBalance) {
  uint32_t masked = (uint32_t)newBalance ^ SECRET_MASK;
  uint8_t bytes[4];
  bytes[0] = (uint8_t)(masked >> 24);
  bytes[1] = (uint8_t)(masked >> 16);
  bytes[2] = (uint8_t)(masked >> 8);
  bytes[3] = (uint8_t)(masked & 0xFF);
  return writePage(BALANCE_PAGE, bytes);
}

bool processOfflineStoredValuePayment(const String &uidHex) {
  int32_t currentBal = readOfflineCardBalance();
  if (currentBal < 0) return false; // Not a stored-value formatted tag

  int32_t fare = (int32_t)saleAmount;
  if (currentBal < fare) {
    Serial.println("❌ OFFLINE PAYMENT DECLINED: Low Card Balance!");
    showDisplayMessage("LOW BALANCE\nCard: Rs." + String(currentBal) + "\nFare: Rs." + String(fare));
    return true;
  }

  int32_t newBal = currentBal - fare;
  if (writeOfflineCardBalance(newBal)) {
    Serial.print("⚡ METHOD 1 OFFLINE TAP OK! Old: ");
    Serial.print(currentBal);
    Serial.print(" | New: ");
    Serial.println(newBal);
    showDisplayMessage("OFFLINE TAP OK\nPaid: Rs." + String(fare) + "\nBal: Rs." + String(newBal));
    return true;
  }
  return false;
}
bool readPages(uint8_t startPage, uint8_t *out16) {
  uint8_t cmd[4] = {UL_READ, startPage, 0, 0};
  crcA(cmd, 2, &cmd[2]);
  uint8_t rx[20];
  uint8_t n = sizeof(rx);
  uint8_t st = transceive(cmd, 4, rx, &n, 0);
  if (st != ST_OK || n < 16) return false;
  uint8_t crc[2];
  crcA(rx, 16, crc);
  if (n >= 18 && (crc[0] != rx[16] || crc[1] != rx[17])) return false;
  memcpy(out16, rx, 16);
  return true;
}

// WRITE page + 4 bytes -> 4-bit ACK (0xA).
bool writePage(uint8_t page, const uint8_t *data4) {
  uint8_t cmd[8];
  cmd[0] = UL_WRITE;
  cmd[1] = page;
  memcpy(&cmd[2], data4, 4);
  crcA(cmd, 6, &cmd[6]);
  uint8_t rx[4];
  uint8_t n = sizeof(rx);
  uint8_t st = transceive(cmd, 8, rx, &n, 0);
  bool ack = (st == ST_OK) && n >= 1
             && ((rx[0] & 0x0F) == 0x0A || (rx[0] >> 4) == 0x0A);
  delay(12);  // EEPROM programming time (tWR)
  return ack;
}

// Builds NDEF TLV (0x03 len message 0xFE) padded to 4 bytes.
// Returns total bytes written to out, or 0 when the payload does not fit.
size_t buildNdefTlv(const String &json, uint8_t *out, size_t outCap, size_t tagCapacity) {
  size_t payloadLen = 1 + json.length();  // status byte + UTF-8 text
  bool shortRecord = payloadLen <= 255;

  size_t recordLen = 4 + payloadLen;            // header + typeLen + payloadLen + 'T'
  if (!shortRecord) recordLen = 7 + payloadLen; // 4-byte payload length

  size_t tlvHeaderLen = (recordLen < 255) ? 2 : 4;
  size_t total = tlvHeaderLen + recordLen + 1;  // + terminator 0xFE
  size_t padded = (total + 3) & ~((size_t)3);
  if (padded > outCap || padded > tagCapacity) return 0;

  memset(out, 0, padded);
  size_t pos = 0;

  // NDEF TLV
  out[pos++] = 0x03;
  if (recordLen < 255) {
    out[pos++] = (uint8_t)recordLen;
  } else {
    out[pos++] = 0xFF;
    out[pos++] = (uint8_t)((recordLen >> 8) & 0xFF);
    out[pos++] = (uint8_t)(recordLen & 0xFF);
  }

  // NDEF record header: MB=1, ME=1, TNF=0x01 (Well Known)
  if (shortRecord) {
    out[pos++] = 0xD1;  // MB | ME | SR | TNF_WELL_KNOWN
    out[pos++] = 1;     // type length
    out[pos++] = (uint8_t)payloadLen;
  } else {
    out[pos++] = 0xC1;  // MB | ME | TNF_WELL_KNOWN
    out[pos++] = 1;
    out[pos++] = (uint8_t)((payloadLen >> 24) & 0xFF);
    out[pos++] = (uint8_t)((payloadLen >> 16) & 0xFF);
    out[pos++] = (uint8_t)((payloadLen >> 8) & 0xFF);
    out[pos++] = (uint8_t)(payloadLen & 0xFF);
  }
  out[pos++] = 'T';     // RTD_TEXT
  out[pos++] = 0x00;    // UTF-8, language code length 0 (no language bytes follow)
  for (size_t i = 0; i < json.length(); i++) {
    out[pos++] = (uint8_t)json[i];
  }
  out[pos++] = 0xFE;    // NDEF TLV terminator
  return padded;
}

// Shared tag scratch buffer (max NTAG216 user memory ~872 bytes).
uint8_t tagBuf[900];

bool writeGooptionTag(const String &uidHex) {
  uint8_t ccPage[16];
  if (!readPages(3, ccPage)) {
    Serial.println("FAILED: cannot read tag CC (READ page 3). Is it NTAG21x / Ultralight?");
    showDisplayMessage("TAG WRITE FAILED\nNot NTAG/Ultralight\nUse NTAG213/215/6");
    return false;
  }
  Serial.print("Tag CC: ");
  Serial.printf("%02X %02X %02X %02X\n", ccPage[0], ccPage[1], ccPage[2], ccPage[3]);
  if (ccPage[0] != 0xE1) {
    Serial.println("FAILED: tag is not NDEF Type 2 formatted (CC[0] != E1). Use a factory NDEF NTAG213/215/216 tag.");
    showDisplayMessage("TAG WRITE FAILED\nNot NDEF formatted\nUse blank NTAG tag");
    return false;
  }
  size_t capacity = (size_t)ccPage[2] * 8;
  Serial.print("User memory: ");
  Serial.print(capacity);
  Serial.println(" bytes");

  String json = buildGooptionPayloadJson();
  Serial.print("Payload: ");
  Serial.println(json);

  size_t total = buildNdefTlv(json, tagBuf, sizeof(tagBuf), capacity);
  if (total == 0) {
    Serial.println("FAILED: payload does not fit this tag (too long). Use NTAG215/216 or shorten text.");
    showDisplayMessage("TAG WRITE FAILED\nPayload too big\nUse NTAG215/216");
    return false;
  }
  size_t pages = total / 4;
  Serial.print("Writing ");
  Serial.print(total);
  Serial.print(" bytes (");
  Serial.print(pages);
  Serial.print(" pages) starting at page 4...\n");
  showDisplayMessage("WRITING TAG...\n" + clip(gooptionMerchant, 21) + "\nRs." + gooptionAmount);

  for (size_t i = 0; i < pages; i++) {
    uint8_t page = (uint8_t)(4 + i);
    if (!writePage(page, &tagBuf[i * 4])) {
      Serial.print("FAILED: WRITE page ");
      Serial.print(page);
      Serial.println(" did not ACK. Tag may be locked/read-only or not NTAG/Ultralight.");
      showDisplayMessage("TAG WRITE FAILED\nPage did not ACK\nTag locked/read-only?");
      return false;
    }
  }

  // Verify by reading back the written pages.
  bool ok = true;
  for (size_t i = 0; i < pages; i += 4) {
    uint8_t block[16];
    uint8_t startPage = (uint8_t)(4 + i);
    if (!readPages(startPage, block)) {
      Serial.println("VERIFY FAILED: read back failed");
      showDisplayMessage("VERIFY FAILED\nRead back failed\nTap tag again");
      return false;
    }
    size_t chunkPages = pages - i;
    if (chunkPages > 4) chunkPages = 4;
    if (memcmp(block, &tagBuf[i * 4], chunkPages * 4) != 0) ok = false;
  }
  if (!ok) {
    Serial.println("VERIFY FAILED: read-back data does not match. Tag may be write-protected.");
    showDisplayMessage("VERIFY FAILED\nData mismatch\nTag write-protected?");
    return false;
  }

  Serial.println("SUCCESS: Gooption tag written and verified.");
  Serial.print("UID: ");
  Serial.println(uidHex);
  Serial.print("Merchant: ");
  Serial.println(gooptionMerchant);
  Serial.print("Amount:   Rs.");
  Serial.println(gooptionAmount);
  Serial.print("Tag ID:   ");
  Serial.println(gooptionTagId);
  Serial.println("Now tap this tag behind the phone on Home > Gooption Card & Tag.");
  showDisplayMessage("TAG WRITTEN OK\n" + clip(gooptionMerchant, 21) + "\nRs." + gooptionAmount);
  return true;
}

const char *uriPrefix(uint8_t code) {
  static const char *PREFIXES[] = {
    "", "http://www.", "https://www.", "http://", "https://", "tel:", "mailto:",
    "ftp://anonymous:anonymous@", "ftp://ftp.", "ftps://", "sftp://", "smb://",
    "nfs://", "ftp://", "dav://", "news:", "telnet://", "imap:", "rtsp://",
    "urn:", "pop:", "sip:", "sips:", "tftp:", "btspp://", "btl2cap://",
    "btgoep://", "tcpobex://", "irdaobex://", "file://", "urn:epc:id:",
    "urn:epc:tag:", "urn:epc:pat:", "urn:epc:raw:", "urn:epc:", "urn:nfc:"
  };
  if (code < (sizeof(PREFIXES) / sizeof(PREFIXES[0]))) return PREFIXES[code];
  return "";
}

// Decodes the NDEF records in msg and returns the first text/URI/MIME payload.
bool decodeNdefMessage(const uint8_t *msg, size_t len, String &outText) {
  bool found = false;
  size_t p = 0;
  while (p + 3 <= len) {
    uint8_t hdr = msg[p++];
    bool me = (hdr & 0x40) != 0;
    bool cf = (hdr & 0x20) != 0;
    bool sr = (hdr & 0x10) != 0;
    bool il = (hdr & 0x08) != 0;
    uint8_t tnf = hdr & 0x07;
    if (cf) break;  // chunked records not supported
    if (p >= len) break;
    uint8_t typeLen = msg[p++];
    size_t payloadLen = 0;
    if (sr) {
      if (p >= len) break;
      payloadLen = msg[p++];
    } else {
      if (p + 4 > len) break;
      payloadLen = ((size_t)msg[p] << 24) | ((size_t)msg[p + 1] << 16)
                   | ((size_t)msg[p + 2] << 8) | (size_t)msg[p + 3];
      p += 4;
    }
    uint8_t idLen = 0;
    if (il) {
      if (p >= len) break;
      idLen = msg[p++];
    }
    if (p + typeLen + idLen > len) break;
    const uint8_t *type = msg + p;
    p += typeLen + idLen;
    if (p + payloadLen > len) break;
    const uint8_t *payload = msg + p;
    p += payloadLen;

    String recordText = "";
    if (tnf == 0x01 && typeLen == 1 && type[0] == 'T' && payloadLen >= 1) {
      uint8_t status = payload[0];
      size_t langLen = status & 0x3F;
      if ((status & 0x80) == 0 && 1 + langLen <= payloadLen) {
        recordText = String((const char *)(payload + 1 + langLen),
                            (unsigned int)(payloadLen - 1 - langLen));
      }
    } else if (tnf == 0x01 && typeLen == 1 && type[0] == 'U' && payloadLen >= 1) {
      recordText = String(uriPrefix(payload[0]))
                   + String((const char *)(payload + 1), (unsigned int)(payloadLen - 1));
    } else if (tnf == 0x02) {  // MIME media (e.g. application/json)
      recordText = String((const char *)payload, (unsigned int)payloadLen);
    } else if (tnf == 0x03 && typeLen == 0) {  // Absolute URI
      recordText = String((const char *)payload, (unsigned int)payloadLen);
    }
    recordText.trim();
    if (recordText.length() > 0) {
      if (found) outText += "\n";
      outText += recordText;
      found = true;
      if (outText.length() > 400) break;
    }
    if (me) break;
  }
  return found;
}

String queryValueFor(const String &text, const char *const *keys, size_t keyCount) {
  String lower = text;
  lower.toLowerCase();
  for (size_t k = 0; k < keyCount; k++) {
    String needle = String(keys[k]) + "=";
    int from = 0;
    while (from < (int)lower.length()) {
      int idx = lower.indexOf(needle, from);
      if (idx < 0) break;
      char prev = (idx == 0) ? ' ' : text.charAt(idx - 1);
      bool boundary = (idx == 0 || prev == '?' || prev == '&' || prev == ';' || prev == '\n'
                       || prev == '\r' || prev == ' ' || prev == ',' || prev == '"' || prev == '\'');
      if (!boundary) {
        from = idx + 1;
        continue;
      }
      int start = idx + needle.length();
      int end = text.length();
      for (int i = start; i < (int)text.length(); i++) {
        char c = text.charAt(i);
        if (c == '&' || c == ';' || c == '\n' || c == '\r' || c == '#' || c == '"' || c == '}') {
          end = i;
          break;
        }
      }
      String value = text.substring(start, end);
      value.trim();
      if (value.length() > 0) return value;
      from = idx + 1;
    }
  }
  return "";
}

void parseGooptionText(const String &text, String &merchant, String &amount) {
  String raw = text;
  raw.trim();
  merchant = "";
  amount = "";
  // Tolerate tags written by older firmware where the leading '{"' was eaten.
  if (raw.startsWith("merchant\"") || raw.startsWith("amount\"") || raw.startsWith("tagId\"")) {
    raw = "{\"" + raw;
  } else if (raw.startsWith("\"merchant") || raw.startsWith("\"amount") || raw.startsWith("\"tagId")) {
    raw = "{" + raw;
  }

  if (raw.startsWith("{")) {
    JsonDocument doc;
    if (!deserializeJson(doc, raw)) {
      const char *mkeys[] = {"merchant", "merchantName", "merchant_name", "payee", "name", "pn", "to", "store"};
      for (size_t i = 0; i < sizeof(mkeys) / sizeof(mkeys[0]); i++) {
        if (!doc[mkeys[i]].isNull() && doc[mkeys[i]].is<const char *>()) {
          String v = doc[mkeys[i]].as<String>();
          v.trim();
          if (v.length() > 0) { merchant = v; break; }
        }
      }
      const char *akeys[] = {"amount", "amt", "am", "price", "total"};
      for (size_t i = 0; i < sizeof(akeys) / sizeof(akeys[0]); i++) {
        if (!doc[akeys[i]].isNull()) {
          double value = 0;
          if (doc[akeys[i]].is<const char *>()) {
            value = doc[akeys[i]].as<String>().toFloat();
          } else {
            value = doc[akeys[i]].as<double>();
          }
          if (value >= 1.0 && value <= 10000.0) {
            amount = String(value, 2);
            break;
          }
        }
      }
    }
  }

  if (merchant.length() == 0) {
    const char *mkeys[] = {"merchant", "merchantname", "merchant_name", "payee", "name", "pn", "to", "store"};
    merchant = queryValueFor(raw, mkeys, sizeof(mkeys) / sizeof(mkeys[0]));
  }
  if (amount.length() == 0) {
    const char *akeys[] = {"amount", "amt", "am", "price", "total"};
    String a = queryValueFor(raw, akeys, sizeof(akeys) / sizeof(akeys[0]));
    if (a.length() > 0) {
      float v = a.toFloat();
      if (v >= 1.0 && v <= 10000.0) amount = String(v, 2);
    }
  }
}

// Reads and displays the Gooption details stored on a Type 2 tag.
// Returns true when the tag was a readable NDEF tag (nothing is charged).
bool readGooptionTag(const String &uidHex) {
  uint8_t ccPage[16];
  if (!readPages(3, ccPage) || ccPage[0] != 0xE1) {
    Serial.println("Tag is not NDEF Type 2 formatted (or not readable).");
    showDisplayMessage("TAG NOT NDEF\nUse NTAG213/215/6\nor TAGWRITE to write");
    suppressIdleDisplayUntil = millis() + 4000UL;
    return false;
  }
  size_t capacity = (size_t)ccPage[2] * 8;
  if (capacity > sizeof(tagBuf)) capacity = sizeof(tagBuf);

  // Read the user memory in 16-byte blocks (4 pages) from page 4.
  size_t bytesRead = 0;
  while (bytesRead < capacity) {
    uint8_t block[16];
    if (!readPages((uint8_t)(4 + bytesRead / 4), block)) break;
    size_t chunk = capacity - bytesRead;
    if (chunk > 16) chunk = 16;
    memcpy(&tagBuf[bytesRead], block, chunk);
    bytesRead += chunk;
  }
  if (bytesRead < 4) {
    Serial.println("Read failed: no data from tag.");
    showDisplayMessage("TAG READ FAILED\nTap tag again");
    suppressIdleDisplayUntil = millis() + 4000UL;
    return false;
  }

  // Find the NDEF TLV (0x03) and decode the first NDEF message.
  String payloadText = "";
  bool gotNdef = false;
  size_t pos = 0;
  while (pos < bytesRead) {
    uint8_t t = tagBuf[pos];
    if (t == 0x00) { pos++; continue; }
    if (t == 0xFE) break;  // terminator
    if (pos + 1 >= bytesRead) break;
    size_t len = tagBuf[pos + 1];
    size_t hdr = 2;
    if (len == 0xFF) {
      if (pos + 4 > bytesRead) break;
      len = ((size_t)tagBuf[pos + 2] << 8) | tagBuf[pos + 3];
      hdr = 4;
    }
    if (pos + hdr + len > bytesRead) {
      if (t == 0x03) Serial.println("NDEF TLV is longer than tag data read.");
      break;
    }
    if (t == 0x03) {
      gotNdef = decodeNdefMessage(&tagBuf[pos + hdr], len, payloadText);
      break;
    }
    pos += hdr + len;  // skip lock/memory control/proprietary TLVs
  }

  String merchant = "";
  String amount = "";
  if (gotNdef) parseGooptionText(payloadText, merchant, amount);

  Serial.println();
  Serial.println("---- GOOPTION TAG READ ----");
  Serial.print("UID: ");
  Serial.println(uidHex);
  if (gotNdef) { 
    Serial.print("Payload: ");
    Serial.println(payloadText);
    if (merchant.length() > 0) { Serial.print("Merchant: "); Serial.println(merchant); }
    if (amount.length() > 0) { Serial.print("Amount:   Rs."); Serial.println(amount); }
  } else {
    Serial.println("No readable NDEF text/URI record found (tag may be empty).");
  }
  Serial.println("---------------------------");

  String cleanMerchant = merchant;
  cleanMerchant.replace('\n', ' ');
  cleanMerchant.replace('\r', ' ');
  if (cleanMerchant.length() > 0 && amount.length() > 0) {
    showDisplayMessage("GOOPTION TAG OK\n" + clip(cleanMerchant, 21) + "\nRs." + amount);
  } else if (gotNdef && payloadText.length() > 0) {
    showDisplayMessage("TAG DATA\n" + clip(payloadText, 21) + "\nOpen Gooption app");
  } else {
    showDisplayMessage("TAG EMPTY\nSend TAGWRITE\nto write Gooption");
  }
  suppressIdleDisplayUntil = millis() + 6000UL;
  tokenWaitShown = true;
  return gotNdef;
}

// =====================================================================
//  BLE phone link: the phone writes its armed token, the terminal sends
//  the payment receipt back as a notification.
// =====================================================================
#if USE_BLE

class BleServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer *server) override {
    bleDeviceConnected = true;
    Serial.println("BLE: phone connected");
  }
  void onDisconnect(BLEServer *server) override {
    bleDeviceConnected = false;
    approvalPending = false;
    Serial.println("BLE: phone disconnected, advertising again");
    BLEDevice::startAdvertising();
  }
};

class BleTokenCallbacks : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic *characteristic) override {
    String value = characteristic->getValue().c_str();
    value.trim();
    if (value.length() == 0) return;
    JsonDocument doc;
    if (deserializeJson(doc, value)) return;
    const char *tok = doc["token"] | "";
    double maxAmount = doc["maxAmount"] | 0.0;
    // Amount the customer entered; the backend still enforces the cap.
    double amount = doc["amount"] | maxAmount;
    const char *nonce = doc["nonce"] | "";
    const char *reqId = doc["requestId"] | "";
    if (strlen(tok) < 20 || maxAmount < 1.0 || maxAmount > 10000.0) return;
    if (amount < 1.0) amount = maxAmount;
    if (amount > maxAmount) amount = maxAmount;
    blePendingToken = String(tok);
    blePendingAmount = amount;
    blePendingRequestId = String(reqId);
    bleClientNonce = String(nonce);
    bleTokenPending = true;
    Serial.print("BLE token received, amount Rs.");
    Serial.println(blePendingAmount, 2);
  }
};

void bleNotifyReceipt(const String &json) {
  if (!bleDeviceConnected || bleReceiptChar == nullptr) return;
  bleReceiptChar->setValue(json.c_str());
  bleReceiptChar->notify();
  Serial.print("BLE receipt: ");
  Serial.println(json);
}

void setupBle() {
  BLEDevice::init(BLE_DEVICE_NAME);
  BLEDevice::setMTU(247);
  bleServer = BLEDevice::createServer();
  bleServer->setCallbacks(new BleServerCallbacks());

  BLEService *service = bleServer->createService(BLE_SERVICE_UUID);

  BLECharacteristic *tokenChar = service->createCharacteristic(
      BLE_TOKEN_UUID,
      BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR);
  tokenChar->setCallbacks(new BleTokenCallbacks());

  bleReceiptChar = service->createCharacteristic(
      BLE_RECEIPT_UUID,
      BLECharacteristic::PROPERTY_NOTIFY | BLECharacteristic::PROPERTY_READ);
  bleReceiptChar->addDescriptor(new BLE2902());

  service->start();

  BLEAdvertising *advertising = BLEDevice::getAdvertising();
  // Explicit name so scanners (and the phone's Bluetooth list) can show it.
  advertising->setName(BLE_DEVICE_NAME);
  advertising->addServiceUUID(BLE_SERVICE_UUID);
  advertising->setScanResponse(true);
  advertising->setMinPreferred(0x06);
  advertising->setMaxPreferred(0x12);
  BLEDevice::startAdvertising();
  Serial.print("BLE: advertising as ");
  Serial.print(BLE_DEVICE_NAME);
  Serial.print(" (address ");
  Serial.print(BLEDevice::getAddress().toString().c_str());
  Serial.println(")");
}

// Called from loop(): the BLE callback only queues the token so the blocking
// HTTP payment never runs inside the BLE task.
void pollBleToken() {
  if (!bleTokenPending || paymentInProgress) return;
  bleTokenPending = false;
  customerToken = blePendingToken;
  saleAmount = blePendingAmount;
  amountFromToken = true;
  customerTokenExpiresAt = millis() + 30000UL;
  paymentReference = newPaymentReference();
  tokenWaitShown = true;
  if (approvalPending && blePendingRequestId == approvalRequestId) {
    String uid = approvalUid;
    approvalPending = false;
    showDisplayMessage("APPROVED\nRs." + String(saleAmount, 2) + "\nProcessing...");
    processPayment(uid);
    return;
  }
  if (pendingPhoneUid.length() > 0) {
    // The phone was tapped before the app was armed: pay now.
    String uid = pendingPhoneUid;
    pendingPhoneUid = "";
    showDisplayMessage("TOKEN READY\nRs." + String(saleAmount, 2) + "\nProcessing...");
    processPayment(uid);
    return;
  }
  // Token armed; wait for the phone tap instead of charging on its own.
  showDisplayMessage("TAP PHONE NOW\nRs." + String(saleAmount, 2) + "\nToken ready");
}

// Called on a hardware card tap while a phone is connected: ask the phone to
// confirm (fingerprint when Security is on) before any money moves.
bool requestBleApprovalIfConnected(const String &uidHex) {
  if (!bleDeviceConnected) return false;
  if (approvalPending) return true;  // already waiting; ignore further taps
  if (saleAmount < 1.0 || saleAmount > 10000.0) saleAmount = 50.0;
  approvalPending = true;
  approvalUid = uidHex;
  approvalRequestId = "APR-" + String((uint32_t)esp_random());
  approvalDeadline = millis() + 20000UL;
  bleNotifyReceipt("{\"type\":\"APPROVAL_REQUEST\",\"requestId\":\""
                   + approvalRequestId + "\",\"uid\":\"" + uidHex
                   + "\",\"amount\":" + String(saleAmount, 2) + "}");
  showDisplayMessage("APPROVE ON PHONE\nRs." + String(saleAmount, 2) + "\nFingerprint");
  return true;
}

void pollBleApprovalTimeout() {
  if (!approvalPending) return;
  if ((long)(millis() - approvalDeadline) < 0) return;
  approvalPending = false;
  showDisplayMessage("APPROVAL TIMEOUT\nTap card again");
  suppressIdleDisplayUntil = millis() + 4000UL;
}

#else

void bleNotifyReceipt(const String &json) {
  // BLE disabled: the phone falls back to HTTP polling.
}

void setupBle() {
}

void pollBleToken() {
}

bool requestBleApprovalIfConnected(const String &uidHex) {
  return false;
}

void pollBleApprovalTimeout() {
}

#endif

// =====================================================================
//  Arduino setup / loop
// =====================================================================
void setup() {
  Serial.begin(115200);
  delay(300);

  Wire.begin(I2C_SDA_PIN, I2C_SCL_PIN);
  Wire.setClock(I2C_FREQ_HZ);
  u8g2.begin();
  showDisplayMessage("PROXIPAY\nStarting terminal...");

  Serial.println();
  Serial.println("ProxiPay ESP32 all-in-one firmware booting...");
  Serial.println("Phone/card NFC payments + Gooption tag writer/reader");
  Serial.println("Reader: HW-147C / Si512 on I2C 0x28");
  printHelp();

  for (uint8_t attempt = 1; attempt <= 3 && !readerReady; attempt++) {
    if (attempt > 1) {
      Serial.print("HW-147C init retry ");
      Serial.print(attempt);
      Serial.println("/3 ...");
      delay(300);
    }
    readerReady = initReader();
  }

  if (!readerReady) {
    Serial.println("HW-147C NOT FOUND at 0x28.");
    Serial.println("Check: SDA=GPIO21, SCL=GPIO22, VCC=3V3, GND=GND, I2C DIP switches unchanged.");
    Serial.println("You can still test the backend with PAY over serial.");
  } else {
    Serial.print("HW-147C ready, chip version 0x");
    Serial.println(readerVersion, HEX);
    Serial.println("NFC antenna activated.");
  }

#if USE_DFPLAYER
  dfSerial.begin(9600, SERIAL_8N1, 16, 17);
  if (!dfPlayer.begin(dfSerial)) {
    Serial.println("DFPlayer Mini not detected (continuing without audio).");
  } else {
    dfPlayer.volume(25);
    Serial.println("DFPlayer Mini ready.");
  }
#endif

  setupBle();
  ensureWiFi();
  if (!readerReady) {
    showDisplayMessage("READER NOT FOUND\nI2C 0x28\nUse PAY over serial");
  } else {
    showDisplayMessage("READY\nOpen Pay on phone\nor AMT <amount>");
  }
  tokenWaitShown = true;
  printStatus();
}

void loop() {
  handleSerial();
  if (paymentInProgress) return;

  ensureWiFi();
  pollPendingTapToken();
  pollBleToken();
  pollBleApprovalTimeout();
  pollPendingPhoneTap();

  // Reader health check / re-init every 3 s.
  static uint32_t lastReaderCheck = 0;
  if (millis() - lastReaderCheck > 3000) {
    lastReaderCheck = millis();
    bool alive = false;
    if (readerReady) {
      uint8_t v = readReg(VersionReg);
      alive = (v != 0x00 && v != 0xFF);
    }
    if (!alive) {
      readerReady = initReader();
      if (readerReady) {
        Serial.print("HW-147C re-initialised, chip version 0x");
        Serial.println(readerVersion, HEX);
      }
    }
  }

  if (!readerReady) {
    delay(50);
    return;
  }

  uint8_t atqa[2];
  if (!cardPresent(atqa)) {
    delay(5);
    return;
  }

  uint8_t uid[10];
  uint8_t uidLen = 0;
  uint8_t sak = 0;
  if (!selectCard(uid, &uidLen, &sak)) {
    delay(5);
    return;
  }

  String uidHex = uidToHex(uid, uidLen);
  Serial.print("Card UID: ");
  Serial.println(uidHex);
  Serial.print("SAK: 0x");
  Serial.println(sak, HEX);

  // Type 2 tags (NTAG213/215/216, MIFARE Ultralight) report SAK 0x00.
  bool isType2Tag = (sak == 0x00);
  // SAK bit 0x20 = ISO-DEP (ISO/IEC 14443-4): phones in HCE mode, DESFire, ...
  // A phone's UID is random per tap, so it can only be paid with a token.
  bool isIsoDepPhone = (sak & 0x20) != 0;

  if (tagMode == TAG_MODE_WRITER || tagWriteOnce) {
    if (isType2Tag) {
      bool written = writeGooptionTag(uidHex);
      if (written) tagWriteOnce = false;
    } else {
      Serial.println("Tag-writer mode expects an NTAG213/215/216 (Type 2) tag. Tap a tag or send TERMINAL.");
      showDisplayMessage("WRITE MODE\nTap NTAG tag only\nSend TERMINAL");
    }
  } else if (registrationToken.length() > 0) {
    if (isIsoDepPhone) {
      Serial.println("Phone HCE UID is random per tap; it cannot be registered.");
      showDisplayMessage("PHONE NOT A CARD\nUse Pay instead");
    } else {
      registerCard(uidHex);
    }
  } else if (customerToken.length() > 0) {
    // Phone confirmed with fingerprint: pay with the token
    processPayment(uidHex);
  } else if (isType2Tag && readGooptionTag(uidHex)) {
    // NTAG/Ultralight with NDEF details: show them, never charge here.
  } else if (isType2Tag && processOfflineStoredValuePayment(uidHex)) {
    // ⚡ Stored-value offline card balance handled on card memory.
  } else if (isIsoDepPhone) {
    // Phone tap without an armed token: hold it instead of posting a UID
    // that can never identify an account.
    pendingPhoneUid = uidHex;
    pendingPhoneAt = millis();
    showDisplayMessage("PHONE TAP\nOpen Pay + confirm\nThen tap again");
  } else if (requestBleApprovalIfConnected(uidHex)) {
    // Phone connected: it must approve (fingerprint when Security is on)
    // before the wallet is charged. Nothing is deducted here.
  } else {
    // No phone nearby: registered physical card lookup via the backend.
    processPayment(uidHex);
  }

  // Halt the card so the same tap is not processed twice while it stays on
  // the reader. It answers again after it leaves and re-enters the field.
  haltCard();
  delay(30);
}
