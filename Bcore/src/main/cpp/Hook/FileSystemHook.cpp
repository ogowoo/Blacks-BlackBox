#include "FileSystemHook.h"

#include "Dobby/dobby.h"
#include "IO.h"
#include "Log.h"
#include "xdl.h"

#include <cerrno>
#include <cstdlib>
#include <dlfcn.h>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <sys/stat.h>
#include <string>
#include <unistd.h>

using OpenFunction = int (*)(const char *pathname, int flags, ...);
using OpenAtFunction = int (*)(int dirfd, const char *pathname, int flags, ...);
using FopenFunction = FILE *(*)(const char *pathname, const char *mode);

static OpenFunction orig_open = nullptr;
static OpenFunction orig_open64 = nullptr;
static OpenAtFunction orig_openat = nullptr;
static OpenAtFunction orig_openat64 = nullptr;
static FopenFunction orig_fopen = nullptr;
static FopenFunction orig_fopen64 = nullptr;

// Defined below (mvp32 exec redirection); declared here for init().
#include <spawn.h>
#include <sys/types.h>
using ExecveFunction = int (*)(const char *, char *const *, char *const *);
using PosixSpawnFunction = int (*)(pid_t *, const char *,
                                   const posix_spawn_file_actions_t *,
                                   const posix_spawnattr_t *,
                                   char *const *, char *const *);
using ChdirFunction = int (*)(const char *);
static ExecveFunction orig_execve = nullptr;
static PosixSpawnFunction orig_posix_spawn = nullptr;
static PosixSpawnFunction orig_posix_spawnp = nullptr;
static ChdirFunction orig_chdir = nullptr;
static int new_execve(const char *, char *const *, char *const *);
static int new_posix_spawn(pid_t *, const char *,
                           const posix_spawn_file_actions_t *,
                           const posix_spawnattr_t *,
                           char *const *, char *const *);
static int new_posix_spawnp(pid_t *, const char *,
                            const posix_spawn_file_actions_t *,
                            const posix_spawnattr_t *,
                            char *const *, char *const *);
static int new_chdir(const char *);


// mvp45: stat/access/unlink/rename family redirection. open/fopen were
// redirected but stat was not: SQLite compares the inode from stat(path)
// against fstat(fd) to detect a moved database; with the literal guest
// path stat resolved to the host app's directory (different inode or
// ENOENT), every write failed SQLITE_READONLY_DBMOVED -- Finsky appstate
// inserts died, install state 5, status_code=6400, session abandoned
// before any download (mvp44 log 12:00:08). Path-taking libc calls must
// all resolve through the same redirection as open.
using StatFunction = int (*)(const char *, struct stat *);
using Stat64Function = int (*)(const char *, struct stat64 *);
using FstatatFunction = int (*)(int, const char *, struct stat *, int);
using Fstatat64Function = int (*)(int, const char *, struct stat64 *, int);
using FaccessatFunction = int (*)(int, const char *, int, int);
using UnlinkatFunction = int (*)(int, const char *, int);
using RenameatFunction = int (*)(int, const char *, int, const char *);
using MkdiratFunction = int (*)(int, const char *, mode_t);
// statx (API 30+ in bionic headers; APP_PLATFORM is 24, so declare the
// kernel struct opaquely -- we only pass the buffer through).
struct StatxBuf { char bytes[256]; };
using StatxFunction = int (*)(int, const char *, int, unsigned int, StatxBuf *);
using TruncateFunction = int (*)(const char *, off_t);
using Truncate64Function = int (*)(const char *, off64_t);
static StatFunction orig_stat = nullptr;
static StatFunction orig_lstat = nullptr;
static Stat64Function orig_stat64 = nullptr;
static Stat64Function orig_lstat64 = nullptr;
static FstatatFunction orig_fstatat = nullptr;
static Fstatat64Function orig_fstatat64 = nullptr;
static FaccessatFunction orig_faccessat = nullptr;
static UnlinkatFunction orig_unlinkat = nullptr;
static RenameatFunction orig_renameat = nullptr;
static MkdiratFunction orig_mkdirat = nullptr;
static StatxFunction orig_statx = nullptr;
static TruncateFunction orig_truncate = nullptr;
static Truncate64Function orig_truncate64 = nullptr;
static int new_stat(const char *, struct stat *);
static int new_lstat(const char *, struct stat *);
static int new_stat64(const char *, struct stat64 *);
static int new_lstat64(const char *, struct stat64 *);
static int new_fstatat(int, const char *, struct stat *, int);
static int new_fstatat64(int, const char *, struct stat64 *, int);
static int new_faccessat(int, const char *, int, int);
static int new_unlinkat(int, const char *, int);
static int new_renameat(int, const char *, int, const char *);
static int new_mkdirat(int, const char *, mode_t);
static int new_statx(int, const char *, int, unsigned int, StatxBuf *);
static int new_truncate(const char *, off_t);
static int new_truncate64(const char *, off64_t);

// Single blocked-path semantics for open/openat/fopen: exact system
// locations only (IO::isBlockedSystemPath), rejected with ENOENT.
// Guest-owned files whose names merely contain those substrings pass.
static bool isBlockedPath(const char *pathname) {
    return IO::isBlockedSystemPath(pathname);
}

static bool isNativeSavePath(const char *pathname) {
    return pathname != nullptr && (
            strstr(pathname, "CCGameManager") != nullptr ||
            strstr(pathname, "CCLocalLevels") != nullptr);
}

static bool requiresMode(int flags) {
    if ((flags & O_CREAT) != 0) {
        return true;
    }
#ifdef O_TMPFILE
    return (flags & O_TMPFILE) == O_TMPFILE;
#else
    return false;
#endif
}

static int callOriginalOpen(OpenFunction original, const char *pathname, int flags,
                            va_list args) {
    if (original == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    if (requiresMode(flags)) {
        const mode_t mode = va_arg(args, mode_t);
        return original(pathname, flags, mode);
    }
    return original(pathname, flags);
}

static int callOriginalOpenAt(OpenAtFunction original, int dirfd, const char *pathname,
                              int flags, va_list args) {
    if (original == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    if (requiresMode(flags)) {
        const mode_t mode = va_arg(args, mode_t);
        return original(dirfd, pathname, flags, mode);
    }
    return original(dirfd, pathname, flags);
}

static void logSaveFileAttempt(const char *operation, const char *originalPath,
                               const char *redirectedPath, const char *details,
                               int result, int savedErrno) {
    if (!isNativeSavePath(originalPath)) {
        return;
    }
    ALOGD("FileSystemHook: %s %s -> %s %s result=%d errno=%d", operation,
          originalPath, redirectedPath == nullptr ? "(null)" : redirectedPath,
          details == nullptr ? "" : details, result, result < 0 ? savedErrno : 0);
}

static void logDbOpen(const char *path, const char *redirected, int result);

static int new_open(const char *pathname, int flags, ...) {
    if (isBlockedPath(pathname)) {
        ALOGD("FileSystemHook: Blocking problematic file access: %s", pathname);
        errno = ENOENT;
        return -1;
    }

    const char *redirectedPath = IO::redirectPath(pathname);
    va_list args;
    va_start(args, flags);
    const int result = callOriginalOpen(orig_open, redirectedPath, flags, args);
    va_end(args);
    logDbOpen(pathname, redirectedPath, result);
    const int savedErrno = errno;
    if (isNativeSavePath(pathname)) {
        char details[24];
        snprintf(details, sizeof(details), "flags=0x%x", flags);
        logSaveFileAttempt("open", pathname, redirectedPath, details, result, savedErrno);
    }
    errno = savedErrno;
    return result;
}

static int new_open64(const char *pathname, int flags, ...) {
    if (isBlockedPath(pathname)) {
        ALOGD("FileSystemHook: Blocking problematic file access (64): %s", pathname);
        errno = ENOENT;
        return -1;
    }

    const char *redirectedPath = IO::redirectPath(pathname);
    va_list args;
    va_start(args, flags);
    const int result = callOriginalOpen(orig_open64, redirectedPath, flags, args);
    va_end(args);
    const int savedErrno = errno;
    if (isNativeSavePath(pathname)) {
        char details[24];
        snprintf(details, sizeof(details), "flags=0x%x", flags);
        logSaveFileAttempt("open64", pathname, redirectedPath, details, result, savedErrno);
    }
    errno = savedErrno;
    return result;
}

static int new_openat(int dirfd, const char *pathname, int flags, ...) {
    if (isBlockedPath(pathname)) {
        ALOGD("FileSystemHook: Blocking problematic file access (at): %s", pathname);
        errno = ENOENT;
        return -1;
    }

    const char *redirectedPath = IO::redirectPath(pathname);
    va_list args;
    va_start(args, flags);
    const int result = callOriginalOpenAt(orig_openat, dirfd, redirectedPath, flags, args);
    va_end(args);
    logDbOpen(pathname, redirectedPath, result);
    const int savedErrno = errno;
    if (isNativeSavePath(pathname)) {
        char details[24];
        snprintf(details, sizeof(details), "flags=0x%x", flags);
        logSaveFileAttempt("openat", pathname, redirectedPath, details, result, savedErrno);
    }
    errno = savedErrno;
    return result;
}

static int new_openat64(int dirfd, const char *pathname, int flags, ...) {
    if (isBlockedPath(pathname)) {
        ALOGD("FileSystemHook: Blocking problematic file access (at64): %s", pathname);
        errno = ENOENT;
        return -1;
    }

    const char *redirectedPath = IO::redirectPath(pathname);
    va_list args;
    va_start(args, flags);
    const int result = callOriginalOpenAt(orig_openat64, dirfd, redirectedPath, flags, args);
    va_end(args);
    const int savedErrno = errno;
    if (isNativeSavePath(pathname)) {
        char details[24];
        snprintf(details, sizeof(details), "flags=0x%x", flags);
        logSaveFileAttempt("openat64", pathname, redirectedPath, details, result, savedErrno);
    }
    errno = savedErrno;
    return result;
}

static FILE *new_fopen(const char *pathname, const char *mode) {
    if (isBlockedPath(pathname)) {
        ALOGD("FileSystemHook: Blocking problematic fopen access: %s", pathname);
        errno = ENOENT;
        return nullptr;
    }

    const char *redirectedPath = IO::redirectPath(pathname);
    FILE *result = orig_fopen == nullptr ? nullptr : orig_fopen(redirectedPath, mode);
    if (orig_fopen == nullptr) {
        errno = ENOSYS;
    }
    const int savedErrno = errno;
    logSaveFileAttempt("fopen", pathname, redirectedPath, mode,
                       result == nullptr ? -1 : 0, savedErrno);
    errno = savedErrno;
    return result;
}

static FILE *new_fopen64(const char *pathname, const char *mode) {
    if (isBlockedPath(pathname)) {
        ALOGD("FileSystemHook: Blocking problematic fopen64 access: %s", pathname);
        errno = ENOENT;
        return nullptr;
    }

    const char *redirectedPath = IO::redirectPath(pathname);
    FILE *result = orig_fopen64 == nullptr ? nullptr : orig_fopen64(redirectedPath, mode);
    if (orig_fopen64 == nullptr) {
        errno = ENOSYS;
    }
    const int savedErrno = errno;
    logSaveFileAttempt("fopen64", pathname, redirectedPath, mode,
                       result == nullptr ? -1 : 0, savedErrno);
    errno = savedErrno;
    return result;
}


namespace {
std::string redirectedCopyOf(const char *path) {
    const char *r = IO::redirectPath(path);
    return r == nullptr ? std::string() : std::string(r);
}
}  // namespace

// mvp47 DbDiag: SQLITE_READONLY_DBMOVED persisted in mvp46 (21x,
// Finsky appstate INSERT) even with the stat hook live and the alias
// sharing log present, while the frosting DB in the same process
// wrote fine. unixHasMoved() stats the DB path and compares ino/dev
// against the open fd; if the path stat resolves elsewhere (or
// fails) every write aborts. Log .db stat/open hits (rate-limited)
// with path -> redirected, result and ino/dev so the next log shows
// exactly which path form SQLite stats and whether it lands on the
// container file. No DbDiag stat line next to a DBMOVED would mean
// SQLite is not reaching libc stat (statx / direct syscall), which
// the new statx hook below also covers/logs.
#include <atomic>
static std::atomic<int> g_dbDiagCount{0};
static bool isDbPath(const char *path) {
    return path != nullptr && strstr(path, ".db") != nullptr;
}
static void logDbStat(const char *op, const char *path, const char *redirected,
                      int result, const struct stat *st) {
    if (!isDbPath(path)) return;
    if (g_dbDiagCount.fetch_add(1) >= 100) return;
    const int savedErrno = errno;
    ALOGD("DbDiag: %s %s -> %s result=%d errno=%d ino=%llu dev=%llu", op,
          path, redirected == nullptr ? "(null)" : redirected, result,
          result < 0 ? savedErrno : 0,
          result == 0 && st != nullptr
                  ? static_cast<unsigned long long>(st->st_ino) : 0ULL,
          result == 0 && st != nullptr
                  ? static_cast<unsigned long long>(st->st_dev) : 0ULL);
    errno = savedErrno;
}
static void logDbOpen(const char *path, const char *redirected, int result) {
    if (!isDbPath(path)) return;
    if (g_dbDiagCount.fetch_add(1) >= 100) return;
    const int savedErrno = errno;
    ALOGD("DbDiag: open %s -> %s result=%d errno=%d", path,
          redirected == nullptr ? "(null)" : redirected, result,
          result < 0 ? savedErrno : 0);
    errno = savedErrno;
}

static int new_stat(const char *path, struct stat *st) {
    if (orig_stat == nullptr) { errno = ENOSYS; return -1; }
    const char *redirected = IO::redirectPath(path);
    const int result = orig_stat(redirected, st);
    logDbStat("stat", path, redirected, result, st);
    return result;
}
static int new_lstat(const char *path, struct stat *st) {
    if (orig_lstat == nullptr) { errno = ENOSYS; return -1; }
    const char *redirected = IO::redirectPath(path);
    const int result = orig_lstat(redirected, st);
    logDbStat("lstat", path, redirected, result, st);
    return result;
}
static int new_stat64(const char *path, struct stat64 *st) {
    if (orig_stat64 == nullptr) { errno = ENOSYS; return -1; }
    return orig_stat64(IO::redirectPath(path), st);
}
static int new_lstat64(const char *path, struct stat64 *st) {
    if (orig_lstat64 == nullptr) { errno = ENOSYS; return -1; }
    return orig_lstat64(IO::redirectPath(path), st);
}
static int new_fstatat(int dirfd, const char *path, struct stat *st, int flags) {
    if (orig_fstatat == nullptr) { errno = ENOSYS; return -1; }
    // Relative paths resolve against dirfd (already a real fd); only
    // absolute guest paths redirect.
    const char *p = (path != nullptr && path[0] == '/') ? IO::redirectPath(path) : path;
    const int result = orig_fstatat(dirfd, p, st, flags);
    logDbStat("fstatat", path, p, result, st);
    return result;
}
static int new_statx(int dirfd, const char *path, int flags, unsigned int mask,
                     StatxBuf *buf) {
    if (orig_statx == nullptr) { errno = ENOSYS; return -1; }
    const char *p = (path != nullptr && path[0] == '/') ? IO::redirectPath(path) : path;
    const int result = orig_statx(dirfd, p, flags, mask, buf);
    if (isDbPath(path) && g_dbDiagCount.fetch_add(1) < 100) {
        const int savedErrno = errno;
        ALOGD("DbDiag: statx %s -> %s result=%d errno=%d", path,
              p == nullptr ? "(null)" : p, result, result < 0 ? savedErrno : 0);
        errno = savedErrno;
    }
    return result;
}
static int new_fstatat64(int dirfd, const char *path, struct stat64 *st, int flags) {
    if (orig_fstatat64 == nullptr) { errno = ENOSYS; return -1; }
    const char *p = (path != nullptr && path[0] == '/') ? IO::redirectPath(path) : path;
    return orig_fstatat64(dirfd, p, st, flags);
}
static int new_faccessat(int dirfd, const char *path, int mode, int flags) {
    if (orig_faccessat == nullptr) { errno = ENOSYS; return -1; }
    const char *p = (path != nullptr && path[0] == '/') ? IO::redirectPath(path) : path;
    return orig_faccessat(dirfd, p, mode, flags);
}
static int new_unlinkat(int dirfd, const char *path, int flags) {
    if (orig_unlinkat == nullptr) { errno = ENOSYS; return -1; }
    const char *p = (path != nullptr && path[0] == '/') ? IO::redirectPath(path) : path;
    return orig_unlinkat(dirfd, p, flags);
}
static int new_renameat(int oldDirfd, const char *oldPath, int newDirfd,
                        const char *newPath) {
    if (orig_renameat == nullptr) { errno = ENOSYS; return -1; }
    std::string oldCopy = (oldPath != nullptr && oldPath[0] == '/')
            ? redirectedCopyOf(oldPath) : std::string(oldPath == nullptr ? "" : oldPath);
    std::string newCopy = (newPath != nullptr && newPath[0] == '/')
            ? redirectedCopyOf(newPath) : std::string(newPath == nullptr ? "" : newPath);
    return orig_renameat(oldDirfd, oldCopy.c_str(), newDirfd, newCopy.c_str());
}
static int new_mkdirat(int dirfd, const char *path, mode_t mode) {
    if (orig_mkdirat == nullptr) { errno = ENOSYS; return -1; }
    const char *p = (path != nullptr && path[0] == '/') ? IO::redirectPath(path) : path;
    return orig_mkdirat(dirfd, p, mode);
}
static int new_truncate(const char *path, off_t length) {
    if (orig_truncate == nullptr) { errno = ENOSYS; return -1; }
    return orig_truncate(IO::redirectPath(path), length);
}
static int new_truncate64(const char *path, off64_t length) {
    if (orig_truncate64 == nullptr) { errno = ENOSYS; return -1; }
    return orig_truncate64(IO::redirectPath(path), length);
}

template<typename Function>
static bool installHook(void *target, void *replacement, Function *original,
                        const char *symbolName) {
    if (target == nullptr) {
        ALOGD("FileSystemHook: libc %s symbol was not found", symbolName);
        return false;
    }

    void *trampoline = nullptr;
    const int result = DobbyHook(target, replacement, &trampoline);
    if (result != 0 || trampoline == nullptr) {
        *original = reinterpret_cast<Function>(target);
        ALOGE("FileSystemHook: Could not hook libc %s (result=%d)", symbolName, result);
        return false;
    }

    *original = reinterpret_cast<Function>(trampoline);
    ALOGD("FileSystemHook: Hooked libc %s", symbolName);
    return true;
}

// mvp46: on LP64 bionic the *64 variants are aliases of the plain symbols
// (stat==stat64, lstat==lstat64, fstatat==fstatat64, truncate==truncate64,
// same address). mvp45 DobbyHooked both names at the same address: the
// second hook's trampoline leads back into the first replacement, and the
// replacements tail-call their orig_*, so stat64 spun forever -- every
// guest main thread hung in UnixFileSystem.getBooleanAttributes0
// (File.isDirectory in DeviceSpoofManager) before first frame, black
// screen for all apps (mvp45 log 12:28-12:31, MIUIScout HANG). Hook each
// aliased pair once and share the trampoline, as open/open64 already did.
template<typename Function, typename Function64>
static void installHookPair(void *handle, const char *name, void *replacement,
                            Function *original, const char *name64,
                            void *replacement64, Function64 *original64) {
    void *address = xdl_sym(handle, name, nullptr);
    void *address64 = xdl_sym(handle, name64, nullptr);
    installHook(address, replacement, original, name);
    if (address64 == address && *original != nullptr) {
        *original64 = reinterpret_cast<Function64>(*original);
        ALOGD("FileSystemHook: libc %s aliases %s, sharing hook", name64, name);
    } else if (address64 != nullptr) {
        installHook(address64, replacement64, original64, name64);
    } else {
        *original64 = reinterpret_cast<Function64>(*original);
    }
}

void FileSystemHook::init() {
    ALOGD("FileSystemHook: Initializing native path redirection");

    void *handle = xdl_open("libc.so", XDL_DEFAULT);
    if (handle == nullptr) {
        ALOGE("FileSystemHook: Failed to open libc.so");
        return;
    }

    void *openAddress = xdl_sym(handle, "open", nullptr);
    void *open64Address = xdl_sym(handle, "open64", nullptr);
    installHook(openAddress, reinterpret_cast<void *>(new_open), &orig_open, "open");
    if (open64Address == openAddress && orig_open != nullptr) {
        orig_open64 = orig_open;
    } else if (open64Address != nullptr) {
        installHook(open64Address, reinterpret_cast<void *>(new_open64), &orig_open64, "open64");
    } else {
        orig_open64 = orig_open;
    }

    void *openatAddress = xdl_sym(handle, "openat", nullptr);
    void *openat64Address = xdl_sym(handle, "openat64", nullptr);
    installHook(openatAddress, reinterpret_cast<void *>(new_openat), &orig_openat, "openat");
    if (openat64Address == openatAddress && orig_openat != nullptr) {
        orig_openat64 = orig_openat;
    } else if (openat64Address != nullptr) {
        installHook(openat64Address, reinterpret_cast<void *>(new_openat64),
                    &orig_openat64, "openat64");
    } else {
        orig_openat64 = orig_openat;
    }

    void *fopenAddress = xdl_sym(handle, "fopen", nullptr);
    void *fopen64Address = xdl_sym(handle, "fopen64", nullptr);
    installHook(fopenAddress, reinterpret_cast<void *>(new_fopen), &orig_fopen, "fopen");
    if (fopen64Address == fopenAddress && orig_fopen != nullptr) {
        orig_fopen64 = orig_fopen;
    } else if (fopen64Address != nullptr) {
        installHook(fopen64Address, reinterpret_cast<void *>(new_fopen64),
                    &orig_fopen64, "fopen64");
    } else {
        orig_fopen64 = orig_fopen;
    }

    installHook(xdl_sym(handle, "execve", nullptr),
                reinterpret_cast<void *>(new_execve), &orig_execve, "execve");
    installHook(xdl_sym(handle, "posix_spawn", nullptr),
                reinterpret_cast<void *>(new_posix_spawn), &orig_posix_spawn,
                "posix_spawn");
    installHook(xdl_sym(handle, "posix_spawnp", nullptr),
                reinterpret_cast<void *>(new_posix_spawnp), &orig_posix_spawnp,
                "posix_spawnp");
    installHook(xdl_sym(handle, "chdir", nullptr),
                reinterpret_cast<void *>(new_chdir), &orig_chdir, "chdir");

    installHookPair(handle, "stat", reinterpret_cast<void *>(new_stat),
                    &orig_stat, "stat64", reinterpret_cast<void *>(new_stat64),
                    &orig_stat64);
    installHookPair(handle, "lstat", reinterpret_cast<void *>(new_lstat),
                    &orig_lstat, "lstat64", reinterpret_cast<void *>(new_lstat64),
                    &orig_lstat64);
    installHookPair(handle, "fstatat", reinterpret_cast<void *>(new_fstatat),
                    &orig_fstatat, "fstatat64",
                    reinterpret_cast<void *>(new_fstatat64), &orig_fstatat64);
    // mvp47: do NOT DobbyHook the thin bionic wrappers access/unlink/
    // rmdir/rename/mkdir. Each is a few instructions tail-calling its
    // *at counterpart (rmdir.cpp: return unlinkat(AT_FDCWD, path,
    // AT_REMOVEDIR); likewise unlink/access/mkdir/rename), and
    // patching rmdir's entry produced SIGILL at rmdir+0 on first call
    // (mvp46 log 14:14:51.544, SessionManager via libjavacore
    // Linux_remove, tombstone pc=libc rmdir+0) -- the patch itself,
    // not the replacement, was bad. stat/lstat stay hooked (same
    // wrapper shape, but heavily exercised since mvp45 with no
    // SIGILL, and SQLite may call stat directly); truncate stays
    // hooked (syscall stub, not a wrapper).
    // mvp48: mvp47 skipped the thin wrappers yet Cronet's network
    // thread still died SIGILL at libc rmdir+0 on every
    // vending:background start (18:54:41/46/52, bytes_downloaded=0,
    // Play stuck "waiting"), with the skip log present -- so a
    // remaining inline patch corrupts rmdir's entry (adjacent small
    // bionic stub overwritten / trampoline landing). The *at calls
    // and statx are generated syscall stubs only a few instructions
    // long; Dobby's patch does not fit safely. Do not inline-hook
    // faccessat/unlinkat/renameat/mkdirat/statx either. Guest
    // absolute paths for unlink/rename/mkdir/access then resolve
    // literally (usually ENOENT/EACCES against the host app dir --
    // a failed cache cleanup, not a crash); Java file ops still
    // redirect via UnixFileSystemHook, open/stat via hooks above.
    // DBMOVED was already 0 in the mvp47 log with stat/fstatat live.
    ALOGD("FileSystemHook: skipping thin-wrapper and *at syscall-stub hooks access/unlink/rmdir/rename/mkdir/faccessat/unlinkat/renameat/mkdirat/statx (mvp48 SIGILL)");
    installHookPair(handle, "truncate", reinterpret_cast<void *>(new_truncate),
                    &orig_truncate, "truncate64",
                    reinterpret_cast<void *>(new_truncate64), &orig_truncate64);

    xdl_close(handle);
}

// mvp50: child-process hook inheritance. A guest shell (Termux
// bootstrap second stage) execs nested scripts whose shebang
// interpreter is a literal guest path; the kernel resolves it
// against the host app dir and the exec dies -- "Unable to install
// bootstrap". The exec plan below injects LD_PRELOAD=<this lib>
// plus the serialized IO rules into guest child processes; this
// constructor then installs the same hooks in the child, so nested
// exec/open/stat keep redirecting at every depth.
__attribute__((constructor)) static void blackboxChildHookInit() {
    const char *flag = getenv("BLACKBOX_CHILD_HOOK");
    if (flag == nullptr || flag[0] != '1') return;
    IO::addRulesFromString(getenv("BLACKBOX_IO_RULES"));
    FileSystemHook::init();
    ALOGD("ExecDiag: child hook installed pid=%d", (int) getpid());
}

// ---------------------------------------------------------------------------
// execve / posix_spawn / chdir redirection (mvp32, Termux bootstrap).
//
// open/fopen were redirected, but execve was not: a guest running
// ProcessBuilder("/data/data/com.termux/files/usr/etc/.../second-stage.sh")
// handed the literal guest path to the kernel, which resolved it against
// the host Termux app's private directory (different SELinux categories)
// and failed EACCES -- "Unable to install bootstrap", error=13. The
// working directory (chdir to /data/data/com.termux/files/home) failed
// the same way. Scripts add a second literal path: the shebang
// interpreter (#!/data/data/com.termux/files/usr/bin/sh) is opened by the
// kernel, beyond any in-process hook, so the hook parses the shebang
// itself and execs the redirected interpreter with the redirected script
// as its argument. Env values and argv entries embedding guest paths
// (PATH, TERMUX_PREFIX, ...) are rewritten to the virtual location so
// the child shell finds its ELF tools under the real container path;
// host targetSdk 28 keeps exec-from-app-data legal (W^X legacy).
// Nested scripts exec'd by the child shell still carry literal shebang
// interpreters -- the child has no hooks -- so bootstrap stages that
// only run ELF coreutils work, arbitrary nested guest scripts may not.

#include <spawn.h>
#include <string>
#include <unistd.h>
#include <vector>


namespace {

struct ExecPlan {
    std::string program;                 // redirected program/interpreter
    std::vector<std::string> args;       // rewritten argv (owned)
    std::vector<std::string> env;        // rewritten envp (owned)
    std::vector<char *> argvPtrs;
    std::vector<char *> envPtrs;
    bool redirected = false;

    void finishPtrs() {
        argvPtrs.clear();
        for (auto &a : args) argvPtrs.push_back(a.data());
        argvPtrs.push_back(nullptr);
        envPtrs.clear();
        for (auto &e : env) envPtrs.push_back(e.data());
        envPtrs.push_back(nullptr);
    }
};

std::string redirectedCopy(const char *path) {
    const char *r = IO::redirectPath(path);
    return r == nullptr ? std::string(path) : std::string(r);
}

// Parse "#!interpreter [optional-arg]" from the redirected file.
// Returns false for ELF binaries / unreadable files.
bool readShebang(const std::string &path, std::string *interpreter,
                 std::string *optionalArg) {
    if (orig_open == nullptr) return false;
    int fd = orig_open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    char buf[256];
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n < 3 || buf[0] != '#' || buf[1] != '!') return false;
    buf[n] = '\0';
    char *lineEnd = strchr(buf, '\n');
    if (lineEnd != nullptr) *lineEnd = '\0';
    char *p = buf + 2;
    while (*p == ' ' || *p == '\t') p++;
    char *interpEnd = p;
    while (*interpEnd != '\0' && *interpEnd != ' ' && *interpEnd != '\t' &&
           *interpEnd != '\r') {
        interpEnd++;
    }
    if (interpEnd == p) return false;
    *interpreter = std::string(p, interpEnd);
    char *arg = interpEnd;
    while (*arg == ' ' || *arg == '\t') arg++;
    char *argEnd = arg + strlen(arg);
    while (argEnd > arg && (argEnd[-1] == ' ' || argEnd[-1] == '\t' ||
                            argEnd[-1] == '\r')) {
        argEnd--;
    }
    *optionalArg = std::string(arg, argEnd);
    return true;
}


// mvp33: guest ELF binaries carry a literal RUNPATH into the guest
// prefix (Termux bash: /data/data/com.termux/files/usr/lib). The kernel
// linker resolves that against the host app's private dir, finds
// nothing, and the exec dies: CANNOT LINK EXECUTABLE ".../usr/bin/bash":
// library "libandroid-support.so" not found (mvp32 log 15:39:52.977).
// Bootstrap had unpacked and exec redirection worked; only the library
// search path was missing. Inject LD_LIBRARY_PATH pointing at the
// redirected guest prefix lib dir(s), derived generically from the
// redirected program path (../lib sibling of bin/) and from rewritten
// PREFIX/TERMUX_PREFIX env values. Existing LD_LIBRARY_PATH (already
// path-rewritten above) is preserved after the injected dirs.
bool isDirectory(const std::string &path) {
    struct stat st;
    return stat(path.c_str(), &st) == 0 && S_ISDIR(st.st_mode);
}

void addLibDir(std::vector<std::string> *dirs, const std::string &dir) {
    if (dir.empty() || !isDirectory(dir)) return;
    for (const auto &d : *dirs) {
        if (d == dir) return;
    }
    dirs->push_back(dir);
}

void injectLibraryPath(ExecPlan *plan) {
    // Only for programs that actually live in the container guest data
    // dir; system binaries keep their stock search path.
    const bool inGuestDir =
            plan->program.find("/blackbox/") != std::string::npos;
    // mvp53: only guest-dir programs get the prefix lib path. A system
    // binary exec'd from a guest shell (getprop/echo/ping) has
    // plan.redirected set by env rewriting alone; injecting the guest
    // prefix (and preserving the inherited LD_LIBRARY_PATH with its
    // 32-bit /system/lib) made the linker pick 32-bit system libs:
    // CANNOT LINK EXECUTABLE "getprop": "/system/lib/libbase.so" is
    // 32-bit instead of 64-bit (2026-12-25 13:58 log).
    if (!inGuestDir) return;

    std::vector<std::string> dirs;
    // <prefix>/bin/<prog> -> <prefix>/lib (and libexec sibling tools).
    size_t slash = plan->program.rfind('/');
    if (slash != std::string::npos && slash > 0) {
        std::string binDir = plan->program.substr(0, slash);
        size_t slash2 = binDir.rfind('/');
        if (slash2 != std::string::npos && slash2 > 0) {
            std::string prefix = binDir.substr(0, slash2);
            addLibDir(&dirs, prefix + "/lib");
        }
        if (binDir.size() < 4 ||
            binDir.compare(binDir.size() - 4, 4, "/bin") != 0) {
            addLibDir(&dirs, binDir + "/../lib");
        }
    }
    // Rewritten PREFIX / TERMUX_PREFIX env -> $PREFIX/lib.
    for (const auto &entry : plan->env) {
        size_t eq = entry.find('=');
        if (eq == std::string::npos) continue;
        std::string key = entry.substr(0, eq);
        if (key == "PREFIX" || key == "TERMUX_PREFIX") {
            addLibDir(&dirs, entry.substr(eq + 1) + "/lib");
        }
    }
    if (dirs.empty()) return;

    std::string joined;
    for (size_t i = 0; i < dirs.size(); i++) {
        if (i > 0) joined += ":";
        joined += dirs[i];
    }
    bool replaced = false;
    for (auto &entry : plan->env) {
        if (entry.rfind("LD_LIBRARY_PATH=", 0) == 0) {
            std::string old = entry.substr(strlen("LD_LIBRARY_PATH="));
            entry = "LD_LIBRARY_PATH=" + joined +
                    (old.empty() ? std::string() : ":" + old);
            replaced = true;
            break;
        }
    }
    if (!replaced) {
        plan->env.push_back("LD_LIBRARY_PATH=" + joined);
    }
    ALOGD("ExecDiag: LD_LIBRARY_PATH injected for %s: %s",
          plan->program.c_str(), joined.c_str());
}

void setEnvValue(ExecPlan *plan, const std::string &key,
                 const std::string &value) {
    std::string entry = key + "=" + value;
    for (auto &e : plan->env) {
        if (e.rfind(key + "=", 0) == 0) {
            e = entry;
            return;
        }
    }
    plan->env.push_back(entry);
}

void injectChildHook(ExecPlan *plan) {
    const bool inGuestDir =
            plan->program.find("/blackbox/") != std::string::npos;
    // mvp53: same restriction as injectLibraryPath; LD_PRELOAD of the
    // host lib into a system binary dies on linker namespace rules
    // ("/system/bin/sh": library "libc.so" not accessible).
    if (!inGuestDir) return;
    Dl_info info;
    if (dladdr(reinterpret_cast<void *>(&injectChildHook), &info) == 0
            || info.dli_fname == nullptr) {
        return;
    }
    std::string libPath(info.dli_fname);
    // mvp52: dladdr may hand back a bare soname; a child linker
    // resolving LD_PRELOAD=libblackbox.so searches LD_LIBRARY_PATH
    // (guest prefix lib first) and system dirs, not the host lib
    // dir, so the child hook would silently not load. Absolutize
    // from /proc/self/maps.
    if (libPath.empty() || libPath[0] != '/') {
        if (FILE *maps = fopen("/proc/self/maps", "r")) {
            char line[1024];
            while (fgets(line, sizeof(line), maps) != nullptr) {
                char *path = strchr(line, '/');
                if (path != nullptr && strstr(path, "libblackbox.so") != nullptr) {
                    libPath = path;
                    while (!libPath.empty()
                           && (libPath.back() == '\n' || libPath.back() == '\r'
                               || libPath.back() == ' ')) {
                        libPath.pop_back();
                    }
                    break;
                }
            }
            fclose(maps);
        }
    }
    std::string preload;
    for (const auto &e : plan->env) {
        if (e.rfind("LD_PRELOAD=", 0) == 0) preload = e.substr(11);
    }
    if (preload.find(libPath) == std::string::npos) {
        preload = libPath + (preload.empty() ? "" : ":" + preload);
        setEnvValue(plan, "LD_PRELOAD", preload);
    }
    setEnvValue(plan, "BLACKBOX_CHILD_HOOK", "1");
    setEnvValue(plan, "BLACKBOX_IO_RULES", IO::serializeRules());
    ALOGD("ExecDiag: child hook LD_PRELOAD injected for %s: %s",
          plan->program.c_str(), libPath.c_str());
}

// mvp53: clean the inherited linker env for the child program.
// Guest shells carry LD_LIBRARY_PATH/LD_PRELOAD meant for guest ELF
// tools; exec'ing a system binary with them breaks linking (32-bit
// /system/lib picked for a 64-bit binary, guest libcrypto shadowing
// the system one, host-lib preload rejected by the linker
// namespace). System programs get a stock env; guest programs keep
// theirs minus system lib dirs of the wrong bitness.
int elfClass(const std::string &path) {
    if (orig_open == nullptr) return 0;
    int fd = orig_open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) return 0;
    unsigned char ident[5] = {0};
    ssize_t n = read(fd, ident, sizeof(ident));
    close(fd);
    if (n < 5 || ident[0] != 0x7f || ident[1] != 'E') return 0;
    return ident[4];  // 1 = 32-bit, 2 = 64-bit
}

bool isSystemProgram(const std::string &path) {
    return path.rfind("/system/", 0) == 0 || path.rfind("/vendor/", 0) == 0
            || path.rfind("/apex/", 0) == 0
            || path.rfind("/product/", 0) == 0
            || path.rfind("/system_ext/", 0) == 0;
}

void sanitizeExecEnv(ExecPlan *plan) {
    const bool system = isSystemProgram(plan->program);
    const int cls = elfClass(plan->program);
    std::vector<std::string> kept;
    for (auto &entry : plan->env) {
        if (system && (entry.rfind("LD_LIBRARY_PATH=", 0) == 0
                || entry.rfind("LD_PRELOAD=", 0) == 0
                || entry.rfind("BLACKBOX_CHILD_HOOK=", 0) == 0
                || entry.rfind("BLACKBOX_IO_RULES=", 0) == 0)) {
            continue;
        }
        if (!system && cls != 0
                && entry.rfind("LD_LIBRARY_PATH=", 0) == 0) {
            std::string value = entry.substr(strlen("LD_LIBRARY_PATH="));
            std::string cleaned;
            size_t pos = 0;
            while (pos <= value.size()) {
                size_t colon = value.find(':', pos);
                std::string dir = value.substr(pos,
                        colon == std::string::npos ? std::string::npos
                                                   : colon - pos);
                bool wrongBits = false;
                if (!dir.empty() && isSystemProgram(dir + "/")) {
                    bool lib64 = dir.size() >= 5
                            && dir.compare(dir.size() - 5, 5, "lib64") == 0;
                    bool lib = dir.size() >= 3
                            && dir.compare(dir.size() - 3, 3, "lib") == 0
                            && !lib64;
                    wrongBits = (cls == 2 && lib) || (cls == 1 && lib64);
                }
                if (!dir.empty() && !wrongBits) {
                    if (!cleaned.empty()) cleaned += ":";
                    cleaned += dir;
                }
                if (colon == std::string::npos) break;
                pos = colon + 1;
            }
            entry = "LD_LIBRARY_PATH=" + cleaned;
        }
        kept.push_back(entry);
    }
    plan->env = std::move(kept);
}

ExecPlan buildExecPlan(const char *pathname, char *const argv[],
                       char *const envp[]) {
    ExecPlan plan;
    std::string program = redirectedCopy(pathname);
    plan.redirected = program != pathname;

    std::vector<std::string> origArgs;
    if (argv != nullptr) {
        for (char *const *a = argv; *a != nullptr; a++) {
            origArgs.emplace_back(*a);
        }
    }
    if (envp != nullptr) {
        for (char *const *e = envp; *e != nullptr; e++) {
            std::string entry(*e);
            if (IO::rewriteEmbeddedPaths(&entry)) plan.redirected = true;
            plan.env.push_back(std::move(entry));
        }
    }

    std::string interpreter, optionalArg;
    if (readShebang(program, &interpreter, &optionalArg)) {
        std::string interpRedirected = redirectedCopy(interpreter.c_str());
        plan.redirected = true;
        plan.program = interpRedirected;
        plan.args.push_back(interpRedirected);
        if (!optionalArg.empty()) {
            std::string arg = optionalArg;
            IO::rewriteEmbeddedPaths(&arg);
            plan.args.push_back(arg);
        }
        plan.args.push_back(program);
        // Original argv[0] is replaced by the script path (kernel
        // convention); keep argv[1..].
        for (size_t i = 1; i < origArgs.size(); i++) {
            std::string a = origArgs[i];
            IO::rewriteEmbeddedPaths(&a);
            plan.args.push_back(std::move(a));
        }
        ALOGD("ExecDiag: shebang %s -> interpreter %s script %s",
              pathname, plan.program.c_str(), program.c_str());
    } else {
        plan.program = program;
        if (origArgs.empty()) {
            plan.args.push_back(program);
        } else {
            for (auto &a : origArgs) {
                std::string entry = a;
                if (IO::rewriteEmbeddedPaths(&entry)) plan.redirected = true;
                plan.args.push_back(std::move(entry));
            }
        }
        if (plan.redirected) {
            ALOGD("ExecDiag: exec %s -> %s", pathname, plan.program.c_str());
        }
    }
    sanitizeExecEnv(&plan);
    injectLibraryPath(&plan);
    injectChildHook(&plan);
    plan.finishPtrs();
    return plan;
}

}  // namespace

static int new_execve(const char *pathname, char *const argv[],
                      char *const envp[]) {
    if (pathname == nullptr || orig_execve == nullptr) {
        errno = EINVAL;
        return -1;
    }
    ExecPlan plan = buildExecPlan(pathname, argv, envp);
    int result = orig_execve(plan.program.c_str(), plan.argvPtrs.data(),
                             plan.envPtrs.data());
    int savedErrno = errno;
    ALOGE("ExecDiag: execve %s (%s) failed errno=%d", pathname,
          plan.program.c_str(), savedErrno);
    errno = savedErrno;
    return result;
}

static int new_posix_spawn(pid_t *pid, const char *path,
                           const posix_spawn_file_actions_t *file_actions,
                           const posix_spawnattr_t *attrp,
                           char *const argv[], char *const envp[]) {
    if (path == nullptr || orig_posix_spawn == nullptr) return EINVAL;
    ExecPlan plan = buildExecPlan(path, argv, envp);
    int result = orig_posix_spawn(pid, plan.program.c_str(), file_actions, attrp,
                                  plan.argvPtrs.data(), plan.envPtrs.data());
    if (result != 0) {
        ALOGE("ExecDiag: posix_spawn %s (%s) failed errno=%d", path,
              plan.program.c_str(), result);
    }
    return result;
}

static int new_posix_spawnp(pid_t *pid, const char *file,
                            const posix_spawn_file_actions_t *file_actions,
                            const posix_spawnattr_t *attrp,
                            char *const argv[], char *const envp[]) {
    if (file == nullptr || orig_posix_spawnp == nullptr) return EINVAL;
    // Bare names resolve through PATH in the original; only absolute
    // guest paths need the plan.
    if (file[0] != '/') {
        return orig_posix_spawnp(pid, file, file_actions, attrp, argv, envp);
    }
    ExecPlan plan = buildExecPlan(file, argv, envp);
    return orig_posix_spawn(pid, plan.program.c_str(), file_actions, attrp,
                            plan.argvPtrs.data(), plan.envPtrs.data());
}

static int new_chdir(const char *path) {
    if (path == nullptr || orig_chdir == nullptr) {
        errno = EINVAL;
        return -1;
    }
    std::string redirected = redirectedCopy(path);
    int result = orig_chdir(redirected.c_str());
    if (result != 0) {
        int savedErrno = errno;
        ALOGE("ExecDiag: chdir %s (%s) failed errno=%d", path,
              redirected.c_str(), savedErrno);
        errno = savedErrno;
    }
    return result;
}
