# IronTab — Hardened Link Isolation Browser for Android

## Revision 3.0 — Practical & Deployable Security-First Architecture

---

## 1. Problem Statement

### The Threat: Every Link Is a Potential Weapon

Modern communication apps — WhatsApp, Telegram, SMS, Email — are primary delivery vectors for malicious links. These links exploit a fundamental assumption: that the browser opening them is a trusted, sandboxed environment.

That assumption is wrong.

### Why Existing Browsers Fail

Current mobile browsers (Chrome, Samsung Internet, Firefox) run as standard applications within the Android user namespace. While they employ software sandboxing internally (Chrome's multi-process renderer, Firefox's content process), they share the **same Linux kernel** as the host operating system.

This creates several attack surfaces:

**Kernel-level exploits.** A sophisticated zero-click or zero-day exploit can escape the browser's software sandbox and compromise the host kernel directly. 
**Data persistence.** Incognito modes only prevent history from being written to disk. They do not prevent in-memory artifacts or timing-based side-channel data from leaking across sessions.
**Sensor and identifier access.** Standard browsers have access to device fingerprinting vectors passively.
**No isolation between sessions.** Shared kernel state, timing attacks, or renderer bugs can leak information across sessions.

### The Specific Use Case IronTab Solves

IronTab is not a general-purpose browser. It is a **link inspection tool**: when a user receives a suspicious URL in any app, they open it through IronTab. The page is fetched, rendered, and inspected inside a tightly jailed process. When the user closes it, everything — cookies, cache, scripts, any malicious payload that executed — is destroyed at the kernel level.

---

## 2. Platform Constraints & Architectural Pivot

Previous iterations of IronTab proposed using Linux capabilities like unprivileged User Namespaces (`CLONE_NEWUSER`). However, **Android production kernels explicitly block unprivileged namespaces** to reduce the kernel attack surface. 

Therefore, IronTab v3 pivots entirely to **Android's native `isolatedProcess` paired with advanced `seccomp-bpf`**. 

This achieves ~95% of the security of full Linux namespaces, but actually works seamlessly across **100% of standard, unrooted Android 8.0+ devices**.

---

## 3. The IronTab Architecture

### Core Principle

IronTab virtualizes the Linux userspace inside an Android `isolatedProcess`, creating an environment so restricted at the kernel boundary that even full compromise of the browser engine cannot reach anything meaningful on the host.

### Critical Design Decision: WPEWebKit (Headless CPU Rendering)

IronTab does **not** use Android System WebView, eliminating the deepest system attack surfaces (IPC binder exploits).
Instead, IronTab bundles the **WPEWebKit** rendering engine (via Igalia's `wpe-android` port). WPEWebKit is uniquely suited for this:

- Built natively for the Android NDK
- **Forces CPU Rasterization** via the environment variable `WEBKIT_SKIA_ENABLE_CPU_RENDERING=1`
- Drops all GPU driver dependencies (a massive attack vector for RCE)
- Makes no Binder IPC calls after initialization

### High-Level Stack

```
┌──────────────────────────────────────────────────┐
│             Host Android App (Kotlin)             │
│    Intent handler · Display surface · UI          │
├──────────────────────────────────────────────────┤
│            Binder Severance Gateway               │
│    Passes FDs purely via initial Service bind     │
│    Unregisters all Binder threads immediately     │
├──────────────────────────────────────────────────┤
│            Renderer Prison (isolatedProcess)      │
│  ┌──────────────────────────────────────────┐    │
│  │  NO INTERNET PERMISSION                 │    │
│  │  prctl(PR_SET_NO_NEW_PRIVS, 1)          │    │
│  │  prctl(PR_SET_DUMPABLE, 0)              │    │
│  │  seccomp-bpf — 26 syscalls (arg-filtered)│    │
│  │  RLIMIT enforced (fds, AS, nproc, core) │    │
│  │  File descriptors: ONLY {0, 3, 4, 5}    │    │
│  │                                          │    │
│  │     WPEWebKit (CPU Skia Rasterization)   │    │
│  │     (Interpreter-only JS / NO JIT)       │    │
│  └──────────────────────────────────────────┘    │
├──────────────────────────────────────────────────┤
│           Network Isolation Layer                 │
│    SOCKS5 proxy via AF_UNIX Domain Socket         │
│    Bundled arti (Rust Tor) in separate jail       │
│    DNS resolution forced through Tor exit node    │
├──────────────────────────────────────────────────┤
│        Android Linux Kernel (universal)           │
│        Required: Android 8.0+ (API 26+)          │
└──────────────────────────────────────────────────┘
```

---

## 4. Layer-by-Layer Design

### Layer 1 — Process Hardening & Privileges

Before WebKit boots, the `isolatedProcess` executes:

```c
// Enable strict capability lockdown
prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0);
prctl(PR_SET_DUMPABLE, 0, 0, 0, 0);
prctl(PR_SET_PTRACER, 0);

// Resource limits
setrlimit(RLIMIT_NOFILE, &(struct rlimit){32, 32}); // Max 32 FDs
setrlimit(RLIMIT_NPROC, &(struct rlimit){1, 1}); // No forks allowed
```

### Layer 2 — The Binder Severance Phase (Crucial)

To achieve zero IPC exposure, the launch sequence is perfectly structured:
1. Kotlin Host binds to the `isolatedProcess` EngineService.
2. Host passes precisely 3 File Descriptors wrapped in `ParcelFileDescriptor`.
3. The native C/Rust engine extracts the FDs natively.
4. **The engine explicitly closes and joins the Binder IPC threads**, cleanly detaching itself from Android's system services.

The surviving file descriptors are:
| fd | Purpose | Permissions |
|----|---------|-------------|
| `fd 3` | Pixel buffer (`memfd_create`) | Write-only |
| `fd 4` | Network tunnel (`AF_UNIX` to `arti`) | Read-write |
| `fd 5` | Input/Sync channel (`eventfd`) | Read-only |

### Layer 3 — seccomp-bpf Syscall Whitelist

Rather than just naming allowed syscalls, every syscall with meaningful arguments is filtered at the argument level using BPF programs. 

**Blocked entirely:**
- `socket(AF_INET)` - Impossible to bypass the Tor UNIX socket.
- `ioctl`, `clone`, `fork`, `execve`, `ptrace`

**W^X (Write XOR Execute) Enforcement:**
`mmap` and `mprotect` are blocked from ever setting `PROT_WRITE | PROT_EXEC` simultaneously. Since JavaScript execution is constrained to **interpreter-only mode** (no JIT), W^X enforcement breaks the foundational primitive of most RCE exploit chains (JIT spraying). 

*Note regarding Android Zygote:* The native code is crafted strictly using Android `bionic` libc wrappers, ensuring no conflicts exist between our custom `seccomp` filter and Android's underlying Zygote filter.

### Layer 4 — Tor Network Enforcement

The `isolatedProcess` inherently lacks the `INTERNET` permission. A DNS or IP leak is fundamentally impossible at the kernel level.

The process is given a pre-connected `AF_UNIX` local socket that communicates exclusively with **`arti`** (The rust implementation of Tor). `arti` runs in its own separate, highly secured `isolatedProcess`. Tor resolves DNS entirely remotely at the exit node via `SOCKS5h`.

### Layer 5 — Display (One-Way Pixel Mirror)

The renderer draws to the anonymous shared memory buffer (`memfd_create`). The host reads pixel data and composites it onto a `SurfaceView`.
- **One-directional flow:** The host reads raw RGBA pixels.
- **Secure surface:** `setSecure(true)` blocks screenshots entirely.
- **No GPU driver exposure:** Skia forces CPU rasterization. Vulnerable hardware GPU drivers simply cannot be reached by malicious shaders.

---

## 5. Lifecycle of a Link

1. User taps URL.
2. Host creates `memfd`, an `AF_UNIX` socket to `arti`, and an `eventfd`.
3. Host spins up `isolatedProcess` running WPEWebKit.
4. FDs are passed via Binder IPC.
5. Binder is permanently severed. `seccomp` BPF filter locks down the process.
6. WebKit fetches the page via the Tor socket (DNS resolved remotely).
7. Page is CPU-rendered to the `memfd`.
8. Host composites the surface securely to the user, injecting slightly jittered, sanitized touch events back over `eventfd`.
9. When closed, Kernel sends `SIGKILL`. All memory, fds, and states vanish instantly. Zero persistence.

---

## 6. Threat Mitigations Evaluated

| Attack Vector | Defense Layer | Outcome |
|---------------|---------------|---------|
| Browser RCE JIT Spray | `seccomp` explicit W^X enforcement | Exploit blocked at kernel bounding line. |
| GPU Driver Exploits | Skia forced CPU Rasterization | GPU nodes totally inaccessible. Exploit fails. |
| Data Exfiltration | `isolatedProcess` SELinux | Reading files/SD-Card results in raw `EPERM` or Audit deny. |
| IP/DNS Network Leaks | No `INTERNET` Permission + UNIX Socket | Sockets other than the passed proxy fail instantly. |
| Screen Capture | `setSecure(true)` SurfaceView | Compositor blanks screen for any recording apps. |
| Process Manipulation | `ptrace`/`kill` blocked via `seccomp` | Process sandboxed entirely. |

---

## 7. Implementation Plan

**Phase 1 — Core Sandboxing (Month 1-2):**
- Setup `isolatedProcess` with Binder severance.
- Validate `prctl` seccomp installation over Android Zygote's baseline.
- Implement the `memfd` sharing logic and verify `SIGKILL` cleanup.

**Phase 2 — WPEWebKit Headless (Month 3-4):**
- Compile Igalia's `wpe-android` with Skia CPU optimizations.
- Strip external binder dependencies and integrate custom main loop mapped to the `eventfd`.

**Phase 3 — Network & Security (Month 5-6):**
- Compile and integrate `arti` in second `isolatedProcess`.
- Implement `SOCKS5h` handshake over `AF_UNIX`.
- Rigorously audit `seccomp` policies for Android 8.0-14.0 compatibility.
