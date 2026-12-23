# H-VPN

An Android VPN client project for Myanmar-focused connectivity experiments.

## Current implementation

The Android app includes two separate VPN backends:

- **WireGuard:** import a `.conf` file with Android's document picker and connect through the retained WireGuard Go backend.
- **sing-box / libbox 1.14.10:** import VLESS or VMess share links, or an EDtunnel HTTPS subscription URL. The app fetches the subscription, decodes its Base64 share-link list, selects a VLESS TLS + WebSocket endpoint on port 443 when available, generates a sing-box profile, and starts it through an Android foreground `VpnService`.

The libbox Android platform bridge provides TUN setup, protected outbound sockets, interface enumeration and default-network monitoring. Social Boost uses Android per-app VPN routing for the supported social apps; All Apps mode excludes H-VPN itself from its own tunnel.

**Verification status:** the GitHub Actions debug APK build succeeds on branch `feat/initial-android-vpn`. This confirms compilation and packaging only. It does not prove a successful live tunnel, DNS behavior, IP egress, or split-tunnel behavior on a physical phone. Those still require device testing.

## EDtunnel backend setup

H-VPN does not deploy a Worker into a user's Cloudflare account automatically. Deploy and configure the Worker first:

1. Open the official [6Kmfi6HP/EDtunnel repository](https://github.com/6Kmfi6HP/EDtunnel) and use its **Deploy on Worker.dev** quick-deployment option.
2. In the deployed Worker, open **Settings → Variables** and add `UUID` with a newly generated UUID value. Keep the UUID private; do not put it in this repository or send it in chat.
3. Save and deploy the Worker. Its public address will look like `https://YOUR-WORKER.workers.dev`.
4. In H-VPN, choose **IMPORT VLESS / VMESS / EDtunnel**, then paste the private subscription address `https://YOUR-WORKER.workers.dev/sub/YOUR-UUID`.
5. H-VPN downloads and selects a supported VLESS entry. To refresh the selected server list later, import the subscription URL again.

EDtunnel's subscription is a Base64-encoded list containing VLESS and Trojan links. H-VPN currently imports VLESS/VMess only; Trojan-only subscriptions are not supported. The selected EDtunnel entry uses TLS + WebSocket when available. EDtunnel may also need a working `PROXYIP` setting for reliable outbound connectivity; Cloudflare Worker deployment alone does not guarantee that every destination will be reachable from every network.

The subscription URL contains the UUID and should be treated as a private access link. Do not paste it into public issues or share it with untrusted people.

## Privacy and security notes

- Imported configurations contain access credentials and are stored in app-private preferences. Local profile storage is not encrypted yet.
- The app does not silently select an unknown public VPN provider.
- A Cloudflare Worker operator and Cloudflare may process connection metadata; this is not an anonymity service.
- No paid hosting, paid API, or paid subscription is required by the current project plan. Free endpoints can change or stop working at any time.

## Build target

The debug APK is restricted to `arm64-v8a`, matching the target Redmi device. It is not a universal APK. CI builds the debug artifact through GitHub Actions.
