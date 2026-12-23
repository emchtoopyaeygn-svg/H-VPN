# H-VPN

An Android VPN client project for Myanmar-focused connectivity experiments.

## Current implementation status

The Android app now has a real WireGuard tunnel path based on the official WireGuard Android tunnel library:

- Import a WireGuard `.conf` file using Android's document picker.
- Validate the file with the WireGuard configuration parser before saving it.
- Store the selected profile in the app's private preferences.
- Request Android VPN consent and bring the tunnel up through WireGuard's Go backend.
- Disconnect through the backend and report success only after the backend call returns.

The imported configuration is stored locally on the device. Treat it as a secret: it contains the private key. Do not share it or commit it to this repository.

**Provider setup is still required.** This implementation does not yet create provider credentials automatically, choose a server, or guarantee that an imported server is reachable. It is not yet verified on a physical Android device.

## Provider research and constraints

The project requires free service with no fixed configuration expiry. A provider may still shut down a server at any time; no third-party volunteer endpoint can be guaranteed permanently online.

- VPNBook's free WireGuard profiles explicitly expire after 7 days, so they are not suitable.
- VPN Gate is free and does not require registration, but its published anti-abuse policy says connection logs are retained for at least three months and volunteer relays retain packet-header logs. It is therefore not selected as the default provider.
- Proton VPN has a free plan without a fixed subscription expiry and supports WireGuard, but downloading a manual WireGuard profile requires signing into a Proton account. This conflicts with the original no-signup preference.
- No provider has yet been selected for automatic integration. The app must not silently use an unknown community server.

## Planned next steps

- Verify this import/connect/disconnect path with CI and then on a physical Android device.
- Select a provider only after its expiry, account requirements, privacy policy, and Myanmar reachability are clear.
- Add Social Boost split tunneling and All Apps mode after a provider configuration is available.
- Add automatic key registration only if a stable, supported provider API is available.

## Cost and safety constraints

No paid hosting, paid API, subscription, or user-supplied secret is part of this project plan. Free connectivity cannot be guaranteed across every Myanmar carrier or Wi-Fi network. Server availability, filtering, and network conditions are outside the app's control.
