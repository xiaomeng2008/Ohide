package dev.probe.normsg;

/** Phone-manager-only runtime configuration (system-property bridge). */
public final class Config {
    private static final long REFRESH_INTERVAL_MS = 5000L;
    private static final long RETRY_INTERVAL_MS = 800L;

    private static volatile boolean provider = true;
    private static volatile boolean antiFraud = true;
    private static volatile boolean verifyApp = false;
    private static volatile boolean anyResolved = false;
    private static volatile long lastTry = 0L;

    private Config() {}

    public static boolean isProvider() { ensure(); return provider; }
    public static boolean isAntiFraud() { ensure(); return antiFraud; }
    public static boolean isVerifyApp() { ensure(); return verifyApp; }
    public static void load() { ensure(); }

    private static synchronized void ensure() {
        long now = System.currentTimeMillis();
        long minInterval = anyResolved ? REFRESH_INTERVAL_MS : RETRY_INTERVAL_MS;
        if (now - lastTry < minInterval) return;
        lastTry = now;
        Boolean pProvider = SystemProps.getBoolNullable("debug.normsg.provider");
        Boolean pAntiFraud = SystemProps.getBoolNullable("debug.normsg.antifraud");
        Boolean pVerifyApp = SystemProps.getBoolNullable("debug.normsg.verifyapp");
        if (pProvider != null) provider = pProvider;
        if (pAntiFraud != null) antiFraud = pAntiFraud;
        if (pVerifyApp != null) verifyApp = pVerifyApp;
        if (pProvider != null || pAntiFraud != null || pVerifyApp != null) {
            anyResolved = true;
        }
    }
}
