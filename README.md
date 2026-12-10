<div align="center">

<img src="docs/screenshot-dark.png" alt="VPN Hotspot running on Android" width="100%">

# VPN Hotspot

**Share your phone's VPN tunnel with every device on your hotspot.**

One screen, one tap, no tethered-laptop hacks and no per-device VPN clients.

<a href="#-quick-start"><img src="https://img.shields.io/badge/get%20started-2DD4BF?style=for-the-badge&labelColor=0B1020" alt="Get started"></a>
<a href="https://github.com/arman1310600/vpn-hotspot/stargazers"><img src="https://img.shields.io/github/stars/arman1310600/vpn-hotspot?style=for-the-badge&color=FBBF24&labelColor=0B1020" alt="Stars"></a>

<img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white&labelColor=0B1020" alt="Android 8.0+">
<img src="https://img.shields.io/badge/root-Magisk%20%7C%20KernelSU%20%7C%20APatch-FBBF24?labelColor=0B1020" alt="Root required">
<img src="https://img.shields.io/badge/tunnel-WireGuard%20%7C%20OpenVPN%20%7C%20any%20TUN-38BDF8?labelColor=0B1020" alt="Any TUN VPN">
<img src="https://img.shields.io/badge/license-MIT-2DD4BF?labelColor=0B1020" alt="MIT">

</div>

---

> [!IMPORTANT]
> **This app does not hide the VPN.** It is a *networking* tool, not an anti-detection tool.
>
> Every guest device really does leave through your VPN, so the exit IP is the VPN IP and any
> app on the phone can see a VPN transport. There is no TTL spoofing, no Xposed/LSPosed hook,
> no traffic laundering — and there never will be. It is built for people who *want* the tunnel,
> not for people who want to pretend the tunnel is not there.

---

## Why this exists

Turning on a VPN on Android only protects the phone. The moment you enable the hotspot,
your tablet, your laptop and your friend's phone go out over the mobile network again —
plain, unprotected, and often filtered.

**VPN Hotspot** closes that gap. It pushes every guest packet through the active VPN
interface with policy routing, and it forwards guest DNS through the tunnel as well, so
name resolution does not leak to the carrier.

<div align="center">

```
  ┌──────────────┐        ┌──────────────┐        ┌──────────────┐
  │  guest phone │  Wi-Fi │   hotspot    │  rules │   VPN tun    │
  │   laptop     │ ─────► │ ap0/wlan1    │ ─────► │ tun0 / wg0   │ ──► Internet
  └──────────────┘        └──────────────┘        └──────────────┘
          │                       │                       ▲
          └──── DNS :53 ────► DNS proxy :5353 ────────────┘
```

</div>

## Features

| | |
|---|---|
| **:zap: One-tap start** | Finds the hotspot interface, the active VPN and its DNS servers for you. |
| **:globe_with_meridians: DNS through the tunnel** | A tiny proxy on the AP address answers guest DNS over the VPN, so lookups never leak to the carrier. |
| **:shield: IPv6 leak guard** | Guest IPv6 is rejected on purpose; no silent fallback around the tunnel. |
| **:art: Live console** | A readable log of every routing rule, written by the app while it works. |
| **:wrench: Self-healing cleanup** | Rules carry a cleanup script and a stale-rule check; nothing is left behind after a reboot. |
| **:iphone: No AndroidX, no bloat** | About 90 KB, plain Java, zero third-party dependencies. |
| **:lock: Local only** | No analytics, no network calls, no account. Everything happens on-device. |

## Requirements

- **Android 8.0+ (API 26)** device with **root** — Magisk, KernelSU, or APatch.
- An **active VPN** with a TUN interface: WireGuard, OpenVPN, sing-box, v2rayNG in TUN mode,
  Tailscale, or anything else that shows up as `tun0`, `wg0`, `utun`, …
- A working **hotspot / tethering** interface (`ap0`, `wlan1`, `swlan0`, …).

## Quick start

1. Turn the **VPN on** and wait until it is connected.
2. Turn the **hotspot on**.
3. Open VPN Hotspot and press **Refresh** — the app lists the interfaces and pre-selects the
   likely hotspot and the active VPN.
4. Press **Start sharing**. Connect a device and check its public IP: it is the VPN's IP.
5. Press **Stop** when you are done. The app removes every rule it added.

## Build from source

```bash
git clone https://github.com/arman1310600/vpn-hotspot.git
cd vpn-hotspot

# point Gradle at your SDK
echo "sdk.dir=$HOME/Android/Sdk" > local.properties

./gradlew assembleDebug
# -> app/build/outputs/apk/debug/app-debug.apk
```

Requirements: JDK 17, Android SDK 35, Build Tools 35.0.0. No other dependencies.

## How it works

The app keeps a persistent `su` shell and installs a small, reversible routing layer:

1. **Policy routing** — a dedicated routing table (`51820`) holds the guest subnet route
   through the VPN interface, applied with an `ip rule` at preference `5250`.
2. **DNS capture** — guest DNS to port 53 is DNAT-ed to the AP address on port `5353`,
   where `DnsForwarder` answers it with upstream queries bound to the VPN source address.
3. **NAT** — guest traffic is masqueraded out of the VPN interface, so replies come back
   through the tunnel.
4. **Isolation** — forwarding is accepted only from the guest subnet, and guest IPv6 is
   rejected outright.

Every rule is recorded in `/data/local/tmp/vpnhs` together with an uninstall script, so a
crashed app or a reboot can still be cleaned up. The app never touches dnsmasq or the DHCP
lease file, so the hotspot keeps working exactly as your ROM configured it.

## Troubleshooting

| Symptom | Cause | Fix |
|---|---|---|
| The VPN entry is not listed | The VPN is not connected, or it uses a userspace proxy without TUN | Connect the VPN first, then refresh |
| "Interface mismatch" on start | You picked a VPN interface that is no longer active | Refresh and pick the interface marked **VPN** |
| Guests connect but have no internet | The hotspot interface was guessed wrongly | Pick the interface marked **hotspot** manually |
| DNS resolves but pages do not load | Port `5353` is already used by another app | Reboot the phone, or stop the conflicting service |
| Rules left after a crash | The app could not finish cleanup | Press **Cleanup**, or reboot |

## Limitations

- **Root is mandatory.** Without it the app cannot touch routing tables, and it says so
  instead of pretending to work.
- **One VPN at a time.** It routes guests into the VPN that is currently active.
- **No VPN hiding.** See the note at the top. If a service blocks VPN users, this app cannot
  help you — by design.
- **Some ROMs rename interfaces.** If auto-detection misses, choose the interface by hand.
- Not tested against every vendor ROM; issues and logs are welcome.

## Contributing

Pull requests are welcome — especially interface-detection quirks from real devices.
Please open an issue with your ROM, VPN app and the in-app log so the fix can be reproduced.

If this saved you a tethered laptop and a headache, a ⭐ helps other people find it.

## License

[MIT](LICENSE) — do what you want, no warranty.

---

<div dir="rtl" align="right">

## فارسی

**هات‌اسپات VPN** اینترنت گوشی را که از VPN رد می‌شود، به همهٔ دستگاه‌های متصل به
هات‌اسپات می‌دهد؛ بدون نصب کلاینت VPN روی هر دستگاه.

### پیش‌نیازها

- اندروید ۸ به بالا با **Root** (Magisk، KernelSU یا APatch)
- یک VPN فعال با اینترفیس TUN (WireGuard، OpenVPN، sing-box، v2rayNG در حالت TUN و…)
- هات‌اسپات روشن

### طرز استفاده

۱. VPN را روشن و متصل کن.
۲. هات‌اسپات را روشن کن.
۳. برنامه را باز کن و **به‌روزرسانی** را بزن؛ اینترفیس‌ها خودکار پیدا می‌شوند.
۴. **شروع اشتراک** را بزن. IP دستگاه مهمان همان IP تونل VPN می‌شود.
۵. در پایان **توقف و پاک‌سازی** را بزن؛ همهٔ قواعد حذف می‌شوند.

### نکتهٔ مهم

این برنامه VPN را پنهان **نمی‌کند**. ترافیک مهمان‌ها واقعاً از تونل خارج می‌شود، پس IP خروجی
همان IP سرویس VPN است و سرویس‌های مقصد می‌توانند VPN را تشخیص دهند. هیچ ترفندی برای
دور زدن تشخیص VPN (مثل تغییر TTL، هوک Xposed یا شست‌وشوی IP) در این پروژه وجود ندارد و
اضافه هم نخواهد شد. اگر هدف دور زدن محدودیت سرویسی است که VPN را می‌بندد، این ابزار
مناسب شما نیست.

</div>
