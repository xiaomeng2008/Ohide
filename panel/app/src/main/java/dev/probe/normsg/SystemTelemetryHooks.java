package dev.probe.normsg;

import android.app.Service;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Lightweight, defensive, R8-proof hooks for additional ColorOS reporting and storage-alert
 * system apps. Reuses existing toggles (antiFraud, virusSafe, pm_no_mem_alert, PackageHideConfig).
 */
final class SystemTelemetryHooks {

    private static final String TAG = "NormsgProbe";
    private static final long LOG_THROTTLE_MS = 15_000L;
    private static volatile long lastLogMs = 0L;

    private SystemTelemetryHooks() {
    }

    // --------------------------------------------------------- com.oplus.safecenter

    static void installSafeCenter(ClassLoader cl) {
        hookEmptyProvider(cl,
                "com.oplus.safecenter.accessibility.provider.FraudRiskProvider",
                "SC FraudRiskProvider",
                SystemTelemetryHooks::shouldFilterSafeCenter);
    }

    private static boolean shouldFilterSafeCenter() {
        return Config.isAntiFraud()
                || BoostFlags.virusSafe()
                || PackageHideConfig.isEnabledFor("com.oplus.safecenter");
    }

    // ----------------------------------------------- com.coloros.colordirectservice

    static void installDirectService(ClassLoader cl) {
        final String pkg = "com.coloros.colordirectservice";
        hookEmptyProvider(cl,
                "com.coloros.commons.appswitch.AppSwitchProvider",
                "CDS AppSwitchProvider",
                () -> Config.isAntiFraud() || PackageHideConfig.isEnabledFor(pkg));
        hookTrackProviders(cl, "CDS", new String[]{
                "com.oplus.nearx.track.internal.storage.db.app.balance.dao.BalanceEventProvider",
                "com.oplus.nearx.track.internal.storage.db.common.dao.TrackCommonProvider"
        });
        hookAppSwitchService(cl, "com.coloros.commons.appswitch.AppSwitchService", pkg);
    }

    private static void hookAppSwitchService(ClassLoader cl, final String clsName, final String pkg) {
        try {
            Class<?> svc = XposedHelpers.findClass(clsName, cl);
            XposedBridge.hookAllMethods(svc, "onStartCommand", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!Config.isAntiFraud() && !PackageHideConfig.isEnabledFor(pkg)) return;
                    p.setResult(Service.START_NOT_STICKY);
                    logThrottled("CDS AppSwitchService.onStartCommand suppressed");
                }
            });
            Log.i(TAG, "CDS hooked: " + clsName);
            safeXLog("CDS hooked: " + clsName);
        } catch (Throwable t) {
            Log.i(TAG, "CDS skip " + clsName + ": " + t);
        }
    }

    // ------------------------------------------------------------ com.heytap.market

    /** Track-only silencing + PackageHideHook (keeps app downloads & updates untouched). */
    static void installMarket(ClassLoader cl) {
        hookTrackProviders(cl, "MKT", new String[]{
                "com.oplus.nearx.track.internal.storage.db.app.track.dao.TrackEventProvider",
                "com.oplus.nearx.track.internal.storage.db.app.balance.dao.BalanceEventProvider",
                "com.oplus.statistics.basedata.NearBaseDataContentProvider",
                "com.heytap.market.track.TrackProvider",
                "com.heytap.market.track.InnerTrackProvider"
        });
    }

    // ------------------------------------------------------------ com.oplus.battery

    /** Suppresses low-storage dialog service only; battery stats & charging stay intact. */
    static void installBattery(ClassLoader cl) {
        final String clsName = "com.oplus.storage.StorageMonitorDialogService";
        try {
            Class<?> svc = XposedHelpers.findClass(clsName, cl);
            XposedBridge.hookAllMethods(svc, "onStartCommand", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!isNoMemAlert()) return;
                    if (p.thisObject instanceof Service) {
                        try {
                            ((Service) p.thisObject).stopSelf();
                        } catch (Throwable ignore) {
                        }
                    }
                    p.setResult(Service.START_NOT_STICKY);
                    logThrottled("BAT StorageMonitorDialogService suppressed");
                }
            });
            XposedBridge.hookAllMethods(svc, "onBind", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!isNoMemAlert()) return;
                    p.setResult(null);
                    logThrottled("BAT StorageMonitorDialogService.onBind -> null");
                }
            });
            Log.i(TAG, "BAT hooked: " + clsName);
            safeXLog("BAT hooked: " + clsName);
        } catch (Throwable t) {
            Log.i(TAG, "BAT skip " + clsName + ": " + t);
        }
    }

    // ------------------------------------------------ com.oplus.framework.network.drs

    static void installDrs(ClassLoader cl) {
        hookTrackProviders(cl, "DRS", new String[]{
                "com.oplus.drs.core.ambient.AmbientTrackProvider",
                "com.oplus.drs.core.provider.DrsTrackProvider",
                "com.oplus.drs.core.provider.DrsSdkTrackProvider",
                "com.oplus.drs.selfcollect.collector.AppListScanProvider"
        });
        hookSilentJobService(cl,
                "com.oplus.drs.core.schduler.UploadJobService",
                "DRS UploadJobService",
                Config::isAntiFraud);
        hookSilentJobService(cl,
                "com.oplus.drs.selfcollect.scheduler.SelfCollectJobService",
                "DRS SelfCollectJobService",
                Config::isAntiFraud);
    }

    // -------------------------------------------------------- com.oplus.deepthinker

    static void installDeepThinker(ClassLoader cl) {
        hookTrackProviders(cl, "DT", new String[]{
                "com.oplus.deepthinker.ability.notificationlistener.NotificationRegistrationProvider",
                "com.oplus.drs.rom.sdk.comm.provider.StandaloneTrackProvider"
        });
    }

    // -------------------------------------------------------------- com.oplus.metis

    static void installMetis(ClassLoader cl) {
        hookTrackProviders(cl, "METIS", new String[]{
                "com.oplus.metis.v2.factinput.UserDataCollectionProvider",
                "com.oplus.metis.v2.factstore.datacollect.sceneawareness.behaviormonitor.BehaviorCallProvider",
                "com.oplus.metis.v2.factstore.datacollect.sceneawareness.SceneMonitorProvider",
                "com.oplus.metis.v2.userstate.UserStateContentProvider",
                "com.oplus.contextaware.datacollector.MultiEventProvider",
                "com.oplus.contextaware.datacollector.DecisionIntentProvider",
                "com.oplus.contextaware.datacollector.UserIntentDataProvider"
        });
        hookSilentJobService(cl,
                "com.oplus.contextaware.base.statistic.DcsUploadJobService",
                "METIS DcsUploadJobService",
                Config::isAntiFraud);
    }

    // ------------------------------------------------------------- com.heytap.cloud

    /** Track-only silencing; cloud backup/sync services stay intact. */
    static void installCloud(ClassLoader cl) {
        hookTrackProviders(cl, "CLD", new String[]{
                "com.oplus.drs.rom.sdk.comm.provider.StandaloneTrackProvider"
        });
    }

    // -------------------------------------------------------------- com.oplus.games

    static void installGames(ClassLoader cl) {
        hookTrackProviders(cl, "GMS", new String[]{
                "business.gameusagestats.GameUsageStatsContentProvider",
                "com.oplus.drs.rom.sdk.comm.provider.StandaloneTrackProvider"
        });
        hookSilentService(cl,
                "business.telephony.TelephonyMonitorService",
                "GMS TelephonyMonitorService",
                Config::isAntiFraud);
    }

    // -------------------------------------------------------- com.nearme.gamecenter

    static void installGameCenter(ClassLoader cl) {
        hookTrackProviders(cl, "GC", new String[]{
                "com.oplus.drs.rom.sdk.comm.provider.StandaloneTrackProvider"
        });
    }

    // ------------------------------------------------------ com.oplus.statistics.rom

    static void installStatisticsRom(ClassLoader cl) {
        hookTrackProviders(cl, "DCS", new String[]{
                "com.oplus.statistics.rom.service.DcsCommandProvider",
                "com.oplus.statistics.rom.service.DcsContentProvider"
        });
        hookSilentService(cl,
                "com.oplus.statistics.rom.service.FileUploadService",
                "DCS FileUploadService",
                Config::isAntiFraud);
    }

    // ---------------------------------------------------------------- com.oplus.olc

    static void installOlc(ClassLoader cl) {
        hookTrackProviders(cl, "OLC", new String[]{
                "com.oplus.olc.dcs.service.DcsContentProvider",
                "com.oplus.olc.uploader.provider.TaskInfoProvider"
        });
        hookSilentJobService(cl,
                "com.oplus.olc.dcs.service.UploadJobService",
                "OLC UploadJobService",
                Config::isAntiFraud);
    }

    // --------------------------------------------------------------- com.heytap.mcs

    /** Filters tracking provider only; push notification delivery stays intact. */
    static void installMcs(ClassLoader cl) {
        hookTrackProviders(cl, "MCS", new String[]{
                "com.heytap.mcs.notificationassistant.track.McsContentProvider"
        });
    }

    // ------------------------------------------------------------- com.oplus.athena

    static void installAthena(ClassLoader cl) {
        hookTrackProviders(cl, "ATH", new String[]{
                "com.oplus.athena.client.report.PermStatusProvider"
        });
    }

    // ------------------------------------------------------- com.oplus.pantanal.ums

    static void installPantanalUms(ClassLoader cl) {
        hookTrackProviders(cl, "UMS", new String[]{
                "com.oplus.advice.framework.datacollect.provider.AdviceDataCollectProvider",
                "com.oplus.advice.framework.scene.collect.data.provider.SceneCollectDataProvider",
                "com.oplus.nearx.track.internal.storage.data.EventContentProvider",
                "com.oplus.nearx.track.internal.storage.db.app.track.dao.TrackEventProvider",
                "com.oplus.nearx.track.internal.storage.db.app.balance.dao.BalanceEventProvider",
                "com.oplus.nearx.track.internal.storage.db.common.dao.TrackCommonProvider",
                "com.oplus.nearx.track.internal.storage.sp.MultiProcessSharedPreferencesProvider"
        });
        hookSilentJobService(cl,
                "com.oplus.advice.framework.datacollect.sms.SmsQueryIdleService",
                "UMS SmsQueryIdleService",
                Config::isAntiFraud);
    }

    // ----------------------------------------------------- com.oplus.gleanerservice

    static void installGleanerService(ClassLoader cl) {
        hookTrackProviders(cl, "GLN", new String[]{
                "com.oplus.gleanerservice.behaviormonitor.BehaviorMonitorProvider",
                "com.oplus.gleanerservice.feature.flashnotes.autonotes.notification.CollectorNotificationProvider",
                "com.oplus.gleanerservice.feature.scenemonitor.SceneMonitorInitProvider",
                "com.oplus.gleanerservice.scenemonitor.business.thirdparty.SceneMonitorProvider"
        });
        hookSilentService(cl,
                "com.oplus.gleanerservice.flashnotes.business.service.DataCollectService",
                "GLN DataCollectService",
                Config::isAntiFraud);
    }

    // --------------------------------------------------------- com.heytap.accessory

    /** Filters beacon/track uploaders only; accessory & earbud pairing stay intact. */
    static void installAccessory(ClassLoader cl) {
        hookTrackProviders(cl, "ACC", new String[]{
                "com.heytap.accessory.beacon.BeaconContentProvider"
        });
        hookSilentJobService(cl,
                "com.oplus.pantaconnect.service.EventTrackTimerService",
                "ACC EventTrackTimerService",
                Config::isAntiFraud);
    }

    // ----------------------------------------------------------- com.oplus.thirdkit

    static void installThirdKit(ClassLoader cl) {
        hookSilentJobService(cl,
                "com.oplus.thirdkit.faulthelper.job.DataJobService",
                "3KT DataJobService",
                Config::isAntiFraud);
    }

    // --------------------------------------- com.coloros.ocs.opencapabilityservice

    static void installOcsOpenCapability(ClassLoader cl) {
        hookSilentJobService(cl,
                "com.oplus.ocs.statistics.EventTrackTimerJobService",
                "OCS EventTrackTimerJobService",
                Config::isAntiFraud);
    }

    // ------------------------------------------------------------- com.oplus.subsys

    /** Runs in uid=1000: ONLY suppresses DailyReportAlarm scheduling; modem/radio stay intact. */
    static void installSubsys(ClassLoader cl) {
        final String label = "SUB DailyReportAlarm";
        try {
            Class<?> am = XposedHelpers.findClass("android.app.AlarmManager", cl);
            XC_MethodHook suppressDailyReport = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!Config.isAntiFraud() || p.args == null) return;
                    for (Object arg : p.args) {
                        if ("DailyReportAlarm".equals(arg)) {
                            p.setResult(null);
                            logThrottled(label + " suppressed");
                            return;
                        }
                    }
                }
            };
            XposedBridge.hookAllMethods(am, "set", suppressDailyReport);
            XposedBridge.hookAllMethods(am, "setWindow", suppressDailyReport);
            XposedBridge.hookAllMethods(am, "setExact", suppressDailyReport);
            XposedBridge.hookAllMethods(am, "setRepeating", suppressDailyReport);
            Log.i(TAG, label + " hooked");
            safeXLog(label + " hooked");
        } catch (Throwable t) {
            Log.i(TAG, label + " skip: " + t.getClass().getSimpleName());
        }
    }

    // ---------------------------------------------------------------- shared helpers

    private static void hookSilentJobService(ClassLoader cl, final String clsName,
                                             final String label, final Predicate active) {
        try {
            Class<?> svc = XposedHelpers.findClass(clsName, cl);
            XposedBridge.hookAllMethods(svc, "onStartJob", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!active.test()) return;
                    p.setResult(Boolean.FALSE);
                    logThrottled(label + ".onStartJob suppressed");
                }
            });
            Log.i(TAG, label + " hooked");
            safeXLog(label + " hooked");
        } catch (Throwable t) {
            Log.i(TAG, label + " skip: " + t.getClass().getSimpleName());
        }
    }

    private static void hookSilentService(ClassLoader cl, final String clsName,
                                          final String label, final Predicate active) {
        try {
            Class<?> svc = XposedHelpers.findClass(clsName, cl);
            XposedBridge.hookAllMethods(svc, "onStartCommand", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!active.test()) return;
                    p.setResult(Service.START_NOT_STICKY);
                    logThrottled(label + ".onStartCommand suppressed");
                }
            });
            Log.i(TAG, label + " hooked");
            safeXLog(label + " hooked");
        } catch (Throwable t) {
            Log.i(TAG, label + " skip: " + t.getClass().getSimpleName());
        }
    }

    private interface Predicate {
        boolean test();
    }

    private static boolean isNoMemAlert() {
        return BoostFlags.noMemAlert() || Config.isNoMemAlert();
    }

    private static void hookTrackProviders(ClassLoader cl, String label, String[] candidates) {
        for (String clsName : candidates) {
            hookEmptyProvider(cl, clsName, label + " " + shortName(clsName), Config::isAntiFraud);
        }
    }

    private static void hookEmptyProvider(ClassLoader cl, final String clsName,
                                          final String label, final Predicate active) {
        Class<?> cls;
        try {
            cls = XposedHelpers.findClass(clsName, cl);
        } catch (Throwable t) {
            Log.i(TAG, label + " skip: " + t.getClass().getSimpleName());
            return;
        }
        try {
            XposedBridge.hookAllMethods(cls, "query", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!active.test()) return;
                    String[] proj = p.args != null && p.args.length > 1 && p.args[1] instanceof String[]
                            ? (String[]) p.args[1] : new String[0];
                    p.setResult(new MatrixCursor(proj));
                    logThrottled(label + ".query -> empty");
                }
            });
            XposedBridge.hookAllMethods(cls, "insert", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!active.test()) return;
                    Uri uri = p.args != null && p.args.length > 0 && p.args[0] instanceof Uri
                            ? (Uri) p.args[0] : null;
                    p.setResult(uri);
                    logThrottled(label + ".insert silenced");
                }
            });
            XposedBridge.hookAllMethods(cls, "call", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!active.test()) return;
                    p.setResult(new Bundle());
                    logThrottled(label + ".call -> empty");
                }
            });
            Log.i(TAG, label + " hooked");
            safeXLog(label + " hooked");
        } catch (Throwable t) {
            Log.i(TAG, label + " hook failed: " + t);
        }
    }

    private static String shortName(String clsName) {
        int i = clsName.lastIndexOf('.');
        return i >= 0 ? clsName.substring(i + 1) : clsName;
    }

    private static void logThrottled(String msg) {
        long now = System.currentTimeMillis();
        if (now - lastLogMs < LOG_THROTTLE_MS) return;
        lastLogMs = now;
        safeXLog(msg);
    }

    private static void safeXLog(String msg) {
        try {
            XposedBridge.log("NormsgProbe: " + msg);
        } catch (Throwable ignore) {
        }
    }
}
