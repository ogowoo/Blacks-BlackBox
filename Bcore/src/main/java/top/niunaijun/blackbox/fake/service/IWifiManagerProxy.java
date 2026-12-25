package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiInfo;
import java.util.Collections;
import java.util.List;
import android.util.Log;

import java.lang.reflect.Method;

import black.android.net.wifi.BRIWifiManagerStub;
import black.android.net.wifi.BRWifiInfo;
import black.android.net.wifi.BRWifiSsid;
import black.android.os.BRServiceManager;
import java.net.InetAddress;

import top.niunaijun.blackbox.fake.device.VirtualParamsManager;
import top.niunaijun.blackbox.utils.AttributionSourceUtils;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.fake.frameworks.BLocationManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;


public class IWifiManagerProxy extends BinderInvocationStub {
    public static final String TAG = "IWifiManagerProxy";

    public IWifiManagerProxy() {
        super(BRServiceManager.get().getService(Context.WIFI_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIWifiManagerStub.get().asInterface(BRServiceManager.get().getService(Context.WIFI_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.WIFI_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    // mvp33: WifiService checkPackage()s the calling package against the
    // Binder uid (host uid). Guest package names were passed through
    // untouched, so getConnectionInfo from GMS was rejected with
    // "Package com.google.android.gms does not belong to 10619" and the
    // UndeclaredThrowableException killed the process (mvp32 log
    // 15:40:37.806). Sanitize every call like IConnectivityManagerProxy:
    // installed guest package strings -> host package (from
    // BlackBoxCore.getHostPkg() via MethodParameterUtils, not hardcoded),
    // AttributionSource -> consistent (hostUid, hostPkg).
    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if (args != null) {
            MethodParameterUtils.replaceAllAppPkg(args);
            AttributionSourceUtils.fixAttributionSourceInArgs(args);
        }
        return super.invoke(proxy, method, args);
    }

    /** Empty WifiInfo via reflection (ctor is @hide); null if unavailable. */
    static WifiInfo emptyWifiInfo() {
        try {
            java.lang.reflect.Constructor<WifiInfo> c =
                    WifiInfo.class.getDeclaredConstructor();
            c.setAccessible(true);
            return c.newInstance();
        } catch (Throwable t) {
            Log.w(TAG, "empty WifiInfo unavailable: " + t);
            return null;
        }
    }

    /** Real call; null on any failure (caller supplies neutral value). */
    static Object realCall(Object who, Method method, Object[] args) {
        try {
            return method.invoke(who, args);
        } catch (Throwable t) {
            Log.w(TAG, method.getName() + " real call failed, neutral fallback: " + t);
            return null;
        }
    }

    @ProxyMethod("getConnectionInfo")
    public static class GetConnectionInfo extends MethodHook {
        
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (!BLocationManager.isFakeLocationEnable()) {
                // Real-location mode: real SSID/BSSID (map SDKs use
                // them for network location). Neutral empty WifiInfo on
                // failure instead of letting SecurityException kill the
                // guest; framework callers dereference the result.
                Object real = realCall(who, method, args);
                return real != null ? real : emptyWifiInfo();
            }
            WifiInfo wifiInfo = (WifiInfo) realCall(who, method, args);
            if (wifiInfo == null) {
                // Disconnected / real call refused: still report the
                // virtual AP identity below, never NPE on rewrite.
                wifiInfo = emptyWifiInfo();
            }
            if (wifiInfo == null) return null;
            BRWifiInfo.get(wifiInfo)._set_mBSSID("ac:62:5a:82:65:c4");
            BRWifiInfo.get(wifiInfo)._set_mMacAddress("ac:62:5a:82:65:c4");
            BRWifiInfo.get(wifiInfo)._set_mWifiSsid(BRWifiSsid.get().createFromAsciiEncoded("BlackBox_Wifi"));
            try {
                String ip = VirtualParamsManager.getWifiIp(VirtualParamsManager.currentUserId());
                if (ip != null && !ip.isEmpty()) {
                    BRWifiInfo.get(wifiInfo)._set_mIpAddress(InetAddress.getByName(ip));
                }
            } catch (Throwable e) {
                Log.w(TAG, "Wi-Fi IP spoof failed: " + e.getMessage());
            }
            return wifiInfo;
        }

        public static String intIP2StringIP(int ip) {
            return (ip & 0xFF) + "." +
                    ((ip >> 8) & 0xFF) + "." +
                    ((ip >> 16) & 0xFF) + "." +
                    (ip >> 24 & 0xFF);
        }

        public static int ip2Int(String ipString) {
            
            String[] ipSlices = ipString.split("\\.");
            int rs = 0;
            for (int i = 0; i < ipSlices.length; i++) {
                
                int intSlice = Integer.parseInt(ipSlices[i]) << 8 * i;
                
                rs = rs | intSlice;
            }
            return rs;
        }
    }

    @ProxyMethod("getScanResults")
    public static class GetScanResults extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (!BLocationManager.isFakeLocationEnable()) {
                // Real-location mode: real scan results; empty on failure.
                Object real = realCall(who, method, args);
                if (real != null) return real;
                List<ScanResult> empty = Collections.emptyList();
                if (method.getReturnType() != null
                        && !List.class.isAssignableFrom(method.getReturnType())) {
                    try {
                        return top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat.create(empty);
                    } catch (Throwable ignored) {
                    }
                }
                return empty;
            }
            // Virtual location effective: never leak real nearby APs
            // (they fingerprint the true location); report the single
            // virtual AP instead.
            ScanResult ap = new ScanResult();
            ap.SSID = "BlackBox_Wifi";
            ap.BSSID = "ac:62:5a:82:65:c4";
            ap.level = -45;
            ap.frequency = 5180;
            ap.capabilities = "[WPA2-PSK-CCMP][ESS]";
            ap.timestamp = android.os.SystemClock.elapsedRealtime() * 1000L;
            List<ScanResult> result = Collections.singletonList(ap);
            // Some framework versions wrap in ParceledListSlice.
            if (method.getReturnType() != null
                    && !List.class.isAssignableFrom(method.getReturnType())) {
                try {
                    return top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat.create(result);
                } catch (Throwable ignored) {
                }
            }
            return result;
        }
    }

    @ProxyMethod("startScan")
    public static class StartScan extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (!BLocationManager.isFakeLocationEnable()) {
                Object real = realCall(who, method, args);
                return real instanceof Boolean ? real : false;
            }
            return true;
        }
    }
}
