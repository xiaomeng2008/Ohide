package dev.probe.normsg;

import android.app.Activity;
import android.content.ContentResolver;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

/**
 * Test harness: calls the phone manager's AppRiskProvider directly, so the
 * provider-side hook can be exercised without waiting for a real risk event.
 *
 *   adb shell am start -n dev.probe.normsg/.TestActivity
 *   adb logcat -s NormsgProbe
 */
public final class TestActivity extends Activity {

    private static final String TAG = "NormsgProbe";
    private static final Uri URI = Uri.parse("content://com.oplus.phonemanager.AppRiskProvider");

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        new Thread(new Runnable() {
            @Override
            public void run() {
                ContentResolver cr = getContentResolver();
                String[] methods = {"", "getCurrentInstall"};
                for (String m : methods) {
                    long t0 = System.nanoTime();
                    try {
                        Bundle b = cr.call(URI, m, null, null);
                        long us = (System.nanoTime() - t0) / 1000L;
                        if (b == null) {
                            Log.i(TAG, "TEST call('" + m + "') -> null | " + us + "us");
                        } else {
                            b.setClassLoader(getClassLoader());
                            byte[] out = b.getByteArray("outputData");
                            StringBuilder sb = new StringBuilder();
                            if (out != null) {
                                int n = Math.min(out.length, 24);
                                for (int i = 0; i < n; i++) {
                                    sb.append(String.format("%02x", out[i]));
                                }
                                sb.append(".. (").append(out.length).append("B)");
                            }
                            Log.i(TAG, "TEST call('" + m + "') -> " + sb + " | " + us + "us");
                        }
                    } catch (Throwable t) {
                        Log.e(TAG, "TEST call('" + m + "') failed", t);
                    }
                }
                Log.i(TAG, "TEST done");
                finish();
            }
        }).start();
    }
}
