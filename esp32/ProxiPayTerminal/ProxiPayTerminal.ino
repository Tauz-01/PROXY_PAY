/*
  ProxiPay ESP32 + HW-147C (Si512) NFC terminal firmware
  ------------------------------------------------------
  The HW-147C V0.0.1 is NOT a PN532. It is an Si512 / PN512-RC522-compatible
  frontend that answers on I2C address 0x28. This sketch talks to its registers
  directly (no PN532 library, no MFRC522 library).

  Flow (automatic, no serial token, no card registration needed):
    1. Connect to Wi-Fi.
    2. In the Android app: Pay -> Confirm with fingerprint. The app creates
       a short-lived single-use tap token and watches the wallet for the new
       payment.
    3. The ESP32 polls GET /api/terminal/pending-tap-token (terminal headers)
       every second. As soon as the fingerprint is confirmed it picks up the
       token automatically; the OLED shows TAP PHONE NOW.
    4. Tap the phone (or any ISO14443A card) on the HW-147C. The ESP32 reads
       the UID and calls POST /api/terminal/payments with the picked-up
       customerToken. The backend debits the wallet.
    5. Show the backend displayMessage on the OLED, print announceMessage on
       serial and (if enabled) play track 1 on a DFPlayer Mini. The phone
       detects the new PAY transaction and opens the success screen.
    6. No preset amount: enter the amount in the app (phone flow) or send
       AMT <amount> over Serial for card-only taps.

  Physical registered cards still work too (no phone needed once linked):
    Tap a registered card without a pending phone token -> nfcUid-only
    registered-card payment.

  One-time physical card setup (optional):
    1. In the app: Pay -> First time? Set up a card -> Copy token.
    2. Serial Monitor: REGISTER <tapToken>
    3. Tap the card once on the HW-147C -> POST /api/terminal/cards.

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
    (Wire and WiFi/HTTPClient ship with the ESP32 core.)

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

// ======================= EDIT THESE 5 VALUES =======================
#define WIFI_SSID     "ZTE-2.4G"                 // must be 2.4 GHz Wi-Fi
#define WIFI_PASS     "12345678"
#define BACKEND_URL   "http://192.168.1.7:8081"  // PC LAN IP + port, no trailing slash
#define TERMINAL_ID   "TML-41C5D4C5C22B"
#define TERMINAL_KEY  "JJ232gdgapsQYftWjLg2VBVrOvS--QoptLKf0h6bJTE"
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
// No preset amount. The phone flow sets this from the amount entered in the
// app; card-only taps need a one-time "AMT <amount>" over Serial.
double saleAmount = 0.0;

// Auto pickup of the tap token created by the phone app after fingerprint.
// Fast polling keeps the tap-to-payment delay low.
const unsigned long TOKEN_POLL_INTERVAL_MS = 150UL;
unsigned long customerTokenExpiresAt = 0;
unsigned long lastTokenPollAt = 0;
unsigned long suppressIdleDisplayUntil = 0;
bool tokenWaitShown = false;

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
void ensureWiFi() {
  if (WiFi.status() == WL_CONNECTED) return;
  showDisplayMessage("CONNECTING WIFI\n" + clip(String(WIFI_SSID), 21));
  Serial.print("Connecting to Wi-Fi ");
  Serial.println(WIFI_SSID);
  WiFi.mode(WIFI_STA);
  WiFi.begin(WIFI_SSID, WIFI_PASS);
  uint32_t start = millis();
  while (WiFi.status() != WL_CONNECTED && millis() - start < 20000) {
    delay(300);
    Serial.print(".");
  }
  Serial.println();
  if (WiFi.status() == WL_CONNECTED) {
    WiFi.setSleep(false); // keep the radio hot for low-latency payment requests
    Serial.print("Wi-Fi connected. ESP32 IP: ");
    Serial.println(WiFi.localIP());
    showDisplayMessage("WIFI OK\n" + WiFi.localIP().toString() + "\nReady to pay");
  } else {
    Serial.println("Wi-Fi FAILED. Check WIFI_SSID/WIFI_PASS and use a 2.4 GHz network.");
    showDisplayMessage("WIFI FAILED\nCheck secrets.h\n2.4 GHz only");
  }
}

String backendBaseUrl() {
  String base = String(BACKEND_URL);
  while (base.endsWith("/")) base.remove(base.length() - 1);
  return base;
}

// ---------- Auto pickup of the phone-approved tap token ----------
// The app creates a single-use tap token right after fingerprint. The ESP32
// fetches it automatically (no serial copying) and uses it on the next tap.
void pollPendingTapToken() {
  if (paymentInProgress) return;
  if (registrationToken.length() > 0) return;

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
  http.setTimeout(1000);
  http.setReuse(true);
  if (!http.begin(url)) return;
  http.addHeader("Accept", "application/json");
  http.addHeader("X-Terminal-Id", TERMINAL_ID);
  http.addHeader("X-Terminal-Key", TERMINAL_KEY);
  int code = http.GET();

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
    return; // keep token + reference so retry is idempotent
  }

  const char *status = resp["status"] | "UNKNOWN";
  const char *reason = resp["reason"] | "";
  const char *message = resp["message"] | "";
  const char *display = resp["displayMessage"] | "";
  const char *announce = resp["announceMessage"] | "";
  const char *txnRef = resp["transactionReference"] | "";
  double balance = resp["balance"] | 0.0;

  Serial.print("STATUS: ");
  Serial.println(status);
  Serial.print("REASON: ");
  Serial.println(reason);
  Serial.print("MESSAGE: ");
  Serial.println(message);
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
    return;
  }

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
}

void processPayment(const String &uidHex) {
  if (paymentInProgress) return;

  if (saleAmount < 1.0 || saleAmount > 10000.0) {
    Serial.println("Amount not set. Send AMT <amount> in Serial Monitor (for example AMT 50) or confirm in the app.");
    showDisplayMessage("SET AMOUNT\nSend AMT 50 in\nSerial Monitor");
    return;
  }

  ensureWiFi();
  if (WiFi.status() != WL_CONNECTED) {
    showDisplayMessage("NO WIFI\nCannot reach backend");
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

void printHelp() {
  Serial.println();
  Serial.println("ProxiPay terminal commands:");
  Serial.println("  App Pay -> fingerprint -> tap phone: automatic (ESP32 picks up token)");
  Serial.println("  Tap a REGISTERED physical card directly: also works (no token needed)");
  Serial.println("  AMT <amount>         set sale amount for card-only taps, e.g. AMT 50");
  Serial.println("  REGISTER <tapToken>  optional one-time physical card link");
  Serial.println("  TOKEN <tapToken>     legacy manual token for one payment");
  Serial.println("  PAY                  bench test without a card tap (needs TOKEN)");
  Serial.println("  CLEAR                clear token / registration / template");
  Serial.println("  STATUS               show configuration");
  Serial.println();
}

void printStatus() {
  Serial.println("---- STATUS ----");
  Serial.print("Wi-Fi:      "); Serial.println(WiFi.status() == WL_CONNECTED ? WiFi.localIP().toString() : "not connected");
  Serial.print("Backend:    "); Serial.println(backendBaseUrl());
  Serial.print("Terminal:   "); Serial.println(TERMINAL_ID);
  Serial.print("Amount:     ");
  if (saleAmount >= 1.0) {
    Serial.print("Rs.");
    Serial.println(saleAmount, 2);
  } else {
    Serial.println("not set (use AMT <amount> or confirm in app)");
  }
  Serial.print("Mode:       "); Serial.println(customerToken.length() > 0 ? "token armed (tap phone/card)" : "waiting for phone fingerprint");
  Serial.print("Register:   "); Serial.println(registrationToken.length() > 0 ? "waiting for card tap" : "-");
  Serial.print("Reference:  "); Serial.println(paymentReference.length() > 0 ? paymentReference : "-");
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
    tokenWaitShown = true;
    Serial.println("Tokens cleared.");
    showDisplayMessage("CLEARED\nOpen Pay on phone\nConfirm fingerprint");
  } else if (line.startsWith("AMT ")) {
    double value = line.substring(4).toFloat();
    if (value >= 1.0 && value <= 10000.0) {
      saleAmount = value;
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
  Serial.println("ProxiPay ESP32 terminal booting...");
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

  if (registrationToken.length() > 0) {
    registerCard(uidHex);
  } else {
    processPayment(uidHex);
  }

  // Halt the card so the same tap is not processed twice while it stays on
  // the reader. It answers again after it leaves and re-enters the field.
  haltCard();
  delay(30);
}
