set -eu
export LC_ALL=C
PATH=/usr/bin:/bin
export PATH
reject() { printf '%s\n' "$1" >&2; exit 1; }
ctl() { /usr/bin/systemctl --system --no-pager --no-ask-password "$@"; }
grep -Fxq 'ID=debian' /etc/os-release &&
    { grep -Fxq 'VERSION_ID="12"' /etc/os-release || grep -Fxq 'VERSION_ID="13"' /etc/os-release; } ||
    reject 'This distribution does not have a reviewed packaged xrdp action.'
[ "$(dpkg-query -W -f='${db:Status-Status}' xrdp 2>/dev/null)" = installed ] ||
    reject 'The xrdp package is not confirmed installed.'
[ -r /var/lib/dpkg/info/xrdp.md5sums ] ||
    reject 'The installed xrdp package manifest could not be checked.'

packaged_unit() {
    fragment=$(ctl show --value --property=FragmentPath -- "$1") || return 1
    case "$fragment" in
        "/lib/systemd/system/$1"|"/usr/lib/systemd/system/$1") ;;
        *) return 1 ;;
    esac
    drops=$(ctl show --value --property=DropInPaths -- "$1") || return 1
    [ "$(ctl show --value --property=Id -- "$1")" = "$1" ] &&
        [ "$(ctl show --value --property=LoadState -- "$1")" = loaded ] &&
        [ "$(ctl show --value --property=NeedDaemonReload -- "$1")" = no ] &&
        [ -z "$drops" ] ||
        return 1
    expected=$(awk -v a="lib/systemd/system/$1" -v b="usr/lib/systemd/system/$1" '
        $2==a || $2==b { count++; hash=$1 }
        END { if (count!=1 || length(hash)!=32 || hash !~ /^[0-9a-f]+$/) exit 1; print hash }
    ' /var/lib/dpkg/info/xrdp.md5sums) || return 1
    actual=$(md5sum -- "$fragment") || return 1
    [ "${actual%% *}" = "$expected" ]
}

default_options() {
    # Manager options have the same effect as service environment files.
    # Inspect named keys on the host; expose no other environment values.
    (ctl show-environment && printf '%s\n' server-launcher-env-ok) | awk '
        $0 == "server-launcher-env-ok" { complete++ }
        /^(XRDP_OPTIONS|SESMAN_OPTIONS)=./ { active=1 }
        END { exit !(complete==1 && !active) }
    ' || return 1
    # Options in these files can override the packaged xrdp.ini binding.
    # Parse only a few known empty/default assignments; never source the files.
    for file in /etc/sysconfig/xrdp /etc/default/xrdp; do
        [ ! -L "$file" ] || return 1
        if [ -e "$file" ]; then
            [ -f "$file" ] && [ -r "$file" ] && [ ! -w "$file" ] || return 1
            [ "$(stat -c %s -- "$file")" -le 16384 ] || return 1
            awk '
                { sub(/^[[:space:]]+/, ""); sub(/[[:space:]]+$/, "") }
                /^($|#)/ { next }
                /^SESMAN_START=(yes|"yes")$/ { next }
                /^(XRDP_OPTIONS|SESMAN_OPTIONS)=(""|)$/ { next }
                { exit 1 }
            ' "$file" || return 1
        fi
    done
}

loopback_config() {
    file=/etc/xrdp/xrdp.ini
    [ -f "$file" ] && [ ! -L "$file" ] && [ -r "$file" ] && [ ! -w "$file" ] || return 1
    [ "$(stat -c %s -- "$file")" -le 65536 ] || return 1
    awk '
        { sub(/^[[:space:]]+/, ""); sub(/[[:space:]]+$/, "") }
        tolower($0)=="[globals]" { section++; globals=1; next }
        /^\[/ { globals=0; next }
        globals && tolower($0) ~ /^port[[:space:]]*=/ {
            sub(/^[^=]*=[[:space:]]*/, ""); binding=$0; ports++
        }
        END { exit !(section==1 && ports==1 && binding=="tcp://127.0.0.1:3389") }
    ' "$file"
}

socket_scope() {
    sockets=$(ss -H -ltn 'sport = :3389') || return 1
    if [ -z "$sockets" ]; then printf none; return 0; fi
    printf '%s\n' "$sockets" | awk '
        NF && $4=="127.0.0.1:3389" { local4=1; next }
        NF { unexpected=1 }
        END { if (unexpected || !local4) exit 1; print "local" }
    '
}

packaged_unit xrdp.service && packaged_unit xrdp-sesman.service && default_options ||
    reject 'Expected packaged units or default service options could not be verified. Use manual administration.'
state=$(ctl show --value --property=ActiveState -- xrdp.service) ||
    reject 'The xrdp unit state could not be checked.'
case "$verb:$state" in
    start:inactive|restart:active|stop:active) ;;
    *) reject 'This action does not match the current unit state. Refresh status.' ;;
esac

if [ "$verb" != stop ]; then
    loopback_config ||
        reject 'Configure exactly one IPv4 loopback xrdp listener on port 3389 before starting the service.'
    scope=$(socket_scope) || reject 'The current listener scope is not verified. Nothing was changed.'
    case "$verb:$scope" in
        start:none|restart:local) ;;
        *) reject 'Port state conflicts with the reviewed action. Nothing was changed.' ;;
    esac
fi

printf '%s\n' 'Reviewed xrdp preflight passed; requesting one service action.'
# Existing noninteractive policy only. Never forward a login password or
# retry after another service state has potentially been reached.
if ! /usr/bin/sudo -n -- /usr/bin/systemctl --system --no-pager --no-ask-password --job-mode=fail "$verb" -- xrdp.service; then
    reject 'The action could not be verified. Refresh status; this path requires existing noninteractive sudo permission.'
fi

state=$(ctl show --value --property=ActiveState -- xrdp.service) ||
    reject 'Systemd accepted the action, but the unit state could not be verified.'
if [ "$verb" = stop ]; then
    [ "$state" = inactive ] || reject 'The xrdp unit is not confirmed inactive. Check host status.'
    printf '%s\n' 'xrdp unit confirmed inactive. No package, startup or data settings were changed.'
else
    [ "$state" = active ] && [ "$(socket_scope)" = local ] ||
        reject 'An active loopback xrdp service was not confirmed. Check the host before retrying.'
    printf '%s\n' 'Active xrdp unit and IPv4 loopback listener observed. Desktop login was not tested.'
fi
