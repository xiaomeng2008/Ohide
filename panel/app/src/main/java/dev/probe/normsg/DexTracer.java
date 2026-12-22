package dev.probe.normsg;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Finds the dynamically loaded class behind the `android.content.Theemnt` stack frames:
 *   - traces ClassLoader.loadClass for android.content.* names
 *   - tries to resolve the class by name and dumps its methods
 *   - dumps dex handed to DexClassLoader / InMemoryDexClassLoader to external files dir
 */
final class DexTracer {

    private static final String TAG = "NormsgProbe";
    private static final String SUSPECT = "android.content.Theemnt";

    static void install(ClassLoader cl, Context ctx) {
        hookLoadClass();
        hookDefineClass();
        tryResolve(cl);
        hookDexLoaders(ctx);
    }

    /** ART defines classes through ClassLoader.defineClass / DexFile.defineClass. */
    private static void hookDefineClass() {
        try {
            XposedBridge.hookAllMethods(ClassLoader.class, "defineClass", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable() || p.getResult() == null) return;
                    Object r = p.getResult();
                    if (!(r instanceof Class)) return;
                    String n = ((Class<?>) r).getName();
                    if (n.startsWith("android.content.") || n.contains("Theemnt")) {
                        Log.i(TAG, "DEFINED " + n + " loader=" + p.thisObject.getClass().getName());
                    }
                }
            });
            Log.i(TAG, "hooked ClassLoader.defineClass");
        } catch (Throwable t) {
            Log.i(TAG, "defineClass hook failed: " + t);
        }
    }

    // ---------------------------------------------------------- loadClass

    private static void hookLoadClass() {
        try {
            XposedBridge.hookAllMethods(ClassLoader.class, "loadClass", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable() || !(p.args.length > 0)) return;
                    Object a = p.args[0];
                    if (!(a instanceof String)) return;
                    String n = (String) a;
                    if (n.startsWith("android.content.") && p.getResult() != null) {
                        Log.i(TAG, "LOADED " + n + " from " + p.thisObject.getClass().getName());
                    }
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "loadClass hook failed: " + t);
        }
    }

    private static void tryResolve(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClassIfExists(SUSPECT, cl);
            if (c == null) {
                Log.i(TAG, "resolve " + SUSPECT + " -> not loadable by name");
                return;
            }
            StringBuilder sb = new StringBuilder("RESOLVED " + SUSPECT
                    + " super=" + (c.getSuperclass() == null ? "?" : c.getSuperclass().getName())
                    + " loader=" + c.getClassLoader());
            Log.i(TAG, sb.toString());
            for (Method m : c.getDeclaredMethods()) {
                Log.i(TAG, "  method " + m.getName() + java.util.Arrays.toString(m.getParameterTypes())
                        + " -> " + m.getReturnType().getName()
                        + (java.lang.reflect.Modifier.isNative(m.getModifiers()) ? " [native]" : ""));
            }
            for (Constructor<?> k : c.getDeclaredConstructors()) {
                Log.i(TAG, "  ctor " + java.util.Arrays.toString(k.getParameterTypes()));
            }
        } catch (Throwable t) {
            Log.e(TAG, "resolve failed: " + t);
        }
    }

    // --------------------------------------------------------- dex dump

    private static void hookDexLoaders(final Context ctx) {
        hookCtor("dalvik.system.InMemoryDexClassLoader", ctx);
        hookCtor("dalvik.system.DexClassLoader", ctx);
        hookCtor("dalvik.system.PathClassLoader", ctx);
    }

    private static void hookCtor(String cls, final Context ctx) {
        try {
            Class<?> c = Class.forName(cls);
            XposedBridge.hookAllConstructors(c, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        for (int i = 0; i < p.args.length; i++) {
                            Object a = p.args[i];
                            if (a instanceof ByteBuffer) {
                                ByteBuffer bb = ((ByteBuffer) a).duplicate();
                                byte[] data = new byte[bb.remaining()];
                                bb.get(data);
                                dump(ctx, cls, data);
                                return;
                            }
                            if (a instanceof ByteBuffer[]) {
                                ByteBuffer[] arr = (ByteBuffer[]) a;
                                for (int k = 0; k < arr.length; k++) {
                                    ByteBuffer bb = arr[k].duplicate();
                                    byte[] data = new byte[bb.remaining()];
                                    bb.get(data);
                                    dump(ctx, cls + "#" + k, data);
                                }
                                return;
                            }
                            if (a instanceof String && ((String) a).contains(".dex")) {
                                File f = new File((String) a);
                                if (f.isFile() && f.length() < 64L * 1024 * 1024) {
                                    byte[] data = new byte[(int) f.length()];
                                    RandomAccessFile raf = new RandomAccessFile(f, "r");
                                    raf.readFully(data);
                                    raf.close();
                                    dump(ctx, cls, data);
                                }
                            }
                        }
                    } catch (Throwable t) {
                        Log.e(TAG, "dex dump failed: " + t);
                    }
                }
            });
            Log.i(TAG, "hooked " + cls + " ctor");
        } catch (Throwable t) {
            Log.i(TAG, "skip " + cls + ": " + t);
        }
    }

    private static void dump(Context ctx, String tag, byte[] data) {
        if (data.length < 0x70) return;
        if (!(data[0] == 'd' && data[1] == 'e' && data[2] == 'x' && data[3] == '\n')) {
            Log.i(TAG, "not a dex from " + tag + " len=" + data.length);
            return;
        }
        try {
            File dir = ctx.getExternalFilesDir(null);
            if (dir == null) { Log.e(TAG, "no external dir"); return; }
            File out = new File(dir, "probe_" + System.currentTimeMillis() + "_" + tag.replaceAll("[^A-Za-z0-9]", "_") + ".dex");
            FileOutputStream fos = new FileOutputStream(out);
            fos.write(data);
            fos.close();
            Log.i(TAG, "DEXDUMP " + out.getAbsolutePath() + " len=" + data.length);
        } catch (Throwable t) {
            Log.e(TAG, "write dex failed: " + t);
        }
    }
}
