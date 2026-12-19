set -eu
export LC_ALL=C
PATH=/usr/bin:/bin
export PATH
unset DPKG_ADMINDIR DPKG_ROOT
report() { printf 'xrdp-xorg/1 %s\n' "$1"; exit 0; }

# /etc/os-release is data, not shell input.
platform=$(awk '
    /^ID=/ { id=substr($0,4); ids++ }
    /^VERSION_ID=/ { version=substr($0,12); versions++ }
    END {
        if (ids != 1 || versions != 1) exit 1
        if (id ~ /^".*"$/) id=substr(id,2,length(id)-2)
        if (version ~ /^".*"$/) version=substr(version,2,length(version)-2)
        if (id !~ /^[a-z0-9._-]+$/ || version !~ /^[a-zA-Z0-9._-]+$/) exit 1
        print id ":" version
    }
' /etc/os-release) || report unknown
machine=$(uname -m) || report unknown
case "$machine" in
    x86_64) arch=amd64 ;;
    aarch64) arch=arm64 ;;
    *) report manual ;;
esac
case "$platform:$arch" in
    debian:12:amd64|debian:12:arm64|debian:13:amd64|debian:13:arm64|ubuntu:24.04:amd64) ;;
    *) report manual ;;
esac
[ -x /usr/bin/dpkg-query ] || report unknown
installed() {
    stock=$(/usr/bin/dpkg-query --admindir=/var/lib/dpkg -W \
        -f='${Package} ${db:Status-Eflag} ${db:Status-Status} ${Architecture}\n' "$1:$arch" 2>/dev/null) ||
        return 1
    [ "$stock" = "$1 ok installed $arch" ]
}
package_path() {
    [ -f "$2" ] && [ ! -L "$2" ] && [ -r "$2" ] && [ -s "$2" ] || return 1
    owner=$(/usr/bin/dpkg-query --admindir=/var/lib/dpkg -S -- "$2" 2>/dev/null) || return 1
    [ "$owner" = "$1: $2" ] || [ "$owner" = "$1:$arch: $2" ]
}

installed xorgxrdp || report package-not-verified
for module in /usr/lib/xorg/modules/libxorgxrdp.so \
    /usr/lib/xorg/modules/drivers/xrdpdev_drv.so \
    /usr/lib/xorg/modules/input/xrdpkeyb_drv.so \
    /usr/lib/xorg/modules/input/xrdpmouse_drv.so; do
    package_path xorgxrdp "$module" || report modules-not-verified
done
xorg=/usr/lib/xorg/Xorg
installed xserver-xorg-core && package_path xserver-xorg-core "$xorg" && [ -x "$xorg" ] ||
    report xorg-not-verified
report observed
