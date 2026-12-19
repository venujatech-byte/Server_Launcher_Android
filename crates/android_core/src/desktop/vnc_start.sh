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
