# IRONtab 🛡️

**A hardened, privacy-first Android browser built on WPEWebKit.**

IRONtab replaces Android's standard WebView with the [WPEWebKit](https://wpewebkit.org/) engine — providing multi-process isolation, JIT-disabled JavaScript, and a hardened security architecture designed for users who take their privacy seriously.

---

## Features

### Security Architecture
| Feature | Status | Details |
|---|---|---|
| **WPEWebKit engine** | ✅ | Replaces Android WebView with WebKit |
| **Process isolation** | ✅ | Separate `WPEWebProcess` + `WPENetworkProcess` |
| **JIT disabled** | ✅ | `JSC_useJIT=false` — prevents JIT spray attacks, enables W^X |
| **WebGL blocked** | ✅ | `WEBKIT_DISABLE_WEBGL=1` — no programmable shader exploits |
| **GPU safe rendering** | ✅ | 2D compositing only, runs in isolated child process |
| **HTTPS enforced** | ✅ | Network security config blocks all cleartext traffic |
| **File access blocked** | ✅ | `allowFileAccessFromFileURLs=false` |
| **Screenshot protection** | ✅ | `FLAG_SECURE` — no leaks in recents |
| **Session wipe on exit** | ✅ | Force-kills all child processes on close |
| **DNS-over-HTTPS** | ✅ | Detects Cloudflare DoH — encrypted DNS |

### Privacy
- **Zero tracking** — custom user agent, no fingerprinting APIs
- **Encrypted DNS** — auto-detects Cloudflare 1.1.1.1 Private DNS
- **No persistent state** — all WPE processes killed on exit (zero session data left on device)
- **WebGL disabled** — blocks timing/GPU fingerprinting attacks

### Why WPEWebKit over Android WebView?
Android's stock WebView runs in a **single shared process** with your app — a web exploit can escape directly to the host. WPEWebKit spawns separate child processes for the web renderer and network stack. An RCE exploit is **contained to the child process** with no path to the main app.

---

## Screenshots

> *Browser launches instantly. Security banner shows DNS status.*

---

## Requirements
- Android 12+ (API 31+)
- ARM64 device

---

## Build

### Debug
```bash
./gradlew installDebug
```

### Release
```bash
./gradlew assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk
```

---

## Optional: Encrypted DNS Setup

For maximum DNS privacy, configure Android's **Private DNS**:

1. Go to **Settings → Network → Private DNS**
2. Select **Private DNS Provider Hostname**
3. Enter: `1dot1dot1dot1.cloudflare-dns.com`

IRONtab will display a **green 🛡️ banner** once Cloudflare DNS is detected.

---

## Architecture

```
┌─────────────────────────────────────┐
│         IRONtab (Main Process)       │
│  ┌────────────────────────────────┐ │
│  │     MainActivity / WPEView     │ │
│  └──────────┬─────────────────────┘ │
└─────────────┼───────────────────────┘
              │ IPC (Binder)
   ┌──────────┴──────────┐
   │                     │
┌──▼──────────┐  ┌───────▼──────────┐
│ WPEWebProcess│  │ WPENetworkProcess │
│  (renderer)  │  │  (network stack)  │
│  ISOLATED ✅ │  │   ISOLATED ✅     │
└─────────────┘  └──────────────────┘
```

---

## Security Notes

- **JIT spray mitigated** — JIT compilers are the primary escalation path after a renderer exploit. Disabling JIT forces the interpreter, enabling true W^X (Write XOR Execute) memory policy.
- **WebGL disabled** — attackers use WebGL for timing attacks and GPU buffer exploits. 2D canvas (safe) is still enabled.
- **Process containment** — even if `WPEWebProcess` is fully compromised, it cannot access app data, network credentials, or the host process.

---

## License

MIT License — see [LICENSE](LICENSE)

---

## Acknowledgements

- [WPEWebKit](https://wpewebkit.org/) — WebKit for embedded platforms
- [Guardian Project](https://guardianproject.info/) — Privacy tools for Android
- [Cloudflare 1.1.1.1](https://1.1.1.1/) — Fast, private DNS
