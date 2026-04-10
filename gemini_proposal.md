# Phantom-Link: Hardware-Isolated Disposable Browser (Project Blueprint)

## 1. Problem Statement
Current mobile browsers (Chrome, Safari, Firefox) run as standard applications within the Android/iOS user namespace. While they employ software sandboxing (e.g., Chrome’s "Zygote" process), they ultimately share the same **Linux Kernel** as the host operating system.

**The Risk:**
* **Kernel Exploits:** A sophisticated "Zero-Click" or "Zero-Day" exploit can escape the browser sandbox and compromise the host kernel.
* **Data Persistence:** Even "Incognito" modes can leave traces in memory or system caches that are vulnerable to side-channel attacks.
* **Privacy Leakage:** Standard browsers have access to device identifiers (IMEI, Android ID) and sensors unless manually stripped.

## 2. Objective
To build an open-source, **Stateless Hardware-Isolated Browser (SHIB)** that treats every link as a potential threat by executing it inside a **Protected Virtual Machine (pVM)**. The goal is to move the security boundary from the *Software Sandbox* to the *Hardware Hypervisor*.

---

## 3. High-Level Architecture
The project leverages the **Android Virtualization Framework (AVF)** and the **pKVM (Protected KVM)** hypervisor introduced in Android 13/14.



### The Tech Stack
* **Host Wrapper (Android App):** Written in **Kotlin/Compose**. Acts as the UI and Link Intent Handler.
* **Virtual Machine Monitor (VMM):** **crosvm** (written in Rust), optimized for security and memory safety.
* **Guest OS:** **Microdroid** (a minimal Android OS) or a stripped-down **Alpine Linux** (initrd-only).
* **Browser Engine:** **Chromium (Blink)** or **Ladybird** (for a fully memory-safe, non-Chromium alternative).
* **Display Protocol:** **Virtio-GPU** with a **Wayland Proxy** to stream the browser window to the host Android UI.
* **Language for Logic:** **Rust** (used for all security-critical VM orchestration).

---

## 4. Core Logic & Lifecycle

### Step 1: Intent Interception
The app registers as the **Default Browser**. When a link is clicked in WhatsApp/Messages, `Phantom-Link` intercepts the URL.

### Step 2: pVM Instant-Boot
Instead of opening a tab, the app triggers the `VirtualizationService`. 
* A new pVM is spun up from a **Read-Only** system image.
* The pVM is allocated its own dedicated memory slices which are encrypted and inaccessible to the host Android Kernel (enforced by pKVM).

### Step 3: Isolated Execution
The guest OS boots a minimal environment and launches the browser binary. 
* **Network:** Uses a virtualized network interface (`virtio-net`) that can be routed through a built-in Tor or VPN proxy within the VM.
* **Rendering:** The browser renders the page inside the VM. The pixels are sent via `virtio-gpu` to the host.

### Step 4: Hardware-Enforced Teardown
Once the user closes the "tab":
* The `crosvm` process is killed.
* The memory allocated to that pVM is wiped by the hypervisor.
* **Zero Persistence:** No cookies, cache, or malicious scripts survive because the "disk" was a temporary RAM-disk.

---

## 5. Implementation Logic (Pseudo-Code)

### VM Orchestration (Rust/C++)
```rust
// Simplified logic for spawning the isolated environment
fn spawn_isolated_browser(target_url: String) -> Result<(), VMError> {
    let config = VmConfig {
        cpu_count: 2,
        memory_mb: 1024,
        kernel_path: "/assets/microdroid_kernel",
        is_protected: true, // Triggers pKVM hardware isolation
    };

    let mut vm = VirtualMachine::new(config)?;
    
    // Pass the URL as a boot argument to the guest
    vm.set_boot_args(format!("url={}", target_url));
    
    vm.start()?;
    Ok(())
}
```

### Link Routing (Kotlin)
```kotlin
class LinkHandlerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val url = intent.dataString
        if (isSuspicious(url)) {
            // Trigger the pVM Flow
            startIsolatedService(url)
        } else {
            // Option to use standard sandbox for trusted sites
            openStandardBrowser(url)
        }
    }
}
```

---

## 6. Security Analysis: Why this is "Better"
1.  **Mutual Distrust:** The Host OS cannot read the VM's memory; the VM cannot access the Host's files (Contacts, SMS, Photos).
2.  **Exploit Trapping:** If a link contains a Linux Kernel exploit, it hits the **Guest Kernel**. Even if it escapes the Guest Kernel, it is still trapped by the **Hypervisor (pKVM)**.
3.  **No Side-Channels:** Hardware-backed isolation significantly reduces the efficacy of Spectre/Meltdown-style attacks compared to process-level sandboxing.

## 7. Future Enhancements (AI Integration)
Since you work in AI, a "Modern" version of this should include:
* **Pre-Execution Inference:** Run a quantized **DistilBERT** or **Llama-3-8B (via MLC-LLM)** on-device to analyze the link/page metadata before the VM even loads it, assigning a "Risk Score."
* **Computer Vision Phishing Detection:** Use a CV model to analyze the rendered pixels of the page inside the VM to detect UI-spoofing (e.g., a fake Google login page) before the user sees it.
