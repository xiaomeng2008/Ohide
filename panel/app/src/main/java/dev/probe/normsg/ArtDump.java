package dev.probe.normsg;

import android.util.Log;

import java.io.BufferedReader;
import java.io.FileReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Read-only: for every `static native` in com.tencent.mm.normsg.c$p, locate its ArtMethod
 * and print any pointer inside libwechatnormsg.so as a file offset (name -> native impl).
 */
final class ArtDump {

    private static final String TAG = "NormsgProbe";
    private static final String LIB = "libwechatnormsg.so";

    /** Arm the dump: run as soon as the normsg library is mapped, plus one delayed retry. */
    static void arm(final ClassLoader cl) {
        try {
            XposedBridge.hookAllMethods(System.class, "loadLibrary", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (p.args.length == 0 || !(p.args[0] instanceof String)) return;
                    String n = (String) p.args[0];
                    if (n != null && n.contains("wechatnormsg")) {
                        Log.i(TAG, "ART: loadLibrary(" + n + ") seen, dumping");
                        run(cl);
                    }
                }
            });
            Log.i(TAG, "ART: armed on System.loadLibrary");
        } catch (Throwable t) {
            Log.e(TAG, "ART: arm failed", t);
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(8000);
                } catch (InterruptedException ignored) {
                }
                Log.i(TAG, "ART: delayed dump attempt");
                ArtDump.run(cl);
            }
        }, "normsg-artdump").start();
    }

    static void run(ClassLoader cl) {
        try {
            Class<?> bridge = XposedHelpers.findClass("com.tencent.mm.normsg.c$p", cl);
            long[] range = libRange();
            if (range == null) {
                Log.e(TAG, "ART: " + LIB + " not in /proc/self/maps");
                return;
            }
            Log.i(TAG, "ART: " + LIB + " base=0x" + Long.toHexString(range[0])
                    + " end=0x" + Long.toHexString(range[1]));

            Class<?> uc = Class.forName("sun.misc.Unsafe");
            Field theUnsafe = uc.getDeclaredField("theUnsafe");
            theUnsafe.setAccessible(true);
            Object unsafe = theUnsafe.get(null);

            Method objOffset = uc.getMethod("objectFieldOffset", Field.class);
            Method getLongObj = uc.getMethod("getLong", Object.class, long.class);
            Method getLongAddr = uc.getMethod("getLong", long.class);

            Field artField = Method.class.getDeclaredField("artMethod");
            artField.setAccessible(true);
            long amOff = ((Number) objOffset.invoke(unsafe, artField)).longValue();
            Log.i(TAG, "ART: artMethod field offset=0x" + Long.toHexString(amOff));

            int mapped = 0, total = 0;
            for (Method m : bridge.getDeclaredMethods()) {
                if (!Modifier.isNative(m.getModifiers())) continue;
                total++;
                long art = ((Number) getLongObj.invoke(unsafe, m, amOff)).longValue();
                if (art == 0) {
                    Log.i(TAG, "ART: " + m.getName() + " artMethod=0");
                    continue;
                }
                List<String> hits = new ArrayList<>();
                for (int off = 0; off <= 0x50; off += 8) {
                    long v;
                    try {
                        v = ((Number) getLongAddr.invoke(unsafe, art + off)).longValue();
                    } catch (Throwable t) {
                        continue;
                    }
                    if (v >= range[0] && v < range[1]) {
                        hits.add("+0x" + Integer.toHexString(off) + "->0x" + Long.toHexString(v - range[0]));
                    }
                }
                if (!hits.isEmpty()) mapped++;
                Log.i(TAG, "ART: " + m.getName() + " => "
                        + (hits.isEmpty() ? "none" : String.join(" ", hits)));
            }
            Log.i(TAG, "ART: mapped " + mapped + "/" + total);
        } catch (Throwable t) {
            Log.e(TAG, "ART dump failed", t);
        }
    }

    private static long[] libRange() {
        long lo = Long.MAX_VALUE, hi = 0;
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/self/maps"))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.contains(LIB)) continue;
                String[] parts = line.split("\\s+");
                String[] se = parts[0].split("-");
                long a = Long.parseLong(se[0], 16);
                long b = Long.parseLong(se[1], 16);
                if (a < lo) lo = a;
                if (b > hi) hi = b;
            }
        } catch (Throwable t) {
            return null;
        }
        return hi == 0 ? null : new long[]{lo, hi};
    }
}
