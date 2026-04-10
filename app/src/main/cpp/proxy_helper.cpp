#include <jni.h>
#include <dlfcn.h>
#include <android/log.h>
#include <cstdlib>

#define TAG "IronTab-ProxyJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

/**
 * JNI helper to configure WebKit network proxy settings via dlsym.
 * 
 * WPE-android's Java API doesn't expose proxy configuration.
 * We use dlsym() to call the native WebKit C API directly:
 *   webkit_network_session_set_proxy_settings(session, mode, settings)
 *
 * This routes all WPE NetworkProcess traffic through a SOCKS5 proxy (Tor).
 */

// WebKit proxy mode enum (from webkit/WebKitNetworkProxySettings.h)
typedef enum {
    WEBKIT_NETWORK_PROXY_MODE_DEFAULT = 0,
    WEBKIT_NETWORK_PROXY_MODE_NO_PROXY = 1,
    WEBKIT_NETWORK_PROXY_MODE_CUSTOM = 2
} WebKitNetworkProxyMode;

// Function pointer types for WebKit API
typedef void* (*webkit_network_session_get_default_func)();
typedef void* (*webkit_network_proxy_settings_new_func)(const char* default_proxy_uri, const char** ignore_hosts);
typedef void  (*webkit_network_session_set_proxy_settings_func)(void* session, int mode, void* settings);
typedef void  (*webkit_network_proxy_settings_free_func)(void* settings);

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_irontab_browser_tor_ProxyHelper_nativeSetProxy(
        JNIEnv *env, jclass clazz, jstring proxy_uri) {

    // Open the WPEWebKit shared library (already loaded by WPE runtime)
    void *webkit_lib = dlopen("libWPEWebKit-2.0.so", RTLD_LAZY | RTLD_NOLOAD);
    if (!webkit_lib) {
        // Try loading it fresh
        webkit_lib = dlopen("libWPEWebKit-2.0.so", RTLD_LAZY);
    }
    if (!webkit_lib) {
        LOGE("Failed to open libWPEWebKit-2.0.so: %s", dlerror());
        return JNI_FALSE;
    }

    // Resolve function pointers
    auto get_default = (webkit_network_session_get_default_func)
            dlsym(webkit_lib, "webkit_network_session_get_default");
    auto new_settings = (webkit_network_proxy_settings_new_func)
            dlsym(webkit_lib, "webkit_network_proxy_settings_new");
    auto set_proxy = (webkit_network_session_set_proxy_settings_func)
            dlsym(webkit_lib, "webkit_network_session_set_proxy_settings");
    auto free_settings = (webkit_network_proxy_settings_free_func)
            dlsym(webkit_lib, "webkit_network_proxy_settings_free");

    if (!get_default || !new_settings || !set_proxy || !free_settings) {
        LOGE("Failed to resolve WebKit proxy functions: %s", dlerror());
        dlclose(webkit_lib);
        return JNI_FALSE;
    }

    LOGI("WebKit proxy functions resolved via dlsym ✓");

    // Get the default network session
    void *session = get_default();
    if (!session) {
        LOGE("webkit_network_session_get_default() returned NULL");
        dlclose(webkit_lib);
        return JNI_FALSE;
    }

    LOGI("Default WebKitNetworkSession: %p", session);

    // Create proxy settings with the SOCKS5 URI
    const char *uri = env->GetStringUTFChars(proxy_uri, nullptr);
    LOGI("Setting WebKit proxy to: %s", uri);

    void *settings = new_settings(uri, nullptr);
    if (!settings) {
        LOGE("webkit_network_proxy_settings_new() failed");
        env->ReleaseStringUTFChars(proxy_uri, uri);
        dlclose(webkit_lib);
        return JNI_FALSE;
    }

    // Apply the proxy settings
    set_proxy(session, WEBKIT_NETWORK_PROXY_MODE_CUSTOM, settings);
    
    LOGI("🧅 WebKit proxy configured: %s", uri);

    // Cleanup
    free_settings(settings);
    env->ReleaseStringUTFChars(proxy_uri, uri);
    dlclose(webkit_lib);

    return JNI_TRUE;
}
