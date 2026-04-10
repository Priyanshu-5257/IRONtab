## 1. Problem Statement

### The Threat: Every Link Is a Potential Weapon

Modern communication apps — WhatsApp, Telegram, SMS, Email — are primary delivery vectors for malicious links. These links exploit a fundamental assumption: that the browser opening them is a trusted, sandboxed environment.

That assumption is wrong.

### Why Existing Browsers Fail

Current mobile browsers (Chrome, Samsung Internet, Firefox) run as standard applications within the Android user namespace. While they employ software sandboxing internally (Chrome's multi-process renderer, Firefox's content process), they share the **same Linux kernel** as the host operating system.

This creates several attack surfaces:

**Kernel-level exploits.** A sophisticated zero-click or zero-day exploit can escape the browser's software sandbox and compromise the host kernel directly. Once the kernel is compromised, no application-level protection means anything — the attacker owns the device.

**Data persistence.** Incognito and private modes only prevent history from being written to disk. They do not prevent in-memory artifacts, kernel cache residue, or timing-based side-channel data from leaking across sessions.

**Sensor and identifier access.** Standard browsers have access — even passively — to device fingerprinting vectors: network interface MAC addresses, screen dimensions, available fonts, WebGL renderer strings, and battery state. A well-crafted page can silently fingerprint a device without any user interaction.

**No isolation between sessions.** A malicious script that runs in tab A can — through shared kernel state, timing attacks, or renderer bugs — influence the behavior of tab B or leak information across sessions.

### The Gap in the Market

Existing "secure browser" products address this with:
- VPN integration (hides IP, doesn't isolate execution)
- Ad/tracker blocking (reduces fingerprint surface, doesn't sandbox code)
- Private DNS (prevents DNS leaks, doesn't contain exploits)

None of these move the security boundary. They are cosmetic improvements on a fundamentally permeable architecture.

### The Specific Use Case IronTab Solves

IronTab is not a general-purpose browser. It is a **link inspection tool**: when a user receives a suspicious URL in any app, they open it through IronTab. The page is fetched, rendered, and inspected inside a tightly jailed process. When the user closes it, everything — cookies, cache, scripts, any malicious payload that executed — is destroyed at the kernel level.

This addresses the most common real-world threat: **a malicious link delivered through a trusted communication channel**.

---

## 2. Why Existing Solutions Don't Scale

### The Hardware Hypervisor Approach (Rejected)

The most robust isolation would use Android's Virtualization Framework (AVF) and pKVM (Protected KVM hypervisor) — introduced in Android 13/14 — to run the browser inside a hardware-isolated Protected Virtual Machine (pVM). Memory would be encrypted and invisible to the host kernel.

**Why this was rejected:**

pKVM is not a mandatory Android API. It is a Google/AOSP feature that OEMs are not required to implement. Samsung, Xiaomi, Oppo, Vivo, and most mid-range manufacturers ship modified kernels that do not support AVF. In practice, pKVM-based isolation covers roughly 15–20% of active Android devices — almost exclusively Pixel phones with Tensor chipsets.

A security tool that only works on 1-in-5 devices is not a security tool. It is a product for enthusiasts.

**The constraint we designed around:**

IronTab must work on **any Android device running Android 8.0 (API 26) or higher**, with no root access, no special chipset, and no OEM cooperation. The security model must be built entirely from primitives guaranteed by the Linux kernel itself.

---

## 3. The IronTab Architecture

### Core Principle

Instead of virtualizing hardware (hypervisor approach), IronTab **virtualizes the Linux userspace** — creating an environment so restricted at the kernel boundary that even full compromise of the browser engine cannot reach anything meaningful on the host.

The security boundary moves from "this app is sandboxed by Android" to "this process cannot make any syscall that would damage the host, even if it wanted to."

### High-Level Stack

```
┌─────────────────────────────────────────────┐
│           Host Android App (Kotlin)          │
│   Intent handler · Display surface · UI     │
├─────────────────────────────────────────────┤
│          Binder Isolation Gateway            │
│   One audited channel · Pixels in only      │
│   Touch coordinates out only                │
├─────────────────────────────────────────────┤
│          Renderer Prison Process             │
│  ┌───────────────────────────────────────┐  │
│  │   seccomp-bpf — 28 syscalls allowed   │  │
│  │   All 7 Linux namespaces active       │  │
│  │   SELinux custom enforcing domain     │  │
│  │   Clean fd table at exec              │  │
│  │   tmpfs root — no real filesystem     │  │
│  │                                       │  │
│  │         WebView / Chromium            │  │
│  └───────────────────────────────────────┘  │
├─────────────────────────────────────────────┤
│         Network Isolation Layer              │
│   Separate net namespace · tun0 only        │
│   Bundled Tor process (separate jail)       │
├─────────────────────────────────────────────┤
│      Android Linux Kernel (universal)        │
│      Required: Linux 3.8+ = Android 5.0+    │
└─────────────────────────────────────────────┘
```

---

## 4. Layer-by-Layer Design

### Layer 1 — Linux Namespace Jail

This is the architectural foundation. All seven Linux namespaces are activated simultaneously using the **user namespace unshare trick** — achievable without root on any kernel 3.8+, covering Android 5.0 and above.

| Namespace | What it isolates | Effect |
|-----------|-----------------|--------|
| **User** | UID/GID mapping | Process thinks it is root inside the jail; kernel sees an unprivileged UID. Unlocks all other namespaces without real root. |
| **PID** | Process table | Browser cannot see, signal, or discover any host process. `ps` returns only itself. |
| **Mount** | Filesystem view | Browser gets a synthetic `tmpfs` root. Only `/proc`, `/dev/null`, and `/dev/urandom` are exposed. No `/sdcard`, no `/data`, no contact databases, no photos. |
| **Network** | Network stack | Completely separate network interfaces. Host Wi-Fi, Bluetooth, and LAN are invisible. Only `localhost` and one controlled `tun0` tunnel exit exist. |
| **IPC** | System V IPC | Separate shared memory space. No shared memory with host. |
| **UTS** | Hostname | Separate hostname prevents device name fingerprinting. |
| **Cgroup** | Resource view | Isolated resource accounting. |

The mount namespace deserves emphasis: the browser process cannot read a file that does not exist in its filesystem. There is no path — no symlink, no `/proc/self/root` trick, no bind mount — that reaches the host's real filesystem. The attack surface for data exfiltration is structurally zero.

### Layer 2 — seccomp-bpf Syscall Whitelist

Rather than blocking dangerous syscalls (a losing, ever-expanding list), IronTab whitelists only the syscalls the browser engine actually needs to render a webpage. Everything else kills the process immediately with `SIGSYS`.

**Allowed syscalls (~28 total):**

```
read          write         openat        close
fstat         mmap          mprotect      munmap
brk           madvise       rt_sigaction  rt_sigreturn
futex         clock_gettime getrandom     exit_group
recvmsg       sendmsg       epoll_wait    epoll_ctl
epoll_create1 socket*       connect*      ioctl†
pipe2         eventfd2      tgkill        restart_syscall

* AF_UNIX only — no raw socket access
† Limited to specific FIFO/terminal ioctls only
```

**What this blocks:**

- `ptrace` — cannot inspect or control other processes
- `process_vm_readv` / `process_vm_writev` — cannot read host process memory
- `perf_event_open` — blocks timing-based side-channel attacks
- `kexec_load` — cannot replace the running kernel
- `mount` / `umount2` — cannot modify the filesystem view
- `setuid` / `setgid` — cannot escalate privileges
- `init_module` — cannot load kernel modules

A kernel exploit that requires a syscall not on this whitelist is neutralized before it executes. The BPF filter runs in kernel space before the syscall handler — there is no userspace bypass.

### Layer 3 — Binder Isolation Gateway

The renderer prison process has **zero direct Binder access**. It cannot call `ActivityManager`, `PackageManager`, `TelephonyManager`, `LocationManager`, or any Android system service.

All communication is mediated by a single Gateway Service running in the host app:

**From host → renderer (setup only):**
- The target URL (passed as a constructor argument at process creation, not live IPC)
- A single file descriptor for the `tun0` network interface

**From renderer → host (runtime only):**
- Pixel buffer frames (rendered page content)
- Scroll position (integer pair)

**Never passed in either direction:**
- File descriptors to real filesystem paths
- Binder tokens or handles
- Android content URIs
- Clipboard data
- Sensor readings

The Gateway is the narrowest possible interface — a one-way pixel stream out, a URL string in. Every byte that crosses this boundary is explicitly validated.

### Layer 4 — Network Isolation

The renderer process lives inside its own network namespace. Its only exit to the internet is through a `tun0` interface created by the host and passed in as a single fd before jailing begins.

That `tun0` connects to a **bundled Tor binary** running in its own separate isolation jail — a distinct process from the renderer, with its own seccomp policy and namespace set.

```
Renderer (isolated net namespace)
    ↓  tun0 file descriptor only
Tor Process (separate seccomp jail)
    ↓  Tor circuit
Internet
```

**Why two separate jails?** If the renderer is fully compromised, it still cannot reconfigure the Tor circuit, choose exit nodes, or disable anonymization — because the Tor process is a completely separate jailed process it cannot signal or communicate with except through the pre-established tunnel.

The host network stack never sees raw HTTP(S) traffic from the browser. All requests exit as encrypted Tor cells.

### Layer 5 — Display (One-Way Pixel Mirror)

The renderer draws to an anonymous shared memory buffer (`memfd_create` / Android `ashmem`). The host reads pixel data from this buffer and composites it onto a `SurfaceView`.

Key properties of this design:

**One-directional.** The host reads pixels. It cannot inject drawing commands, modify the renderer's canvas state, or intercept GPU operations. The channel carries rasterized pixel values — nothing executable.

**Secure surface.** The `SurfaceView` is created with `setSecure(true)`, flagging it as protected content. Android's compositor prevents any other app — including malicious background apps — from screenshotting or screen-recording this surface.

**Touch events are sanitized.** The host captures touch events as `(x, y, action)` coordinate tuples and injects them into the renderer's input queue via a dedicated fd. No Binder, no reflection. The renderer cannot inject synthetic touch events back into the host.

---

## 5. Lifecycle of a Link

```
1. User taps a URL in WhatsApp / Telegram / SMS
        ↓
2. Android Intent system offers IronTab as handler
        ↓
3. Host app receives URL string
        ↓
4. Host creates:
   - memfd pixel buffer
   - tun0 network interface (routed to Tor jail)
   - seccomp BPF filter bytecode
   - mount namespace tmpfs root
        ↓
5. Host forks renderer process with:
   - All 7 namespaces activated
   - seccomp filter installed (before any browser code runs)
   - Clean fd table (only pixel buffer fd + tun0 fd passed)
   - URL passed as argv[1]
        ↓
6. Renderer boots, loads browser engine, fetches URL via Tor
        ↓
7. Page renders to pixel buffer
        ↓
8. Host composites pixels to SurfaceView — user sees the page
        ↓
9. User closes the session
        ↓
10. Host sends SIGKILL to renderer PID
    ↓
11. Linux kernel reclaims all memory
    (tmpfs root, pixel buffer, network namespace — all destroyed)
        ↓
12. Zero persistence. No cookies. No cache. No malicious payload.
```

---

## 6. Security Analysis

### What IronTab Defeats

| Attack Vector | Mechanism | Outcome |
|---------------|-----------|---------|
| Browser RCE (arbitrary code execution) | Attacker code runs inside the renderer jail | No useful syscalls available. Cannot reach host. |
| Kernel exploit via browser | Exploit requires a syscall not in the whitelist | seccomp kills process with SIGSYS before syscall executes |
| Data exfiltration (contacts, photos, SMS) | Attacker tries to read `/data` or `/sdcard` | Mount namespace has no real filesystem. Nothing exists to read. |
| Network fingerprinting / IP leak | Page makes direct network requests | All traffic exits through Tor. Host interface is invisible. |
| Process discovery / signal injection | Attacker calls `kill()` on host PIDs | PID namespace: host process table does not exist from renderer's view |
| Device identifier fingerprinting | Page reads hostname, network interfaces | UTS + user namespace present fake values |
| Screenshot by background app | Malicious app tries to capture the screen | `SurfaceView.setSecure(true)` blocks compositor-level capture |
| Session persistence / tracking | Attacker writes cookies, cache, local storage | tmpfs root is destroyed on process exit. Nothing survives. |
| Cross-session correlation | Attacker plants a timing artifact | Each session is a fresh process with a fresh Tor circuit |

### What IronTab Does Not Defeat

Honesty in a security design document is not optional. IronTab has real limits:

**Namespace escape via kernel 0-day.** A sufficiently sophisticated exploit can break out of user namespaces at the kernel level. IronTab mitigates this with seccomp (reduces available attack surface dramatically) but cannot eliminate it. This is an inherent property of software-only isolation.

**Shared CPU cache side-channels.** Spectre and Meltdown-class attacks operate on shared hardware — CPU cache, branch predictor, memory bus timing. No kernel namespace provides isolation from these. Mitigating them requires hardware or hypervisor-level separation.

**Compromised host app.** If the Kotlin wrapper itself is malicious or compromised (e.g., via a supply-chain attack on a dependency), the entire model breaks. The host controls the jail. This is true of any architecture without hardware memory encryption.

**Social engineering.** IronTab cannot prevent a user from voluntarily entering their credentials into a convincing phishing page. It isolates the execution environment; it does not make the user skeptical.

---

## 7. Comparison to Alternatives

| Approach | Device Coverage | Security Boundary | Persistence | Tor Routing |
|----------|----------------|-------------------|-------------|-------------|
| Chrome Incognito | 100% | Software sandbox (shared kernel) | Partial | No |
| Firefox Focus | 100% | Software sandbox (shared kernel) | Good | No |
| pKVM / AVF (original design) | ~15–20% | Hardware hypervisor | Complete | Possible |
| **IronTab** | **~98% (Android 8.0+)** | **Kernel namespace + seccomp** | **Complete** | **Yes** |

---

## 8. Implementation Plan

### Phase 1 — Proof of Concept (Months 1–3)

Goals: prove the namespace + seccomp model works on a real Android device.

- Native binary in **C / Rust** (NDK) that activates all 7 namespaces and installs the seccomp filter
- WebView rendered inside the jail writing to `memfd` pixel buffer
- Host app composites pixels to `SurfaceView`
- No Tor yet — HTTP proxy for initial testing
- Target: Samsung Galaxy A-series (Exynos), Redmi Note (Snapdragon) — mid-range generic devices

Deliverable: a working jailed WebView that renders a page and is killed cleanly.

### Phase 2 — Network Hardening (Months 4–5)

Goals: full Tor integration, dual-process isolation.

- Bundle `tor` binary for `arm64-v8a` and `armeabi-v7a`
- Implement separate Tor jail (own seccomp + namespace)
- Implement `tun0` handoff between host, Tor process, and renderer
- Validate: Tor circuits are fresh per session, renderer cannot modify routing

Deliverable: all traffic exits through Tor with no IP leak.

### Phase 3 — Hardening and Audit (Months 6–8)

Goals: close remaining attack surfaces, prepare for public release.

- Fuzz the Binder Gateway with `AFL++` targeting the pixel buffer parsing path
- Write the seccomp policy using `libseccomp` (human-readable policy → BPF bytecode)
- Audit fd table at `exec` time — verify no unintended descriptors are inherited
- Audit the mount namespace setup — verify no real filesystem path is reachable
- SELinux policy for the renderer domain — written, reviewed, and enforced
- Publish the seccomp policy and mount namespace configuration publicly for independent review

Deliverable: hardened, auditable release candidate.

---

## 9. Tech Stack

| Component | Technology | Rationale |
|-----------|-----------|-----------|
| Host wrapper | Kotlin + Jetpack Compose | Standard Android development, minimal attack surface |
| Jail setup binary | Rust (NDK) | Memory safety, no undefined behavior in security-critical code |
| seccomp policy | libseccomp → BPF | Human-readable, auditable, compiled to kernel BPF bytecode |
| Browser engine | Android System WebView | Ships on every Android device, no additional binary size |
| Pixel buffer | `memfd_create` / ashmem | Anonymous, kernel-managed, destroyed on process exit |
| Display | Android `SurfaceView` (secure) | Prevents screen capture by other apps |
| Anonymization | Bundled `tor` binary | ARM64 + ARM32 builds, separate process jail |
| Network tunnel | `tun0` via Linux TUN/TAP | Standard, well-understood, no OEM-specific APIs |

---

## 10. Open Questions for Future Work

**Memory pressure management.** The renderer process + Tor process together consume 150–400 MB. On 3 GB devices, this is manageable for a single-session tool. If multiple sessions are needed, a memory ballooning strategy is required.

**Cold start time.** Namespace setup and Tor circuit establishment together take 800ms–2s. For a link inspection tool this is acceptable; for any future general browsing use case it would need pre-warming.

**WebView vs. standalone Chromium.** Android System WebView is convenient but its sandbox configuration is controlled by Google. A fully custom Chromium build would allow tighter control of the renderer's internal sandbox. This is a significant engineering investment justified only after the namespace model is proven.

**Formal verification of the seccomp policy.** The BPF filter is security-critical. Tools like `bpf-validate` or formal methods applied to the filter bytecode would increase confidence that no dangerous syscall is accidentally permitted.
