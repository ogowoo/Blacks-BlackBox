package top.niunaijun.blackbox.fake.service;

import android.content.BroadcastReceiver;
import android.content.Intent;
import android.net.Uri;
import android.content.IntentSender;
import android.content.pm.PackageInstaller;
import android.graphics.Bitmap;
import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.entity.pm.InstallOption;
import top.niunaijun.blackbox.entity.am.PendingResultData;
import top.niunaijun.blackbox.entity.pm.InstallResult;
import top.niunaijun.blackbox.fake.delegate.InnerReceiverDelegate;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;

/**
 * Virtual PackageInstaller (mvp43).
 *
 * IPackageManager.getPackageInstaller() used to pass through to the
 * real PackageInstallerService. Play creates sessions with
 * installerPackageName=com.android.vending while the binder uid is the
 * host uid, so AppOpsManager.checkPackage rejected every call
 * ("Package com.android.vending does not belong to 10619",
 * getMySessions/createSession, Finsky status 5402) and no app could
 * be installed from inside the container.
 *
 * This is a guest-side IPackageInstaller implementation: sessions are
 * staged under the host app's blackbox cache (the same tree the
 * engine reads, cf. HostParamsStore's /data/user/0/<host> path),
 * openWrite hands the guest a FileBridge-protocol socket (see
 * openWrite below), and
 * commit installs the written APK(s) into the container through
 * BPackageManager.installPackageAsUser (multi-split sessions are
 * zipped into a .apks bundle so the existing split selection /
 * parser path is reused). Status is reported through the caller's
 * IntentSender and session callbacks, like the real service.
 * Nothing is installed on the host.
 */
public final class VirtualPackageInstaller implements InvocationHandler {
    public static final String TAG = "InstallDiag";

    private static final VirtualPackageInstaller INSTANCE = new VirtualPackageInstaller();
    private static final AtomicInteger NEXT_SESSION_ID =
            new AtomicInteger(1000 + (int) (System.currentTimeMillis() % 100000));
    private static final ExecutorService COMMIT_EXECUTOR =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "virtual-installer-commit");
                t.setDaemon(true);
                return t;
            });

    private final Map<Integer, Session> sessions = new ConcurrentHashMap<>();
    private final List<Object> callbacks = Collections.synchronizedList(new ArrayList<>());
    private final Binder binder = new Binder();
    private volatile Object proxy;

    private VirtualPackageInstaller() {
    }

    /** Dynamic proxy implementing android.content.pm.IPackageInstaller. */
    public static Object asInterfaceProxy() {
        return INSTANCE.proxy();
    }

    private Object proxy() {
        Object p = proxy;
        if (p == null) {
            synchronized (this) {
                if (proxy == null) {
                    try {
                        Class<?> iface = Class.forName("android.content.pm.IPackageInstaller");
                        proxy = Proxy.newProxyInstance(iface.getClassLoader(),
                                new Class<?>[]{iface, IInterface.class}, this);
                        Slog.i(TAG, "virtual PackageInstaller ready");
                    } catch (Throwable t) {
                        Slog.w(TAG, "IPackageInstaller class unavailable: " + t);
                        return null;
                    }
                }
                p = proxy;
            }
        }
        return p;
    }

    private static final class Session {
        int id;
        int userId;
        String installerPackageName;
        String appPackageName;
        CharSequence appLabel;
        Bitmap appIcon;
        int mode;
        long sizeBytes;
        float progress;
        boolean active;
        boolean sealed;
        boolean finished;
        int parentSessionId = -1;
        final Set<Integer> childSessionIds = ConcurrentHashMap.newKeySet();
        File dir;
        long createdMillis = System.currentTimeMillis();
        long updatedMillis = createdMillis;
        final Binder binder = new Binder();
        final List<FileBridgeServer> bridges =
                Collections.synchronizedList(new ArrayList<>());
        Object sessionProxy;
    }

    @Override
    public Object invoke(Object proxyObj, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        switch (name) {
            case "asBinder":
                return binder;
            case "toString":
                return "VirtualPackageInstaller";
            case "hashCode":
                return System.identityHashCode(proxyObj);
            case "equals":
                return proxyObj == (args != null && args.length > 0 ? args[0] : null);
            case "createSession":
                return createSession(args);
            case "openSession": {
                // mvp48: Finsky persists the session id in its own DB
                // and reopens it after process death / container
                // restart, but this installer is per-guest-process
                // in-memory state. Throwing "No session with id
                // 51342" (18:54:42/46/52, statusCode=5425) wedged the
                // install in DOWNLOADING forever. The real
                // PackageInstallerService persists sessions across
                // caller death; adopt the unknown id instead, backed
                // by the deterministic staging dir below so files
                // written by another process are still found.
                Session s = adoptSession(toInt(args, 0, -1));
                return sessionProxy(s);
            }
            case "abandonSession":
                abandonSession(toInt(args, 0, -1));
                return null;
            case "getSessionInfo": {
                int id = toInt(args, 0, -1);
                Session s = sessions.get(id);
                if (s == null && sessionDir(id).isDirectory()) {
                    s = adoptSession(id);
                }
                return s == null ? null : sessionInfo(s);
            }
            case "getStagedSessions":
                // Framework dereferences the slice unconditionally
                // (PackageInstaller.getStagedSessions -> slice.getList());
                // returning neutral null killed the Play main process
                // with NPE on every start (mvp43 log 11:48:55).
                // No staged sessions exist in the virtual profile.
                return ParceledListSliceCompat.create(method, Collections.emptyList());
            case "getAllSessions":
                return ParceledListSliceCompat.create(method, sessionInfos(null));
            case "getMySessions": {
                String installer = args != null && args.length > 0
                        && args[0] instanceof String ? (String) args[0] : null;
                return ParceledListSliceCompat.create(method, sessionInfos(installer));
            }
            case "registerCallback":
                if (args != null && args.length > 0 && args[0] != null) {
                    synchronized (callbacks) {
                        if (!callbacks.contains(args[0])) callbacks.add(args[0]);
                    }
                }
                return null;
            case "unregisterCallback":
                if (args != null && args.length > 0) {
                    synchronized (callbacks) {
                        callbacks.remove(args[0]);
                    }
                }
                return null;
            case "updateSessionAppIcon": {
                Session s = sessions.get(toInt(args, 0, -1));
                if (s != null && args.length > 1 && args[1] instanceof Bitmap) {
                    s.appIcon = (Bitmap) args[1];
                    s.updatedMillis = System.currentTimeMillis();
                    notifyCallback("onSessionBadgingChanged", s.id);
                }
                return null;
            }
            case "updateSessionAppLabel": {
                Session s = sessions.get(toInt(args, 0, -1));
                if (s != null && args.length > 1 && args[1] instanceof CharSequence) {
                    s.appLabel = (CharSequence) args[1];
                    s.updatedMillis = System.currentTimeMillis();
                    notifyCallback("onSessionBadgingChanged", s.id);
                }
                return null;
            }
            case "uninstall":
            case "uninstallExistingPackage":
                uninstall(args);
                return null;
            default:
                Slog.i(TAG, "installer " + name + " -> neutral (virtual)");
                return neutralValue(method.getReturnType());
        }
    }

    private int createSession(Object[] args) {
        Object params = args != null && args.length > 0 ? args[0] : null;
        String installer = null;
        int userId = BlackBoxCore.getUserId();
        if (args != null) {
            for (int i = 1; i < args.length; i++) {
                if (installer == null && args[i] instanceof String) {
                    installer = (String) args[i];
                }
                if (args[i] instanceof Integer && i == args.length - 1) {
                    int u = (Integer) args[i];
                    if (u >= 0) userId = u;
                }
            }
        }
        Session s = new Session();
        s.id = NEXT_SESSION_ID.incrementAndGet();
        while (sessions.containsKey(s.id)) {
            s.id = NEXT_SESSION_ID.incrementAndGet();
        }
        s.userId = userId;
        s.installerPackageName = installer;
        s.appPackageName = readStringField(params, "appPackageName");
        s.appLabel = readCharSequenceField(params, "appLabel");
        Object icon = readField(params, "appIcon");
        if (icon instanceof Bitmap) s.appIcon = (Bitmap) icon;
        s.mode = readIntField(params, "mode", PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        s.sizeBytes = readLongField(params, "sizeBytes", -1);
        s.parentSessionId = readIntField(params, "parentSessionId", -1);
        s.dir = sessionDir(s.id);
        //noinspection ResultOfMethodCallIgnored
        s.dir.mkdirs();
        sessions.put(s.id, s);
        if (s.parentSessionId > 0) {
            Session parent = sessions.get(s.parentSessionId);
            if (parent != null) parent.childSessionIds.add(s.id);
        }
        Slog.i(TAG, "createSession id=" + s.id + " installer=" + installer
                + " app=" + s.appPackageName + " user=" + userId
                + " mode=" + s.mode + " parent=" + s.parentSessionId);
        notifyCallback("onSessionCreated", s.id);
        return s.id;
    }

    private static File sessionDir(int sessionId) {
        return new File(sessionRoot(), "session-" + sessionId);
    }

    private Session adoptSession(int sessionId) {
        Session existing = sessions.get(sessionId);
        if (existing != null) return existing;
        Session s = new Session();
        s.id = sessionId;
        s.userId = BlackBoxCore.getUserId();
        s.mode = PackageInstaller.SessionParams.MODE_FULL_INSTALL;
        s.dir = sessionDir(sessionId);
        //noinspection ResultOfMethodCallIgnored
        s.dir.mkdirs();
        Session raced = sessions.putIfAbsent(sessionId, s);
        if (raced != null) return raced;
        Slog.i(TAG, "adoptSession id=" + sessionId
                + " stagedFiles=" + apkFiles(s).size());
        return s;
    }

    private void abandonSession(int sessionId) {
        Session s = sessions.remove(sessionId);
        if (s == null) return;
        for (Integer childId : new ArrayList<>(s.childSessionIds)) {
            abandonSession(childId);
        }
        synchronized (s.bridges) {
            for (FileBridgeServer bridge : s.bridges) bridge.forceClose();
            s.bridges.clear();
        }
        deleteRecursively(s.dir);
        Slog.i(TAG, "abandonSession id=" + sessionId + " app=" + s.appPackageName);
        notifyCallback("onSessionFinished", sessionId, false);
    }

    private void uninstall(Object[] args) {
        String pkg = null;
        IntentSender sender = null;
        int userId = BlackBoxCore.getUserId();
        if (args != null) {
            for (int i = 0; i < args.length; i++) {
                if (pkg == null && args[i] instanceof String) pkg = (String) args[i];
                if (args[i] instanceof IntentSender) sender = (IntentSender) args[i];
                if (args[i] instanceof Integer && i == args.length - 1) {
                    int u = (Integer) args[i];
                    if (u >= 0) userId = u;
                }
            }
        }
        final String packageName = pkg;
        final IntentSender statusReceiver = sender;
        final int targetUser = userId;
        COMMIT_EXECUTOR.execute(() -> {
            boolean ok = false;
            String message = null;
            try {
                BlackBoxCore.getBPackageManager()
                        .uninstallPackageAsUser(packageName, targetUser);
                ok = true;
            } catch (Throwable t) {
                message = String.valueOf(t);
            }
            Slog.i(TAG, "uninstall " + packageName + " user=" + targetUser + " ok=" + ok);
            sendStatus(statusReceiver, -1, packageName, ok, message);
        });
    }

    private Object sessionProxy(Session s) {
        if (s.sessionProxy == null) {
            try {
                Class<?> iface = Class.forName("android.content.pm.IPackageInstallerSession");
                s.sessionProxy = Proxy.newProxyInstance(iface.getClassLoader(),
                        new Class<?>[]{iface, IInterface.class},
                        new SessionHandler(s));
            } catch (Throwable t) {
                Slog.w(TAG, "IPackageInstallerSession class unavailable: " + t);
                return null;
            }
        }
        return s.sessionProxy;
    }

    private final class SessionHandler implements InvocationHandler {
        private final Session s;

        SessionHandler(Session s) {
            this.s = s;
        }

        @Override
        public Object invoke(Object proxyObj, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            switch (name) {
                case "asBinder":
                    return s.binder;
                case "toString":
                    return "VirtualPackageInstallerSession(" + s.id + ")";
                case "hashCode":
                    return System.identityHashCode(proxyObj);
                case "equals":
                    return proxyObj == (args != null && args.length > 0 ? args[0] : null);
                case "setClientProgress":
                    if (args != null && args.length > 0 && args[0] instanceof Float) {
                        s.progress = (Float) args[0];
                        notifyCallback("onSessionProgressChanged", s.id, s.progress);
                    }
                    return null;
                case "addClientProgress":
                    if (args != null && args.length > 0 && args[0] instanceof Float) {
                        s.progress += (Float) args[0];
                        notifyCallback("onSessionProgressChanged", s.id, s.progress);
                    }
                    return null;
                case "getNames": {
                    String[] names = s.dir.list();
                    return names == null ? new String[0] : names;
                }
                case "openWrite":
                    return openWrite(s, args);
                case "openWriteAppMetadata":
                    return openWrite(s, new Object[]{"app_metadata", 0L, -1L});
                case "write":
                    writeFromFd(s, args);
                    return null;
                case "openRead": {
                    File f = sessionFile(s, args != null && args.length > 0
                            ? String.valueOf(args[0]) : null);
                    return ParcelFileDescriptor.open(f,
                            ParcelFileDescriptor.MODE_READ_ONLY);
                }
                case "removeSplit": {
                    String split = args != null && args.length > 0
                            ? String.valueOf(args[0]) : null;
                    File f = sessionFile(s, split);
                    if (!f.delete()) {
                        File apk = sessionFile(s, split + ".apk");
                        //noinspection ResultOfMethodCallIgnored
                        apk.delete();
                    }
                    return null;
                }
                case "close":
                    Slog.i(TAG, "session close id=" + s.id);
                    return null;
                case "abandon":
                    abandonSession(s.id);
                    return null;
                case "commit": {
                    IntentSender sender = null;
                    if (args != null) {
                        for (Object a : args) {
                            if (a instanceof IntentSender) sender = (IntentSender) a;
                        }
                    }
                    commit(s, sender);
                    return null;
                }
                case "requestUserPreapproval": {
                    // Virtual profile: no system preapproval UI; approve
                    // immediately through the status receiver.
                    IntentSender sender = null;
                    if (args != null) {
                        for (Object a : args) {
                            if (a instanceof IntentSender) sender = (IntentSender) a;
                        }
                    }
                    Slog.i(TAG, "requestUserPreapproval id=" + s.id + " -> approved");
                    sendStatus(sender, s.id, s.appPackageName, true, null);
                    return null;
                }
                default:
                    Slog.i(TAG, "session " + name + " id=" + s.id + " -> neutral");
                    return neutralValue(method.getReturnType());
            }
        }
    }

    private ParcelFileDescriptor openWrite(Session s, Object[] args) throws Exception {
        String name = args != null && args.length > 0 ? String.valueOf(args[0]) : "base.apk";
        long offset = args != null && args.length > 1 && args[1] instanceof Number
                ? ((Number) args[1]).longValue() : 0;
        long length = args != null && args.length > 2 && args[2] instanceof Number
                ? ((Number) args[2]).longValue() : -1;
        //noinspection ResultOfMethodCallIgnored
        s.dir.mkdirs();
        File f = sessionFile(s, name);
        if (offset == 0 && f.exists()) {
            // Fresh write of this split: start from an empty file so a
            // retried download cannot leave a stale tail.
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
        ParcelFileDescriptor target = ParcelFileDescriptor.open(f,
                ParcelFileDescriptor.MODE_CREATE
                        | ParcelFileDescriptor.MODE_READ_WRITE);
        if (offset > 0) {
            Os.lseek(target.getFileDescriptor(), offset, OsConstants.SEEK_SET);
        }
        // The framework client (PackageInstaller.Session.openWrite)
        // wraps the returned fd in FileBridge.FileBridgeOutputStream:
        // it speaks the FileBridge framing protocol ([cmd][len][data],
        // ack on fsync/close), it does NOT write raw file bytes.
        // Returning a plain file fd (mvp43-48) made Finsky write
        // protocol frames into the staging file and then fail close()
        // with "Failed to execute close() across bridge" on every
        // split (20:56 log: config.xxhdpi/arm64_v8a/dm all Status 4030,
        // session abandoned, commit never reached, INSTALL_ERROR 6401
        // despite downloads completing). The real
        // PackageInstallerService returns a FileBridge client socket;
        // serve the same protocol here over a socketpair.
        ParcelFileDescriptor[] pair = ParcelFileDescriptor.createSocketPair();
        FileBridgeServer bridge = new FileBridgeServer(s, f, pair[0], target);
        s.bridges.add(bridge);
        bridge.start();
        s.active = true;
        s.updatedMillis = System.currentTimeMillis();
        Slog.i(TAG, "openWrite id=" + s.id + " name=" + f.getName()
                + " offset=" + offset + " length=" + length + " bridge=filebridge");
        return pair[1];
    }

    /** IPackageInstallerSession.write(name, offset, length, fd). */
    private void writeFromFd(Session s, Object[] args) throws Exception {
        String name = args != null && args.length > 0 ? String.valueOf(args[0]) : "base.apk";
        long offset = args != null && args.length > 1 && args[1] instanceof Number
                ? ((Number) args[1]).longValue() : 0;
        long length = args != null && args.length > 2 && args[2] instanceof Number
                ? ((Number) args[2]).longValue() : -1;
        ParcelFileDescriptor source = null;
        if (args != null) {
            for (Object a : args) {
                if (a instanceof ParcelFileDescriptor) source = (ParcelFileDescriptor) a;
            }
        }
        if (source == null) throw new IOException("write: no source fd");
        //noinspection ResultOfMethodCallIgnored
        s.dir.mkdirs();
        File f = sessionFile(s, name);
        if (offset == 0 && f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
        long written = 0;
        try (ParcelFileDescriptor target = ParcelFileDescriptor.open(f,
                ParcelFileDescriptor.MODE_CREATE
                        | ParcelFileDescriptor.MODE_READ_WRITE)) {
            if (offset > 0) {
                Os.lseek(target.getFileDescriptor(), offset, OsConstants.SEEK_SET);
            }
            ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
            while (length < 0 || written < length) {
                buffer.clear();
                if (length >= 0) {
                    buffer.limit((int) Math.min(buffer.capacity(), length - written));
                }
                int n = Os.read(source.getFileDescriptor(), buffer);
                if (n <= 0) break;
                buffer.flip();
                while (buffer.hasRemaining()) {
                    written += Os.write(target.getFileDescriptor(), buffer);
                }
            }
            Os.fsync(target.getFileDescriptor());
        }
        s.active = true;
        s.updatedMillis = System.currentTimeMillis();
        Slog.i(TAG, "write id=" + s.id + " name=" + f.getName()
                + " offset=" + offset + " bytes=" + written);
    }

    /**
     * Server end of the android.os.FileBridge protocol, mirroring
     * AOSP FileBridge.run(): 8-byte big-endian header [cmd][len];
     * CMD_WRITE=1 followed by len payload bytes shuttled to the
     * target file; CMD_FSYNC=2 / CMD_CLOSE=3 fsync (and close) the
     * target, then ack by echoing the 8-byte header. Implemented
     * directly instead of reflecting the @hide android.os.FileBridge
     * so hidden-API policy cannot silently break installs again.
     */
    private static final class FileBridgeServer extends Thread {
        private static final int CMD_WRITE = 1;
        private static final int CMD_FSYNC = 2;
        private static final int CMD_CLOSE = 3;
        private static final int MAX_FRAME_BYTES = 64 * 1024 * 1024;

        private final Session session;
        private final File file;
        private final ParcelFileDescriptor serverSocket;
        private final ParcelFileDescriptor target;
        private volatile boolean forceClosed;

        FileBridgeServer(Session session, File file,
                         ParcelFileDescriptor serverSocket,
                         ParcelFileDescriptor target) {
            super("virtual-installer-bridge-" + session.id + "-" + file.getName());
            setDaemon(true);
            this.session = session;
            this.file = file;
            this.serverSocket = serverSocket;
            this.target = target;
        }

        void forceClose() {
            forceClosed = true;
            closeQuietly(serverSocket);
            closeQuietly(target);
        }

        @Override
        public void run() {
            long written = 0;
            String endReason = "eof";
            ByteBuffer header = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN);
            ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
            try {
                FileDescriptor socketFd = serverSocket.getFileDescriptor();
                FileDescriptor targetFd = target.getFileDescriptor();
                while (!forceClosed) {
                    header.clear();
                    if (!readFully(socketFd, header)) break;
                    header.flip();
                    int cmd = header.getInt();
                    int len = header.getInt();
                    if (cmd == CMD_WRITE) {
                        if (len < 0 || len > MAX_FRAME_BYTES) {
                            endReason = "bad-frame-len-" + len;
                            break;
                        }
                        int remaining = len;
                        while (remaining > 0) {
                            buffer.clear();
                            buffer.limit(Math.min(buffer.capacity(), remaining));
                            if (!readFully(socketFd, buffer)) {
                                throw new IOException("EOF mid-frame, remaining=" + remaining);
                            }
                            buffer.flip();
                            while (buffer.hasRemaining()) {
                                written += Os.write(targetFd, buffer);
                            }
                            remaining -= buffer.limit();
                        }
                    } else if (cmd == CMD_FSYNC || cmd == CMD_CLOSE) {
                        Os.fsync(targetFd);
                        header.rewind();
                        while (header.hasRemaining()) {
                            Os.write(socketFd, header);
                        }
                        if (cmd == CMD_CLOSE) {
                            endReason = "close";
                            break;
                        }
                    } else {
                        endReason = "unknown-cmd-" + cmd;
                        break;
                    }
                }
            } catch (Throwable t) {
                if (!forceClosed) {
                    endReason = "error:" + t;
                    Slog.w(TAG, "bridge id=" + session.id + " name=" + file.getName()
                            + " failed after bytes=" + written, t);
                } else {
                    endReason = "force-close";
                }
            } finally {
                try {
                    Os.fsync(target.getFileDescriptor());
                } catch (Throwable ignored) {
                }
                closeQuietly(target);
                closeQuietly(serverSocket);
                session.bridges.remove(this);
                session.updatedMillis = System.currentTimeMillis();
                Slog.i(TAG, "bridge close id=" + session.id + " name=" + file.getName()
                        + " bytes=" + written + " fileLength=" + file.length()
                        + " reason=" + endReason);
            }
        }

        private static boolean readFully(FileDescriptor fd, ByteBuffer buffer)
                throws Exception {
            while (buffer.hasRemaining()) {
                int n = Os.read(fd, buffer);
                if (n <= 0) return false;
            }
            return true;
        }

        private static void closeQuietly(ParcelFileDescriptor pfd) {
            try {
                if (pfd != null) pfd.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void commit(Session s, IntentSender statusReceiver) {
        s.sealed = true;
        s.active = true;
        notifyCallback("onSessionActiveChanged", s.id, true);
        COMMIT_EXECUTOR.execute(() -> {
            boolean ok = true;
            String message = null;
            String installedPackage = s.appPackageName;
            try {
                List<Session> units = new ArrayList<>();
                if (!s.childSessionIds.isEmpty()) {
                    for (Integer childId : s.childSessionIds) {
                        Session child = sessions.get(childId);
                        if (child != null) units.add(child);
                    }
                }
                if (units.isEmpty() || !apkFiles(s).isEmpty()) {
                    units.add(0, s);
                }
                for (Session unit : units) {
                    InstallResult result = installSession(unit);
                    if (result == null || !result.success) {
                        ok = false;
                        message = result == null ? "install returned null" : result.msg;
                        break;
                    }
                    if (result.packageName != null) {
                        installedPackage = result.packageName;
                    }
                }
            } catch (Throwable t) {
                ok = false;
                message = String.valueOf(t);
                Slog.w(TAG, "commit id=" + s.id + " failed", t);
            }
            s.active = false;
            s.finished = true;
            s.progress = ok ? 1f : s.progress;
            Slog.i(TAG, "commit id=" + s.id + " app=" + s.appPackageName
                    + " ok=" + ok + (message == null ? "" : " msg=" + message));
            sendStatus(statusReceiver, s.id, installedPackage, ok, message);
            if (ok && installedPackage != null) {
                broadcastPackageAdded(installedPackage, s.userId);
            }
            notifyCallback("onSessionFinished", s.id, ok);
            sessions.remove(s.id);
            for (Integer childId : new ArrayList<>(s.childSessionIds)) {
                Session child = sessions.remove(childId);
                if (child != null) deleteRecursively(child.dir);
            }
            deleteRecursively(s.dir);
        });
    }

    private InstallResult installSession(Session s) throws Exception {
        List<File> apks = apkFiles(s);
        if (apks.isEmpty()) {
            return new InstallResult().installError(s.appPackageName,
                    "No APK files written to session " + s.id);
        }
        File source;
        if (apks.size() == 1
                && apks.get(0).getName().toLowerCase().endsWith(".apk")) {
            source = apks.get(0);
        } else {
            source = new File(s.dir, "bundle.apks");
            try (ZipOutputStream zip = new ZipOutputStream(
                    new java.io.FileOutputStream(source))) {
                byte[] buffer = new byte[64 * 1024];
                for (File apk : apks) {
                    String entryName = apk.getName();
                    if (!entryName.toLowerCase().endsWith(".apk")) {
                        entryName = entryName + ".apk";
                    }
                    zip.putNextEntry(new ZipEntry(entryName));
                    try (FileInputStream in = new FileInputStream(apk)) {
                        int n;
                        while ((n = in.read(buffer)) > 0) {
                            zip.write(buffer, 0, n);
                        }
                    }
                    zip.closeEntry();
                }
            }
        }
        StringBuilder names = new StringBuilder();
        for (File apk : apks) {
            if (names.length() > 0) names.append(',');
            names.append(apk.getName()).append(':').append(apk.length());
        }
        Slog.i(TAG, "installing session id=" + s.id + " apks=" + apks.size()
                + " [" + names + "] source=" + source.getName()
                + " user=" + s.userId);
        return BlackBoxCore.getBPackageManager().installPackageAsUser(
                source.getAbsolutePath(), InstallOption.installByStorage(), s.userId);
    }

    private List<File> apkFiles(Session s) {
        // Finsky writes splits under resource names without an .apk
        // suffix (config.xxhdpi, config.arm64_v8a; base is
        // <package>.apk, plus a <package>.dm dex-metadata file).
        // Filtering on .apk alone would drop every split at commit.
        // Accept .apk files plus any staged zip that carries an
        // AndroidManifest.xml (the .dm zip has none).
        List<File> result = new ArrayList<>();
        File[] files = s.dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (!f.isFile() || f.getName().equals("bundle.apks")) continue;
                if (f.getName().toLowerCase().endsWith(".apk") || isApkZip(f)) {
                    result.add(f);
                }
            }
        }
        Collections.sort(result, (a, b) -> a.getName().compareTo(b.getName()));
        return result;
    }

    private static boolean isApkZip(File f) {
        try (ZipFile zip = new ZipFile(f)) {
            return zip.getEntry("AndroidManifest.xml") != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // mvp50: the real PackageManagerService broadcasts
    // PACKAGE_ADDED after an install; container installs never did,
    // so guests relying on it (Play's package monitor) kept showing
    // "installing" for an app already in the container. It is a
    // protected broadcast, so it cannot go through the host AMS;
    // deliver directly to guest manifest receivers via the engine,
    // like ProxyBroadcastReceiver does.
    private void broadcastPackageAdded(String packageName, int userId) {
        try {
            Intent intent = new Intent(Intent.ACTION_PACKAGE_ADDED);
            intent.setData(Uri.parse("package:" + packageName));
            intent.putExtra(Intent.EXTRA_UID, 0);
            intent.putExtra(Intent.EXTRA_REPLACING, false);
            // PendingResult's full constructor is @hide; reflect it.
            java.lang.reflect.Constructor<BroadcastReceiver.PendingResult> ctor =
                    BroadcastReceiver.PendingResult.class.getDeclaredConstructor(
                            int.class, String.class, android.os.Bundle.class,
                            int.class, boolean.class, boolean.class,
                            IBinder.class, int.class, int.class);
            ctor.setAccessible(true);
            BroadcastReceiver.PendingResult pending = ctor.newInstance(
                    0, null, null, 0 /* TYPE_UNREGISTERED */,
                    false, false, null, userId, 0);
            BlackBoxCore.getBActivityManager().scheduleBroadcastReceiver(
                    intent, new PendingResultData(pending), userId);
            // mvp53: scheduleBroadcastReceiver only resolves manifest
            // receivers; Finsky's package monitor is a dynamic
            // in-memory receiver (log: "Registering in memory receiver
            // for PACKAGE_ADDED"), which a protected broadcast can
            // never reach through the host AMS. Deliver directly to
            // matching dynamic receivers tracked in this process.
            int dynamic = InnerReceiverDelegate.deliverToDynamic(intent);
            Slog.i(TAG, "PACKAGE_ADDED broadcast pkg=" + packageName
                    + " user=" + userId + " dynamicReceivers=" + dynamic);
        } catch (Throwable t) {
            Slog.w(TAG, "PACKAGE_ADDED broadcast failed pkg=" + packageName + ": " + t);
        }
    }

    private void sendStatus(IntentSender sender, int sessionId, String packageName,
                            boolean ok, String message) {
        if (sender == null) return;
        Intent intent = new Intent();
        intent.putExtra(PackageInstaller.EXTRA_STATUS,
                ok ? PackageInstaller.STATUS_SUCCESS : PackageInstaller.STATUS_FAILURE);
        intent.putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId);
        if (packageName != null) {
            intent.putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, packageName);
        }
        if (message != null) {
            intent.putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, message);
        }
        try {
            sender.sendIntent(BlackBoxCore.getContext(), 0, intent, null, null);
            Slog.i(TAG, "status sent session=" + sessionId + " ok=" + ok
                    + " creator=" + sender.getCreatorPackage());
        } catch (Throwable t) {
            Slog.w(TAG, "status send failed session=" + sessionId + ": " + t);
        }
    }

    private List<Object> sessionInfos(String installer) {
        List<Object> result = new ArrayList<>();
        for (Session s : sessions.values()) {
            if (installer != null && !installer.equals(s.installerPackageName)) {
                continue;
            }
            Object info = sessionInfo(s);
            if (info != null) result.add(info);
        }
        return result;
    }

    private Object sessionInfo(Session s) {
        try {
            Class<?> cls = Class.forName("android.content.pm.PackageInstaller$SessionInfo");
            Constructor<?> ctor = cls.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object info = ctor.newInstance();
            setField(info, "sessionId", s.id);
            setField(info, "userId", s.userId);
            setField(info, "installerPackageName", s.installerPackageName);
            setField(info, "appPackageName", s.appPackageName);
            setField(info, "appLabel", s.appLabel);
            setField(info, "appIcon", s.appIcon);
            setField(info, "mode", s.mode);
            setField(info, "sizeBytes", s.sizeBytes);
            setField(info, "progress", s.progress);
            setField(info, "sealed", s.sealed);
            setField(info, "active", s.active);
            setField(info, "isActive", s.active);
            setField(info, "parentSessionId", s.parentSessionId);
            int[] childIds = new int[s.childSessionIds.size()];
            int i = 0;
            for (Integer childId : s.childSessionIds) childIds[i++] = childId;
            setField(info, "childSessionIds", childIds);
            setField(info, "createdMillis", s.createdMillis);
            setField(info, "updatedMillis", s.updatedMillis);
            return info;
        } catch (Throwable t) {
            Slog.w(TAG, "sessionInfo failed: " + t);
            return null;
        }
    }

    private void notifyCallback(String methodName, Object... params) {
        List<Object> snapshot;
        synchronized (callbacks) {
            snapshot = new ArrayList<>(callbacks);
        }
        for (Object callback : snapshot) {
            try {
                Class<?>[] types = new Class<?>[params.length];
                for (int i = 0; i < params.length; i++) {
                    Object p = params[i];
                    types[i] = p instanceof Integer ? int.class
                            : p instanceof Boolean ? boolean.class
                            : p instanceof Float ? float.class : p.getClass();
                }
                Method m = callback.getClass().getMethod(methodName, types);
                m.setAccessible(true);
                m.invoke(callback, params);
            } catch (Throwable t) {
                Slog.w(TAG, "callback " + methodName + " failed: " + t);
            }
        }
    }

    private static File sessionRoot() {
        // Mirror BEnvironment: <host data>/blackbox/cache. Guest
        // processes can write the host path (HostParamsStore does),
        // and the engine reads the same tree at commit time.
        File root = new File("/data/user/" + BlackBoxCore.getHostUserId()
                + "/" + BlackBoxCore.getHostPkg()
                + "/blackbox/cache/installer-sessions");
        //noinspection ResultOfMethodCallIgnored
        root.mkdirs();
        return root;
    }

    private static File sessionFile(Session s, String name) {
        String safe = name == null ? "base.apk" : new File(name).getName();
        if (safe.isEmpty() || safe.equals(".") || safe.equals("..")) {
            safe = "base.apk";
        }
        return new File(s.dir, safe);
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursively(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static int toInt(Object[] args, int index, int fallback) {
        if (args != null && args.length > index && args[index] instanceof Number) {
            return ((Number) args[index]).intValue();
        }
        return fallback;
    }

    private static Object readField(Object target, String field) {
        if (target == null) return null;
        try {
            Field f = target.getClass().getDeclaredField(field);
            f.setAccessible(true);
            return f.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String readStringField(Object target, String field) {
        Object v = readField(target, field);
        return v instanceof String ? (String) v : null;
    }

    private static CharSequence readCharSequenceField(Object target, String field) {
        Object v = readField(target, field);
        return v instanceof CharSequence ? (CharSequence) v : null;
    }

    private static int readIntField(Object target, String field, int fallback) {
        Object v = readField(target, field);
        return v instanceof Number ? ((Number) v).intValue() : fallback;
    }

    private static long readLongField(Object target, String field, long fallback) {
        Object v = readField(target, field);
        return v instanceof Number ? ((Number) v).longValue() : fallback;
    }

    private static void setField(Object target, String field, Object value) {
        try {
            Field f = target.getClass().getDeclaredField(field);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Throwable ignored) {
            // Field renamed/removed on this Android version.
        }
    }

    static Object neutralValue(Class<?> rt) {
        if (rt == void.class || rt == Void.class) return null;
        if (rt == boolean.class || rt == Boolean.class) return false;
        if (rt == int.class || rt == Integer.class) return 0;
        if (rt == long.class || rt == Long.class) return 0L;
        if (rt == short.class || rt == Short.class) return (short) 0;
        if (rt == byte.class || rt == Byte.class) return (byte) 0;
        if (rt == float.class || rt == Float.class) return 0f;
        if (rt == double.class || rt == Double.class) return 0d;
        if (rt == char.class || rt == Character.class) return '\0';
        if (List.class.isAssignableFrom(rt)) return Collections.emptyList();
        // Framework code dereferences slice/Bundle results without
        // null checks; neutral must be an empty instance, not null
        // (getStagedSessions NPE, mvp43).
        if ("android.content.pm.ParceledListSlice".equals(rt.getName())
                || (rt.getSuperclass() != null
                && "android.content.pm.ParceledListSlice".equals(rt.getSuperclass().getName()))) {
            return ParceledListSliceCompat.create(Collections.emptyList());
        }
        if ("android.os.Bundle".equals(rt.getName())) return new android.os.Bundle();
        if ("android.os.PersistableBundle".equals(rt.getName())) {
            return new android.os.PersistableBundle();
        }
        if (Set.class.isAssignableFrom(rt)) return Collections.emptySet();
        if (Map.class.isAssignableFrom(rt)) return Collections.emptyMap();
        if (rt.isArray()) return Array.newInstance(rt.getComponentType(), 0);
        return null;
    }
}
