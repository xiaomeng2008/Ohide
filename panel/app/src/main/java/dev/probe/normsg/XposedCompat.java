package dev.probe.normsg;

import android.content.SharedPreferences;
import android.util.Log;

import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import io.github.libxposed.api.XposedInterface;

/**
 * Minimal compatibility helper over modern libxposed API 101 so hook classes stay
 * small, readable, and preserve exact before/after/short-circuit/throw semantics.
 */
final class XposedCompat {

    private static final String TAG = "NormsgProbe";
    private static volatile XposedInterface sModule;

    private XposedCompat() {
    }

    static void attach(XposedInterface module) {
        if (module != null) {
            sModule = module;
        }
    }

    static XposedInterface module() {
        return sModule;
    }

    static void log(String msg) {
        XposedInterface m = sModule;
        if (m == null) return;
        try {
            m.log(Log.INFO, TAG, msg);
        } catch (Throwable ignore) {
        }
    }

    static SharedPreferences getRemotePreferences(String group) {
        XposedInterface m = sModule;
        if (m == null) return null;
        try {
            return m.getRemotePreferences(group);
        } catch (Throwable ignore) {
            return null;
        }
    }

    static Class<?> findClass(String className, ClassLoader cl) throws ClassNotFoundException {
        ClassLoader loader = cl != null ? cl : XposedCompat.class.getClassLoader();
        return Class.forName(className, false, loader);
    }

    static Field findField(Class<?> cls, String fieldName) throws NoSuchFieldException {
        Class<?> c = cls;
        while (c != null) {
            try {
                Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignore) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException(cls.getName() + "." + fieldName);
    }

    static Object callMethod(Object target, String methodName) throws Exception {
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                Method m = c.getDeclaredMethod(methodName);
                m.setAccessible(true);
                return m.invoke(target);
            } catch (NoSuchMethodException ignore) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchMethodException(target.getClass().getName() + "." + methodName + "()");
    }

    static Object invokeOriginal(Method method, Object thisObject, Object[] args) throws Throwable {
        XposedInterface m = sModule;
        if (m == null) {
            method.setAccessible(true);
            return method.invoke(thisObject, args);
        }
        return m.getInvoker(method)
                .setType(XposedInterface.Invoker.Type.ORIGIN)
                .invoke(thisObject, args);
    }

    static XposedInterface.HookHandle hookMethod(Executable target, final HookCallback cb) {
        XposedInterface m = sModule;
        if (m == null || target == null || cb == null) return null;
        return m.hook(target)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    Object[] args = toMutableArgs(chain.getArgs());
                    Param p = new Param(chain.getExecutable(), chain.getThisObject(), args);
                    cb.before(p);
                    if (p.returnEarly) {
                        if (p.hasThrowable()) {
                            throw p.throwable;
                        }
                        return p.result;
                    }
                    try {
                        Object res = p.argsModified ? chain.proceed(p.args) : chain.proceed();
                        p.result = res;
                    } catch (Throwable t) {
                        p.throwable = t;
                    }
                    cb.after(p);
                    if (p.hasThrowable()) {
                        throw p.throwable;
                    }
                    return p.result;
                });
    }

    static List<XposedInterface.HookHandle> hookAllMethods(Class<?> cls, String methodName, HookCallback cb) {
        List<XposedInterface.HookHandle> handles = new ArrayList<>();
        if (cls == null || methodName == null || cb == null) return handles;
        for (Method method : cls.getDeclaredMethods()) {
            if (methodName.equals(method.getName())) {
                XposedInterface.HookHandle h = hookMethod(method, cb);
                if (h != null) handles.add(h);
            }
        }
        return handles;
    }

    static XposedInterface.HookHandle findAndHookMethod(
            String className, ClassLoader cl, String methodName, Object... paramsAndCallback)
            throws ClassNotFoundException, NoSuchMethodException {
        return findAndHookMethod(findClass(className, cl), methodName, paramsAndCallback);
    }

    static XposedInterface.HookHandle findAndHookMethod(
            Class<?> cls, String methodName, Object... paramsAndCallback)
            throws NoSuchMethodException {
        if (paramsAndCallback == null || paramsAndCallback.length == 0
                || !(paramsAndCallback[paramsAndCallback.length - 1] instanceof HookCallback)) {
            throw new IllegalArgumentException("last argument must be HookCallback");
        }
        int paramCount = paramsAndCallback.length - 1;
        Class<?>[] paramTypes = new Class<?>[paramCount];
        for (int i = 0; i < paramCount; i++) {
            Object arg = paramsAndCallback[i];
            if (!(arg instanceof Class<?>)) {
                throw new IllegalArgumentException("parameter type must be Class<?>: " + arg);
            }
            paramTypes[i] = (Class<?>) arg;
        }
        HookCallback cb = (HookCallback) paramsAndCallback[paramCount];
        Method method = findMethodExact(cls, methodName, paramTypes);
        return hookMethod(method, cb);
    }

    private static Method findMethodExact(Class<?> cls, String name, Class<?>[] paramTypes)
            throws NoSuchMethodException {
        Class<?> c = cls;
        while (c != null) {
            try {
                Method m = c.getDeclaredMethod(name, paramTypes);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignore) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchMethodException(cls.getName() + "." + name + Arrays.toString(paramTypes));
    }

    private static Object[] toMutableArgs(List<Object> list) {
        if (list == null || list.isEmpty()) return new Object[0];
        return list.toArray(new Object[0]);
    }

    static class HookCallback {
        protected void before(Param p) {
        }

        protected void after(Param p) {
        }
    }

    static final class Param {
        final Executable executable;
        final Object thisObject;
        final Object[] args;
        boolean argsModified;
        boolean returnEarly;
        Object result;
        Throwable throwable;

        Param(Executable executable, Object thisObject, Object[] args) {
            this.executable = executable;
            this.thisObject = thisObject;
            this.args = args;
        }

        void setArg(int index, Object value) {
            args[index] = value;
            argsModified = true;
        }

        Object getResult() {
            return result;
        }

        void setResult(Object result) {
            this.result = result;
            this.throwable = null;
            this.returnEarly = true;
        }

        Throwable getThrowable() {
            return throwable;
        }

        boolean hasThrowable() {
            return throwable != null;
        }

        void setThrowable(Throwable throwable) {
            this.throwable = throwable;
            this.result = null;
            this.returnEarly = true;
        }
    }
}
