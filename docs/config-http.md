# Local configuration server

When **Allow remote access** is enabled in Decoder's Network settings, the app retries a
LAN-only server on port `8081`. Open `http://TV_IP:8081/` to edit JSON, or use `/config`:

- `GET /config` returns the current configuration. RTSP user/password fields are redacted.
- `PUT /config` or `POST /config` accepts the JSON schema in [`config.example.json`](../config.example.json).

The example is a template only: replace `CAMERA_USER` and `CAMERA_PASSWORD` before importing.
It is not loaded automatically, so existing Decoder settings are never overwritten on first run.
Camera URLs are encrypted using Decoder's existing credential store. The configured `dns_server`
is used only by the app-local resolver; an empty value keeps normal Android resolution.

Page keys in multi-view are `Page Up`/`Channel Up` for page 1 and `Page Down`/`Channel Down`
for page 2. Set `grid.auto_rotate_seconds` to a positive value to rotate pages automatically.

Each camera may also contain `telnet_host`, `telnet_port`, `telnet_username`,
`telnet_password`, `telnet_reboot_command`, `reboot_if_stalled`, `stall_seconds`, and
`cooldown_seconds`. Telnet recovery is disabled unless `reboot_if_stalled` is explicitly true.
It requires a connected RTSP session with no received or decoded frames for the stall window,
then verifies that the Telnet port is reachable before sending the command. Passwords are never
returned by `GET /config` and are encrypted in Android settings. The example keeps Garage Main
Door streaming-enabled but leaves its reboot policy disabled.
