# LETHE v1.0.0 — Privacy-first Android overlay on LineageOS

**A LineageOS overlay without Google apps and with basic tracker blocking. Its main privacy features do not work yet.**

LETHE is not a ROM — it's an overlay you flash on top of LineageOS. v1.0 is R&D — testers wanted, not users yet. What works today: no Google apps, a short tracker blocklist, and the theme. The reboot wipe, Tor and encrypted DNS do **not** work in v1.0. The in-OS AI guardian, Dead Man's Switch, and Void launcher are also v1.1.

---

## What's different from stock LineageOS?

| Feature | LineageOS | LETHE v1.0 |
|---------|-----------|------------|
| Trackers | Not blocked | Short built-in hosts list |
| Google services | Optional | Removed at build time |
| DNS | Google/ISP | v1.0: the network's DNS server. **v1.1**: all lookups through Tor |
| Tor | — | In the image, but does not start. **v1.1** |
| Tor bridges | — | **v1.1** |
| MAC | Fixed | Script runs at boot; effect not verified |
| Theme | LineageOS default | Teal-on-black, custom boot animation |
| Data on reboot (burner) | Persists | Persists: the wipe does not run. **v1.1** |
| Android ID rotation | — | **v1.1** (bound to burner-wipe path) |
| AI guardian | — | **v1.1** |
| Panic wipe | — | **v1.1** |
| Dead man's switch | — | **v1.1** |
| Void launcher | — | **v1.1** |

---

## Supported devices

### Android 15 (LineageOS 22.1)

| Brand | Device | Codename |
|-------|--------|----------|
| Google | Pixel 7 | panther |
| Google | Pixel 7 Pro | cheetah |
| Google | Pixel 7a | lynx |
| Google | Pixel 8 | shiba |
| Google | Pixel 8 Pro | husky |
| Google | Pixel 8a | akita |
| Google | Pixel 9 | caiman |
| Google | Pixel 9 Pro | komodo |
| Google | Pixel 9 Pro Fold | tokay |
| Nothing | Phone (1) | spacewar |
| Nothing | Phone (2) | pong |
| Nothing | Phone (2a) | pacman |
| Fairphone | Fairphone 4 | FP4 |
| Fairphone | Fairphone 5 | FP5 |
| OnePlus | 8 Pro | instantnoodlep |
| OnePlus | 9 | lemonades |
| OnePlus | 9 Pro | martini |
| Xiaomi | Mi 11 Lite 4G | courbet |
| Xiaomi | Mi 11 Lite 5G | renoir |
| Motorola | Moto G7 Plus | hawao |
| Motorola | Moto G52 | devon |
| Sony | Xperia 1 II | pdx206 |
| Sony | Xperia 1 III | pdx215 |
| Samsung | Galaxy Tab S 10.5 | chagalllte |

### Android 7.1 (LineageOS 14.1, legacy)

| Brand | Device | Codename | Notes |
|-------|--------|----------|-------|
| Samsung | Galaxy Note II | t03g | Exynos 4412, in v1.0.x |
| Samsung | Galaxy Note II LTE | t0lte | Exynos 4412, the only phone v1.0 was run on |

The other 24 codenames in the LOS 22.1 table use the same overlay pipeline but have not been individually verified for v1.0; they roll out in v1.0.x point releases.

---

## Requirements

- A supported device with LineageOS already installed
- A computer running Linux (macOS/Windows with WSL2 also work)
- A USB data cable (not charge-only)
- OSmosis installed on the computer (optional but recommended)

---

## Install instructions

### Option A: Via OSmosis (recommended)

```bash
git clone https://github.com/thdelmas/OSmosis.git ~/OSmosis
cd ~/OSmosis && make install && make serve
```

1. Plug your phone in via USB
2. OSmosis detects the device and shows compatible OS options
3. Select LETHE, click Build
4. OSmosis builds the overlay and flashes it to your phone
5. Reboot — LETHE is active

### Option B: Manual sideload

1. Install LineageOS on your device (follow the official LineageOS wiki for your device)

2. Download the LETHE overlay ZIP for your device from the GitHub releases page

3. Boot into TWRP recovery:
   - **Samsung**: Power off, hold Volume Down + Home + Power
   - **Pixel/OnePlus/Xiaomi/Motorola/Fairphone**: Power off, hold Volume Down + Power
   - **Nothing/Sony**: Power off, hold Volume Down + Power

4. In TWRP, select "Advanced" → "ADB Sideload" → swipe to start

5. On your computer:
   ```bash
   adb sideload Lethe-1.0.0-YOUR_CODENAME.zip
   ```

6. After it finishes, tap "Reboot System"

7. LETHE is now installed. Your traffic is not going through Tor and restarting erases nothing: see "What's included in v1.0" below.

---

## AI guardian (v1.1)

The in-OS AI guardian — a system-service agent that lives in the OS rather than as a separate app — is coming in v1.1. v1.0 ships the foundation; v1.1 adds the agent (cloud LLMs via your API key, with on-device models targeted for capable hardware) and the Void launcher (clock + mascot + gesture-driven home screen).

When v1.1 ships, the agent's API key will live in /persist (survives the burner-mode wipe so you don't have to re-pair every reboot).

---

## What's included in v1.0

- **Google-free** — no Google Play Services, Play Store, Maps, YouTube or other Google apps in the image.
- **Tracker blocking** — a short built-in hosts list of common ad and tracker domains, blocked for every app. It is not the full StevenBlack or AdAway list.
- **LETHE theme** — teal-on-black, custom boot animation, dark wallpaper.

In the image or announced, but **not working in v1.0**:

- **Reboot wipe** — it does not run. Nothing is erased when you restart. Treat all your data as still on the phone.
- **Tor** — the daemon and firewall rules are in the image, but Tor does not start, and traffic goes out directly.
- **Tor bridges** — not in the v1.0 build.
- **DNS** — lookups go to the network's own DNS server. Quad9 DNS-over-TLS is declared, but Android does not read those properties.
- **Sensor defaults** — denying background location, body sensors and nearby devices is declared, but nothing applies it.
- **MAC rotation** — the script is in the image and was seen to run at boot, not per connection. Whether the address really changes has not been verified.

## Coming in v1.1

- **Reboot wipe** — erase the phone on every restart. In v1.0 the service never starts, because its name is one character too long for Android 7.1. Even once it starts, Android 7.1's security rules keep a script from clearing all of `/data/system`, so a complete wipe probably has to go through recovery's factory reset.
- **Tor for all apps and all name lookups** — written, and tested in part; not in a release yet.
- **Android ID rotation** — currently bound to the burner-wipe path; lands when full wipe lands.
- **LETHE agent** — in-OS AI guardian with tool calling, provider-agnostic (bring your own key), on-device models for capable hardware.
- **Void launcher** — minimalist clock + mascot home screen with gesture navigation.
- **Dead man's switch** — missed-check-in escalation chain (lock → wipe → optional brick) with hint-based recovery. Not usable yet.
- **Duress PIN** — a second PIN that wipes the phone while seeming to unlock it. Not usable yet: the lock screen does not recognise one.
- **Panic wipe** — 5× power-button press = instant wipe. Depends on the reboot wipe.
- **Mesh signaling preview** — short-range BLE heartbeat between trust-ring devices as DMS transport (chat lives in Briar/Molly, not the mesh).
- **IPFS OTA** — Tor-routed, Ed25519-signed firmware updates.
- **Tor uid drop** — Tor is set up to run as root in v1.0; v1.1 moves it to uid 9050 with proper privilege drop.
- **ADB hardening** — paired-host RSA whitelisting, ADB-over-USB only by default. (`ro.adb.secure=1` is already on.)
- **Anthropic OAuth** — use your claude.ai subscription as the agent backend.

## Not yet planned

- WiFi QR code scanner
- Per-app sensor permissions UI
- Verified boot (AVB relock for Pixels)

---

## Screenshots

| Home screen | App drawer |
|:-----------:|:----------:|
| ![Home](screenshots/01-home-screen.png) | ![Drawer](screenshots/02-app-drawer.png) |

*Galaxy Note II (t0lte) — Android 7.1*

The Void launcher and agent chat screenshots will be added when v1.1 ships those features.

---

## Legal

Check your local laws regarding encryption and privacy software before installing. Some countries restrict or ban Tor, VPNs, encryption tools, or AI systems. Full legal disclaimers: [PRIVACY.md](https://github.com/thdelmas/lethe/blob/main/PRIVACY.md)

---

## Source code

- **LETHE overlay:** [github.com/thdelmas/lethe](https://github.com/thdelmas/lethe)
- **OSmosis (installer):** [github.com/thdelmas/OSmosis](https://github.com/thdelmas/OSmosis)

## Community

- **Discord (LETHE):** https://discord.gg/tAqyY47Szp
- **Discord (OSmosis):** https://discord.gg/vWqxwvRpJe

---

## FAQ

**Q: Will this brick my phone?**
A: No. LETHE is an overlay on LineageOS — you can always re-flash stock LineageOS to remove it.

**Q: Does v1.0 actually wipe data on reboot?**
A: No. The wipe service never starts, so nothing is erased. Tor does not start either. Both are planned for v1.1.

**Q: When does the AI guardian ship?**
A: v1.1. v1.0 is the foundation it'll run on (system service slot, agent settings UI, EU AI Act consent flow). When v1.1 ships, it'll route to a cloud LLM via your API key, with on-device models for capable hardware.

**Q: Why not just use GrapheneOS?**
A: Different goals. GrapheneOS is deeper security on Pixels only. LETHE aims at operational security (reboot wipe, identity rotation, tracker blocking) on 26 device codenames across 8 brands.

**Q: My old phone from 2012 — will it work?**
A: If it runs LineageOS, probably yes. The Galaxy Note II (2012) is a tested device.
