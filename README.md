# H-VPN

An Android VPN client project for Myanmar-focused connectivity experiments.

## Current implementation status

The Android app currently has a WireGuard import/connect path based on the WireGuard Android tunnel library, plus a VLESS/VMess profile-import prototype:

- Import a WireGuard `.conf` file with Android's document picker.
- Validate it with the WireGuard parser, save it locally, request Android VPN consent, and connect through WireGuard's Go backend.
- Paste a VLESS or VMess share link and convert supported fields into a sing-box JSON profile.
- Save that generated profile locally. This is profile preparation only; VLESS/VMess tunnel startup is not implemented yet.

Imported configurations contain access credentials and are stored in app-private preferences. Proxy profile storage is not encrypted yet. Do not share profile links or commit them to this repository.

**This is not yet a complete VLESS/VMess VPN client.** The libbox AAR is included and resolves in CI, but the Android PlatformInterface, TUN file-descriptor handoff, CommandServer lifecycle, and native config validation still need implementation. Physical-device runtime testing has not been done.

## Remaining implementation

1. Integrate the official libbox Android API with a real foreground `VpnService`, Android VPN consent, TUN lifecycle, and truthful connection-state reporting.
2. Validate generated profiles with libbox before enabling VLESS/VMess Connect.
3. Add subscription URL import, Cloudflare Workers WebSocket+TLS, Reality, Clean-IP selection, Social Boost split tunneling, and All Apps mode.
4. Add encrypted local profile storage and test on a physical Android device.
5. Choose any default free provider only after checking account requirements, expiry, privacy policy, and Myanmar reachability. The app must not silently use unknown community servers.

## Cost and safety constraints

No paid hosting, paid API, subscription, or user-supplied secret is part of the project plan. A free server can disappear at any time, and no app can guarantee access on every Myanmar carrier or Wi-Fi network. Community VPN operators may observe connection metadata or traffic; use only endpoints you trust.

## Build target

The current debug build is restricted to `arm64-v8a` to reduce APK size for the target Redmi device. It is not a universal APK.
