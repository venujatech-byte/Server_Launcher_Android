set -eu
export LC_ALL=C
PATH=/usr/bin:/bin
export PATH
reject() { printf '%s\n' "$1" >&2; exit 1; }
readiness() { printf 'vnc-start-readiness/1 %s %s\n' "$port" "$1"; exit 0; }
blocked() {
    if [ "$read_only" = 1 ]; then readiness "$1"; fi
    reject "$2"
}
uid=$(id -u) || blocked account 'Could not identify the SSH account.'
[ "$uid" -gt 0 ] || blocked account 'Start from a non-root SSH account.'
home=$(getent passwd "$uid" | cut -d: -f6) || blocked account 'Could not verify the SSH home directory.'
[ -n "$home" ] && [ "${HOME:-}" = "$home" ] || blocked account 'SSH home directory is not verified.'
grep -Fxq 'ID=debian' /etc/os-release || blocked unsupported-host 'Automatic session start is currently limited to the reviewed Debian wrapper.'
if grep -Fxq 'VERSION_ID="12"' /etc/os-release; then
    auth="$home/.vnc/passwd"
elif grep -Fxq 'VERSION_ID="13"' /etc/os-release; then
    auth="$home/.config/tigervnc/passwd"
else
    blocked unsupported-host 'This Debian release has not been reviewed for automatic start.'
fi
[ -f "$auth" ] && [ ! -L "$auth" ] && [ -r "$auth" ] ||
    blocked password-metadata 'Create a private TigerVNC password file as the SSH account first.'
case "$(stat -c '%u %a' -- "$auth")" in
    "$uid 600"|"$uid 400") ;;
    *) blocked password-metadata 'The SSH account must own its private TigerVNC password file.' ;;
esac
[ "$(dpkg-query -W -f='${db:Status-Status}' tigervnc-standalone-server 2>/dev/null)" = installed ] &&
    [ "$(dpkg-query -S /usr/bin/tigervncserver 2>/dev/null)" = 'tigervnc-standalone-server: /usr/bin/tigervncserver' ] &&
    [ "$(dpkg-query -S /usr/bin/Xtigervnc 2>/dev/null)" = 'tigervnc-standalone-server: /usr/bin/Xtigervnc' ] &&
    [ -x /usr/bin/tigervncserver ] && [ ! -L /usr/bin/tigervncserver ] &&
    [ -x /usr/bin/Xtigervnc ] && [ ! -L /usr/bin/Xtigervnc ] ||
    blocked packaged-tools 'A supported packaged TigerVNC wrapper and server were not confirmed.'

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
policy_clear || blocked mandatory-policy 'System TigerVNC policy could override loopback or authentication. Use the reviewed manual route.'
available || blocked display-availability 'Display or port availability could not be verified; nothing was started.'
if [ "$read_only" = 1 ]; then readiness observed; fi
