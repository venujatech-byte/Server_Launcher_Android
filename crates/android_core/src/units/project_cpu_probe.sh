# Only the saved, already loaded transient project's public usage fields are read.
export LC_ALL=C PATH=/usr/bin:/bin
[ "$#" = 3 ] || exit 70
name=$1 path=$2 expected=$3
nl='
'
bus() {
    /usr/bin/busctl --user --no-pager --auto-start=no --allow-interactive-authorization=no --timeout=1 "$@"
}
reply=$(bus call org.freedesktop.DBus /org/freedesktop/DBus org.freedesktop.DBus GetNameOwner s org.freedesktop.systemd1) || exit 71
case "$reply" in 's "'*'"') ;; *) exit 71 ;; esac
owner=${reply#'s "'}
owner=${owner%'"'}
case "$owner" in :[0-9]*.[0-9]*) ;; *) exit 71 ;; esac
case "${owner#:}" in *[!0-9.]*|*.*.*) exit 71 ;; esac
# A unique connection name cannot implicitly activate another manager.
loaded=$(bus call "$owner" /org/freedesktop/systemd1 org.freedesktop.systemd1.Manager GetUnit s "$name") || exit 72
[ "$loaded" = "o \"$path\"" ] || exit 72
identity() {
    bus get-property "$owner" "$path" org.freedesktop.systemd1.Unit InvocationID Id Description Transient LoadState ActiveState
}
first=$(identity) || exit 73
case "$first" in 'ay 16 '*"$nl$expected") ;; *) exit 73 ;; esac
invocation=${first%%"$nl"*}
# Require a genuine nonzero invocation before reading even the CPU counter.
set -f
set -- ${invocation#'ay 16 '}
[ "$#" = 16 ] || exit 73
nonzero=0
for byte do
    case "$byte" in
        0) ;;
        [1-9]|[1-9][0-9]|[1-9][0-9][0-9])
            [ "$byte" -le 255 ] || exit 73
            nonzero=1 ;;
        *) exit 73 ;;
    esac
done
[ "$nonzero" = 1 ] || exit 73
IFS=' ' read -r before rest < /proc/uptime || exit 74
cpu=$(bus get-property "$owner" "$path" org.freedesktop.systemd1.Service CPUUsageNSec) || exit 74
IFS=' ' read -r after rest < /proc/uptime || exit 74
last=$(identity) || exit 75
[ "$first" = "$last" ] || exit 75
printf '%s\n' "$owner" "$invocation" "$before" "$cpu" "$after"
