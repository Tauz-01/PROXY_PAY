# ProxiPay - Contactless & Stored-Value Payment System

> **Primary Artifact**: The resultant compiled Android application binary is **`ProxiPay-final.apk`** in the root repository (also attached to GitHub releases: `https://github.com/Tauz-01/PROXY_PAY.git`). Build `ProxiPay-debug.apk` locally from `/ProxiPay` when needed.

---

## 📌 Project Overview
**ProxiPay** is an end-to-end contactless payment ecosystem featuring:
1. **Android Application**: Mobile wallet with Biometric authentication, UPI intent top-ups, offline stored-value cards, Gooption tag parsing, and HCE phone-as-card capabilities.
2. **Spring Boot Backend**: RESTful microservice providing JWT authentication, atomic wallet transactions, card registration/claiming, terminal integration, and double-spending prevention.
3. **ESP32 Terminal Hardware**: Hardware POS terminal firmware interfacing with PN532 / Si512 NFC readers, OLED display, and BLE/Wi-Fi communication channels for ultra-fast offline and tokenized online transactions.

---

## 🏗️ System Architecture

```
                                  +---------------------------------------+
                                  |         ProxiPay Android App          |
                                  |     (ProxyPay.apk / Java & XML)      |
                                  +-------------------+-------------------+
                                                      |
                                       +--------------+--------------+
                                       |                             |
                            REST API / HTTP (JWT)           BLE / NFC HCE (Tap)
                                       |                             |
                                       v                             v
+--------------------------------------+-------+           +---------+---------------------+
|          Spring Boot Backend Server          |           |    ESP32 Hardware Terminal        |
|  (Authentication, Wallet, Cards, Terminal)   | <=======> |  (PN532/Si512 NFC, OLED, BLE)    |
+--------------------------------------+-------+  REST API +-------------------------------+
                                       | (Terminal Auth)
                                       v
                        +--------------+--------------+
                        |  Database (PostgreSQL / H2) |
                        +-----------------------------+
```

---

## 📑 Core Architecture Components

### 1. Android Client (`/ProxiPay`)
- **UI Architecture**: Material 3 Design, View-based XML layouts, and custom animations.
- **Security & Authentication**: Fingerprint/Biometric prompt integration (`BiometricPrompt`) protecting transaction submission and local app lock.
- **NFC Engine & HCE**:
  - `ProxiPayCardHceService` (`HostApduService` on AID `F0010203040506`): Emulates a physical card UID on the phone.
  - `GooptionTagParser`: Reads NDEF text/URI/JSON records from NTAG213/215/216 tags to automatically fill merchant & amount.
- **BLE Transport Client**: `BleReceiptClient` for direct phone-to-terminal token transmission and interactive payment approvals.

### 2. Backend Server (`/proxipay-backend`)
- **Framework**: Java 21 + Spring Boot 3.4.5 + Spring Data JPA + Spring Security.
- **Database Support**: PostgreSQL (Production default) & embedded H2 database (`-Dspring-boot.run.profiles=h2` for zero-setup local dev).
- **Core Services**:
  - **Wallet Service**: Multi-threaded concurrency safeguards, daily spending limits, stored-value balance tracking, and ledger history.
  - **NFC Card Service**: Physical card binding, user claim authorization (`/api/cards/claim`), and terminal registration validation.
  - **Terminal Service**: Single-use token generation (`/api/payments/tap-tokens`), token auto-pickup polling (`/api/terminal/pending-tap-token`), and terminal authentication.

### 3. ESP32 Terminal Firmware (`/esp32/ProxiPayTerminal`)
- **Hardware Integration**: PN532 / HW-147C (Si512) NFC reader over I2C, SSD1306 OLED display, and status LEDs.
- **Offline & Online Processing**:
  - **Ultra-Fast Method 1 (Stored-Value)**: Sub-20ms offline stored-value card deductions directly on card memory.
  - **Online Tokenized Tap**: Dual BLE and Wi-Fi HTTP polling to receive customer single-use payment tokens automatically.
  - **BLE Approval Handshake**: Sends approval requests to nearby phone before charging hardware cards when active.

---

## 🚀 Getting Started

### 1. Running the Backend
From `proxipay-backend`:
```powershell
# Run with local H2 database (default port 8080)
mvn spring-boot:run "-Dspring-boot.run.profiles=h2"

# Or run with default PostgreSQL (port 8080)
mvn spring-boot:run
```
Health check: `http://localhost:8080/api/health`. On the current dev Wi‑Fi (`ZTE-2.4G`) the PC is `192.168.1.22`, so phones/ESP32 use `http://192.168.1.22:8080/`. If the PC's IP changes, update the app's **Profile → Backend server** field and the ESP32 `BACKEND_URL`, then re-upload the sketch.

### 2. Building / Installing the Android App
- Install the pre-built `ProxiPay-final.apk` from the root of the repository.
- Alternatively, open the `/ProxiPay` directory in Android Studio and select **Run > Build APK**.
- The app's default backend URL (see `Store.DEFAULT_BACKEND_URL`) is `http://192.168.1.22:8080/`. Change it in the app under **Profile → Backend server** if the PC IP changes.

### 3. Flashing the ESP32 Terminal
- Open `esp32/ProxiPayTerminal/ProxiPayTerminal.ino` in Arduino IDE or PlatformIO.
- The firmware connects **only** to the 2.4 GHz Wi‑Fi `ZTE-2.4G` (no fallback SSID) and calls `http://192.168.1.22:8080`.
- Update `WIFI_SSID`, `WIFI_PASS` and `BACKEND_URL` at the top of the sketch if needed, then upload to the ESP32 board.

### 4. Local Network Checklist
- PC, phone and ESP32 must all be on the same 2.4 GHz network (`ZTE-2.4G`).
- Allow inbound TCP **8080** in Windows Firewall.
- If the Android app shows `Cannot reach backend at ...`: open the shown URL in the phone browser and add `/api/health`; restart the app after starting/restarting the backend. The ESP32 polls `/api/terminal/pending-tap-token` automatically once Wi‑Fi is connected.

---

## 🔗 Repository
- **GitHub**: [https://github.com/Tauz-01/PROXY_PAY.git](https://github.com/Tauz-01/PROXY_PAY.git)
