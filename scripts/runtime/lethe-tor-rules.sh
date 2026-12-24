#!/system/bin/sh
# Lethe — apply Tor transparent proxy iptables rules.
# Called after Tor bootstraps. Installed to /system/bin/ at build time.

# Every app of every Android user. User N's apps run as N*100000 + 10000 and
# up, so a range ending at 99999 would cover the main user only.
APPS="10000-4294967294"

# -w: wait for the lock. netd edits the same tables, and without it a rule
# is silently skipped when both run at once.
v4() { iptables -w "$@" || log -t lethe-tor "FAILED: iptables $*"; }
v6() { ip6tables -w "$@" || log -t lethe-tor "FAILED: ip6tables $*"; }

log -t lethe-tor "Applying transparent proxy rules..."

# IPv6: closed to apps for good. Tor's TransPort is IPv4 only and many
# kernels have no IPv6 NAT to redirect with. REJECT, where the kernel has it,
# makes apps fall back to IPv4 at once instead of timing out.
# A kernel that cannot filter IPv6 by app gets IPv6 switched off instead.
if ! ip6tables -w -I OUTPUT -m owner --uid-owner "$APPS" -j DROP; then
    log -t lethe-tor "No IPv6 app filter, switching IPv6 off"
    for scope in all default; do
        echo 1 > "/proc/sys/net/ipv6/conf/$scope/disable_ipv6"
    done
fi
v6 -I OUTPUT -m owner --uid-owner "$APPS" -j REJECT

# Name lookups, from anyone. Android resolves names for apps in netd, as root,
# so rules on app uids never see them. Nothing may leave for a DNS server
# (53, DNS-over-TLS on 853, DNS-over-HTTP/3 on UDP 443); phase 2 points the
# IPv4 ones at Tor instead, before these rules see them.
# Tor relays on 53 or 853 become unreachable, Tor picks others.
for rule in "udp --dport 53" "tcp --dport 53" "tcp --dport 853" \
    "udp --dport 853" "udp --dport 443"; do
    # $rule is several words on purpose.
    # shellcheck disable=SC2086
    v4 -I OUTPUT -p $rule -j DROP
    # shellcheck disable=SC2086
    v6 -I OUTPUT -p $rule -j DROP
    # shellcheck disable=SC2086
    v6 -I OUTPUT -p $rule -j REJECT
done

# Phase 1: Block all user app traffic immediately (no leak window)
v4 -I OUTPUT -m owner --uid-owner "$APPS" -j DROP
log -t lethe-tor "User app traffic blocked (pre-Tor)"

# Wait for Tor to bootstrap
sleep 10

# Phase 2: redirect to Tor. The block above is lifted last.

# DNS → Tor DNS port, whoever asks
v4 -t nat -A OUTPUT -p udp --dport 53 -j REDIRECT --to-ports 5400
v4 -t nat -A OUTPUT -p tcp --dport 53 -j REDIRECT --to-ports 5400

# DNS-over-TLS → through Tor to the server it was meant for, so a private DNS
# server chosen in Settings keeps working
v4 -t nat -A OUTPUT -p tcp --dport 853 -j REDIRECT --to-ports 9040

# All TCP → Tor TransPort
v4 -t nat -A OUTPUT -m owner --uid-owner "$APPS" -p tcp \
    -j REDIRECT --to-ports 9040

# Only what now points at Tor may leave; everything else is dropped (Tor is
# TCP only). A redirect that failed to load therefore blocks, not leaks.
v4 -A OUTPUT -m owner --uid-owner "$APPS" -d 127.0.0.1 -p tcp --dport 9040 -j ACCEPT
v4 -A OUTPUT -m owner --uid-owner "$APPS" -d 127.0.0.1 -p tcp --dport 5400 -j ACCEPT
v4 -A OUTPUT -m owner --uid-owner "$APPS" -d 127.0.0.1 -p udp --dport 5400 -j ACCEPT
v4 -A OUTPUT -m owner --uid-owner "$APPS" -j DROP

# Allow Tor daemon direct access
v4 -A OUTPUT -m owner --uid-owner 0 -j ACCEPT

# Allow IPFS daemon loopback only (routes through Tor SOCKS)
v4 -A OUTPUT -m owner --uid-owner 9051 -o lo -j ACCEPT
v4 -A OUTPUT -m owner --uid-owner 9051 -j DROP

v4 -D OUTPUT -m owner --uid-owner "$APPS" -j DROP

log -t lethe-tor "Transparent proxy rules applied"
