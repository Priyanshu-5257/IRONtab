#include <jni.h>
#include <android/log.h>
#include <unistd.h>
#include <sys/prctl.h>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <errno.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <time.h>

// Android/Linux seccompBPF headers
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <linux/audit.h>

#define LOG_TAG "IronTab-Native"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// Define syscall number offset for arch
#if defined(__aarch64__)
    #define SECCOMP_LOC_SYSCALL 0
#elif defined(__arm__)
    #define SECCOMP_LOC_SYSCALL 0
#elif defined(__i386__)
    #define SECCOMP_LOC_SYSCALL 0
#elif defined(__x86_64__)
    #define SECCOMP_LOC_SYSCALL 0
#endif

#ifndef __NR_mmap
#define __NR_mmap __NR_mmap2
#endif

// A dummy frame buffer representation for 1920x1080 32-bit RGBA
#define FRAME_SIZE (1920 * 1080 * 4)

static int install_seccomp_filter() {
    struct sock_filter filters[] = {
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, SECCOMP_LOC_SYSCALL),
        
        // Allow pure computation and Memory IO
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_read, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
        
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_write, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
        
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_mmap, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),

        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_munmap, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
        
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_mprotect, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
        
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_close, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
        
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_rt_sigreturn, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
        
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_exit, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
        
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_exit_group, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
        
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_clock_gettime, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
        
        // Let nanosleep through for the rendering loop simulation
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_nanosleep, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
        
        // Everything else dies. No network, no forks, no JVM interaction.
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_KILL),
    };

    struct sock_fprog prog;
    prog.len = sizeof(filters) / sizeof(filters[0]);
    prog.filter = filters;

    if (prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &prog) != 0) {
        return -1;
    }
    return 0;
}

#include "font8x8_basic.h"

// Rasterizes text using 8x8 bitmap font scaled 3x (24x24 font size)
static void draw_text_8x8(uint32_t* pixels, const char* str, int start_x, int start_y, uint32_t bg_color, uint32_t text_color) {
    // Fill background for the text bounds crudely
    for(int y = 0; y < 1080; y++) {
        for(int x = 0; x < 1920; x++) {
            pixels[y * 1920 + x] = bg_color;
        }
    }
    
    int x = start_x;
    int y = start_y;
    int scale = 3; 
    
    while(*str) {
        char ch = *str;
        if(ch == '\n' || ch == '\r') {
            if (ch == '\n') {
                y += (8 * scale) + 6;
                x = start_x;
            }
            str++;
            continue;
        }
        if(x + (8 * scale) > 1900) { 
            y += (8 * scale) + 6; 
            x = start_x; 
        }
        if(y + (8 * scale) > 1070) break; 
        
        if (ch >= 0 && ch <= 127) {
            unsigned char* bitmap = font8x8_basic[(int)ch];
            for (int r = 0; r < 8; r++) {
                for (int c = 0; c < 8; c++) {
                    if (bitmap[r] & (1 << c)) {
                        for(int dy = 0; dy < scale; dy++) {
                           for(int dx = 0; dx < scale; dx++) {
                               pixels[(y + (r * scale) + dy) * 1920 + (x + (c * scale) + dx)] = text_color;
                           }
                        }
                    }
                }
            }
        }
        x += (8 * scale) + 2;
        str++;
    }
}

static void render_loop(int pixelFd, int socketFd) {
    // Map the shared memory to write pixels directly
    void* buffer = mmap(NULL, FRAME_SIZE, PROT_READ | PROT_WRITE, MAP_SHARED, pixelFd, 0);
    if (buffer == MAP_FAILED) {
        return;
    }
    
    uint32_t* pixels = (uint32_t*) buffer;
    
    // 64KB buffer for HTML source
    const int BUF_SIZE = 64 * 1024;
    char raw_html[BUF_SIZE];
    memset(raw_html, 0, BUF_SIZE);
    char clean_text[BUF_SIZE];
    memset(clean_text, 0, BUF_SIZE);
    bool layout_ready = false;
    
    // Fetch the HTML source code over the isolated AF_UNIX socket
    if (socketFd > 0) {
        const char* req = "GET\n";
        write(socketFd, req, strlen(req));
        
        // Read in a loop to get full response
        int total = 0;
        while(total < BUF_SIZE - 1) {
            int n = read(socketFd, raw_html + total, BUF_SIZE - 1 - total);
            if (n <= 0) break;
            total += n;
        }
        raw_html[total] = '\0';
        
        if (total > 0) {
            // ---- HTML Tag Stripping ----
            int out = 0;
            bool in_tag = false;
            bool in_script = false;
            bool in_style = false;
            bool last_was_space = false;
            
            for (int i = 0; i < total && out < BUF_SIZE - 2; i++) {
                char c = raw_html[i];
                
                if (c == '<') {
                    in_tag = true;
                    
                    // Check for block-level tags to insert newlines
                    const char* rest = raw_html + i;
                    if (strncasecmp(rest, "<br", 3) == 0 ||
                        strncasecmp(rest, "<p", 2) == 0 ||
                        strncasecmp(rest, "<div", 4) == 0 ||
                        strncasecmp(rest, "<li", 3) == 0 ||
                        strncasecmp(rest, "<h1", 3) == 0 ||
                        strncasecmp(rest, "<h2", 3) == 0 ||
                        strncasecmp(rest, "<h3", 3) == 0 ||
                        strncasecmp(rest, "<h4", 3) == 0 ||
                        strncasecmp(rest, "<tr", 3) == 0 ||
                        strncasecmp(rest, "</p", 3) == 0 ||
                        strncasecmp(rest, "</div", 5) == 0 ||
                        strncasecmp(rest, "</h", 3) == 0) {
                        clean_text[out++] = '\n';
                        last_was_space = false;
                    }
                    
                    // Detect <script> and <style> blocks
                    if (strncasecmp(rest, "<script", 7) == 0) in_script = true;
                    if (strncasecmp(rest, "<style", 6) == 0) in_style = true;
                    if (strncasecmp(rest, "</script", 8) == 0) in_script = false;
                    if (strncasecmp(rest, "</style", 7) == 0) in_style = false;
                    
                    continue;
                }
                
                if (c == '>') {
                    in_tag = false;
                    continue;
                }
                
                if (in_tag || in_script || in_style) continue;
                
                // Decode basic HTML entities
                if (c == '&' && i + 2 < total) {
                    const char* ent = raw_html + i;
                    if (strncmp(ent, "&amp;", 5) == 0) { clean_text[out++] = '&'; i += 4; continue; }
                    if (strncmp(ent, "&lt;", 4) == 0) { clean_text[out++] = '<'; i += 3; continue; }
                    if (strncmp(ent, "&gt;", 4) == 0) { clean_text[out++] = '>'; i += 3; continue; }
                    if (strncmp(ent, "&nbsp;", 6) == 0) { clean_text[out++] = ' '; i += 5; continue; }
                    if (strncmp(ent, "&quot;", 6) == 0) { clean_text[out++] = '"'; i += 5; continue; }
                    if (strncmp(ent, "&#39;", 5) == 0) { clean_text[out++] = '\''; i += 4; continue; }
                }
                
                // Collapse whitespace
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    if (!last_was_space) {
                        clean_text[out++] = ' ';
                        last_was_space = true;
                    }
                    continue;
                }
                
                last_was_space = false;
                
                // Only emit printable ASCII
                if (c >= 32 && c <= 126) {
                    clean_text[out++] = c;
                }
            }
            clean_text[out] = '\0';
            layout_ready = true;
        } else {
            sprintf(clean_text, "Error reading from isolated network socket.");
            layout_ready = true;
        }
    }
    
    uint8_t c = 0;
    
    // This loop effectively breaks the JNI thread forever, achieving Binder Severance.
    while(1) {
        c++;
        if(layout_ready) {
            // Draw stripped text using pure Native Software rasterization
            draw_text_8x8(pixels, clean_text, 10, 10, 0xFF121212, 0xFF00FF00); // Green text on dark bg
        } else {
            // Loading screen / Mock Gradient
            for(int y = 0; y < 1080; y++) {
                for(int x = 0; x < 1920; x++) {
                    pixels[y * 1920 + x] = 0xFF000000 | ((x % 256) << 16) | (((y + c) % 256) << 8) | (c % 256);
                }
            }
        }
        
        // Simulate a 16ms frame (approx 60fps)
        struct timespec ts;
        ts.tv_sec = 0;
        ts.tv_nsec = 16000000;
        nanosleep(&ts, NULL);
    }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_irontab_browser_engine_EngineService_nativeInitEngine(
        JNIEnv* env,
        jobject thiz,
        jstring url,
        jint pixelFd,
        jint socketFd,
        jint eventFd) {
    
    const char* url_str = env->GetStringUTFChars(url, nullptr);
    LOGI("========================================");
    LOGI("IronTab Sandbox Initializing");
    LOGI("URL: %s", url_str);
    LOGI("========================================");
    env->ReleaseStringUTFChars(url, url_str);

    // 1. Process Hardening
    prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0);
    prctl(PR_SET_DUMPABLE, 0, 0, 0, 0);
    prctl(PR_SET_NAME, "IronTab-Renderer", 0, 0, 0);
    
    // 2. Install BPF Filter
    install_seccomp_filter();
    
    // 3. Fall into the infinite isolated rendering pipeline.
    // At this exact point, standard Android Binder operations are strictly blockaded. 
    // Attempting to return to JVM would trigger SIGSYS since JVM makes huge amounts of syscalls.
    render_loop(pixelFd, socketFd);
    
    return 1L;
}

extern "C" JNIEXPORT void JNICALL
Java_com_irontab_browser_engine_EngineService_nativeDestroyEngine(
        JNIEnv* env,
        jobject thiz,
        jlong handle) {
    LOGI("Destroying engine");
}