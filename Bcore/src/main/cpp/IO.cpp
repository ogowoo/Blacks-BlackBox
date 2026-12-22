#include "IO.h"
#include "Log.h"
#include <cstring>
#include <mutex>
#include <shared_mutex>

jmethodID getAbsolutePathMethodId;

namespace {

// Redirect rules: written rarely (bind time / runtime addIORule), read on
// every native open/fopen in the guest process, including render and codec
// threads. A shared_mutex matches that read-mostly pattern: readers run in
// parallel and only hold the lock for the in-memory prefix scan (no logging,
// no allocation beyond the thread_local result buffer, and no call into any
// function that could re-enter open/redirectPath), so there is no lock-order
// or re-entrancy deadlock. The uncontended cost is one atomic reader-count
// update per open, negligible next to the open syscall itself.
std::shared_mutex &relocateRuleMutex() {
    static std::shared_mutex mutex;
    return mutex;
}

list<IO::RelocateInfo> &relocateRules() {
    static list<IO::RelocateInfo> rules;
    return rules;
}

bool startsWithPathPrefix(const char *path, const char *prefix) {
    const size_t len = strlen(prefix);
    return strncmp(path, prefix, len) == 0 &&
           (path[len] == '\0' || path[len] == '/');
}

bool segmentEquals(const char *segment, size_t len, const char *word) {
    return strlen(word) == len && strncmp(segment, word, len) == 0;
}

bool segmentStartsWith(const char *segment, size_t len, const char *prefix) {
    const size_t prefixLen = strlen(prefix);
    return len > prefixLen && strncmp(segment, prefix, prefixLen) == 0 &&
           segment[prefixLen] == '-';
}

bool segmentEndsWith(const char *segment, size_t len, const char *suffix) {
    const size_t suffixLen = strlen(suffix);
    return len >= suffixLen &&
           strncmp(segment + len - suffixLen, suffix, suffixLen) == 0;
}

bool segmentContains(const char *segment, size_t len, const char *needle) {
    const size_t needleLen = strlen(needle);
    if (len < needleLen) {
        return false;
    }
    for (size_t i = 0; i + needleLen <= len; i++) {
        if (strncmp(segment + i, needle, needleLen) == 0) {
            return true;
        }
    }
    return false;
}

}  // namespace

// System resource-overlay artifacts (idmap/.frro, SystemUI overlays) must
// stay invisible to guests, as before -- but matched by exact system
// location, not by substring anywhere in the path. A guest file that merely
// contains "systemui", "resource-cache", "@idmap" or ".frro" in its own
// data/container/external-storage path is no longer blocked. Relative paths
// (guest cwd / openat dirfd) are never blocked. Framework paths reaching
// here are absolute and canonical, so no ".." normalization is done.
bool IO::isBlockedSystemPath(const char *__path) {
    if (__path == nullptr || __path[0] != '/') {
        return false;
    }

    // Overlay idmap/frro store: /data/resource-cache/<flattened>@idmap etc.
    if (startsWithPathPrefix(__path, "/data/resource-cache")) {
        return true;
    }

    // SystemUI / overlay artifacts under system partitions or the system
    // app install area only.
    static const char *const kSystemPrefixes[] = {
            "/system/", "/system_ext/", "/product/", "/vendor/", "/odm/",
            "/apex/", "/data/app/",
    };
    bool underSystemPrefix = false;
    for (const char *prefix : kSystemPrefixes) {
        if (strncmp(__path, prefix, strlen(prefix)) == 0) {
            underSystemPrefix = true;
            break;
        }
    }
    if (!underSystemPrefix) {
        return false;
    }

    const char *segment = __path + 1;
    while (true) {
        const char *slash = strchr(segment, '/');
        const size_t len = slash == nullptr ? strlen(segment)
                                            : static_cast<size_t>(slash - segment);
        const bool isLast = slash == nullptr;
        if (segmentEquals(segment, len, "systemui") ||
            segmentEquals(segment, len, "SystemUI") ||
            segmentEquals(segment, len, "com.android.systemui") ||
            segmentStartsWith(segment, len, "com.android.systemui")) {
            return true;
        }
        if (isLast && (segmentEndsWith(segment, len, ".frro") ||
                       segmentContains(segment, len, "@idmap"))) {
            return true;
        }
        if (isLast) {
            return false;
        }
        segment = slash + 1;
    }
}

const char *IO::redirectPath(const char *__path) {
    if (__path == nullptr) {
        return nullptr;
    }

    // Blocked system paths are rejected by the caller (FileSystemHook,
    // ENOENT) before redirecting; there is deliberately no second,
    // divergent "/dev/null" semantics here anymore.

    static thread_local std::string redirectedPath;
    {
        std::shared_lock<std::shared_mutex> lock(relocateRuleMutex());
        for (const IO::RelocateInfo &info : relocateRules()) {
            const size_t targetLength = info.targetPath.length();
            if (targetLength == 0 || strncmp(__path, info.targetPath.c_str(), targetLength) != 0
                    || (__path[targetLength] != '\0' && __path[targetLength] != '/')
                    || strstr(__path, "/blackbox/") != nullptr) {
                continue;
            }

            redirectedPath = info.relocatePath;
            redirectedPath.append(__path + targetLength);
            return redirectedPath.c_str();
        }
    }
    return __path;
}

jstring IO::redirectPath(JNIEnv *env, jstring path) {
    return BoxCore::redirectPathString(env, path);
}

jobject IO::redirectPath(JNIEnv *env, jobject path) {
    return BoxCore::redirectPathFile(env, path);
}

void IO::addRule(const char *targetPath, const char *relocatePath) {
    if (targetPath == nullptr || relocatePath == nullptr || targetPath[0] == '\0') {
        return;
    }
    // Build (and allocate) outside the lock; only the list insertion is
    // serialized against concurrent redirectPath readers.
    IO::RelocateInfo info{};
    info.targetPath = targetPath;
    info.relocatePath = relocatePath;
    std::unique_lock<std::shared_mutex> lock(relocateRuleMutex());
    relocateRules().push_back(std::move(info));
}

void IO::init(JNIEnv *env) {
    jclass tmpFile = env->FindClass("java/io/File");
    getAbsolutePathMethodId = env->GetMethodID(tmpFile, "getAbsolutePath", "()Ljava/lang/String;");
}
