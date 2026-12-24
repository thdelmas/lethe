# LETHE

**Logical Erasure & Total History Elimination** — a privacy-hardened Android overlay on LineageOS.

LETHE is named after the river of forgetting in Greek mythology. It's an overlay applied at build time to LineageOS — not a fork. The scope is privacy: the phone aims to forget by default — that's the long-term point. v1.0 is the foundation; the runtime that makes the OS forget arrives in v1.1.

- **Release notes:** [docs/RELEASE-v1.0.0.md](docs/RELEASE-v1.0.0.md)
- **Privacy policy and disclaimers:** [PRIVACY.md](PRIVACY.md)
- **Internal docs index:** [docs/README.md](docs/README.md)

## What ships in v1.0

v1.0 is R&D. It is not ready to protect anyone: most of the privacy features are in the image but do not work.

Working in the published build (Galaxy Note II, t0lte):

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
- **Dead Man's Switch** — opt-in escalation chain (lock → wipe → optional brick) on missed check-in. First-boot wizard. **Not ready: do not rely on it yet.** Check-ins and the boot-time timer do not share the same file, so a phone could be wiped despite check-ins.
- **Duress PIN** — a second PIN that wipes the phone while seeming to unlock it. **Not available yet:** the lock screen does not recognise one.
- **Mesh signaling (preview)** — short-range BLE heartbeat between devices in your trust ring as DMS transport. Not a messenger — for conversations install [Briar](https://briarproject.org) or [Molly-FOSS](https://molly.im).
- **Panic wipe** — 5× power button press, 5-second cancel window. Same `system_data_file` constraint as burner wipe — ships when that's resolved.
- **IPFS OTA** — firmware updates resolved via signed IPNS, fetched via Tor SOCKS, Ed25519-verified.

## Agent layer: moving out

The on-device agent and its interface are no longer part of the LETHE roadmap. They are planned to move to a separate project, so that LETHE stays a privacy OS and the agent can target more than one operating system. This covers:

- **AI guardian** — system-service agent (`org.osmosis.lethe.agent` on `localhost:8080`), provider-agnostic, bring your own key.
- **Void launcher** — clock + mascot home screen, the agent's surface on the phone.
- **Voice and text exchange** with the agent.

The code stays in this repository (`agent/`, `static/`, the agent `initrc/` service) until that project exists. It is not in the v1.0 image described above.

## Supported devices

26 devices across 8 brands — Samsung, Google Pixel, Nothing, Fairphone, OnePlus, Xiaomi, Motorola, Sony. Includes legacy LineageOS 14.1 builds for the Samsung Galaxy Note II (2012). Full list and per-device notes: [manifest.yaml](manifest.yaml).

## Building

LETHE is an overlay applied to a LineageOS source tree at build time. The source tree itself is never modified.

```bash
# 1. Sync LineageOS 22.1
repo init -u https://github.com/LineageOS/android.git -b lineage-22.1 --depth=1
repo sync -c -j$(nproc) --force-sync --no-clone-bundle --no-tags

# 2. Apply LETHE overlays
./apply-overlays.sh <codename>

# 3. Build
source build/envsetup.sh && lunch lineage_<codename>-user && mka bacon

# 4. Sign and package
./scripts/sign-build.sh <codename>
./scripts/generate-ota.sh <codename>
```

Codenames are listed in [manifest.yaml](manifest.yaml). Signing keys are not committed (`keys/` is gitignored).

## Repository layout

See [CLAUDE.md](CLAUDE.md) for the architecture overview. In short:

- `manifest.yaml` — single source of truth for devices and features
- `overlays/` — declarative configs baked into the system image
- `initrc/` — Android `init.rc` services for burner, dead-man, Tor, IPFS, agent
- `static/` — agent WebView UI (Void launcher, mascot, chat)
- `scripts/` — build and runtime helpers
- `docs/` — internal documentation (agent, security roadmap, research, audits)

## Contributing

Run `bash scripts/setup-hooks.sh` after cloning to install pre-commit hooks. Conventional commits (`type(scope): description`). Shell scripts must pass `shellcheck` and `set -euo pipefail`. Files are capped at 500 lines.

## License

GPL-3.0 — see [LICENSE](LICENSE).

---

Check your local laws regarding encryption and privacy software before installing. Some jurisdictions restrict or prohibit Tor, VPNs, encryption tools, or AI systems. Full disclaimers in [PRIVACY.md](PRIVACY.md).
