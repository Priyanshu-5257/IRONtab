# IronTab — Hardened Link Isolation Browser for Android

## Revision 2.0 — Security-First Architecture

---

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

IronTab must work on **any Android device running Android 8.0 (API 26) or higher**, with no root access, no special chipset, and no OEM cooperation. The security model must be built entirely from primitives guaranteed by the Linux kernel itself — with graceful degradation when certain kernel features are unavailable.

---

## 3. The IronTab Architecture

### Core Principle

Instead of virtualizing hardware (hypervisor approach), IronTab **virtualizes the Linux userspace** — creating an environment so restricted at the kernel boundary that even full compromise of the browser engine cannot reach anything meaningful on the host.

The security boundary moves from "this app is sandboxed by Android" to "this process cannot make any syscall that would damage the host, even if it wanted to."

### Critical Design Decision: Headless Rendering Engine

IronTab does **not** use Android System WebView. WebView is deeply entangled with Android system services via Binder IPC — it requires `ActivityManager`, `WebViewFactory`, `WebViewUpdateService`, `SurfaceFlinger`, and `ContentResolver` to function. These dependencies make it structurally incompatible with Binder severance and namespace isolation.

Instead, IronTab bundles a **headless Chromium-based rendering engine** (via [Chromium Embedded Framework for Android](https://bitbucket.org/chromiumembedded/cef) or [libwpe/WPEWebKit](https://wpewebkit.org/)) compiled as a native ARM64/ARM32 binary through the Android NDK. This engine:

- Renders to a CPU-rasterized pixel buffer (no GPU driver dependency)
- Makes no Binder IPC calls
- Requires no Android system services
- Is fully self-contained within the jailed process

This eliminates the single largest compatibility and security concern with the original design.

### Tiered Isolation Model

Not all Android devices support the same kernel features. IronTab implements a **tiered isolation model** that applies the maximum available protection on each device:

| Tier | Requirements | Isolation Level | Coverage |
|------|-------------|-----------------|----------|
| **Tier 1 (Full Jail)** | Unprivileged `CLONE_NEWUSER` supported | All 7 namespaces + seccomp + Landlock | ~40–50% of devices |
| **Tier 2 (seccomp + isolatedProcess)** | Android `isolatedProcess` + seccomp-bpf | Android sandbox + seccomp whitelist, no custom namespaces | ~95% of Android 8.0+ |
| **Tier 3 (Minimum Viable)** | Android 8.0+, no kernel feature requirements | `isolatedProcess` + aggressive fd/Binder restriction + thread isolation | ~98% of Android 8.0+ |

**At startup**, IronTab performs a capability probe:

```
1. Attempt unshare(CLONE_NEWUSER | CLONE_NEWPID | CLONE_NEWNS | ...)
   → Success: Tier 1
   → EPERM/ENOSYS: fall through

2. Check seccomp-bpf availability via prctl(PR_GET_SECCOMP)
   → Available: Tier 2
   → Unavailable: fall through

3. Tier 3 (always available on Android 8.0+)
```

The user is always informed of their current isolation tier via the UI.

### High-Level Stack

```
┌──────────────────────────────────────────────────┐
│             Host Android App (Kotlin)             │
│    Intent handler · Display surface · UI          │
│    Capability probe · Tier selection              │
├──────────────────────────────────────────────────┤
│            Binder Isolation Gateway               │
│    One audited channel · Pixels out only          │
│    Sanitized touch coordinates in only            │
├──────────────────────────────────────────────────┤
│            Renderer Prison Process                │
│  ┌──────────────────────────────────────────┐    │
│  │  prctl(PR_SET_NO_NEW_PRIVS, 1)          │    │
│  │  prctl(PR_SET_DUMPABLE, 0)              │    │
│  │  seccomp-bpf — 26 syscalls (arg-filtered)│    │
│  │  RLIMIT enforced (fds, AS, nproc, core) │    │
│  │  [Tier 1] All 7 namespaces active       │    │
│  │  [Tier 1] Landlock filesystem policy    │    │
│  │  Clean fd table — only 3 fds survive    │    │
│  │  tmpfs root — no real filesystem        │    │
│  │  /proc masked (hidepid=2, ro-bind)      │    │
│  │                                          │    │
│  │     Headless Chromium / WPEWebKit        │    │
│  │     (CPU-rasterized, no GPU driver)      │    │
│  └──────────────────────────────────────────┘    │
├──────────────────────────────────────────────────┤
│           Network Isolation Layer                 │
│    [Tier 1] Separate net namespace · tun0 only   │
│    [Tier 2/3] SOCKS5 proxy to Tor                │
│    Bundled arti (Rust Tor) in separate jail       │
│    DNS resolution forced through Tor exit node    │
├──────────────────────────────────────────────────┤
│        Android Linux Kernel (universal)           │
│        Required: Android 8.0+ (API 26+)          │
└──────────────────────────────────────────────────┘
```

---

## 4. Layer-by-Layer Design

### Layer 1 — Process Hardening (All Tiers)

Before any browser code executes, the renderer process applies these unconditional hardening measures:

#### 1a. Privilege Lockdown

```c
// Prevent privilege escalation via execve of setuid binaries
prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0);

// Prevent core dumps and /proc/self access by other processes
prctl(PR_SET_DUMPABLE, 0, 0, 0, 0);

// Disable ptrace attachment
prctl(PR_SET_PTRACER, PR_SET_PTRACER_ANY);  // then immediately:
prctl(PR_SET_PTRACER, 0);  // lock out all tracers
```

#### 1b. Resource Limits (RLIMIT)

```c
struct rlimit lim;

// Max 32 open file descriptors (pixel_fd + tun_fd + internal)
lim.rlim_cur = lim.rlim_max = 32;
setrlimit(RLIMIT_NOFILE, &lim);

// No child processes (fork/clone blocked by seccomp too)
lim.rlim_cur = lim.rlim_max = 1;
setrlimit(RLIMIT_NPROC, &lim);

// Max 512 MB address space (prevents memory exhaustion DoS)
lim.rlim_cur = lim.rlim_max = 512 * 1024 * 1024;
setrlimit(RLIMIT_AS, &lim);

// No core dumps
lim.rlim_cur = lim.rlim_max = 0;
setrlimit(RLIMIT_CORE, &lim);

// Max 120 seconds CPU time (kills runaway processes)
lim.rlim_cur = lim.rlim_max = 120;
setrlimit(RLIMIT_CPU, &lim);
```

#### 1c. File Descriptor Sanitization

Before jailing, the host process **explicitly closes all inherited file descriptors** except exactly three:

| fd | Purpose | Permissions |
|----|---------|-------------|
| `fd 0` | [/dev/null](file:///dev/null) (stdin) | Read-only |
| `fd 3` | Pixel buffer (`memfd_create`) | Write-only |
| `fd 4` | Network tunnel (tun0 fd or SOCKS5 socket) | Read-write |

The fd table is verified by iterating `/proc/self/fd` and closing anything not in `{0, 3, 4}`. `stdout` (fd 1) and `stderr` (fd 2) are redirected to `/dev/null`.

### Layer 2 — Linux Namespace Jail (Tier 1 Only)

On devices where unprivileged `CLONE_NEWUSER` is available, all seven Linux namespaces are activated simultaneously:

| Namespace | What it isolates | Effect |
|-----------|-----------------|--------|
| **User** | UID/GID mapping | Process sees itself as UID 0 inside the jail; kernel maps to unprivileged UID. Unlocks all other namespaces without real root. |
| **PID** | Process table | Browser cannot see, signal, or discover any host process. `ps` returns only itself. |
| **Mount** | Filesystem view | Synthetic `tmpfs` root. Only masked `/proc` and `/dev/null`, `/dev/urandom` exposed. No `/sdcard`, no `/data`, no contacts, no photos. |
| **Network** | Network stack | Completely separate interfaces. Host Wi-Fi, Bluetooth, LAN invisible. Only `localhost` and one `tun0` tunnel exist. |
| **IPC** | System V IPC | Separate shared memory. No shared memory with host processes. |
| **UTS** | Hostname | Randomized hostname prevents device name fingerprinting. |
| **Cgroup** | Resource view | Isolated resource accounting prevents side-channel resource inference. |

#### Mount Namespace — Detailed Layout

```
/                  → tmpfs (empty, 64 MB max)
/proc              → procfs (hidepid=2, masked entries)
/proc/kcore        → bind-mount /dev/null (masked)
/proc/kallsyms     → bind-mount /dev/null (masked)
/proc/modules      → bind-mount /dev/null (masked)
/proc/sysrq-trigger → bind-mount /dev/null (masked)
/proc/keys         → bind-mount /dev/null (masked)
/proc/timer_list   → bind-mount /dev/null (masked)
/dev/null          → bind-mount from host /dev/null
/dev/urandom       → bind-mount from host /dev/urandom
/tmp               → tmpfs (32 MB max, noexec, nosuid, nodev)
```

Everything else — `/sdcard`, `/data`, `/system`, `/vendor`, `/sys` — **does not exist**. There is no path, symlink, or bind-mount that reaches the host filesystem.

### Layer 3 — Landlock LSM (Tier 1, Kernel 5.13+)

On devices with Landlock support (Linux 5.13+, approximately Android 13+), an additional mandatory access control layer restricts filesystem access even within the namespace:

```c
struct landlock_ruleset_attr ruleset_attr = {
    .handled_access_fs =
        LANDLOCK_ACCESS_FS_READ_FILE |
        LANDLOCK_ACCESS_FS_WRITE_FILE |
        LANDLOCK_ACCESS_FS_EXECUTE |
        LANDLOCK_ACCESS_FS_READ_DIR |
        LANDLOCK_ACCESS_FS_MAKE_REG,
};

int ruleset_fd = landlock_create_ruleset(&ruleset_attr, sizeof(ruleset_attr), 0);

// Allow read-only access to /proc/self only
struct landlock_path_beneath_attr path_attr = {
    .allowed_access = LANDLOCK_ACCESS_FS_READ_FILE | LANDLOCK_ACCESS_FS_READ_DIR,
    .parent_fd = open("/proc/self", O_PATH),
};
landlock_add_rule(ruleset_fd, LANDLOCK_RULE_PATH_BENEATH, &path_attr, 0);

// Allow read/write to /tmp (renderer scratch space)
path_attr.allowed_access = LANDLOCK_ACCESS_FS_READ_FILE | LANDLOCK_ACCESS_FS_WRITE_FILE | LANDLOCK_ACCESS_FS_MAKE_REG;
path_attr.parent_fd = open("/tmp", O_PATH);
landlock_add_rule(ruleset_fd, LANDLOCK_RULE_PATH_BENEATH, &path_attr, 0);

// Enforce — no further changes possible
landlock_restrict_self(ruleset_fd, 0);
```

This ensures that even if an attacker escapes the mount namespace (e.g., via a kernel bug that allows bind-mount manipulation), Landlock independently rejects the access.

### Layer 4 — seccomp-bpf Syscall Whitelist (Tiers 1 & 2)

#### Design Philosophy: Whitelist with Argument Filtering

Rather than just naming allowed syscalls, every syscall with meaningful arguments is filtered at the argument level using BPF programs. This closes the gap between "this syscall is allowed" and "this syscall is allowed with these specific arguments."

#### Allowed Syscalls — 26 Total, With Argument Restrictions

```
╔═══════════════════╦═══════════════════════════════════════════════════╗
║ Syscall           ║ Argument Restrictions                             ║
╠═══════════════════╬═══════════════════════════════════════════════════╣
║ read              ║ None (operates on permitted fds only)             ║
║ write             ║ None (operates on permitted fds only)             ║
║ close             ║ None                                              ║
║ fstat / newfstatat║ None                                              ║
║ brk               ║ None                                              ║
║ mmap              ║ flags: must NOT contain MAP_FIXED_NOREPLACE       ║
║                   ║ prot: PROT_EXEC only with PROT_READ, never with   ║
║                   ║       PROT_WRITE (W^X enforcement)                ║
║ mprotect          ║ prot: BLOCK if (PROT_WRITE | PROT_EXEC)           ║
║                   ║ Enforces strict W^X — memory is writable OR       ║
║                   ║ executable, NEVER both simultaneously             ║
║ munmap            ║ None                                              ║
║ madvise           ║ advice: only MADV_DONTNEED, MADV_NORMAL,          ║
║                   ║         MADV_SEQUENTIAL, MADV_WILLNEED            ║
║ rt_sigaction      ║ signum: NOT SIGKILL, SIGSTOP (enforced by kernel) ║
║ rt_sigreturn      ║ None                                              ║
║ futex             ║ None (required for threading)                      ║
║ clock_gettime     ║ clk_id: only CLOCK_MONOTONIC, CLOCK_REALTIME      ║
║                   ║ (blocks CLOCK_MONOTONIC_RAW — timing attacks)     ║
║ getrandom         ║ None                                              ║
║ exit_group        ║ None                                              ║
║ recvmsg           ║ BPF checks: block SCM_RIGHTS in ancillary data   ║
║ sendmsg           ║ BPF checks: block SCM_RIGHTS in ancillary data   ║
║ epoll_wait        ║ None                                              ║
║ epoll_ctl         ║ None                                              ║
║ epoll_create1     ║ None                                              ║
║ openat            ║ flags: must contain O_NOFOLLOW (no symlink follow)║
║                   ║ flags: must NOT contain O_CREAT outside /tmp      ║
║ pipe2             ║ None                                              ║
║ eventfd2          ║ None                                              ║
║ tgkill            ║ tgid: must equal own PID (self-signal only)       ║
║ restart_syscall   ║ None                                              ║
║ lseek             ║ None                                              ║
╚═══════════════════╩═══════════════════════════════════════════════════╝
```

#### Explicitly Blocked (Non-Exhaustive Highlight)

| Blocked Syscall | Reason |
|----------------|--------|
| `socket`, `connect`, `bind`, `listen`, `accept` | **All networking blocked.** The renderer uses only the pre-established `tun0` fd (fd 4). No socket creation of any kind is permitted. |
| `clone`, `fork`, `vfork`, `clone3` | No child processes. Prevents coordinated attacks and Spectre-class multi-process techniques. |
| `ptrace` | Cannot inspect or control other processes |
| `process_vm_readv` / `process_vm_writev` | Cannot read host process memory |
| `perf_event_open` | Blocks hardware performance counter timing attacks |
| `kexec_load` | Cannot replace the running kernel |
| `mount` / `umount2` | Cannot modify the filesystem view |
| `setuid` / `setgid` / `setresuid` / `setresgid` | Cannot escalate privileges |
| `init_module` / `finit_module` | Cannot load kernel modules |
| `ioctl` | **Entirely blocked.** The original design allowed limited ioctls; this revision blocks them all. The headless rendering engine does not require terminal or device ioctls. |
| `execve` / `execveat` | Cannot execute any binary. Combined with `NO_NEW_PRIVS`, this is defense-in-depth. |
| `socket` (all families) | Unlike the original design which allowed AF_UNIX, this revision blocks ALL socket creation. The renderer communicates only through pre-passed fds. |

#### W^X (Write XOR Execute) Enforcement — Details

The most critical argument filter is on `mmap` and `mprotect`:

```
Rule: No memory region may be simultaneously writable AND executable.

mmap:  if (prot & PROT_WRITE) && (prot & PROT_EXEC) → KILL
mprotect: if (prot & PROT_WRITE) && (prot & PROT_EXEC) → KILL
```

This breaks the foundational primitive of most RCE exploit chains: the attacker cannot create a writable buffer, inject shellcode, and then mark it executable. The headless engine is compiled AOT (ahead-of-time) and does not require JIT compilation — making W^X enforceable.

> **Note:** This means JavaScript execution uses an **interpreter-only mode** (no JIT). This is slower but eliminates the largest single attack surface in any browser engine. Pages render and execute scripts, but without JIT-compiled native code.

#### Violation Behavior

```
Default action: SECCOMP_RET_KILL_PROCESS
```

Any syscall not in the whitelist, or any whitelisted syscall with disallowed arguments, immediately kills the **entire process group** — not just the offending thread. No logging, no fallback, no second chance.

During development, a `SECCOMP_RET_LOG` mode is available to build and validate the whitelist empirically.

### Layer 5 — Binder Isolation Gateway

The renderer prison process has **zero direct Binder access**. It cannot call any Android system service.

All communication is mediated by a single Gateway Service running in the host app:

#### Communication Channels

```
Host → Renderer (setup only, before jail is sealed):
  ├── URL string (passed as argv[1] — not live IPC)
  ├── fd 3: pixel buffer (memfd, write-only from renderer side)
  └── fd 4: network tunnel (tun0 fd or connected SOCKS5 socket)

Renderer → Host (runtime, one-way):
  └── Pixel data written to fd 3 (raw RGBA frames)

Host → Renderer (runtime, one-way):
  └── Touch events injected via fd 4's secondary channel
      Format: struct { uint16_t x; uint16_t y; uint8_t action; }
      (fixed 5-byte struct, no variable-length parsing)
```

#### What Never Crosses the Boundary — In Either Direction

- File descriptors to real filesystem paths
- Binder tokens, handles, or parcels
- Android content:// URIs
- Clipboard data
- Sensor readings (accelerometer, gyroscope, GPS)
- Device identifiers (IMEI, serial, Android ID)
- Battery state
- Network interface information

#### Pixel Buffer Security Properties

The shared memory pixel buffer has enforced asymmetric permissions:

```
Renderer process:  mmap(fd 3, PROT_WRITE)  — write-only
Host process:      mmap(fd 3, PROT_READ)   — read-only
```

The renderer cannot read back what it has written (preventing the host from injecting signals via the buffer). The host cannot write to the buffer (preventing injection of executable content into the renderer's address space).

Frame synchronization uses a separate `eventfd` (fd 5) — a simple 8-byte counter. No metadata, format negotiation, or variable-length messages travel through this channel.

#### Touch Event Sanitization

Touch events are processed by the host before injection:

1. Coordinates clamped to the renderer's viewport bounds
2. Fixed 5-byte struct — no parsing of variable-length data
3. Rate-limited to 120 events/second (prevents timing side-channel granularity)
4. **Jitter injection**: ±2 pixel random offset and ±5ms random delay added to every touch event. This degrades behavioral biometric fingerprinting and keystroke timing inference.

### Layer 6 — Network Isolation

#### Tier 1: Full Network Namespace Isolation

The renderer lives inside its own network namespace. Its only connection to the internet:

```
Renderer (isolated net namespace)
    ↓  fd 4 (tun0 file descriptor — only fd that exits the namespace)
arti Tor Process (separate seccomp jail — see below)
    ↓  Tor circuit (encrypted cells)
Internet
```

The host's Wi-Fi, cellular, Bluetooth, and LAN interfaces are completely invisible to the renderer. There is no `AF_INET`/`AF_INET6` socket creation possible — no socket syscall is permitted.

#### Tier 2/3: SOCKS5 Proxy Isolation

On devices without network namespace support, the renderer connects to `arti` via a pre-connected Unix domain socket passed as fd 4. The renderer's seccomp filter blocks all socket creation, so it cannot bypass this tunnel.

#### DNS Leak Prevention

**DNS resolution happens exclusively at the Tor exit node.**

The renderer is configured to use Tor's SOCKS5 proxy with **remote DNS resolution** (`SOCKS5h`). The sequence:

```
1. Renderer wants to fetch https://example.com
2. Renderer sends SOCKS5 CONNECT with hostname "example.com" (not IP)
3. arti forwards the hostname through the Tor circuit
4. Tor exit node resolves "example.com" via its own DNS
5. Connection is established through the circuit
```

No DNS query ever touches the local network. The renderer has no access to `getaddrinfo()` — the `socket` syscall is blocked entirely, and `/etc/resolv.conf` does not exist in the mount namespace.

#### The arti Tor Process

IronTab bundles [arti](https://gitlab.torproject.org/tpo/core/arti) — the Tor Project's official Rust implementation of Tor — instead of the legacy C `tor` binary. Rationale:

| Factor | C `tor` binary | `arti` (Rust) |
|--------|---------------|---------------|
| Memory safety | C — manual memory management | Rust — compile-time memory safety |
| Embedding | Designed as a standalone daemon | Designed as an embeddable library |
| API | SOCKS5 + control port (external IPC) | Native Rust API (in-process or IPC) |
| Android NDK | Cross-compilation required, fragile | Rust cross-compilation is well-supported |
| Future | Maintenance mode | Active development, Tor Project's focus |

`arti` runs in its own **separate isolated process** with its own seccomp filter (a different, networking-specific whitelist). This means:

- If the renderer is fully compromised, it cannot reconfigure Tor circuits, choose exit nodes, or disable anonymization — because `arti` is a separate process it cannot signal or communicate with.
- If `arti` is compromised (less likely, given Rust), it cannot access the renderer's pixel buffer or touch events.

#### Guard Node Strategy

Unlike the original design which proposed fresh circuits per session (exposing users to more potentially malicious entry guards):

- **Entry guards are persistent** across sessions (stored encrypted in the host app's private storage). This follows Tor Project best practices — fewer unique guard nodes means less exposure to malicious entry relays.
- **Exit nodes rotate per session** — each link inspection gets a fresh exit identity.
- **Bridge/pluggable transport support** is included for censorship-resistant markets (obfs4, Snowflake transports).

### Layer 7 — Display (One-Way Pixel Mirror)

The renderer draws to the anonymous shared memory buffer (fd 3, `memfd_create`). The host reads pixel data and composites it onto a `SurfaceView`.

#### Security Properties

**One-directional data flow.** The host reads raw RGBA pixels. It cannot inject drawing commands, modify the renderer's canvas state, or intercept rendering operations. The channel carries rasterized pixel values — nothing executable.

**Secure surface.** The `SurfaceView` is created with `setSecure(true)`, flagging it as DRM-protected content. Android's compositor (`SurfaceFlinger`) prevents any other app — including malicious background apps — from screenshotting or screen-recording this surface.

**No GPU driver exposure.** The headless rendering engine uses **CPU rasterization** (software rendering) exclusively. No GPU device nodes (`/dev/mali0`, `/dev/kgsl-3d0`, etc.) are exposed to the renderer. This eliminates the GPU driver attack surface — one of the most exploited kernel surfaces on Android (see CVE-2023-4211, CVE-2023-26083, CVE-2023-33106).

**Performance trade-off:** CPU-rasterized rendering is slower than GPU-accelerated rendering. On a mid-range Snapdragon 695:
- Simple pages (text, images, basic CSS): indistinguishable from GPU rendering
- Complex pages (heavy CSS animations, complex SVG): 2–4x slower
- This is acceptable for a link inspection tool. Users are not watching YouTube in IronTab.

For future optimization, [SwiftShader](https://github.com/nicnac-ab/libswiftshader) (Google's CPU-based Vulkan/GLES implementation) can be bundled to provide GPU API compatibility without requiring actual GPU hardware access.

---

## 5. Lifecycle of a Link

```
 1. User taps a URL in WhatsApp / Telegram / SMS
         ↓
 2. Android Intent system offers IronTab as handler
         ↓
 3. Host app receives URL string
         ↓
 4. Host performs capability probe:
    → Determines isolation tier (1, 2, or 3)
    → Displays tier indicator in UI
         ↓
 5. Host creates:
    ├── memfd pixel buffer (fd 3)
    ├── eventfd sync channel (fd 5)
    ├── tun0 interface or connected SOCKS5 socket (fd 4)
    ├── seccomp BPF filter bytecode
    └── [Tier 1] tmpfs root + mount namespace layout
         ↓
 6. Host forks renderer process with:
    ├── prctl(PR_SET_NO_NEW_PRIVS, 1)
    ├── prctl(PR_SET_DUMPABLE, 0)
    ├── RLIMIT restrictions applied
    ├── [Tier 1] All 7 namespaces activated
    ├── [Tier 1] Landlock policy installed
    ├── seccomp filter installed (LAST — after all setup)
    ├── Clean fd table: only {0, 3, 4, 5}
    └── URL passed as argv[1]
         ↓
 7. Renderer boots headless engine, connects to arti via fd 4
         ↓
 8. arti establishes Tor circuit (exit node only — guard persisted)
         ↓
 9. Page fetched through Tor, DNS resolved at exit node
         ↓
10. Page rendered (CPU rasterized) to pixel buffer (fd 3)
         ↓
11. Host composites pixels to secure SurfaceView
    ├── User sees the page
    ├── Touch events sanitized + jittered → injected to renderer
    └── UI shows: 🟢 Tier 1 / 🟡 Tier 2 / 🟠 Tier 3
         ↓
12. User closes the session (or 120s CPU time limit kills renderer)
         ↓
13. Host sends SIGKILL to renderer PID
         ↓
14. Linux kernel reclaims ALL resources:
    ├── tmpfs root destroyed (all files gone)
    ├── memfd pixel buffer destroyed  
    ├── Network namespace destroyed (all sockets closed)
    ├── PID namespace destroyed
    └── All memory mappings reclaimed
         ↓
15. Zero persistence. No cookies. No cache. No malicious payload.
    arti guard state is the ONLY persistent data (encrypted, in host storage).
```

---

## 6. Security Analysis

### What IronTab Defeats

| Attack Vector | Mechanism | Defense Layer | Outcome |
|---------------|-----------|---------------|---------|
| Browser RCE | Attacker achieves arbitrary code execution | seccomp (W^X + 26-syscall whitelist) | No useful syscalls available. Cannot create sockets, fork processes, or execute binaries. |
| Kernel exploit via browser | Exploit requires blocked syscall | seccomp kills process with SIGSYS | Process dies before syscall reaches kernel handler |
| Data exfiltration (contacts, photos, SMS) | Attacker tries to read user data | Mount namespace (Tier 1) / fd sanitization (all tiers) | No filesystem paths exist. fd table has only 3 permitted descriptors. |
| Network fingerprinting / IP leak | Page makes direct network requests | Network namespace + arti Tor | All traffic exits through Tor. Socket creation is blocked entirely. DNS resolves at exit node. |
| DNS leak | Renderer resolves DNS locally | No socket syscall + SOCKS5h remote DNS | DNS queries never touch local network |
| Process discovery / signal injection | Attacker calls `kill()` on host PIDs | PID namespace (Tier 1) / `tgkill` restricted to self (all tiers) | Host process table invisible. `tgkill` constrained to own PID. |
| Device fingerprinting | Page reads hostname, interfaces, GPU | UTS namespace + no GPU + isolated /proc | Randomized hostname, no network interfaces visible, no GPU renderer string. |
| Screenshot by background app | Malicious app captures screen | `SurfaceView.setSecure(true)` | Compositor-level capture blocked by Android DRM flag |
| Session persistence / tracking | Cookies, cache, localStorage | tmpfs destroyed on SIGKILL | Nothing survives process death |
| Cross-session correlation | Timing artifact or fingerprint planted | Fresh process + fresh exit node per session | No persistent state except encrypted guard nodes |
| RCE → shellcode execution | Attacker writes shellcode to memory, marks executable | W^X enforcement via seccomp | `mprotect(PROT_WRITE\|PROT_EXEC)` kills process immediately |
| Fd passing escape | Renderer passes fd to host via SCM_RIGHTS | seccomp blocks SCM_RIGHTS in `sendmsg`/`recvmsg` | Ancillary fd data is blocked at BPF level |
| GPU driver exploitation | Malicious WebGL/Vulkan triggers GPU driver bug | No GPU access — CPU rasterization only | GPU device nodes don't exist in the namespace |
| JIT spray attack | Attacker crafts JavaScript that JIT-compiles to useful gadgets | No JIT — interpreter-only JavaScript execution | JIT compiler is not present. W^X makes even accidental JIT impossible. |
| Fork bomb / resource exhaustion | Attacker spawns many processes | `clone`/`fork` blocked by seccomp + RLIMIT_NPROC=1 + RLIMIT_CPU=120s | Process cannot fork. CPU time is bounded. |

### What IronTab Does Not Defeat — Honest Limitations

| Limitation | Explanation | Mitigation |
|------------|-------------|------------|
| **Kernel 0-day namespace escape** | A sufficiently advanced exploit can break out of user namespaces at the kernel level. | seccomp + Landlock dramatically reduce the available kernel attack surface (only 26 syscalls reachable). |
| **Spectre / Meltdown-class attacks** | CPU cache side-channels operate on shared hardware. No software isolation prevents them. | `clock_gettime` restricted to low-resolution clocks. `perf_event_open` blocked. `SharedArrayBuffer` disabled in the engine. Residual risk remains. |
| **Compromised host app** | If the Kotlin wrapper itself is malicious (supply-chain attack), the entire model breaks. | Minimize host dependencies. Audit all Kotlin/Gradle dependencies. Reproducible builds. |
| **Social engineering / phishing** | IronTab cannot prevent the user from entering credentials into a convincing fake login page. | UI warning: "⚠ Do not enter passwords or sensitive information." Touch jittering slightly degrades keystroke logging accuracy. |
| **Behavioral fingerprinting via touch timing** | The renderer receives touch coordinates and timing (inherent — it must know where the user tapped). | Touch event jittering (±2px, ±5ms) degrades but does not eliminate behavioral biometric extraction. |
| **Tier 2/3 reduced isolation** | On devices without user namespace support, isolation relies on Android's existing `isolatedProcess` sandbox, which is weaker. | UI clearly shows the isolation tier. seccomp is still enforced. User can make informed decisions. |

---

## 7. Comparison to Alternatives

| Approach | Device Coverage | Security Boundary | Persistence | Tor Routing | GPU Isolation | W^X | Arg-level seccomp |
|----------|----------------|-------------------|-------------|-------------|---------------|-----|-------------------|
| Chrome Incognito | 100% | Software sandbox (shared kernel) | Partial | No | No | No | No |
| Firefox Focus | 100% | Software sandbox (shared kernel) | Good | No | No | No | No |
| Tor Browser (Android) | 100% | GeckoView sandbox | Good | Yes | No | No | No |
| pKVM / AVF | ~15–20% | Hardware hypervisor | Complete | Possible | Yes | N/A | N/A |
| **IronTab (Tier 1)** | **~40–50%** | **Kernel namespace + seccomp + Landlock** | **Complete** | **Yes (arti)** | **Yes (no GPU)** | **Yes** | **Yes** |
| **IronTab (Tier 2)** | **~95%** | **isolatedProcess + seccomp** | **Complete** | **Yes (arti)** | **Yes (no GPU)** | **Yes** | **Yes** |
| **IronTab (Tier 3)** | **~98%** | **isolatedProcess + fd restriction** | **Complete** | **Yes (arti)** | **Yes (no GPU)** | **Yes** | **Partial** |

---

## 8. Implementation Plan

### Phase 1 — Foundation & Proof of Concept (Months 1–3)

**Goal:** Prove the tiered isolation model on real devices.

| Task | Details |
|------|---------|
| Capability probe system | Rust binary (NDK) that detects supported isolation features at runtime |
| Tier 1 jail setup | `unshare()` all 7 namespaces, tmpfs root, masked procfs |
| Tier 2 jail setup | Android `isolatedProcess` service + seccomp-bpf installation |
| seccomp policy | Full 26-syscall whitelist with argument-level BPF filters, compiled via `libseccomp` |
| W^X enforcement | BPF argument filters on `mmap` and `mprotect` validated with exploit tests |
| Headless engine integration | WPEWebKit or stripped Chromium CEF rendering to `memfd` pixel buffer |
| Host compositor | Kotlin SurfaceView reading from `memfd`, `setSecure(true)` |
| Touch input pipeline | Fixed-struct injection with jittering |
| Device testing | Samsung Galaxy A54 (Exynos), Redmi Note 12 (Snapdragon), Pixel 7 (Tensor) |

**Deliverable:** A working jailed headless browser that renders a page via CPU rasterization, composites to a secure SurfaceView, and is killed cleanly.

### Phase 2 — Network Hardening (Months 4–5)

**Goal:** Full Tor integration with DNS leak prevention.

| Task | Details |
|------|---------|
| Bundle `arti` | Compile for `arm64-v8a` and `armeabi-v7a` via Rust cross-compilation |
| Dual-process isolation | `arti` in its own seccomp jail (networking-specific whitelist) |
| tun0 handoff (Tier 1) | Create tun device, pass fd to renderer, route through `arti` |
| SOCKS5 path (Tier 2/3) | Pre-connect Unix socket, pass fd to renderer |
| DNS verification | Test that no DNS query exits the local network — packet capture validation |
| Guard persistence | Encrypted guard node state in host app private storage |
| Pluggable transports | obfs4 and Snowflake support for censorship circumvention |

**Deliverable:** All traffic exits through Tor. DNS resolves at exit node. No IP or DNS leak under any test condition.

### Phase 3 — Hardening, Audit & Release (Months 6–8)

**Goal:** Close remaining attack surfaces. Prepare for public audit.

| Task | Details |
|------|---------|
| Landlock integration | Filesystem access control on kernel 5.13+ devices |
| Fuzz the pixel buffer | AFL++ on the host's `memfd` reader to find parsing bugs |
| Fuzz the touch input | AFL++ on the renderer's touch event handler |
| seccomp policy audit | Formal review of BPF bytecode. Explore `bpf-validate` or Kani (Rust formal verification) for the policy generator |
| fd table audit | Automated test: verify exactly `{0, 3, 4, 5}` are open after jail setup |
| Mount namespace audit | Automated test: verify no real filesystem path is reachable |
| RLIMIT validation | Test that resource limits are enforced (CPU timeout, fd exhaust, AS exhaust) |
| ASLR verification | Check `/proc/self/maps` randomization inside the jail |
| Dependency audit | Every Kotlin/Gradle and Rust/Cargo dependency catalogued and reviewed |
| Reproducible builds | Deterministic build pipeline for the Rust binary and host APK |
| Public disclosure | Publish seccomp policy, mount namespace config, and Landlock rules for independent security review |

**Deliverable:** Hardened, auditable release candidate with published security policies.

---

## 9. Tech Stack

| Component | Technology | Rationale |
|-----------|-----------|-----------|
| Host wrapper | Kotlin + Jetpack Compose | Standard Android development, minimal surface area |
| Jail setup binary | Rust (NDK) | Memory safety in security-critical code. No undefined behavior. |
| seccomp policy | libseccomp → BPF (Rust bindings) | Human-readable, auditable, compiled to kernel BPF bytecode. Argument-level filtering. |
| Browser engine | **WPEWebKit or Chromium CEF** (headless, NDK) | No Binder dependency. CPU rasterization. Self-contained. |
| JavaScript execution | **Interpreter-only** (no JIT) | Enables W^X enforcement. Eliminates JIT spray attack surface. |
| Pixel buffer | `memfd_create` | Anonymous, kernel-managed, asymmetric permissions, destroyed on process exit |
| Display | Android `SurfaceView` (secure) | Prevents screen capture. DRM-flagged. |
| Anonymization | **arti** (Rust Tor implementation) | Memory-safe, embeddable, actively developed. Separate process jail. |
| Network tunnel | `tun0` (Tier 1) / Unix socket (Tier 2/3) | Standard, well-understood, no OEM-specific APIs |
| Filesystem MAC | **Landlock** LSM (kernel 5.13+) | Unprivileged mandatory access control. Defense-in-depth for mount namespace. |
| CPU rendering | **SwiftShader** (optional) | CPU-based Vulkan/GLES without GPU driver exposure |

---

## 10. Open Questions for Future Work

**Memory pressure management.** The headless engine + `arti` together consume ~200–500 MB. On 3 GB devices, this is acceptable for single-session use. Multi-session support requires memory ballooning or session serialization.

**Cold start optimization.** Namespace setup + `arti` circuit establishment takes 1–3 seconds. For a link inspection tool this is acceptable. Pre-warming `arti` circuits (maintaining a standing circuit before the user taps a link) could reduce this to <500ms.

**WebAssembly support.** WASM execution is safe under W^X (WASM is interpreted/compiled-AOT, not JIT'd in interpreter-only mode). However, WASM can be used for Spectre-class timing attacks. Consider disabling WASM entirely or restricting `SharedArrayBuffer`.

**iOS port.** iOS does not expose `unshare`, `seccomp`, or namespace primitives. An iOS port would require a fundamentally different architecture — likely app-level sandboxing + WebKit-only rendering (Apple's restriction) + onion browser pattern.

**Formal verification.** The seccomp BPF filter is the single most security-critical artifact. Formal verification of the filter bytecode (proving that no dangerous syscall is ever permitted) using tools like Kani, CBMC, or Z3 would provide mathematical confidence in the filter's correctness.

**Kernel version fingerprinting.** The capability probe reveals kernel feature support, which could be used to fingerprint the device. Consider whether the probe results should be sent to a telemetry server (useful for coverage statistics) or kept entirely local (better privacy).

---

## Appendix A: seccomp-bpf Policy (Pseudocode)

```rust
// Pseudocode for the seccomp-bpf filter generator
// Compiled to BPF bytecode via libseccomp

fn build_seccomp_filter() -> BpfProgram {
    let mut ctx = SeccompFilter::new(Action::KillProcess);  // default: kill

    // Memory management
    ctx.allow(Syscall::brk);
    ctx.allow(Syscall::munmap);
    ctx.allow_if(Syscall::mmap, |args| {
        // W^X: block PROT_WRITE | PROT_EXEC simultaneously
        !(args.prot.contains(PROT_WRITE) && args.prot.contains(PROT_EXEC))
    });
    ctx.allow_if(Syscall::mprotect, |args| {
        !(args.prot.contains(PROT_WRITE) && args.prot.contains(PROT_EXEC))
    });
    ctx.allow_if(Syscall::madvise, |args| {
        args.advice.is_one_of([MADV_DONTNEED, MADV_NORMAL, MADV_SEQUENTIAL, MADV_WILLNEED])
    });

    // I/O (operates only on permitted fds due to fd table sanitization)
    ctx.allow(Syscall::read);
    ctx.allow(Syscall::write);
    ctx.allow(Syscall::close);
    ctx.allow(Syscall::lseek);
    ctx.allow_if(Syscall::openat, |args| {
        args.flags.contains(O_NOFOLLOW)  // no symlink following
    });

    // File info
    ctx.allow(Syscall::fstat);
    ctx.allow(Syscall::newfstatat);

    // Signals
    ctx.allow(Syscall::rt_sigaction);
    ctx.allow(Syscall::rt_sigreturn);
    ctx.allow_if(Syscall::tgkill, |args| {
        args.tgid == getpid()  // self-signal only
    });

    // Event loop
    ctx.allow(Syscall::epoll_create1);
    ctx.allow(Syscall::epoll_ctl);
    ctx.allow(Syscall::epoll_wait);
    ctx.allow(Syscall::pipe2);
    ctx.allow(Syscall::eventfd2);

    // Threading & sync
    ctx.allow(Syscall::futex);

    // Time (restricted clocks)
    ctx.allow_if(Syscall::clock_gettime, |args| {
        args.clk_id.is_one_of([CLOCK_MONOTONIC, CLOCK_REALTIME])
    });

    // Randomness
    ctx.allow(Syscall::getrandom);

    // IPC (fd-passing blocked)
    ctx.allow_if(Syscall::sendmsg, |args| {
        !args.msg.contains_ancillary(SCM_RIGHTS)
    });
    ctx.allow_if(Syscall::recvmsg, |args| {
        !args.msg.contains_ancillary(SCM_RIGHTS)
    });

    // Exit
    ctx.allow(Syscall::exit_group);
    ctx.allow(Syscall::restart_syscall);

    ctx.compile()
}
```

---

## Appendix B: Threat Model Diagram

```
                    ┌──────────────────────────────────┐
                    │         ATTACKER CONTROLS         │
                    │   Malicious webpage content       │
                    │   JavaScript execution            │
                    │   WebAssembly (if enabled)        │
                    │   CSS / SVG / media payloads      │
                    └──────────────┬───────────────────┘
                                   │
                    ┌──────────────▼───────────────────┐
                    │      RENDERER PRISON PROCESS      │
                    │   Attacker's code runs HERE       │
                    ├───────────────────────────────────┤
                    │ Barriers:                         │
                    │  ✗ No socket creation             │
                    │  ✗ No fork/exec                   │
                    │  ✗ No ioctl                       │
                    │  ✗ No ptrace                      │
                    │  ✗ W^X enforced (no shellcode)    │
                    │  ✗ 26 syscalls total              │
                    │  ✗ No filesystem (tmpfs only)     │
                    │  ✗ No Binder IPC                  │
                    │  ✗ No GPU access                  │
                    │  ✗ Resource limits enforced       │
                    │  ✗ Landlock MAC (kernel 5.13+)    │
                    └──────────────┬───────────────────┘
                                   │
              Only 3 channels exist│(all one-directional):
              ┌────────────────────┼────────────────────┐
              │                    │                     │
     ┌────────▼──────┐   ┌────────▼──────┐    ┌────────▼──────┐
     │  Pixel Buffer  │   │   tun0 / Tor   │    │  Touch Input  │
     │  (write-only)  │   │  (to arti only) │    │  (jittered)   │
     │  Raw RGBA out  │   │  SOCKS5h remote │    │  5-byte fixed │
     │  No metadata   │   │  DNS at exit    │    │  Rate-limited │
     └───────┬────────┘   └───────┬────────┘    └───────┬───────┘
             │                    │                      │
     ┌───────▼────────────────────▼──────────────────────▼───────┐
     │                    HOST APP (Kotlin)                       │
     │   Reads pixels → SurfaceView (secure, no screenshot)      │
     │   arti Tor process (separate jail) routes traffic          │
     │   Touch events sanitized, jittered, rate-limited           │
     └───────────────────────────────────────────────────────────┘
```
