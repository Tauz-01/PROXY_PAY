// Copy this file to secrets.h in the same folder and fill in your values.
// secrets.h is local-only; do not commit real keys.

#define WIFI_SSID "YOUR_WIFI_NAME"          // must be a 2.4 GHz network (ESP32 has no 5 GHz)
#define WIFI_PASS "YOUR_WIFI_PASSWORD"

// PC LAN IP + backend port (H2 profile uses 8081). Find it with ipconfig.
// Phone and ESP32 must be on the same Wi-Fi network as the PC.
#define BACKEND_URL "http://192.168.1.100:8081"

// Register a terminal (Postman -> Terminals -> Register terminal) and paste the
// terminalId and the one-time apiKey here.
#define TERMINAL_ID "TML-XXXXXXXXXXXX"
#define TERMINAL_KEY "PASTE_TERMINAL_KEY_HERE"

// Optional: uncomment if you later connect a DFPlayer Mini (0001.mp3 = success).
// #define USE_DFPLAYER 1
