# LETHE v1.0.0 — The River of Forgetting

**May 4th, 2026**

LETHE is a privacy-hardened Android built on top of LineageOS. It's named after the river of forgetting in Greek mythology.

Growing up collecting old machines, I found hard drives full of data — photos, documents, accounts. People get rid of their devices but their devices don't get rid of them. Sometimes the best way to protect someone is to forget them.

OSmosis was built to free hardware from proprietary software. LETHE is where we're going next — free users from screens. We're not there yet. v1.0 is the foundation.

## What ships in v1.0

> **Corrected on 24 December 2026.** These notes first said that Tor, encrypted DNS and the sensor defaults were active and that the release was validated end to end. The published build does not do that. Do not rely on v1.0 to protect you from someone who holds your phone or watches your network.

v1.0 is R&D. Working in the published build (Galaxy Note II, t0lte):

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

## Coming in v1.1 (preview/in-flight)

- **Reboot wipe** — erase the phone on every restart. In v1.0 the service never starts, because its name is one character too long for Android 7.1. Even once it starts, Android 7.1's security rules keep a script from clearing all of `/data/system`, so a complete wipe probably has to go through recovery's factory reset.
- **Tor for all apps and all name lookups** — written, and tested in part; not in a release yet.
- **Dead Man's Switch** — the missed-check-in escalation chain (lock → wipe → optional brick), hint-based recovery. Not in v1.0; do not rely on it.
- **Duress PIN** — a second PIN that wipes the phone while seeming to unlock it. Not in v1.0: the lock screen does not recognise one.
- **LETHE Agent** — the in-OS guardian. Provider-agnostic: bring your own LLM key. Cloud first, on-device for capable hardware.
- **Void launcher** — minimalist clock-and-mascot home screen with gesture navigation.
- **IPFS OTA** — Tor-routed Ed25519-signed firmware updates (no central update server).
- **Mesh signaling** — short-range BLE heartbeat between trust-ring devices as DMS transport (not chat — for chat install [Briar](https://briarproject.org) or [Molly-FOSS](https://molly.im)).
- **Panic wipe** — 5× power-button press, 5-second cancel window. Depends on the reboot wipe.
- **Android ID rotation** — currently bound to the burner wipe path; lands when full wipe lands.
- **Tor uid drop** — Tor is set up to run as root in v1.0; v1.1 moves it to uid 9050 with proper privilege drop, matching the `tor_uid: 9050` spec in the manifest.
- **ADB hardening** — paired-host RSA whitelisting, ADB-over-USB only by default. (`ro.adb.secure=1` is already on; the harder constraints come in v1.1.)

## Supported devices

26 device codenames in the build manifest across 8 brands (Samsung, Pixel, Nothing, Fairphone, OnePlus, Xiaomi, Motorola, Sony) — including a Galaxy Note II from 2012 on the legacy LineageOS 14.1 base.

**v1.0 has only been run on a Galaxy Note II (t0lte),** where it starts and is usable but the privacy features listed above do not work. Builds for the other codenames in [manifest.yaml](../manifest.yaml) have not been tested.

Old phones in drawers are not trash — they have screens, mics, speakers, batteries, radios. They're perfect.

## Legal notice

**LETHE is not available everywhere.** Some countries restrict or ban privacy tools, encryption software, VPNs, or AI systems. Distributing, downloading, or using LETHE may violate local laws in certain jurisdictions.

**Do not use LETHE if you are in:** North Korea, Iran, Syria, Cuba, or any country under comprehensive US/EU sanctions. LETHE cannot be legally distributed to these regions.

**Use with caution in:** China, Russia, Belarus, Turkmenistan, Myanmar, Vietnam, and other countries that restrict encryption, VPNs, or AI agents. LETHE's privacy architecture (Tor enforcement, identity rotation, encrypted local storage) may conflict with lawful interception or data localization laws in your jurisdiction. **Check your local laws before installing.**

**AI-generated content (v1.1):** When the agent ships, all responses will be generated by language models. They may be inaccurate, incomplete, or outdated. LETHE is not a human. Verify anything that matters.

**Health (Bios topic, v1.1):** LETHE is not a medical device. When the agent discusses health, it provides general wellness information only. It does not diagnose, treat, predict, or prevent any disease or medical condition. Do not use it as a substitute for professional medical advice.

**Financial (PreuJust topic, v1.1):** LETHE is not a financial advisor. When the agent discusses finances, it provides general information only. It does not provide personalized investment advice, access bank accounts, or make financial decisions. Do not use it as a substitute for professional financial advice.

**Export controls:** LETHE includes encryption software. The source code is publicly available. Distribution may be subject to EU dual-use controls (Regulation 2021/821) and US EAR depending on jurisdiction. Open-source exemptions exist in both frameworks.

For the full legal and regulatory analysis, see [docs/research/legal-compliance.md](research/legal-compliance.md).

---

## What's next

Beyond the v1.1 features above: more protection modules. Health, finances, digital legacy, home network, your rights. All opt-in, all local. The goal is for LETHE to go from device guardian to life guardian.

---

*May the 4th be with you.*
