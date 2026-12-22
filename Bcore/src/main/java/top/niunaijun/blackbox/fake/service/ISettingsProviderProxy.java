package top.niunaijun.blackbox.fake.service;

import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;

/**
 * Intentionally a no-op placeholder.
 *
 * This class used to carry getInt/getString hooks for location_mode and
 * location_providers_allowed, but getWho() returned null, so
 * ClassInvocationStub.injectHook() bailed out and the hooks were never
 * installed — dead code that looked like coverage. That is why map apps
 * still saw the host location switch and prompted to enable it even with
 * virtual location on.
 *
 * Settings reads in a guest process do not go through an ISettingsProvider
 * interface at all: Settings.NameValueCache talks to the settings content
 * provider via IContentProvider.call("GET_secure", key, ...). The real
 * interception therefore lives in
 * fake.service.context.providers.SystemProviderStub (settings provider
 * wrapper), which answers location_mode / location_providers_allowed /
 * assisted_gps_enabled from the unified virtual-location config and
 * swallows writes. Android ID is intercepted there too.
 */
public class ISettingsProviderProxy extends ClassInvocationStub {
    public static final String TAG = "ISettingsProviderProxy";

    public ISettingsProviderProxy() {
        super();
    }

    @Override
    protected Object getWho() {
        return null;
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }
}
