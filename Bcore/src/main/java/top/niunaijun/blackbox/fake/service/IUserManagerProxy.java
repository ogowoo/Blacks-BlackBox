package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.os.Bundle;

import java.lang.reflect.Method;
import java.util.ArrayList;

import black.android.content.pm.BRUserInfo;
import black.android.os.BRIUserManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;


public class IUserManagerProxy extends BinderInvocationStub {
    public IUserManagerProxy() {
        super(BRServiceManager.get().getService(Context.USER_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIUserManagerStub.get().asInterface(BRServiceManager.get().getService(Context.USER_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.USER_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @ProxyMethod("getApplicationRestrictions")
    public static class GetApplicationRestrictions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // Privacy-first: never delegate per-app restrictions to the host.
            // Sandboxed apps normally do not have enterprise restrictions, and
            // Chromium-based browsers crash if the framework throws here.
            return new Bundle();
        }
    }

    @ProxyMethod("getApplicationRestrictionsForUser")
    public static class GetApplicationRestrictionsForUser extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // Android 14+/16 paths may call the "*ForUser" variant directly.
            // Return an empty bundle rather than leaking host policy state or
            // surfacing a SecurityException for the sandbox package/uid pair.
            return new Bundle();
        }
    }

    @ProxyMethod("getProfileParent")
    public static class GetProfileParent extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object blackBox = BRUserInfo.get()._new(BActivityThread.getUserId(), "BlackBox", BRUserInfo.get().FLAG_PRIMARY());
            return blackBox;
        }
    }

    @ProxyMethod("getProfileIds")
    public static class GetProfileIds extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            // UserManager.getUserProfiles() reaches this binder method on Android 13+.
            // Do not delegate a virtual user ID to the host UserManagerService: its
            // cross-user permission check rejects the sandbox caller and can crash
            // Chromium browsers during first-run. BlackBox has no host-profile
            // relationship for virtual users, so expose only this guest's own ID.
            int virtualUserId = BActivityThread.getUserId();
            int requestedUserId = args != null && args.length > 0 && args[0] instanceof Integer
                    ? (Integer) args[0] : virtualUserId;
            return requestedUserId == virtualUserId ? new int[]{virtualUserId} : new int[0];
        }
    }

    @ProxyMethod("isMainUser")
    public static class IsMainUser extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            // Host UserManagerService requires QUERY_USERS etc.; the guest is
            // the primary user of its virtual profile. GMS AccountIntroActivity
            // crashed in onCreate on this passthrough (mvp25 log 12:07:21).
            return true;
        }
    }

    @ProxyMethod("getUserInfo")
    public static class GetUserInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            int virtualUserId = BActivityThread.getUserId();
            int requested = args != null && args.length > 0 && args[0] instanceof Integer
                    ? (Integer) args[0] : virtualUserId;
            if (requested != virtualUserId) return null;
            return BRUserInfo.get()._new(virtualUserId, "BlackBox", BRUserInfo.get().FLAG_PRIMARY());
        }
    }

    @ProxyMethod("getSeedAccountOptions")
    public static class GetSeedAccountOptions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            // Host requires MANAGE_USERS; virtual profile has no seed account.
            // GMS PreAddAccountActivity crashed (process suicide) on this
            // passthrough SecurityException (mvp27 log 13:05:08).
            return null;
        }
    }

    @ProxyMethod("hasUserRestriction")
    public static class HasUserRestriction extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return false;
        }
    }

    @ProxyMethod("getUserRestrictions")
    public static class GetUserRestrictions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return new Bundle();
        }
    }

    // mvp33: GMS checkin (CheckinIntentOperation) died on isUserOfType
    // passthrough -- host UserManagerService requires QUERY_USERS etc.,
    // the checkin process never completed, PreAddAccount timed out after
    // 10s (Checkin timed out -> checkinResult=false -> ErrorActivity).
    // The guest is the primary/full/system user of its virtual profile;
    // answer from virtual semantics, never delegate the permission check.
    static boolean isSelfUser(int requested) {
        // Framework UserManager.isUserOfType(String) passes
        // UserHandle.myUserId(), which inside a guest process is the host
        // user id; callers aware of the virtual profile pass the virtual
        // id. Both denote "self"; anything else is not us.
        return requested == BActivityThread.getUserId()
                || requested == BlackBoxCore.getHostUserId();
    }

    static boolean isPrimaryUserType(String type) {
        if (type == null) return false;
        String t = type.trim();
        // android.os.UserManager.USER_TYPE_FULL_SYSTEM and friends.
        return t.equals("android.os.usertype.full.SYSTEM")
                || t.equals("android.os.usertype.system.HEADLESS")
                || t.equalsIgnoreCase("full")
                || t.equalsIgnoreCase("system")
                || t.equalsIgnoreCase("primary");
        // profile.MANAGED / full.SECONDARY / full.GUEST / restricted etc.
        // are not what a virtual primary profile is: false.
    }

    @ProxyMethod("isUserOfType")
    public static class IsUserOfType extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            Integer userId = null;
            String type = null;
            if (args != null) {
                for (Object a : args) {
                    if (a instanceof Integer && userId == null) userId = (Integer) a;
                    else if (a instanceof String && type == null) type = (String) a;
                }
            }
            if (userId != null && !isSelfUser(userId)) return false;
            return isPrimaryUserType(type);
        }
    }

    @ProxyMethod("getUserType")
    public static class GetUserType extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            int requested = args != null && args.length > 0 && args[0] instanceof Integer
                    ? (Integer) args[0] : BActivityThread.getUserId();
            return isSelfUser(requested)
                    ? "android.os.usertype.full.SYSTEM" : null;
        }
    }

    @ProxyMethod("isUserAGoat")
    public static class IsUserAGoat extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return false;
        }
    }

    @ProxyMethod("isManagedProfile")
    public static class IsManagedProfile extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return false;
        }
    }

    @ProxyMethod("getUsers")
    public static class getUsers extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return new ArrayList<>();
        }
    }
}
