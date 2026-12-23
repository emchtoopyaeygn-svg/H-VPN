# H-VPN

An Android VPN client project for Myanmar-focused connectivity experiments.

## Project status

This repository currently contains the Android build scaffold and VPN permission/lifecycle entry point. It is **not yet a functioning VPN client**. The app deliberately does not display a false Connected state or create a dummy tunnel.

## Planned implementation

- One-tap Android VPN permission and connection flow.
- WireGuard tunnel integration with a supported, verifiable provider.
- Social-app split tunneling and an All Apps mode.
- Dark deep-space / liquid-glass interface and connection telemetry.
- GitHub Actions debug APK builds.

## Important provider limitation

A client application cannot create a working VPN server by itself. A working tunnel requires a reachable VPN endpoint and valid peer credentials. The proposed public Cloudflare WARP registration URL is not treated as a guaranteed, supported public API; it must be validated before use. No paid hosting, paid API, subscription, or user-supplied secret is part of this project plan.

Free connectivity cannot be guaranteed across every Myanmar carrier or Wi-Fi network. Server availability, filtering, and network conditions are outside the app's control.

## Build

GitHub Actions runs gradle assembleDebug on pushes, pull requests, and manual dispatch. The debug APK is uploaded as the H-VPN-debug workflow artifact when the build succeeds.
