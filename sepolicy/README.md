# LETHE SELinux Policy

Custom SELinux domain for LETHE init services.

> **v1.1 status — Tor + LETHE userspace re-enabled.** `tor.te` + `lethe.te`
> + `file_contexts` ship active. The 5 userspace scripts (burner-wipe,
> mac-rotate, tor-rules, tor-pt-select, apply-settings) are labeled
> `lethe_exec`; init either keeps them in init: via seclabel (privileged
> scripts that need system_data_file write) or transitions them into the
> `lethe:` domain via init_daemon_domain (network/IPC scripts that need
> net_admin + binder). The original `lethe.te.disabled-in-v1.0` is kept
> for diff reference — it contains rules for deferred services
> (agent/ipfs/p2p/dead-man) plus the overbroad `set_prop(lethe,
> system_prop)` that the v1.1 policy narrows to `persist_prop`.
> Investigation that established this design: [issue #122].
>
> [issue #122]: https://github.com/thdelmas/lethe/issues/122

## Why this exists

On Android 7.1 enforcing SELinux, services declared with `seclabel u:r:init:s0`
in init.rc inherit the init domain, but init cannot `execute_no_trans` to
binaries labeled `system_file`, and shell scripts invoked from init cannot
`setattr` on `/data/*` directories. This silently broke **burner mode** on
GT-N7105 and similar Android 7.1 devices — the wipe service was blocked
by policy and user data persisted across reboot.

## What this does

- Defines a single `lethe` domain covering all LETHE init services:
  burner-wipe, mac-rotate, tor, tor-rules, agent, deadman-{boot,monitor,duress},
  ipfs, ota-check, ota-boot, channels-init, p2p, p2p-mesh
- Labels LETHE binaries and scripts as `lethe_exec` so init can execute them
  and transition into the `lethe` domain automatically (via `init_daemon_domain`)
- Grants permissions needed for the full LETHE feature set: data wipe,
  network/iptables control, property read/write, binder calls to system_server
  (for `settings put secure android_id`)

## Files

- `lethe.te` — domain and allow rules
- `file_contexts` — binary/script labels
- `property_contexts` — `persist.lethe.*` property labels

## Integration

Installed to the LineageOS build tree by `lethe/scripts/install-sepolicy.sh`,
called from `apply-overlays.sh` step 12/17 with the build codename.

Target depends on the source tree:

- **cm-14.1** (`vendor/cm/` present): `device/<vendor>/<codename>/selinux/`,
  picked up by the device tree's existing `BOARD_SEPOLICY_DIRS`. The script
  resolves `<vendor>` by globbing `device/*/<codename>/` and fails loudly if
  the device tree isn't synced — it must not silently fall back, or the OTA
  ships without LETHE's policy and burner mode breaks under enforcement.
- **LineageOS 15.1+** (`device/lineage/sepolicy/` present): tries
  `device/lineage/sepolicy/vendor`, then `.../common`, then `.../sepolicy`.
- **Otherwise**: falls back to `vendor/lethe/sepolicy` (consumer must add it
  to `BOARD_SEPOLICY_DIRS` in BoardConfig.mk).

## Adding new LETHE binaries

1. Add an entry to `file_contexts` labeling the binary as `lethe_exec`
2. Use `seclabel u:r:lethe:s0` in the init.rc service definition
3. If the binary needs permissions not in `lethe.te`, add allow rules here

## Modern Android

`modern/` holds the policy for LineageOS 15.1+ trees. It covers the agent only:
the cm-14.1 policy here breaks modern neverallow rules. Tor and the boot scripts
have no domain there yet, so those builds still need permissive mode.

## Agent caller check

The agent looks up who is calling it in `/proc/net/tcp` and `/proc/net/tcp6`
(`agent/src/caller.rs`) and refuses everyone when it cannot read them. `modern/`
grants this through `proc_net_tcp_udp`; on cm-14.1, `proc_net` covers it.

## Trust boundary

One domain covers all LETHE services. This is a simplification — all LETHE
services are root-owned system services that LineageOS builds include by
default. Splitting into per-service domains would tighten least-privilege
but complicate maintenance. Revisit if a specific service grows beyond the
trust boundary (e.g., an untrusted plugin system).
