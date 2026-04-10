# WPEWebKit Integration Guide for IronTab

> **Purpose:** This document gives a multi-agent system everything it needs to compile WPEWebKit for Android and integrate it into IronTab's secure sandboxed architecture, replacing the current Android WebView.

---

## 1. What Is WPEWebKit?

**WPE WebKit** (Web Platform for Embedded) is an official port of the WebKit browser engine, developed by **Igalia**, designed for **embedded Linux systems**. It is the same rendering engine that powers Safari on macOS/iOS, but stripped down and decoupled from any specific UI toolkit.

### Why WPEWebKit Instead of Android WebView?

| Property | Android WebView (Chromium) | WPEWebKit |
|---|---|---|
| **Engine** | Chromium Blink + V8 | WebKit + JavaScriptCore |
| **Process Model** | Runs in host app process | Separate Web Process (multi-process) |
| **JIT** | V8 JIT enabled (attack surface) | JSC can run interpreter-only (no JIT) |
| **GPU** | Hardware GPU always | Can force CPU-only via `WEBKIT_SKIA_ENABLE_CPU_RENDERING=1` |
| **Binder IPC** | Deeply integrated | Zero Binder calls after init |
| **UI Toolkit** | Tied to Android View system | UI-toolkit agnostic via `libwpe` backends |
| **seccomp-bpf** | Conflicts with Chromium's own seccomp | Compatible with custom seccomp filters |
| **Size** | Ships with Android OS | ~50-80MB bundled library |

### The Key Insight

WPEWebKit renders web pages to a **buffer** (shared memory or hardware buffer) instead of directly to a screen. This makes it perfect for IronTab's architecture: the engine renders to a `memfd` inside an `isolatedProcess`, and the host reads the pixels to display them.

---

## 2. Architecture

### WPE Components

```
┌──────────────────────────────────────────────────────────┐
│                   Your Android App                        │
│                                                          │
│  ┌─────────────────────────────────────────────────┐    │
│  │                  WPEView                         │    │
│  │  (Drop-in replacement for Android WebView)       │    │
│  │  API: loadUrl(), evaluateJavascript(), goBack()  │    │
│  └─────────────┬───────────────────────────────────┘    │
│                │                                         │
│  ┌─────────────▼───────────────────────────────────┐    │
│  │             WPEBackend-android                    │    │
│  │  Buffer sharing: ASharedMemory / HardwareBuffer   │    │
│  │  Input forwarding: Touch events → Web Process     │    │
│  └─────────────┬───────────────────────────────────┘    │
│                │ IPC (Unix sockets)                      │
│  ┌─────────────▼───────────────────────────────────┐    │
│  │         WPEWebKit Web Process                     │    │
│  │  ┌──────────────────────────────────────────┐    │    │
│  │  │  WebKit Layout Engine                    │    │    │
│  │  │  JavaScriptCore (interpreter-only mode)  │    │    │
│  │  │  Skia Rasterizer (CPU-only possible)     │    │    │
│  │  │  Networking (libsoup)                    │    │    │
│  │  └──────────────────────────────────────────┘    │    │
│  └──────────────────────────────────────────────────┘    │
└──────────────────────────────────────────────────────────┘
```

### How It Fits Into IronTab

```
┌─────────────────────────────────────────────────────────────┐
│                    Host App (MainActivity)                    │
│  ┌──────────────────┐    ┌──────────────────────────────┐   │
│  │   WPEView UI      │    │  Network Proxy (arti/Tor)     │   │
│  │   (SurfaceView)   │◄──│  AF_UNIX → SOCKS5h → Tor      │   │
│  └────────┬─────────┘    └──────────────┬───────────────┘   │
│           │ pixels (memfd)              │ AF_UNIX socket     │
├───────────┼─────────────────────────────┼───────────────────┤
│           ▼                             ▼                    │
│  ┌──────────────────────────────────────────────────────┐   │
│  │        isolatedProcess + seccomp-bpf                   │   │
│  │                                                        │   │
│  │  WPEWebKit Web Process                                │   │
│  │  • JavaScriptCore (interpreter-only, no JIT)          │   │
│  │  • Skia CPU Rasterization                             │   │
│  │  • libsoup → AF_UNIX socket (network severed)         │   │
│  │  • Renders to memfd shared buffer                     │   │
│  │  • seccomp: 26 syscalls whitelisted                   │   │
│  │  • W^X enforced: PROT_WRITE|PROT_EXEC blocked        │   │
│  └──────────────────────────────────────────────────────┘   │
└─────────────────────────────────────────────────────────────┘
```

---

## 3. Compilation Guide (wpe-android)

### Prerequisites

| Requirement | Version |
|---|---|
| **OS** | Ubuntu 22.04+ or Debian 12+ (Linux only) |
| **RAM** | 16GB minimum, 32GB recommended |
| **Disk** | 50GB+ free space |
| **Python** | 3.8+ |
| **Java JDK** | 17+ |
| **Android SDK** | API 26+ |
| **Android NDK** | r27 LTS (auto-installed by script) |
| **Build time** | 2-6 hours depending on machine |

### Step-by-Step Build

```bash
# 1. Clone the repository
git clone https://github.com/Igalia/wpe-android.git
cd wpe-android

# 2. Install system dependencies (Ubuntu/Debian)
sudo apt-get update && sudo apt-get install -y \
    build-essential cmake ninja-build pkg-config \
    python3 python3-pip python3-venv \
    autoconf automake libtool gettext \
    gperf flex bison ruby nasm \
    libffi-dev libssl-dev zlib1g-dev \
    openjdk-17-jdk

# 3. Set up Android SDK
export ANDROID_HOME=$HOME/Android/Sdk
export ANDROID_SDK_ROOT=$ANDROID_HOME

# 4. Install the exact NDK version required
./tools/scripts/install-android-ndk.sh

# 5. Bootstrap + cross-compile all dependencies via Cerbero
# For physical devices (arm64):
./tools/scripts/bootstrap.py --build --arch=arm64

# For emulator (x86_64):
# ./tools/scripts/bootstrap.py --build --arch=x86_64

# For debug build (includes symbols, useful for development):
# ./tools/scripts/bootstrap.py --build --arch=arm64 --debug

# 6. Build the Android library (AAR)
./gradlew assembleRelease

# 7. The output AAR is at:
# wpe/build/outputs/aar/wpe-release.aar
```

### What Cerbero Compiles

Cerbero cross-compiles ~40 libraries for the Android NDK target:

| Library | Purpose |
|---|---|
| **WebKit** | Core layout/rendering engine |
| **JavaScriptCore** | JavaScript interpreter |
| **libsoup3** | HTTP networking |
| **GLib/GIO** | Core utilities |
| **Cairo** | 2D graphics |
| **HarfBuzz** | Text shaping |
| **FreeType** | Font rendering |
| **libpng/libjpeg/libwebp** | Image decoding |
| **ICU** | Unicode support |
| **libxml2/libxslt** | XML/HTML parsing |
| **GStreamer** | Media playback |
| **Skia** | Rasterization (CPU mode) |

### Output Artifacts

After a successful build, you get:
- `wpe-release.aar` — Android library containing `WPEView` widget and all native `.so` libraries
- Native libs for `arm64-v8a` (and `x86_64` if built)
- Total size: ~50-80MB

---

## 4. WPEView API Reference

`WPEView` is a drop-in replacement for Android's [WebView](file:///home/prinshu/exp/islbrowser/app/src/main/java/com/irontab/browser/ui/MainActivity.kt#67-210). Key APIs:

### XML Layout

```xml
<com.aspect14.browser.WPEView
    android:id="@+id/wpe_view"
    android:layout_width="match_parent"
    android:layout_height="match_parent" />
```

### Kotlin Usage

```kotlin
// Get the view
val browser = findViewById<WPEView>(R.id.wpe_view)

// Load a URL
browser.loadUrl("https://example.com")

// Load HTML string
browser.loadHtml("<h1>Hello from WPE</h1>", "https://example.com")

// Execute JavaScript (with callback)
browser.evaluateJavascript("document.title") { result ->
    Log.d("WPE", "Page title: $result")
}

// Navigation
browser.goBack()
browser.goForward()
browser.reload()
browser.canGoBack()    // Boolean
browser.canGoForward() // Boolean

// Page lifecycle callbacks
browser.setClient(object : WPEViewClient() {
    override fun onPageStarted(view: WPEView, url: String) {
        // Show loading indicator
    }
    
    override fun onPageFinished(view: WPEView, url: String) {
        // Hide loading indicator
    }
    
    override fun onLoadError(view: WPEView, errorCode: Int, description: String, url: String) {
        // Handle errors
    }
})
```

### Environment Variables for Security

```kotlin
// BEFORE initializing WPEView, set these:

// Force CPU-only rendering (eliminates GPU attack surface)
Os.setenv("WEBKIT_SKIA_ENABLE_CPU_RENDERING", "1", true)

// Disable JIT (interpreter-only JavaScript)
Os.setenv("JSC_useJIT", "false", true)

// Disable WebGL (prevents GPU shader attacks)
Os.setenv("WEBKIT_DISABLE_WEBGL", "1", true)
```

---

## 5. IronTab Integration Plan

### Phase 1: Add WPEView as Dependency

```kotlin
// app/build.gradle.kts
dependencies {
    implementation(files("libs/wpe-release.aar"))
}
```

### Phase 2: Replace WebView with WPEView in MainActivity

```kotlin
// Replace:  webView = WebView(this)
// With:     wpeView = WPEView(this)

// The API is nearly identical:
// webView.loadUrl(url)    →  wpeView.loadUrl(url)
// webView.goBack()        →  wpeView.goBack()
// webView.settings.xyz    →  Environment variables (set before init)
```

### Phase 3: Move WPE Web Process into isolatedProcess

This is the critical security step. WPEWebKit naturally runs its Web Process as a separate Linux process. We configure it to:
1. Run inside an `isolatedProcess` Android Service
2. Receive only 3 file descriptors (memfd, AF_UNIX, eventfd)
3. Install `seccomp-bpf` filter after initialization
4. Sever Binder threads permanently

```kotlin
// EngineService.kt (isolatedProcess=true)
class WPEEngineService : Service() {
    override fun onCreate() {
        // 1. Set CPU-only rendering
        Os.setenv("WEBKIT_SKIA_ENABLE_CPU_RENDERING", "1", true)
        Os.setenv("JSC_useJIT", "false", true)
        
        // 2. Initialize WPE headless with custom backend
        //    that renders to the memfd buffer
        
        // 3. Install seccomp-bpf filter
        //    (native C code via JNI)
        
        // 4. Enter render loop (never returns to JVM)
    }
}
```

### Phase 4: Custom WPE Backend for memfd

Instead of rendering to a SurfaceTexture, create a custom backend that:
- Renders WebKit output to a shared `memfd` buffer
- Host reads pixels from the same `memfd` and displays via `SurfaceView`
- This is the "one-way pixel mirror" from the v3 proposal

```c
// Custom WPE backend (C code)
// Implements wpe_view_backend_interface

struct irontab_backend {
    int pixel_fd;       // memfd for pixel output
    int network_fd;     // AF_UNIX to Tor proxy
    int width, height;
};

// Called by WebKit when a frame is ready
void on_frame_complete(void* data, struct wpe_fdo_egl_exported_image* image) {
    struct irontab_backend* backend = (struct irontab_backend*)data;
    
    // Read pixels from the EGL image
    // Write them to the memfd buffer
    // Host will pick them up on next SurfaceView refresh
}
```

### Phase 5: Network Isolation via libsoup

WPEWebKit uses `libsoup` for HTTP. Configure it to use a SOCKS5 proxy over AF_UNIX:

```c
// Configure libsoup to route through our AF_UNIX Tor socket
SoupSession* session = webkit_get_default_session();
GProxyResolver* resolver = g_simple_proxy_resolver_new(
    "socks5h://localhost",  // SOCKS5 with DNS resolution
    NULL
);
g_object_set(session, "proxy-resolver", resolver, NULL);
```

---

## 6. Critical Configuration for Security

### Disable JIT (Interpreter-Only JavaScript)

```bash
# Environment variable BEFORE WebKit init
export JSC_useJIT=false
export JSC_useDFGJIT=false
export JSC_useFTLJIT=false
```

This forces JavaScriptCore into interpreter-only mode. Without JIT:
- W^X enforcement cannot be bypassed (no RWX pages)
- JIT spray attacks are impossible
- Performance drops ~5-10x but security increases dramatically

### Force CPU Rendering

```bash
export WEBKIT_SKIA_ENABLE_CPU_RENDERING=1
```

This tells Skia to use software rasterization. Benefits:
- GPU drivers are never touched (huge attack surface eliminated)
- No WebGL/shader exploits possible
- Works in processes without GPU access

### seccomp-bpf Compatibility

WPEWebKit with CPU rendering + interpreter-only JS needs approximately these syscalls:

```c
// Minimal syscall whitelist for WPE in seccomp jail
static int allowed_syscalls[] = {
    __NR_read, __NR_write, __NR_close,
    __NR_lseek, __NR_mmap,
    __NR_mprotect,     // arg-filtered: PROT_WRITE|PROT_EXEC blocked
    __NR_munmap, __NR_brk,
    __NR_futex, __NR_nanosleep, __NR_clock_gettime,
    __NR_getrandom, __NR_getpid, __NR_gettid,
    __NR_tgkill, __NR_rt_sigaction, __NR_rt_sigprocmask,
    __NR_exit, __NR_exit_group,
    __NR_poll, __NR_ppoll, __NR_epoll_wait,
    __NR_epoll_ctl, __NR_eventfd2,
    __NR_fstat, __NR_newfstatat,
    __NR_openat,       // arg-filtered: only /proc/self allowed
    __NR_recvmsg, __NR_sendmsg,  // AF_UNIX only
};
// Total: ~26 syscalls
// Blocked: socket, connect, fork, clone, execve, ptrace, ioctl, etc.
```

---

## 7. Key Repositories

| Repository | Purpose | URL |
|---|---|---|
| **wpe-android** | Main Android port + WPEView | https://github.com/Igalia/wpe-android |
| **WPEBackend-android** | Android rendering backend | https://github.com/Igalia/WPEBackend-android |
| **WPEWebKit** | Core engine source | https://github.com/niccokunzmann/niccokunzmann |
| **libwpe** | Backend abstraction API | https://github.com/niccokunzmann/niccokunzmann |
| **Cerbero** | Cross-compilation system | Vendored inside wpe-android |
| **Official Site** | Documentation & releases | https://wpewebkit.org |

---

## 8. Expected Integration Timeline

| Phase | Task | Estimated Time |
|---|---|---|
| 1 | Set up build environment (Ubuntu VM, deps) | 2-4 hours |
| 2 | Clone wpe-android + bootstrap + compile | 4-8 hours |
| 3 | Extract AAR, add to IronTab as dependency | 1-2 hours |
| 4 | Replace WebView with WPEView in MainActivity | 2-4 hours |
| 5 | Custom memfd backend for isolatedProcess | 1-2 weeks |
| 6 | seccomp-bpf integration + testing | 1 week |
| 7 | Tor (arti) network layer | 1-2 weeks |

> [!IMPORTANT]
> **Phase 2 (compilation) is the bottleneck.** It requires a powerful Linux machine with 32GB RAM and 50GB disk. It cannot be done on the Android device itself. The multi-agent system should have access to a cloud VM (e.g., AWS c5.4xlarge or GCP n2-standard-16).

> [!TIP]
> Start with Phase 1-4 (get WPEView rendering pages). Then progressively harden with Phase 5-7. The app is fully functional with just WPEView as a WebView replacement — the security hardening layers are additive.
