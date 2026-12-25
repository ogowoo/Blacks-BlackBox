package top.niunaijun.blackbox.fake.hook;

import android.text.TextUtils;
import android.util.Log;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

import top.niunaijun.blackbox.utils.AttributionSourceUtils;
import top.niunaijun.blackbox.utils.MethodParameterUtils;


public abstract class ClassInvocationStub implements InvocationHandler, IInjectHook {
    public static final String TAG = ClassInvocationStub.class.getSimpleName();

    private final Map<String, MethodHook> mMethodHookMap = new HashMap<>();
    private Object mBase;
    private Object mProxyInvocation;
    private boolean onlyProxy;

    protected abstract Object getWho();

    protected abstract void inject(Object baseInvocation, Object proxyInvocation);

    protected void onBindMethod() {

    }

    protected Object getProxyInvocation() {
        return mProxyInvocation;
    }

    protected Object getBase() {
        return mBase;
    }

    protected void onlyProxy(boolean o) {
        onlyProxy = o;
    }

    @Override
    public void injectHook() {
        mBase = getWho();
        
        if (mBase == null) {
            return;
        }
        mProxyInvocation = Proxy.newProxyInstance(mBase.getClass().getClassLoader(), MethodParameterUtils.getAllInterface(mBase.getClass()), this);
        if (!onlyProxy) {
            inject(mBase, mProxyInvocation);
        }

        onBindMethod();
        Class<?>[] declaredClasses = this.getClass().getDeclaredClasses();
        for (Class<?> declaredClass : declaredClasses) {
            initAnnotation(declaredClass);
        }
        ScanClass scanClass = this.getClass().getAnnotation(ScanClass.class);
        if (scanClass != null) {
            for (Class<?> aClass : scanClass.value()) {
                for (Class<?> declaredClass : aClass.getDeclaredClasses()) {
                    initAnnotation(declaredClass);
                }
            }
        }
    }

    protected void initAnnotation(Class<?> clazz) {
        ProxyMethod proxyMethod = clazz.getAnnotation(ProxyMethod.class);
        if (proxyMethod != null) {
            final String name = proxyMethod.value();
            if (!TextUtils.isEmpty(name)) {
                try {
                    addMethodHook(name, (MethodHook) clazz.newInstance());
                } catch (Throwable t) {
                    t.printStackTrace();
                }
            }
        }
        ProxyMethods proxyMethods = clazz.getAnnotation(ProxyMethods.class);
        if (proxyMethods != null) {
            String[] value = proxyMethods.value();
            for (String name : value) {
                try {
                    addMethodHook(name, (MethodHook) clazz.newInstance());
                } catch (Throwable t) {
                    t.printStackTrace();
                }
            }
        }
    }

    // mvp50: a hook returning an object of the wrong type is only
    // caught by ART when a native caller uses JNI CallObjectMethodV,
    // where it aborts the whole guest process (JNI DETECTED ERROR:
    // return type does not match ILocationManager.getProviderProperties,
    // killed a freshly installed app on launch). Validate against the
    // declared return type and degrade to null with a diagnostic
    // naming the actual class, instead of a fatal abort.
    private Object checkReturnType(Method method, Object result) {
        if (result == null) return null;
        Class<?> rt = method.getReturnType();
        if (rt.isPrimitive()) {
            Class<?> boxed = rt == boolean.class ? Boolean.class
                    : rt == int.class ? Integer.class
                    : rt == long.class ? Long.class
                    : rt == float.class ? Float.class
                    : rt == double.class ? Double.class
                    : rt == short.class ? Short.class
                    : rt == byte.class ? Byte.class
                    : rt == char.class ? Character.class : Void.class;
            if (boxed.isInstance(result)) return result;
        } else if (rt.isInstance(result)) {
            return result;
        }
        Log.w("HookDiag", "return type mismatch " + method.getDeclaringClass().getSimpleName()
                + "." + method.getName() + " declared=" + rt.getName()
                + " actual=" + result.getClass().getName() + " -> null");
        return null;
    }

    protected void addMethodHook(MethodHook methodHook) {
        mMethodHookMap.put(methodHook.getMethodName(), methodHook);
    }

    protected void addMethodHook(String name, MethodHook methodHook) {
        mMethodHookMap.put(name, methodHook);
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {











        MethodHook methodHook = mMethodHookMap.get(method.getName());
        if (methodHook == null || !methodHook.isEnable()) {
            // Passthrough reaches the real system service: any
            // AttributionSource arg must be a consistent (hostUid, hostPkg)
            // pair, else the system rejects guest packages it does not own
            // under the host uid (GMS listenForNetwork crashed this way).
            AttributionSourceUtils.fixAttributionSourceInArgs(args);
            try {
                return method.invoke(mBase, args);
            } catch (Throwable e) {
                throw e.getCause();
            }
        }

        Object result = methodHook.beforeHook(mBase, method, args);
        if (result != null) {
            return checkReturnType(method, result);
        }
        result = methodHook.hook(mBase, method, args);
        result = methodHook.afterHook(result);
        return checkReturnType(method, result);
    }
}
