package top.niunaijun.blackbox.fake.device;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.AtomicFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import top.niunaijun.blackbox.BlackBoxCore;

/**
 * Cross-process parameter store anchored at an explicit file under the HOST
 * app's data directory.
 *
 * Why not SharedPreferences: inside a virtual app process the host
 * Application's dataDir has been swapped to the virtual app's data dir, so
 * Context.getSharedPreferences() resolves to a different (empty) file per
 * virtual app, depending on when it is first touched. Settings written by
 * the host UI then silently never reach the virtual app. MODE_MULTI_PROCESS
 * does not help when the file path itself differs.
 *
 * Here the host data dir is derived deterministically: if the current
 * context dataDir contains the "/blackbox/" virtual root segment, the host
 * dir is the prefix before it; otherwise the dataDir already is the host's.
 * Every read re-parses the file, so a change saved in the host UI is seen
 * by any newly launched (or already running) virtual app process.
 *
 * Legacy SharedPreferences values (written by older builds from the host UI
 * process, where the path was correct) are merged underneath file values so
 * existing settings survive the migration, and updates are mirrored back to
 * the legacy prefs so removals do not resurrect from the legacy copy.
 */
public final class HostParamsStore {
    private HostParamsStore() {
    }

    public static File hostDataDir() {
        try {
            File dataDir = BlackBoxCore.getContext().getDataDir();
            if (dataDir != null) {
                String path = dataDir.getAbsolutePath();
                int idx = path.indexOf("/blackbox/");
                if (idx > 0) {
                    return new File(path.substring(0, idx));
                }
                if (path.endsWith("/blackbox")) {
                    return dataDir.getParentFile();
                }
                return dataDir;
            }
        } catch (Throwable ignored) {
        }
        String hostPkg = BlackBoxCore.getHostPkg();
        File primary = new File("/data/user/0/" + hostPkg);
        if (primary.isDirectory()) {
            return primary;
        }
        return new File("/data/data/" + hostPkg);
    }

    public static File hostFilesDir() {
        File dir = new File(hostDataDir(), "files");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    private static File storeFile(String name) {
        File dir = new File(hostFilesDir(), "host-params");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return new File(dir, name + ".properties");
    }

    @SuppressWarnings("deprecation")
    private static SharedPreferences legacyPrefs(String name) {
        try {
            return BlackBoxCore.getContext().getSharedPreferences(
                    name, Context.MODE_PRIVATE | Context.MODE_MULTI_PROCESS);
        } catch (Throwable e) {
            return null;
        }
    }

    /** All key/value pairs for a store; file values win over legacy prefs. */
    public static synchronized Map<String, String> readAll(String name) {
        Map<String, String> result = new HashMap<>();
        SharedPreferences legacy = legacyPrefs(name);
        if (legacy != null) {
            try {
                for (Map.Entry<String, ?> e : legacy.getAll().entrySet()) {
                    if (e.getValue() != null) {
                        result.put(e.getKey(), String.valueOf(e.getValue()));
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        File file = storeFile(name);
        if (file.isFile()) {
            Properties props = new Properties();
            try (InputStream in = new FileInputStream(file)) {
                props.load(in);
                for (String key : props.stringPropertyNames()) {
                    result.put(key, props.getProperty(key));
                }
            } catch (Throwable ignored) {
            }
        }
        return result;
    }

    public static String get(String name, String key) {
        return readAll(name).get(key);
    }

    /**
     * Merge updates into the store file (null value removes the key) and
     * mirror them to the legacy prefs. Returns true when the file write
     * succeeded, so the UI can tell the user whether the save landed.
     */
    public static synchronized boolean update(String name, Map<String, String> updates) {
        Map<String, String> merged = readAll(name);
        for (Map.Entry<String, String> e : updates.entrySet()) {
            if (e.getValue() == null) {
                merged.remove(e.getKey());
            } else {
                merged.put(e.getKey(), e.getValue());
            }
        }
        boolean ok = false;
        AtomicFile atomic = new AtomicFile(storeFile(name));
        FileOutputStream out = null;
        try {
            out = atomic.startWrite();
            Properties props = new Properties();
            props.putAll(merged);
            props.store(out, name);
            out.flush();
            atomic.finishWrite(out);
            out = null;
            ok = true;
        } catch (Throwable e) {
            if (out != null) {
                atomic.failWrite(out);
            }
        }
        SharedPreferences legacy = legacyPrefs(name);
        if (legacy != null) {
            try {
                SharedPreferences.Editor editor = legacy.edit();
                for (Map.Entry<String, String> e : updates.entrySet()) {
                    if (e.getValue() == null) {
                        editor.remove(e.getKey());
                    } else {
                        editor.putString(e.getKey(), e.getValue());
                    }
                }
                editor.commit();
            } catch (Throwable ignored) {
            }
        }
        return ok;
    }
}
