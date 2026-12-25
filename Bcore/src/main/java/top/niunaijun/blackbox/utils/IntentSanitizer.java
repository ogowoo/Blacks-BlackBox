package top.niunaijun.blackbox.utils;

import android.content.Intent;
import android.os.Bundle;

import java.util.ArrayList;

public final class IntentSanitizer {
    private static final String TAG = "IntentSanitizer";
    private static final String CLASS_MARKER_PREFIX = "_B_|_class_extra_|";

    private IntentSanitizer() {
    }

    public static void sanitizeClassExtrasForIpc(Intent intent) {
        if (intent == null) {
            return;
        }
        sanitizeIntent(intent);
    }

    public static void restoreSanitizedClassExtras(Intent intent, ClassLoader classLoader) {
        if (intent == null) {
            return;
        }
        restoreIntent(intent, classLoader != null ? classLoader : IntentSanitizer.class.getClassLoader());
    }

    private static void sanitizeIntent(Intent intent) {
        sanitizeBundle(intent.getExtras());
        Intent selector = intent.getSelector();
        if (selector != null) {
            sanitizeIntent(selector);
        }
    }

    // mvp35 CheckinDiag helpers. describeExtrasState never unparcels:
    // it only reports presence + parcelled-ness, safe on the delivery
    // side where extras belong to the guest's classloader.
    // describeExtrasKeys is for the caller side, where extras are live
    // objects the caller just built; comparing the two shows whether a
    // callback extra (ResultReceiver/Messenger) survived transit.
    public static boolean isExtrasParcelled(Intent intent) {
        return intent != null && intent.getExtras() != null && isParcelled(intent.getExtras());
    }

    public static String describeExtrasState(Intent intent) {
        if (intent == null || intent.getExtras() == null) {
            return "none";
        }
        return isParcelled(intent.getExtras()) ? "parcelled" : "live";
    }

    public static String describeExtrasKeys(Intent intent) {
        if (intent == null || intent.getExtras() == null) {
            return "none";
        }
        Bundle bundle = intent.getExtras();
        if (isParcelled(bundle)) {
            return "parcelled";
        }
        try {
            StringBuilder sb = new StringBuilder();
            for (String key : bundle.keySet()) {
                if (sb.length() > 0) sb.append(',');
                sb.append(key).append(':');
                try {
                    Object value = bundle.get(key);
                    sb.append(value == null ? "null" : value.getClass().getSimpleName());
                } catch (Throwable e) {
                    sb.append('?').append(e.getClass().getSimpleName());
                }
            }
            return sb.length() == 0 ? "empty" : sb.toString();
        } catch (Throwable e) {
            return "unreadable:" + e.getClass().getSimpleName();
        }
    }

    private static boolean isParcelled(Bundle bundle) {
        try {
            Object result = Bundle.class.getMethod("isParcelled").invoke(bundle);
            return Boolean.TRUE.equals(result);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void sanitizeBundle(Bundle bundle) {
        if (bundle == null || isParcelled(bundle)) {
            // Parcelled extras arrived over Binder and have not been
            // unmarshalled yet. Forcing bundle.get() here unmarshals with
            // the engine classloader, which cannot load guest Parcelables
            // (e.g. GMS AddAccountController) and the extra was dropped,
            // breaking the login flow. Leave the lazy parcel bytes intact;
            // the guest process unmarshals with its own classloader, the
            // same way real AMS forwards extras untouched.
            return;
        }
        for (String key : new ArrayList<>(bundle.keySet())) {
            Object value;
            try {
                value = bundle.get(key);
            } catch (Throwable e) {
                // Keep unreadable extras: the receiving guest may still be
                // able to unmarshal them with its own classloader.
                Slog.w(TAG, "Keeping unreadable extra before IPC: " + key + ", error=" + e.getClass().getSimpleName());
                continue;
            }

            if (value instanceof Class<?>) {
                Class<?> clazz = (Class<?>) value;
                bundle.putString(CLASS_MARKER_PREFIX + key, clazz.getName());
                bundle.remove(key);
                Slog.d(TAG, "Sanitized Class extra for IPC: " + key + " -> " + clazz.getName());
                continue;
            }

            if (value instanceof Intent) {
                sanitizeIntent((Intent) value);
            } else if (value instanceof Bundle) {
                sanitizeBundle((Bundle) value);
            } else if (value instanceof ArrayList<?>) {
                sanitizeList((ArrayList<?>) value);
            }
        }
    }

    private static void sanitizeList(ArrayList<?> values) {
        for (Object value : values) {
            if (value instanceof Intent) {
                sanitizeIntent((Intent) value);
            } else if (value instanceof Bundle) {
                sanitizeBundle((Bundle) value);
            }
        }
    }

    private static void restoreIntent(Intent intent, ClassLoader classLoader) {
        Bundle extras = intent.getExtras();
        if (extras != null) {
            extras.setClassLoader(classLoader);
            restoreBundle(extras, classLoader);
        }
        Intent selector = intent.getSelector();
        if (selector != null) {
            restoreIntent(selector, classLoader);
        }
    }

    private static void restoreBundle(Bundle bundle, ClassLoader classLoader) {
        bundle.setClassLoader(classLoader);
        for (String key : new ArrayList<>(bundle.keySet())) {
            if (key.startsWith(CLASS_MARKER_PREFIX)) {
                String originalKey = key.substring(CLASS_MARKER_PREFIX.length());
                String className = bundle.getString(key);
                bundle.remove(key);
                if (className == null || bundle.containsKey(originalKey)) {
                    continue;
                }
                try {
                    bundle.putSerializable(originalKey, Class.forName(className, false, classLoader));
                    Slog.d(TAG, "Restored Class extra after IPC: " + originalKey + " <- " + className);
                } catch (Throwable e) {
                    Slog.w(TAG, "Failed to restore Class extra after IPC: " + originalKey + ", class=" + className + ", error=" + e.getClass().getSimpleName());
                }
                continue;
            }

            Object value;
            try {
                value = bundle.get(key);
            } catch (Throwable e) {
                // Keep it: the guest app may unmarshal with a chimera /
                // dynamite classloader that we do not have here.
                Slog.w(TAG, "Keeping unreadable extra after IPC: " + key + ", error=" + e.getClass().getSimpleName());
                continue;
            }

            if (value instanceof Intent) {
                restoreIntent((Intent) value, classLoader);
            } else if (value instanceof Bundle) {
                restoreBundle((Bundle) value, classLoader);
            } else if (value instanceof ArrayList<?>) {
                restoreList((ArrayList<?>) value, classLoader);
            }
        }
    }

    private static void restoreList(ArrayList<?> values, ClassLoader classLoader) {
        for (Object value : values) {
            if (value instanceof Intent) {
                restoreIntent((Intent) value, classLoader);
            } else if (value instanceof Bundle) {
                restoreBundle((Bundle) value, classLoader);
            }
        }
    }
}
