set -eu
export LC_ALL=C
PATH=/usr/bin:/bin
export PATH
reject() { printf '%s\n' "$1" >&2; exit 1; }
uid=$(id -u) || reject 'Could not identify the SSH account.'
[ "$uid" -gt 0 ] || reject 'Start from a non-root SSH account.'
home=$(getent passwd "$uid" | cut -d: -f6) || reject 'Could not verify the SSH home directory.'
[ -n "$home" ] && [ "${HOME:-}" = "$home" ] || reject 'SSH home directory is not verified.'
grep -Fxq 'ID=debian' /etc/os-release || reject 'Automatic session start is currently limited to the reviewed Debian wrapper.'
if grep -Fxq 'VERSION_ID="12"' /etc/os-release; then
    auth="$home/.vnc/passwd"
elif grep -Fxq 'VERSION_ID="13"' /etc/os-release; then
    auth="$home/.config/tigervnc/passwd"
else
    reject 'This Debian release has not been reviewed for automatic start.'
fi
[ -f "$auth" ] && [ ! -L "$auth" ] && [ -r "$auth" ] ||
    reject 'Create a private TigerVNC password file as the SSH account first.'
case "$(stat -c '%u %a' -- "$auth")" in
    "$uid 600"|"$uid 400") ;;
    *) reject 'The SSH account must own its private TigerVNC password file.' ;;
esac
[ "$(dpkg-query -W -f='${db:Status-Status}' tigervnc-standalone-server 2>/dev/null)" = installed ] &&
    [ "$(dpkg-query -S /usr/bin/tigervncserver 2>/dev/null)" = 'tigervnc-standalone-server: /usr/bin/tigervncserver' ] &&
    [ "$(dpkg-query -S /usr/bin/Xtigervnc 2>/dev/null)" = 'tigervnc-standalone-server: /usr/bin/Xtigervnc' ] &&
    [ -x /usr/bin/tigervncserver ] && [ ! -L /usr/bin/tigervncserver ] &&
    [ -x /usr/bin/Xtigervnc ] && [ ! -L /usr/bin/Xtigervnc ] ||
    reject 'A supported packaged TigerVNC wrapper and server were not confirmed.'

policy=/etc/tigervnc/vncserver-config-mandatory
policy_clear() {
    # Debian applies this policy after command-line options. Do not replace,
    # bypass or interpret active rules, or follow an unexpected policy link.
    [ -d /etc/tigervnc ] && [ ! -L /etc/tigervnc ] && [ ! -w /etc/tigervnc ] || return 1
    [ ! -L "$policy" ] || return 1
    [ -e "$policy" ] || return 0
    [ -f "$policy" ] && [ -r "$policy" ] && [ ! -w "$policy" ] || return 1
    [ "$(stat -c %s -- "$policy")" -le 16384 ] || return 1
    if grep -Eqv '^[[:space:]]*(#.*)?$' "$policy"; then return 1; else [ "$?" -eq 1 ]; fi
}
available() {
    current=$(ss -H -ltn "sport = :$port") || return 1
    [ -z "$current" ] || return 1
    for prior in "/tmp/.X${display}-lock" "/tmp/.X11-unix/X${display}"; do
        [ ! -e "$prior" ] && [ ! -L "$prior" ] || return 1
    done
}
policy_clear || reject 'System TigerVNC policy could override loopback or authentication. Use the reviewed manual route.'
available || reject 'Display or port availability could not be verified; nothing was started.'
set -- ":$display" -localhost yes -rfbport "$port" -SecurityTypes VncAuth -PasswordFile "$auth" -geometry "$geometry" -depth "$depth"
/usr/bin/tigervncserver -dry-run "$@" </dev/null >/dev/null 2>&1 ||
    reject 'TigerVNC did not approve the dry run. Nothing was started; check the server prerequisites.'
policy_clear && available || reject 'Preflight changed after review. Nothing was started.'
printf '%s\n' 'Preflight passed; requesting a new loopback TigerVNC session.'
if ! /usr/bin/tigervncserver "$@" </dev/null >/dev/null 2>&1; then
    reject 'TigerVNC did not confirm startup. Refresh status before attempting another action.'
fi
# Distinguish launcher success from observation of the requested listener.
# No retry, stop or cleanup occurs when ownership is uncertain.
observed=$(ss -H -lntp "sport = :$port") ||
    reject 'Start returned success, but listener verification is unavailable. Refresh status before retrying.'
pid=$(printf '%s\n' "$observed" | awk -v port="$port" '
    NF {
        if ($4 == "127.0.0.1:" port) ipv4=1;
        else if ($4 != "[::1]:" port && $4 != "::1:" port) bad=1;
        if (!sub(/^.*[[:space:]]users:\(\("Xtigervnc",pid=/, "")) { bad=1; next; }
        if ($0 !~ /^[1-9][0-9]*,fd=[0-9]+\)\)[[:space:]]*$/) { bad=1; next; }
        sub(/,.*/, "");
        if (owner != "" && owner != $0) bad=1;
        owner=$0;
    }
    END { if (bad || !ipv4 || owner !~ /^[1-9][0-9]*$/) exit 1; print owner; }
') || reject 'Start returned success, but the selected owned IPv4 loopback listener was not confirmed. Refresh status before retrying.'
[ "$(stat -c %u -- "/proc/$pid" 2>/dev/null)" = "$uid" ] &&
    [ "$(readlink -- "/proc/$pid/exe" 2>/dev/null)" = /usr/bin/Xtigervnc ] ||
    reject 'Start returned success, but the listening process was not verified. Review the host before retrying.'
printf '%s\n' 'Owned IPv4 loopback TigerVNC listener observed. Desktop login was not tested.'
