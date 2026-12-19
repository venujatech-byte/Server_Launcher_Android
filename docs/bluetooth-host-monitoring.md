# Bluetooth host monitoring scope

Android's existing unprivileged Linux SSH read opens the rfkill switch states for devices already reported as Bluetooth. The Sensors screen shows reported switch block states only. "Unblocked" is not equivalent to adapter power, visibility, or a connected device. Empty data means no readable Bluetooth switch was reported, not that Bluetooth is unavailable on the host.

The desktop reference (`materaudit` snapshot `1ba7a3c32864200f4f98c9ed63491730ba9f08ff`, `shared/bluetooth/remote_linux.rs` and `shared/bluetooth/device.rs`) uses `bluetoothctl show`, `devices`, and `info` per address. It returns controller and peer identifiers, text properties, and optional device battery values. Android does not reuse this identifier-bearing command loop or desktop discovery and controls.

## Requirements before adding a reviewed BlueZ snapshot

- Read only an already-running BlueZ service on the host's trusted local system bus. Require one explicit review per read under the same verified, foreground SSH connection. No service activation, interactive authorization, elevation, discovery, background polling, or radio/device changes.
- Prove the exact data shape for supported host versions. The [D-Bus ObjectManager API](https://dbus.freedesktop.org/doc/dbus-specification.html#standard-interfaces-objectmanager) returns the entire property tree; [busctl dictionary formats changed](https://github.com/systemd/systemd/issues/28711). Neither field presence nor a portable JSON shape should be assumed without a fixture from the supported path.
- Bound time and bytes and reduce the complete D-Bus response to allowed fields on the host, before forwarding it. Drop peer addresses, names, object paths and other identifying properties; no raw output in diagnostics or storage. Include only already paired or connected devices, with optional reported states and no synthetic zeros.
- Distinguish missing from false; [Adapter1](https://bluez.readthedocs.io/en/latest/adapter-api/), [Device1](https://bluez.readthedocs.io/en/latest/device-api/), and optional [Battery1](https://bluez.readthedocs.io/en/latest/battery-api/) describe different sources. They do not provide a scoped traffic chart or a nearby-device count without discovery.

The managed environment could not open a socket even for a private synthetic bus. No physical Bluetooth adapter, real host, or system bus was contacted in this change.
