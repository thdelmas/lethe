#!/system/bin/sh
# Lethe — Apply Android Settings.Global keys at first boot.
# Installed to /system/bin/ at build time. Triggered by init.lethe-settings.rc
# on sys.boot_completed=1. Settings.Global keys (e.g. captive_portal_mode)
# live in the Settings provider DB, not build.prop, so they need a runtime
# applicator. Runs once per version of the list, so that changes the user makes
# later are kept; persist.lethe.settings_applied holds the list's checksum.
set -e

CONF=/system/extras/lethe/settings-global.conf
FLAG=persist.lethe.settings_applied

if [ ! -f "$CONF" ]; then
    log -t lethe-settings "no conf at $CONF; nothing to do"
    exit 0
fi

version="$(cksum < "$CONF" | cut -d' ' -f1)"
if [ "$(getprop $FLAG)" = "$version" ]; then
    log -t lethe-settings "already applied; skipping"
    exit 0
fi

log -t lethe-settings "applying Settings.Global keys from $CONF"
ok=0
fail=0
while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in ''|\#*) continue ;; esac
    case "$line" in
        *=*)
            key="${line%%=*}"
            val="${line#*=}"
            [ -z "$key" ] && continue
            # Read it back: `settings` can fail and still report success.
            settings put global "$key" "$val" 2>/dev/null || true
            if [ "$(settings get global "$key" 2>/dev/null)" = "$val" ]; then
                ok=$((ok + 1))
            else
                fail=$((fail + 1))
                log -t lethe-settings "failed: $key"
            fi
            ;;
    esac
done < "$CONF"

log -t lethe-settings "applied=$ok failed=$fail"
# Only when all of them took; otherwise the next boot tries again.
if [ "$fail" -eq 0 ]; then
    setprop $FLAG "$version"
fi
