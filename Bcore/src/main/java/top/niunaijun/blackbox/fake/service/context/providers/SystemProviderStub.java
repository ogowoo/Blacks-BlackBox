package top.niunaijun.blackbox.fake.service.context.providers;

import android.database.MatrixCursor;
import android.net.Uri;
import android.os.IInterface;
import android.os.Bundle;
import android.provider.Settings;

import java.lang.reflect.Method;

import black.android.content.BRAttributionSource;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.device.DeviceSpoofManager;
import top.niunaijun.blackbox.fake.frameworks.BLocationManager;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.utils.compat.ContextCompat;


public class SystemProviderStub extends ClassInvocationStub implements BContentProvider {
    private IInterface mBase;
    private String mAppPkg;
    private boolean mSettingsProvider;

    @Override
    public IInterface wrapper(IInterface contentProviderProxy, String appPkg) {
        return wrapper(contentProviderProxy, appPkg, false);
    }

    public IInterface wrapper(IInterface contentProviderProxy, String appPkg, boolean settingsProvider) {
        mBase = contentProviderProxy;
        mAppPkg = appPkg;
        mSettingsProvider = settingsProvider;
        injectHook();
        return (IInterface) getProxyInvocation();
    }

    @Override
    protected Object getWho() {
        return mBase;
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {

    }

    @Override
    protected void onBindMethod() {

    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if ("asBinder".equals(method.getName())) {
            return method.invoke(mBase, args);
        }
        
        String methodName = method.getName();
        
        
        
        if ("call".equals(methodName)) {
            
            if (args != null) {
                Class<?> attributionSourceClass = BRAttributionSource.getRealClass();
                for (int i = 0; i < args.length; i++) {
                    Object arg = args[i];
                    
                    if (arg != null && attributionSourceClass != null && 
                            arg.getClass().getName().equals(attributionSourceClass.getName())) {
                        int uid = BActivityThread.getUid();
                        if (uid <= 0) {
                            uid = BlackBoxCore.getHostUid();
                        }
                        String pkg = mAppPkg != null ? mAppPkg : BlackBoxCore.getHostPkg();
                        ContextCompat.fixAttributionSourceState(arg, pkg, uid);
                    }
                }
            }
            if (mSettingsProvider) {
                try {
                    Bundle locationResult = handleLocationSettingsCall(args);
                    if (locationResult != null) {
                        return locationResult;
                    }
                } catch (Throwable ignored) {
                    // Fail open: settings reads are on every guest app's
                    // startup path and must never break because of the
                    // location-switch interception.
                }
            }
            if (mSettingsProvider && isSecureAndroidIdRead(args)) {
                Bundle result;
                try {
                    Object providerResult = method.invoke(mBase, args);
                    result = providerResult instanceof Bundle ? (Bundle) providerResult : new Bundle();
                } catch (Exception e) {
                    result = new Bundle();
                }
                result.putString("value", DeviceSpoofManager.getAndroidIdForCurrentUser());
                return result;
            }
            return method.invoke(mBase, args);
        }
        
        
        if (mSettingsProvider && ("query".equals(methodName)
                || "update".equals(methodName) || "delete".equals(methodName)
                || "insert".equals(methodName))) {
            try {
                Object locationResult = handleLocationSettingsQuery(methodName, args);
                if (locationResult != null) {
                    return locationResult;
                }
            } catch (Throwable ignored) {
                // Fail open, see above.
            }
        }

        if (args != null && args.length > 0) {
            Object arg = args[0];
            if (arg instanceof String) {
                String authority = (String) arg;
                
                if (!isSystemProviderAuthority(authority)) {
                    args[0] = BlackBoxCore.getHostPkg();
                }
            } else if (arg != null) {
                Class<?> attrSourceClass = BRAttributionSource.getRealClass();
                
                if (attrSourceClass != null && arg.getClass().getName().equals(attrSourceClass.getName())) {
                    int uid = BActivityThread.getUid();
                    if (uid <= 0) {
                        uid = BlackBoxCore.getHostUid();
                    }
                    String pkg = mAppPkg != null ? mAppPkg : BlackBoxCore.getHostPkg();
                    ContextCompat.fixAttributionSourceState(arg, pkg, uid);
                }
            }
        }
        return method.invoke(mBase, args);
    }

    private boolean isSystemProviderAuthority(String authority) {
        if (authority == null) return false;
        
        return authority.equals("settings") || 
               authority.equals("media") || 
               authority.equals("downloads") || 
               authority.equals("contacts") || 
               authority.equals("call_log") || 
               authority.equals("telephony") || 
               authority.equals("calendar") || 
               authority.equals("browser") || 
               authority.equals("user_dictionary") || 
               authority.equals("applications") ||
               authority.startsWith("com.android.") ||
               authority.startsWith("android.");
    }

    /**
     * Location-switch settings must follow the unified virtual-location
     * config, not the host switch. Apps (map SDKs in particular) commonly
     * decide "system location is off" from Settings.Secure.LOCATION_MODE
     * rather than LocationManager.isLocationEnabled, so both surfaces have
     * to agree: virtual location effective for this app ->
     * location_mode=3 (HIGH_ACCURACY) and gps/network providers allowed.
     * No effective virtual coordinate (per-app DISABLED, or follow-global
     * with the global switch off) means real location, so reads pass
     * through to the host settings untouched. Writes are always
     * swallowed so a guest app can never flip the host's real setting.
     *
     * Settings reads reach here as IContentProvider.call with method
     * GET_secure/GET_global/GET_system and the key as the string argument
     * (Settings.NameValueCache), which is the path getInt/getString take.
     */
    private Bundle handleLocationSettingsCall(Object[] args) {
        if (args == null) return null;
        String callMethod = null;
        String key = null;
        for (Object arg : args) {
            if (!(arg instanceof String)) continue;
            String value = (String) arg;
            if (value.startsWith("GET_") || value.startsWith("PUT_")) {
                callMethod = value;
            } else if (isLocationSettingKey(value)) {
                key = value;
            }
        }
        if (callMethod == null || key == null) return null;
        Bundle result = new Bundle();
        if (callMethod.startsWith("PUT_")) {
            // Swallow: never write virtual location state to the host.
            return result;
        }
        if (!BLocationManager.isFakeLocationEnable()) {
            return null; // real-location mode: host value as-is
        }
        result.putString("value", locationSettingValue(key));
        return result;
    }

    private Object handleLocationSettingsQuery(String methodName, Object[] args) {
        if (args == null) return null;
        String key = null;
        Uri uri = null;
        String[] projection = null;
        for (Object arg : args) {
            if (arg instanceof Uri) {
                uri = (Uri) arg;
                if (!"settings".equals(uri.getAuthority())) {
                    return null;
                }
                for (String segment : uri.getPathSegments()) {
                    if (isLocationSettingKey(segment)) {
                        key = segment;
                    }
                }
            } else if (arg instanceof String[]) {
                String[] values = (String[]) arg;
                for (String value : values) {
                    if (isLocationSettingKey(value)) {
                        key = value;
                    }
                }
                if (projection == null && values.length > 0
                        && ("name".equals(values[0]) || "value".equals(values[0]))) {
                    projection = values;
                }
            } else if (arg instanceof String && isLocationSettingKey((String) arg)) {
                key = (String) arg;
            }
        }
        if (key == null) return null;
        if ("query".equals(methodName) && !BLocationManager.isFakeLocationEnable()) {
            return null; // real-location mode: host value as-is
        }
        if ("query".equals(methodName)) {
            String[] columns = projection != null ? projection : new String[]{"name", "value"};
            MatrixCursor cursor = new MatrixCursor(columns);
            Object[] row = new Object[columns.length];
            for (int i = 0; i < columns.length; i++) {
                row[i] = "value".equals(columns[i]) ? locationSettingValue(key) : key;
            }
            cursor.addRow(row);
            return cursor;
        }
        if ("insert".equals(methodName)) {
            return uri;
        }
        // update/delete: pretend success, touch nothing on the host.
        return 1;
    }

    private boolean isLocationSettingKey(String key) {
        return key != null && (key.equalsIgnoreCase("location_mode")
                || key.equalsIgnoreCase("location_providers_allowed")
                || key.equalsIgnoreCase("assisted_gps_enabled"));
    }

    private String locationSettingValue(String key) {
        // Only called when fake location is effective for this app.
        boolean enabled = true;
        if (key.equalsIgnoreCase("location_mode")) {
            // Settings.Secure.LOCATION_MODE_HIGH_ACCURACY / LOCATION_MODE_OFF.
            return enabled ? "3" : "0";
        }
        if (key.equalsIgnoreCase("location_providers_allowed")) {
            return enabled ? "gps,network" : "";
        }
        // assisted_gps_enabled
        return enabled ? "1" : "0";
    }

    private boolean isSecureAndroidIdRead(Object[] args) {
        if (args == null) {
            return false;
        }
        boolean secureRead = false;
        boolean androidIdRead = false;
        for (Object arg : args) {
            if (!(arg instanceof String)) {
                continue;
            }
            String value = (String) arg;
            secureRead |= "GET_secure".equals(value);
            androidIdRead |= Settings.Secure.ANDROID_ID.equalsIgnoreCase(value);
        }
        return secureRead && androidIdRead;
    }
}
