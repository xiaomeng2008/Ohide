package dev.probe.normsg;

/** Phone-manager-only feature switches, forwarded from SharedPreferences by the Zygisk module. */
final class BoostFlags {

    private BoostFlags() {
    }

    static boolean fullScore() {
        return SystemProps.getBool("debug.normsg.pmfullscore", true);
    }

    static boolean virusSafe() {
        return SystemProps.getBool("debug.normsg.pmvirus", true);
    }

    static boolean installRisk() {
        return SystemProps.getBool("debug.normsg.pminstallrisk", true);
    }

    static boolean familyGuard() {
        return SystemProps.getBool("debug.normsg.pmfamilyguard", true);
    }
}
