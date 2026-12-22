#include <sys/system_properties.h>
#include <cstring>
#include <mutex>
#include <shared_mutex>
#include <string>
#include "./xdl.h"
#include <android/log.h>
#include <dlfcn.h>
#include "Dobby/dobby.h"
#include "VirtualSpoof.h"


#define LOG_TAG "VirtualSpoof"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)

static int (*orig_system_property_get)(const char *name, char *value) = nullptr;
static std::shared_mutex g_spoof_mutex;
static std::string g_manufacturer = "Google";
static std::string g_brand = "google";
static std::string g_model = "Pixel 6";
static std::string g_device = "oriole";
static std::string g_product = "oriole";
static std::string g_fingerprint = "google/oriole/oriole:12/SP1A.210812.015/7679548:user/release-keys";
static std::string g_serial = "1A2B3C4D5E6F";

// Callers allocate PROP_VALUE_MAX bytes (bionic contract). Truncate a
// longer custom-profile value instead of overflowing the caller's buffer.
static int copy_spoofed_value(const std::string &source, char *value) {
    const size_t maxLen = PROP_VALUE_MAX - 1;
    const size_t len = source.size() < maxLen ? source.size() : maxLen;
    memcpy(value, source.c_str(), len);
    value[len] = '\0';
    return static_cast<int>(len);
}

void setDeviceSpoofValues(
        const char *manufacturer,
        const char *brand,
        const char *model,
        const char *device,
        const char *product,
        const char *fingerprint,
        const char *serial) {
    std::string manufacturerCopy;
    std::string modelCopy;
    {
        std::unique_lock<std::shared_mutex> lock(g_spoof_mutex);
        if (manufacturer != nullptr) g_manufacturer = manufacturer;
        if (brand != nullptr) g_brand = brand;
        if (model != nullptr) g_model = model;
        if (device != nullptr) g_device = device;
        if (product != nullptr) g_product = product;
        if (fingerprint != nullptr) g_fingerprint = fingerprint;
        if (serial != nullptr) g_serial = serial;
        manufacturerCopy = g_manufacturer;
        modelCopy = g_model;
    }
    // Log outside the lock: logging may itself read properties.
    LOGD("[spoof] Updated profile: %s %s", manufacturerCopy.c_str(), modelCopy.c_str());
}


int my_system_property_get(const char *name, char *value) {
    // Null arguments: do not dereference; forward to the original exactly
    // as an unhooked call would behave (never under our lock).
    if (name == nullptr || value == nullptr) {
        if (orig_system_property_get) {
            return orig_system_property_get(name, value);
        }
        if (value != nullptr) {
            value[0] = '\0';
        }
        return 0;
    }
    {
        // Read-mostly: shared lock, and only memcpy out while holding it.
        // The original function is never called under the lock, so a
        // property read from driver/HWUI threads cannot deadlock against
        // a profile update or against re-entrant property reads.
        std::shared_lock<std::shared_mutex> lock(g_spoof_mutex);
        if (strcmp(name, "ro.product.model") == 0) {
            return copy_spoofed_value(g_model, value);
        }
        if (strcmp(name, "ro.product.brand") == 0) {
            return copy_spoofed_value(g_brand, value);
        }
        if (strcmp(name, "ro.product.manufacturer") == 0) {
            return copy_spoofed_value(g_manufacturer, value);
        }
        if (strcmp(name, "ro.product.device") == 0) {
            return copy_spoofed_value(g_device, value);
        }
        if (strcmp(name, "ro.product.name") == 0) {
            return copy_spoofed_value(g_product, value);
        }
        if (strcmp(name, "ro.build.fingerprint") == 0) {
            return copy_spoofed_value(g_fingerprint, value);
        }
        if (strcmp(name, "ro.serialno") == 0) {
            return copy_spoofed_value(g_serial, value);
        }
    }
    if (orig_system_property_get) {
        return orig_system_property_get(name, value);
    }
    value[0] = '\0';
    return 0;
}

void install_property_get_hook() {
    void* handle = xdl_open("libc.so", XDL_DEFAULT);
    if (handle == nullptr) {
        LOGD("Spoof hook failed: libc.so not found");
        return;
    }
    void* target = xdl_dsym(handle, "__system_property_get", nullptr);
    if (target) {
        if (DobbyHook(target, (void*)my_system_property_get, (void**)&orig_system_property_get) == 0) {
            LOGD("Spoof installed successfully");
        } else {
            LOGD("Spoof hook failed");
        }
        xdl_close(handle);
    } else{
        xdl_close(handle);
    }

}


__attribute__((constructor)) void init_virtual_spoof()
{
    install_property_get_hook();
    LOGD("VirtualSpoof: __system_property_get hook loaded");
}
