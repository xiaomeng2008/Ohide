package dev.probe.normsg;

import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

/**
 * Read-only environment probe, executed inside the target app's uid.
 * Answers: "after my KernelSU change, what can WeChat still see?"
 */
final class EnvProbe {

    private static final String TAG = "NormsgProbe";
    private static final String[] SU_PATHS = {
            "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su",
            "/data/local/bin/su", "/data/local/xbin/su", "/debug_ramdisk/su",
            "/system/bin/failsafe/su", "/system/sd/xbin/su", "/data/local/su"
    };
    private static final String[] MARKERS = {
            "magisk", "ksu", "kernelsu", "zygisk", "lsposed", "riru",
            "overlay", "sush", "susfs", "worker"
    };

    static void run() {
        Log.i(TAG, "ENV ---- start (uid=" + android.os.Process.myUid()
                + " pid=" + android.os.Process.myPid() + ") ----");

        for (String p : SU_PATHS) {
            File f = new File(p);
            Log.i(TAG, "ENV su " + p + " exists=" + f.exists()
                    + (f.exists() ? " canRead=" + f.canRead() : ""));
        }

        String path = System.getenv("PATH");
        Log.i(TAG, "ENV PATH=" + path);
        if (path != null) {
            for (String d : path.split(":")) {
                if (d.isEmpty()) continue;
                File f = new File(d, "su");
                if (f.exists()) Log.i(TAG, "ENV PATH-su " + f.getAbsolutePath());
            }
        }

        grepFile("/proc/self/mountinfo", "ENV mountinfo");
        grepFile("/proc/self/mounts", "ENV mounts");
        grepFile("/proc/self/maps", "ENV maps");
        grepFile("/proc/self/status", "ENV status");
        grepFile("/proc/self/cmdline", "ENV cmdline");

        Log.i(TAG, "ENV ns/user -> " + readLink("/proc/self/ns/user"));
        Log.i(TAG, "ENV ns/mnt  -> " + readLink("/proc/self/ns/mnt"));
        Log.i(TAG, "ENV ---- done ----");
    }

    private static void grepFile(String path, String label) {
        int hits = 0;
        try (BufferedReader r = new BufferedReader(new FileReader(path))) {
            String line;
            while ((line = r.readLine()) != null) {
                String low = line.toLowerCase();
                for (String m : MARKERS) {
                    if (low.contains(m)) {
                        hits++;
                        if (hits <= 6) Log.i(TAG, label + " HIT[" + m + "] " + trim(line));
                        break;
                    }
                }
                if (path.endsWith("status") && line.startsWith("TracerPid")) {
                    Log.i(TAG, label + " " + line.trim());
                }
            }
        } catch (Throwable t) {
            Log.i(TAG, label + " read failed: " + t);
            return;
        }
        Log.i(TAG, label + " totalHits=" + hits);
    }

    private static String readLink(String p) {
        try {
            return new File(p).getCanonicalPath();
        } catch (Throwable t) {
            return "err:" + t;
        }
    }

    private static String trim(String s) {
        return s.length() > 160 ? s.substring(0, 160) + "..." : s;
    }
}
