# ProxiPay - Contactless & Stored-Value Payment System

> **Primary Artifact**: The resultant compiled Android application binary is **`ProxyPay.apk`** (available as `ProxiPay-final.apk` / `ProxiPay-debug.apk` in the root repository and attached releases on GitHub: `https://github.com/Tauz-01/PROXY_PAY.git`).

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
```bash
# Run with local H2 database (Port 8081)
mvn spring-boot:run -Dspring-boot.run.profiles=h2

# Or run with default PostgreSQL (Port 8080)
mvn spring-boot:run
```

### 2. Building / Installing the Android App (`ProxyPay.apk`)
- Download the pre-built `ProxyPay.apk` (`ProxiPay-final.apk` / `ProxiPay-debug.apk`) directly from the root of the repository.
- Alternatively, open the `/ProxiPay` directory in Android Studio and select **Run > Build APK**.

### 3. Flashing the ESP32 Terminal
- Open `esp32/ProxiPayTerminal/ProxiPayTerminal.ino` in Arduino IDE or PlatformIO.
- Copy `secrets.example.h` to `secrets.h` and configure Wi-Fi credentials and Backend URL.
- Upload to ESP32 board.

---

## 🔗 Repository
- **GitHub**: [https://github.com/Tauz-01/PROXY_PAY.git](https://github.com/Tauz-01/PROXY_PAY.git)
