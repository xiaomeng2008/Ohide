package com.mfxiao.wxhelper.lsp.hook

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.mfxiao.wxhelper.BuildConfig
import com.mfxiao.wxhelper.lsp.account.WeChatAccountIdResolver
import com.mfxiao.wxhelper.lsp.beta.BetaAccessGuard
import com.mfxiao.wxhelper.lsp.beta.BetaUserCrypto
import com.mfxiao.wxhelper.lsp.beta.BetaUserManager
import com.mfxiao.wxhelper.lsp.config.ChatAnimationSettings
import com.mfxiao.wxhelper.lsp.config.ChatMessageDissolveSettings
import com.mfxiao.wxhelper.lsp.config.ChatAvatarShapeSettings
import com.mfxiao.wxhelper.lsp.config.ChatBubbleBackgroundSettings
import com.mfxiao.wxhelper.lsp.config.ChatBubbleColorSettings
import com.mfxiao.wxhelper.lsp.config.ChatBubbleGlassSettings
import com.mfxiao.wxhelper.lsp.config.ChatBubbleRadiusSettings
import com.mfxiao.wxhelper.lsp.config.ChatMessageTimestampSettings
import com.mfxiao.wxhelper.lsp.config.ChatRecallStyleSettings
import com.mfxiao.wxhelper.lsp.config.ChatTextColorSettings
import com.mfxiao.wxhelper.lsp.config.ChatVoiceEnhanceSettings
import com.mfxiao.wxhelper.lsp.config.HostAiAssistantSettings
import com.mfxiao.wxhelper.lsp.config.LeftSidebarSettings
import com.mfxiao.wxhelper.lsp.config.LiquidGlassBottomBarSettings
import com.mfxiao.wxhelper.lsp.config.ChatCapsuleGlassSettings
import com.mfxiao.wxhelper.lsp.config.NewFeaturesSettings
import com.mfxiao.wxhelper.lsp.config.NotificationQuickReplySettings
import com.mfxiao.wxhelper.lsp.config.PrefsManager
import com.mfxiao.wxhelper.lsp.config.WeChatVersionPolicy
import com.mfxiao.wxhelper.lsp.dexkit.DyDexKitAutoPrewarmStarter
import com.mfxiao.wxhelper.lsp.dexkit.DyDexKitKey
import com.mfxiao.wxhelper.lsp.dexkit.DyDexKitManager
import com.mfxiao.wxhelper.lsp.dexkit.DyDexKitPrewarmRegistry
import com.mfxiao.wxhelper.lsp.hook.ai.ChatFooterAiPanelHook
import com.mfxiao.wxhelper.lsp.hook.ai.ChatMessageAiReplyMenuHook
import com.mfxiao.wxhelper.lsp.hook.appbrand.ad.AppBrandAdBlockHook
import com.mfxiao.wxhelper.lsp.hook.autopay.AutoPayClaimHook
import com.mfxiao.wxhelper.lsp.hook.backup.BackupExportSpeedHook
import com.mfxiao.wxhelper.lsp.hook.backup.HostMediaDownloadHook
import com.mfxiao.wxhelper.lsp.hook.balance.LocalBalanceHook
import com.mfxiao.wxhelper.lsp.hook.avatar.AvatarShapeRenderer
import com.mfxiao.wxhelper.lsp.hook.avatar.GlobalAvatarShapeHook
import com.mfxiao.wxhelper.lsp.hook.bizlist.BizListModeHook
import com.mfxiao.wxhelper.lsp.hook.bottombar.LiquidGlassBottomBarHook
import com.mfxiao.wxhelper.lsp.hook.chatglass.ChatCapsuleGlassHook
import com.mfxiao.wxhelper.lsp.hook.chatpanel.ChatLiquidGlassPanelHook
import com.mfxiao.wxhelper.lsp.hook.chatmenu.ChatLiquidGlassMenuHook
import com.mfxiao.wxhelper.lsp.hook.chatmenu.ChatLiquidGlassMenuResolver
import com.mfxiao.wxhelper.lsp.hook.chatmenu.ConversationLiquidGlassMenuHook
import com.mfxiao.wxhelper.lsp.hook.chatmenu.ConversationLiquidGlassMenuResolver
import com.mfxiao.wxhelper.lsp.hook.chatmenu.HomePlusLiquidGlassMenuHook
import com.mfxiao.wxhelper.lsp.hook.sns.liquid.SnsLiquidGlassHook
import com.mfxiao.wxhelper.lsp.hook.sns.liquid.SnsLiquidGlassResolver
import com.mfxiao.wxhelper.lsp.hook.chat.ChatAtUnreadGuardHook
import com.mfxiao.wxhelper.lsp.hook.chat.ChatTransferGuardHook
import com.mfxiao.wxhelper.lsp.hook.chat.ChatAvatarShapeHook
import com.mfxiao.wxhelper.lsp.hook.chat.ChatMessageBindHook
import com.mfxiao.wxhelper.lsp.hook.chat.ChatMessageGestureHook
import com.mfxiao.wxhelper.lsp.hook.chat.ChatRepeatHook
import com.mfxiao.wxhelper.lsp.hook.chat.ChatRecordForwardHook
import com.mfxiao.wxhelper.lsp.hook.chat.ChatMessageTimestampHook
import com.mfxiao.wxhelper.lsp.hook.chat.ChatOriginalImageDownloadHook
import com.mfxiao.wxhelper.lsp.hook.chat.ChatInputHintHook
import com.mfxiao.wxhelper.lsp.hook.chat.ChatQuickActionBarHook
import com.mfxiao.wxhelper.lsp.hook.chat.ChatTextColorHook
import com.mfxiao.wxhelper.lsp.hook.chat.GroupLeaveDetectHook
import com.mfxiao.wxhelper.lsp.hook.groupstats.GroupActivityStatsHook
import com.mfxiao.wxhelper.lsp.hook.chat.ChatTypingHideHook
import com.mfxiao.wxhelper.lsp.hook.chat.ChatVoiceEnhanceHook
import com.mfxiao.wxhelper.lsp.hook.chat.ChatVoiceForwardHook
import com.mfxiao.wxhelper.lsp.hook.chat.FavVoiceHook
import com.mfxiao.wxhelper.lsp.hook.chat.ChatVoiceSendMenuHook
import com.mfxiao.wxhelper.lsp.hook.chatanim.ChatAnimationResolver
import com.mfxiao.wxhelper.lsp.hook.chatanim.ChatInputTypingAnimationHook
import com.mfxiao.wxhelper.lsp.hook.chatanim.ChatMessageAnimationHook
import com.mfxiao.wxhelper.lsp.hook.chatanim.ChatMessageDissolveHook
import com.mfxiao.wxhelper.lsp.hook.chatbubble.ChatBubbleColorHook
import com.mfxiao.wxhelper.lsp.hook.chatbubble.ChatVoiceBubbleResolver
import com.mfxiao.wxhelper.lsp.hook.chatfold.ChatFoldHookEntry
import com.mfxiao.wxhelper.lsp.hook.closefriend.CloseFriendHookEntry
import com.mfxiao.wxhelper.lsp.hook.common.HostActivityLifecycleRegistry
import com.mfxiao.wxhelper.lsp.hook.contact.AddressBookAvatarShapeHook
import com.mfxiao.wxhelper.lsp.hook.conversation.ConversationReadAllHook
import com.mfxiao.wxhelper.lsp.hook.conversation.HomeConversationAvatarShapeHook
import com.mfxiao.wxhelper.lsp.hook.conversation.WeChatConversationResolver
import com.mfxiao.wxhelper.lsp.hook.debug.WindowDebugOverlayHook
import com.mfxiao.wxhelper.lsp.hook.emoji.ChatEmojiContextMenuExportHook
import com.mfxiao.wxhelper.lsp.hook.emoji.ChatEmojiSender
import com.mfxiao.wxhelper.lsp.hook.emoji.ChatFooterGroupMenuHook
import com.mfxiao.wxhelper.lsp.hook.emoji.EmojiExportHook
import com.mfxiao.wxhelper.lsp.hook.emoji.EmojiGameHook
import com.mfxiao.wxhelper.lsp.hook.emoji.EmojiPanelScrollPerfHook
import com.mfxiao.wxhelper.lsp.hook.emoji.EmojiStoreAlbumExportHook
import com.mfxiao.wxhelper.lsp.hook.emoji.CustomEmojiLimitHook
import com.mfxiao.wxhelper.lsp.hook.friend.AutoFriendHook
import com.mfxiao.wxhelper.lsp.hook.friend.FriendAddTimeResolver
import com.mfxiao.wxhelper.lsp.hook.friend.FriendDeletePassiveHook
import com.mfxiao.wxhelper.lsp.hook.friend.WxidProfileAndSearchHook
import com.mfxiao.wxhelper.lsp.hook.gallery.GalleryAutoOriginalHook
import com.mfxiao.wxhelper.lsp.hook.gallery.GalleryAutoOriginalResolver
import com.mfxiao.wxhelper.lsp.hook.gallery.GalleryLimitHook
import com.mfxiao.wxhelper.lsp.hook.hide.ModuleHideHook
import com.mfxiao.wxhelper.lsp.hook.hide.WxHelperSelfStatus
import com.mfxiao.wxhelper.lsp.hook.hide.ZygiskBindingVerifier
import com.mfxiao.wxhelper.lsp.hook.hotpatch.HotpatchDisableHook
import com.mfxiao.wxhelper.lsp.hook.hometab.HomeTabBarHook
import com.mfxiao.wxhelper.lsp.hook.maintabbg.MainTabBackgroundHook
import com.mfxiao.wxhelper.lsp.hook.msgblock.MessageBlockHook
import com.mfxiao.wxhelper.lsp.hook.notification.CustomNotificationHook
import com.mfxiao.wxhelper.lsp.hook.notification.NotificationAtGuardHook
import com.mfxiao.wxhelper.lsp.hook.notification.NotificationQuickReplyHook
import com.mfxiao.wxhelper.lsp.hook.pat.PatControlHook
import com.mfxiao.wxhelper.lsp.hook.recall.ChatRecallBlockHook
import com.mfxiao.wxhelper.lsp.hook.scanner.ScanGalleryCameraSimulationHook
import com.mfxiao.wxhelper.lsp.hook.scanner.WeChatRewardJumpHook
import com.mfxiao.wxhelper.lsp.hook.scheduled.ScheduledSendHostUiHook
import com.mfxiao.wxhelper.lsp.hook.scheduled.ScheduledSendResolver
import com.mfxiao.wxhelper.lsp.hook.scheduled.ScheduledSendScheduler
import com.mfxiao.wxhelper.lsp.hook.settings.ModuleSettingsEntryHook
import com.mfxiao.wxhelper.lsp.hook.sidebar.LeftSidebarHook
import com.mfxiao.wxhelper.lsp.hook.sport.SportAutoLikeHook
import com.mfxiao.wxhelper.lsp.hook.sport.SportStepHook
import com.mfxiao.wxhelper.lsp.hook.settings.ModuleSettingsHotkeyHook
import com.mfxiao.wxhelper.lsp.hook.sns.SnsAdBlockHook
import com.mfxiao.wxhelper.lsp.hook.sns.SnsDeleteBlockHook
import com.mfxiao.wxhelper.lsp.hook.sns.SnsHistoryHook
import com.mfxiao.wxhelper.lsp.hook.sns.SnsNotifyHook
import com.mfxiao.wxhelper.lsp.hook.sns.SnsProfileAvatarShapeHook
import com.mfxiao.wxhelper.lsp.hook.sns.SnsRepostHook
import com.mfxiao.wxhelper.lsp.hook.sns.SnsTimelineAvatarShapeHook
import com.mfxiao.wxhelper.lsp.hook.sns.SnsTimelineBackgroundHook
import com.mfxiao.wxhelper.lsp.hook.sns.auto.SnsAutoAutomationHook
import com.mfxiao.wxhelper.lsp.hook.sns.fake.SnsFakeInteractHook
import com.mfxiao.wxhelper.lsp.hook.voip.OutgoingCallRingtoneBlockHook
import com.mfxiao.wxhelper.lsp.hook.voip.VideoPlaybackDuringVoiceCallHook
import com.mfxiao.wxhelper.lsp.hook.voip.VoipAutoRejectHook
import com.mfxiao.wxhelper.lsp.hook.webview.WebViewEnhancementHook
import com.mfxiao.wxhelper.lsp.hook.webwx.ExtDeviceLoginAutoConfirmHook
import com.mfxiao.wxhelper.lsp.resource.ModuleResourceManager
import com.mfxiao.wxhelper.lsp.security.HookPointIntegrityGuard
import com.mfxiao.wxhelper.lsp.security.ModuleShieldGuard
import com.mfxiao.wxhelper.lsp.security.ProtectedHookGuard
import com.mfxiao.wxhelper.lsp.security.ProtectedStringVault
import com.mfxiao.wxhelper.lsp.util.WxLog
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 微信 Hook 入口。
 *
 * Hook 点记录：
 * 1. 目标类：android.app.Application。
 * 2. 定位依据：Application.attach(Context) 是 Android 框架稳定生命周期方法，
 *    参数类型明确，不依赖微信混淆类名、方法名或字符串。
 * 3. Hook 目的：在微信各进程拿到宿主 Context，先初始化隐藏保护、账号识别与设置入口，
 *    并在通过 native 内测门禁后按进程装配全部模块功能 Hook。
 * 4. 兼容风险：微信存在多进程，入口可能被调用多次，因此用进程内原子标记避免重复安装。
 * 5. 降级策略：任何异常或未通过内测授权时只写日志并保持微信原行为，绝不影响微信宿主启动。
 */
class WeChatHookEntry : IXposedHookLoadPackage, IXposedHookZygoteInit {
    /**
     * 在 Zygote 初始化阶段记录 Xposed 传入的模块 APK 磁盘路径。
     *
     * 该路径不经过 `PackageManagerService` 查询，可在 HMA OSS 等隐藏模块拦截宿主查询
     * 本模块包名导致 `createPackageContext` 失败时，作为离线构建模块资源与 Context 的兜底依据。
     *
     * @param startupParam Xposed 启动参数，包含当前模块 APK 路径 `modulePath`。
     */
    override fun initZygote(startupParam: IXposedHookZygoteInit.StartupParam) {
        ModuleResourceManager.setModulePath(startupParam.modulePath)
    }

    /**
     * 仅接管微信包，并将初始化转发到 Application.attach 生命周期。
     *
     * @param lpparam LSPosed 传入的宿主加载参数，包含进程名和 ClassLoader。
     */
    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName == BuildConfig.APPLICATION_ID) {
            hookSelfActivationStatus(lpparam)
            return
        }
        if (lpparam.packageName != wechatPackageName()) return

        runCatching {
            hookApplicationAttach(lpparam)
        }.onFailure {
            if (BuildConfig.DEBUG) {
                WxLog.e(TAG, "微信 Hook 入口安装失败", it)
            }
        }
    }

    /**
     * 在模块自身进程中标记 LSPosed 已激活，供主界面状态卡片检测。
     *
     * @param lpparam 模块自身包加载参数。
     */
    private fun hookSelfActivationStatus(lpparam: XC_LoadPackage.LoadPackageParam) {
        runCatching {
            XposedHelpers.findAndHookMethod(
                WxHelperSelfStatus::class.java.name,
                lpparam.classLoader,
                "isLspModuleActive",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = true
                    }
                }
            )
        }
    }

    /**
     * 安装 Application.attach Hook。
     *
     * @param lpparam Xposed 提供的宿主加载参数，用于读取宿主 ClassLoader 和包信息。
     */
    private fun hookApplicationAttach(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (!attachHooked.compareAndSet(false, true)) return

        XposedHelpers.findAndHookMethod(
            Application::class.java,
            "attach",
            Context::class.java,
            object : XC_MethodHook() {
                /**
                 * 在微信 Application.attach 执行前（`TinkerApplication.loadTinker()` 之前）尽早安装
                 * `TinkerLoader.tryLoad` 拦截，确保强制关闭热补丁开关开启时不加载任何补丁 DEX/SO/资源。
                 *
                 * @param param Xposed 提供的生命周期参数，包含宿主早期 Context。
                 */
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val context = param.args.firstOrNull() as? Context ?: return
                    runCatching {
                        val hostLoader = runCatching { context.classLoader }.getOrNull()
                            ?: lpparam.classLoader
                        if (hostLoader != null) {
                            HotpatchDisableHook.installEarlyTinkerLoaderHook(context, hostLoader)
                        }
                    }
                }

                /**
                 * 在微信 Application.attach 完成后按进程装配基础能力与受内测保护的功能 Hook。
                 *
                 * 基础能力（隐藏保护、账号 ID 解析、模块设置入口）始终加载，保证未开通内测的用户仍能
                 * 打开模块设置复制申请 ID 与刷新状态；其余全部模块功能仅在 native 内测门禁通过后安装，
                 * 且各功能回调在运行期仍会继续核验原生门禁状态。
                 *
                 * @param param Xposed 提供的生命周期参数，包含宿主 Context。
                 */
                override fun afterHookedMethod(param: MethodHookParam) {
                    val context = param.args.firstOrNull() as? Context ?: return

                    runCatching {
                        val wechatPkg = wechatPackageName()
                        val processName = lpparam.processName.orEmpty()
                        val isMainProcess = processName == wechatPkg
                        val isPushProcess = processName == "$wechatPkg:push"
                        val isAppBrandProcess = AppBrandAdBlockHook.isAppBrandProcess(processName)
                        val isToolsProcess = processName == "$wechatPkg:tools" || processName == "$wechatPkg:toolsmp"
                        val needsDexKitNative = isMainProcess || isPushProcess || isAppBrandProcess
                        WxLog.configureProcessProfile(isMainProcess)

                        val pkgInfo = runCatching {
                            context.packageManager.getPackageInfo(wechatPkg, 0)
                        }.getOrNull()
                        val hostVersionName = pkgInfo?.versionName
                        val hostVersionCode = pkgInfo?.longVersionCode ?: 0L
                        if (!WeChatVersionPolicy.isAdapted(hostVersionName, hostVersionCode)) {
                            if (BuildConfig.DEBUG) {
                                WxLog.e(
                                    TAG,
                                    "当前微信版本未适配（version=$hostVersionName ($hostVersionCode)，" +
                                        "仅支持 ${WeChatVersionPolicy.formatAdaptedVersions()}），停止加载全部 Hook"
                                )
                            }
                            return
                        }
                        // 在 Zygisk 伴生隐藏模块武装（拦截对模块 APK 路径的 open/openat）之前先完成模块资源
                        // Context 初始化、libwxhelper_guard.so 加载与首次签名基线预热；仅需要 DexKit 的进程加载 libdex_idx.so。
                        ModuleResourceManager.initialize(context)
                        BetaUserCrypto.preload(context)
                        if (needsDexKitNative) {
                            DyDexKitManager.preloadNativeLibrary(context)
                        }
                        if (!ZygiskBindingVerifier.verifyZygiskCompanion()) {
                            val failureReason = ZygiskBindingVerifier.lastVerifyFailureReason()
                            if (BuildConfig.DEBUG) {
                                WxLog.e(
                                    TAG,
                                    "未检测到 Zygisk 伴生隐藏模块或双向绑定校验失败（reason=$failureReason），停止加载全部 Hook"
                                )
                            }
                            if (isMainProcess) {
                                val hostAppContext = (param.thisObject as? Application)
                                    ?: context.applicationContext
                                    ?: context
                                scheduleMainProcessCompanionFailureToast(
                                    context = hostAppContext,
                                    message = ZygiskBindingVerifier.formatHostFailureToastMessage(failureReason)
                                )
                            }
                            return
                        }
                        // 立即将一次性 Zygisk 绑定应答提交至 Native 层密码学强绑定，避免伴生校验退化为单点布尔。
                        if (!ModuleShieldGuard.bindZygiskAttestation(context)) {
                            if (BuildConfig.DEBUG) {
                                WxLog.e(
                                    TAG,
                                    "Zygisk 伴生绑定凭证未通过 Native 密码学验签，停止加载全部 Hook"
                                )
                            }
                            if (isMainProcess) {
                                val hostAppContext = (param.thisObject as? Application)
                                    ?: context.applicationContext
                                    ?: context
                                scheduleMainProcessCompanionFailureToast(
                                    context = hostAppContext,
                                    message = ZygiskBindingVerifier.NATIVE_ATTESTATION_FAILURE_TOAST
                                )
                            }
                            return
                        }

                        val contextClassLoader = runCatching { context.classLoader }.getOrNull()
                        val threadClassLoader = Thread.currentThread().contextClassLoader
                        val loadPackageClassLoader = lpparam.classLoader
                        val hostClassLoader = WeChatHostClassLoaderResolver.resolve(
                            contextClassLoader = contextClassLoader,
                            threadClassLoader = threadClassLoader,
                            loadPackageClassLoader = loadPackageClassLoader
                        ) ?: return

                        if (BuildConfig.DEBUG) {
                            WxLog.d(
                                TAG,
                                "宿主 ClassLoader 选择：selected=${describeClassLoader(hostClassLoader)}, " +
                                    "context=${describeClassLoader(contextClassLoader)}, " +
                                    "thread=${describeClassLoader(threadClassLoader)}, " +
                                    "loadPackage=${describeClassLoader(loadPackageClassLoader)}, " +
                                    "selectedIsLoadPackage=${hostClassLoader === loadPackageClassLoader}"
                            )
                        }

                        PrefsManager.init(context)
                        if (isMainProcess) {
                            ChatAnimationSettings.init()
                            ChatMessageDissolveSettings.init()
                            ChatAvatarShapeSettings.init()
                            ChatBubbleColorSettings.init()
                            ChatBubbleRadiusSettings.init()
                            ChatBubbleBackgroundSettings.init()
                            ChatBubbleGlassSettings.init()
                            ChatMessageTimestampSettings.init()
                            LiquidGlassBottomBarSettings.init()
                            LeftSidebarSettings.init()
                            ChatCapsuleGlassSettings.init()
                            ChatTextColorSettings.initialize()
                            ChatRecallStyleSettings.init()
                            ChatVoiceEnhanceSettings.init()
                            NotificationQuickReplySettings.init()
                            NewFeaturesSettings.init(context)
                        } else if (isPushProcess) {
                            ChatRecallStyleSettings.init()
                            NotificationQuickReplySettings.init()
                            NewFeaturesSettings.init(context)
                        }
                        BetaAccessGuard.init(context, hostClassLoader) { authorizedContext ->
                            activateBetaFeaturesFromSettings(authorizedContext)
                        }
                        savedAppContext = context.applicationContext ?: context
                        savedHostClassLoader = hostClassLoader
                        savedProcessName = processName

                        if (needsDexKitNative) {
                            DyDexKitManager.initFromLoadPackage(
                                context = context,
                                lpparam = lpparam,
                                classLoader = hostClassLoader,
                                moduleVersionCode = BuildConfig.VERSION_CODE.toLong(),
                                moduleVersionName = BuildConfig.VERSION_NAME,
                                preloadedPackageInfo = pkgInfo
                            )
                            DyDexKitManager.preloadNativeLibrary(context)
                        }
                        // 在 DyDexKitManager 初始化完成后校验环境隐藏是否就绪；若隐藏未开启或核心隐藏安装失败，阻断后续全部模块加载。
                        if (!ModuleHideHook.init(context, hostClassLoader)) {
                            if (BuildConfig.DEBUG) {
                                WxLog.e(TAG, "环境隐藏未就绪或安装失败，停止加载全部模块功能")
                            }
                            return
                        }
                        if (needsDexKitNative) {
                            HotpatchDisableHook.init(hostClassLoader)
                        }
                        if (isMainProcess) {
                            ModuleHideHook.registerDexKitPrewarmProvider()
                            HotpatchDisableHook.registerDexKitPrewarmProvider()
                            WeChatAccountIdResolver.registerDexKitPrewarmProvider()
                            // 设置入口仅存在于微信主进程，跳过 :push/:appbrand 等无设置页子进程的无谓 Hook。
                            ModuleSettingsEntryHook.init()
                        }
                        // 开发者布局树调试工具不受内测门禁限制，同时支持主进程与小程序进程（开关关闭时零 Hook 注入）。
                        if (isMainProcess || isAppBrandProcess) {
                            WindowDebugOverlayHook.init(context, processName)
                        }

                        if (isMainProcess) {
                            // 先部署宿主 Activity 生命周期首扫启动器并武装“进入微信后延迟 2000ms 执行首次冷扫”门控，
                            // 确保后续任意路径（含 attach 阶段即时装配）触发 startOnce 时，若需冷扫均在进入微信 2 秒后执行。
                            DyDexKitAutoPrewarmStarter.hook(hostClassLoader)
                            val attachPermit = ProtectedHookGuard.acquireFeaturePermit(
                                context = context,
                                classLoader = hostClassLoader,
                                featureId = "bootstrap_main",
                                allowSubprocessFallback = false
                            )
                            if (attachPermit != null) {
                                // 在最早时期（Application.attach）立即同步装配主进程功能 Hook，保证全链路 Hook 点最早生效；
                                // 内部 Batch E 会在全部 Provider 注册完成后统一调用一次 DyDexKitPrewarmRegistry.startOnce。
                                installMainBetaFeatures(
                                    context = context,
                                    hostClassLoader = hostClassLoader,
                                    triggerPrewarmIfNeeded = false,
                                    permit = attachPermit,
                                    immediateAll = true
                                )
                            } else {
                                if (BuildConfig.DEBUG) {
                                    WxLog.d(TAG, "冷启动阶段尚未通过内测门禁，延迟到账号就绪或手动刷新后再装配功能 Hook")
                                }
                                registerDelayedBetaBootstrap(context, hostClassLoader)
                                // 门禁未通过前仅为已注册的前置核心规则（隐藏、热补丁、账号）启动一次轻量缓存核验/预热。
                                DyDexKitPrewarmRegistry.startOnce(hostClassLoader)
                            }
                        } else if (isPushProcess || isAppBrandProcess || isToolsProcess) {
                            val subprocessPermit = ProtectedHookGuard.acquireFeaturePermit(
                                context = context,
                                classLoader = hostClassLoader,
                                featureId = "bootstrap_subprocess",
                                allowSubprocessFallback = true
                            )
                            if (subprocessPermit != null) {
                                installSubprocessBetaFeatures(context, hostClassLoader, processName, subprocessPermit)
                            } else {
                                if (BuildConfig.DEBUG) {
                                    WxLog.d(TAG, "子进程未通过内测门禁，跳过全部功能 Hook：process=$processName")
                                }
                                if (isPushProcess || isToolsProcess) {
                                    registerDelayedSubprocessBetaBootstrap(context, hostClassLoader, processName)
                                }
                            }
                        }

                        if (BuildConfig.DEBUG) {
                            WxLog.d(
                                TAG,
                                "微信 Hook 初始化完成，process=${lpparam.processName}"
                            )
                        }
                    }.onFailure {
                        // 宿主安全优先：初始化失败只记录，不把异常抛回微信进程。
                        if (BuildConfig.DEBUG) {
                            WxLog.e(TAG, "微信 Hook 初始化失败", it)
                        }
                    }
                }
            }
        )
    }

    companion object {
        private val TAG = WxLog.tag(WeChatHookEntry::class.java)

        /** 获取受保护表中的微信宿主包名，避免在主 DEX 字符串池保留明文锚点。 */
        private fun wechatPackageName(): String = ProtectedStringVault.wechatPackageName()
        private val attachHooked = AtomicBoolean(false)
        private val companionFailureToastScheduled = AtomicBoolean(false)
        private val companionFailureToastShown = AtomicBoolean(false)
        private val mainBetaFeaturesInstalled = AtomicBoolean(false)
        private val mainStage1Started = AtomicBoolean(false)
        private val subprocessBetaFeaturesInstalled = AtomicBoolean(false)
        private val delayedBootstrapRegistered = AtomicBoolean(false)
        private val delayedSubprocessBootstrapRegistered = AtomicBoolean(false)
        private val mainHandler: Handler by lazy(LazyThreadSafetyMode.PUBLICATION) {
            Handler(Looper.getMainLooper())
        }

        private const val LAUNCHER_UI_CLASS_NAME = "com.tencent.mm.ui.LauncherUI"
        private const val COMPANION_TOAST_LISTENER_ID = "entry_companion_failure_toast"
        private const val DELAYED_BETA_RESUME_LISTENER_ID = "entry_delayed_beta_bootstrap"
        private const val STAGE1_FIRST_FRAME_LISTENER_ID = "entry_stage1_first_frame"
        private const val COMPANION_TOAST_ACTIVITY_DELAY_MS = 450L
        private const val COMPANION_TOAST_FALLBACK_DELAY_MS = 3_500L
        private const val STAGE1_FALLBACK_DELAY_MS = 550L

        /** 门禁解锁前必须就绪的 9 条基础规则键（账号识别、核心隐藏与热补丁阻断）。 */
        private val PRE_AUTH_CORE_KEYS = listOf(
            DyDexKitKey.WECHAT_SELF_ACCOUNT_ID_METHODS,
            DyDexKitKey.WECHAT_HIDE_WCPROBE_NATIVE_METHODS,
            DyDexKitKey.WECHAT_HIDE_NORMSG_CALLBACK_METHODS,
            DyDexKitKey.WECHAT_HIDE_TINKER_PROTECT_METHODS,
            DyDexKitKey.WECHAT_HOTPATCH_TINKER_ENABLED_METHODS,
            DyDexKitKey.WECHAT_HOTPATCH_SYNC_PROCESSOR_METHODS,
            DyDexKitKey.WECHAT_HOTPATCH_LEGACY_APPLY_METHODS,
            DyDexKitKey.WECHAT_HOTPATCH_FETCH_UPDATE_METHODS,
            DyDexKitKey.WECHAT_HOTPATCH_NATIVE_LIB_LOADER_METHODS
        )

        /**
         * 在微信主进程伴生模块校验失败时，安全延迟弹出一次主线程 Toast 提示（Release 与 Debug 均生效）。
         *
         * 接入 [HostActivityLifecycleRegistry] 订阅首个可见 Activity 的 `onResume`（触发后自动注销），
         * 同时附加 3.5 秒主线程兜底定时器；两者共用 [companionFailureToastShown] 原子锁，确保严格仅弹 1 次。
         *
         * @param context 微信宿主 Application 或基础 Context。
         * @param message 要展示的伴生模块失败原因与修复引导文案。
         */
        private fun scheduleMainProcessCompanionFailureToast(context: Context, message: String) {
            if (!companionFailureToastScheduled.compareAndSet(false, true)) return
            val safeAppContext = context.applicationContext ?: context

            fun showOnceOnMainThread(toastContext: Context) {
                if (!companionFailureToastShown.compareAndSet(false, true)) return
                HostActivityLifecycleRegistry.unregister(COMPANION_TOAST_LISTENER_ID)
                runCatching {
                    Toast.makeText(toastContext, message, Toast.LENGTH_LONG).show()
                }
            }

            runCatching {
                HostActivityLifecycleRegistry.registerResume(
                    id = COMPANION_TOAST_LISTENER_ID,
                    oneShot = true
                ) { activity ->
                    if (companionFailureToastShown.get()) return@registerResume true
                    val targetCtx = activity.applicationContext ?: activity
                    mainHandler.postDelayed(
                        { showOnceOnMainThread(targetCtx) },
                        COMPANION_TOAST_ACTIVITY_DELAY_MS
                    )
                    true
                }
            }

            // 兜底：若 Activity.onResume 未在预期时间内触发，仍通过主线程 Looper 安全弹出一次。
            mainHandler.postDelayed(
                { showOnceOnMainThread(safeAppContext) },
                COMPANION_TOAST_FALLBACK_DELAY_MS
            )
        }

        @Volatile
        private var savedAppContext: Context? = null

        @Volatile
        private var savedHostClassLoader: ClassLoader? = null

        @Volatile
        private var savedProcessName: String = ""

        /**
         * 当设置页或交互触发内测刷新并确认已授权时，立即在当前主进程补装全部功能 Hook 并触发按需预热。
         *
         * @param context 当前宿主或模块可见的 Context。
         */
        fun activateBetaFeaturesFromSettings(context: Context) {
            val resolvedContext = savedAppContext ?: context.applicationContext ?: context
            val loader = savedHostClassLoader ?: resolvedContext.classLoader ?: return
            val processName = savedProcessName
            if (processName.isNotBlank() && processName != wechatPackageName()) {
                val subprocessPermit = ProtectedHookGuard.acquireFeaturePermit(
                    resolvedContext,
                    loader,
                    "bootstrap_subprocess",
                    true
                )
                if (subprocessPermit != null) {
                    installSubprocessBetaFeatures(resolvedContext, loader, processName, subprocessPermit)
                }
                return
            }
            val settingsPermit = ProtectedHookGuard.acquireFeaturePermit(
                resolvedContext,
                loader,
                "bootstrap_settings",
                false
            )
            if (settingsPermit != null) {
                installMainBetaFeatures(
                    context = resolvedContext,
                    hostClassLoader = loader,
                    triggerPrewarmIfNeeded = true,
                    permit = settingsPermit,
                    immediateAll = true
                )
            }
        }

        /**
         * 注册主进程延迟激活监听器，解决冷启动阶段宿主内核尚未就绪导致 `wxid` 为空的问题。
         *
         * 微信主进程在 `Application.attach` 与首个 `Activity.onResume` 之间通常尚未完成核心存储
         * 初始化，因此除 prewarm 完成回调外，还结合主线程去抖 `Activity.onResume` 与有界阶梯重试，
         * 一旦读取到有效账号并校验通过即补装全部功能 Hook 并触发按需预热。
         *
         * @param context 微信宿主 Context。
         * @param hostClassLoader 统一解析后的宿主 ClassLoader。
         */
        private fun registerDelayedBetaBootstrap(context: Context, hostClassLoader: ClassLoader) {
            if (!delayedBootstrapRegistered.compareAndSet(false, true)) return
            val appCtx = context.applicationContext ?: context
            val timerRetriesStopped = AtomicBoolean(false)
            val lastResumeAttemptAt = AtomicLong(0L)

            fun tryActivateOnReady(
                loader: ClassLoader,
                source: String,
                resumedActivity: Activity? = null
            ) {
                if (mainBetaFeaturesInstalled.get()) return
                val effectiveLoader = savedHostClassLoader ?: loader
                val wxid = runCatching { WeChatAccountIdResolver.readAccountId(effectiveLoader) }
                    .getOrDefault("")
                    .trim()
                if (wxid.isEmpty()) {
                    return
                }
                // 账号就绪后立即触发一次 PrefsManager.init，确保若冷启动早期落入弱兜底库则立刻重绑至真实账号配置库
                runCatching { PrefsManager.init(appCtx) }
                val cachedPermit = ProtectedHookGuard.acquireFeaturePermit(
                    context = appCtx,
                    classLoader = effectiveLoader,
                    featureId = "bootstrap_delayed",
                    allowSubprocessFallback = false,
                    forceRefreshWxid = true
                )
                if (cachedPermit != null) {
                    if (BuildConfig.DEBUG) {
                        WxLog.d(TAG, "延迟内测门禁通过（本地授权已就绪），装配主进程功能 Hook：source=$source")
                    }
                    installMainBetaFeatures(
                        context = appCtx,
                        hostClassLoader = effectiveLoader,
                        triggerPrewarmIfNeeded = true,
                        permit = cachedPermit,
                        resumedActivity = resumedActivity
                    )
                    return
                }
                BetaUserManager.refreshSilentIfAllowed(appCtx, wxid) { refreshed ->
                    if (mainBetaFeaturesInstalled.get()) return@refreshSilentIfAllowed
                    val remotePermit = if (refreshed.isBeta) {
                        ProtectedHookGuard.acquireFeaturePermit(
                            context = appCtx,
                            classLoader = effectiveLoader,
                            featureId = "bootstrap_delayed",
                            allowSubprocessFallback = false,
                            forceRefreshWxid = true
                        )
                    } else {
                        null
                    }
                    if (remotePermit != null) {
                        if (BuildConfig.DEBUG) {
                            WxLog.d(TAG, "延迟内测门禁通过（远端名单刷新完成），装配主进程功能 Hook：source=$source")
                        }
                        installMainBetaFeatures(
                            context = appCtx,
                            hostClassLoader = effectiveLoader,
                            triggerPrewarmIfNeeded = true,
                            permit = remotePermit,
                            resumedActivity = resumedActivity
                        )
                    } else if (DelayedBetaBootstrapPolicy.shouldStopTimerRetriesAfterRemoteRefresh(
                            isBeta = refreshed.isBeta,
                            error = refreshed.error
                        )
                    ) {
                        timerRetriesStopped.set(true)
                        if (BuildConfig.DEBUG) {
                            WxLog.d(TAG, "当前账号远端校验未开通内测，停止冷启动定时重试：source=$source")
                        }
                    }
                }
            }

            DyDexKitPrewarmRegistry.registerOnFinished("beta_gate_bootstrap") { loader ->
                tryActivateOnReady(loader, "prewarm_finished")
            }

            runCatching {
                HostActivityLifecycleRegistry.registerResume(
                    id = DELAYED_BETA_RESUME_LISTENER_ID
                ) { activity ->
                    if (mainBetaFeaturesInstalled.get()) return@registerResume true
                    val nowMs = System.currentTimeMillis()
                    val previousAttemptMs = lastResumeAttemptAt.get()
                    if (DelayedBetaBootstrapPolicy.shouldThrottleResumeRecheck(previousAttemptMs, nowMs)) {
                        return@registerResume false
                    }
                    if (lastResumeAttemptAt.compareAndSet(previousAttemptMs, nowMs)) {
                        val isLauncherActivity = activity.javaClass.name == LAUNCHER_UI_CLASS_NAME
                        tryActivateOnReady(
                            loader = hostClassLoader,
                            source = if (isLauncherActivity) "launcher_on_resume" else "activity_on_resume",
                            resumedActivity = activity
                        )
                    }
                    mainBetaFeaturesInstalled.get()
                }
            }

            DelayedBetaBootstrapPolicy.MAIN_RETRY_DELAYS_MS.forEachIndexed { index, delayMs ->
                mainHandler.postDelayed({
                    if (!mainBetaFeaturesInstalled.get() && !timerRetriesStopped.get()) {
                        tryActivateOnReady(hostClassLoader, "scheduled_retry_$index")
                    }
                }, delayMs)
            }
        }

        /**
         * 注册 `:push` 子进程的轻量延迟内测复检。
         *
         * 当 `:push` 进程先于主进程冷启动且主进程随后完成了远端白名单续签时，按有界延迟重新读取
         * 跨进程密封缓存，确保消息同步与朋友圈兜底能力也能及时补装。
         *
         * @param context 子进程宿主 Context。
         * @param hostClassLoader 宿主 ClassLoader。
         * @param processName 当前微信子进程名称。
         */
        private fun registerDelayedSubprocessBetaBootstrap(
            context: Context,
            hostClassLoader: ClassLoader,
            processName: String
        ) {
            if (!delayedSubprocessBootstrapRegistered.compareAndSet(false, true)) return
            val appCtx = context.applicationContext ?: context
            DelayedBetaBootstrapPolicy.SUBPROCESS_RETRY_DELAYS_MS.forEachIndexed { index, delayMs ->
                mainHandler.postDelayed({
                    if (subprocessBetaFeaturesInstalled.get()) return@postDelayed
                    val effectiveLoader = savedHostClassLoader ?: hostClassLoader
                    val subprocessPermit = ProtectedHookGuard.acquireFeaturePermit(
                        context = appCtx,
                        classLoader = effectiveLoader,
                        featureId = "bootstrap_subprocess",
                        allowSubprocessFallback = true
                    )
                    if (subprocessPermit != null) {
                        if (BuildConfig.DEBUG) {
                            WxLog.d(TAG, "子进程延迟内测门禁通过，补装功能 Hook：process=$processName, step=$index")
                        }
                        installSubprocessBetaFeatures(appCtx, effectiveLoader, processName, subprocessPermit)
                    }
                }, delayMs)
            }
        }

        /**
         * 在微信主进程分批隔离装配全部受内测保护的功能 Hook 与 DexKit 预热任务。
         *
         * 冷启动性能与安全架构：
         * 1. 入口内部再次独立核验运行期完整性摘要与 Native 签发的 64 位会话能力凭证，防止跳过外层门禁；
         * 2. 所有 Hook 装配阶段均强制 `allowDexKitScan = false`（只读缓存，绝不在主线程阻塞扫描），
         *    并将 Stage 0 与 Batch A/B/C/D/E 分别包裹在独立异常边界（[runStage1BatchSafely]）中，
         *    确保单批异常绝不阻断后续批次及 Batch E 的全部预热 Provider 注册与统一预热调度；
         * 3. 当由延迟门禁或设置页手动激活时，同步触发存活 `LauncherUI` 回溯补挂以即时生效。
         *
         * @param context 微信宿主 Context。
         * @param hostClassLoader 统一解析后的宿主 ClassLoader。
         * @param triggerPrewarmIfNeeded 延迟激活时是否重置并重新调度一次 DexKit 预热。
         * @param permit 由 [ProtectedHookGuard.acquireFeaturePermit] 签发的能力凭证。
         * @param immediateAll 保留兼容性参数；当前主进程统一按微批隔离同步完成装配以确保最早拦截窗口。
         * @param resumedActivity 触发延迟激活时的当前已恢复 Activity，可为空。
         */
        private fun installMainBetaFeatures(
            context: Context,
            hostClassLoader: ClassLoader,
            triggerPrewarmIfNeeded: Boolean,
            permit: ProtectedHookGuard.FeaturePermit,
            immediateAll: Boolean = true,
            resumedActivity: Activity? = null
        ) {
            if (HookPointIntegrityGuard.computeIntegrityDigest(forceFullCheck = true) == 0L) return
            if (!ProtectedHookGuard.verifyFeaturePermit(permit, "bootstrap_")) return
            if (!mainBetaFeaturesInstalled.compareAndSet(false, true)) return
            HostActivityLifecycleRegistry.unregister(DELAYED_BETA_RESUME_LISTENER_ID)
            val appCtx = context.applicationContext ?: context
            runCatching {
                runStage1BatchSafely("0") { installMainStage0ImmediateHooks(appCtx, hostClassLoader) }
                if (mainStage1Started.compareAndSet(false, true)) {
                    runStage1BatchSafely("A") { runMainStage1BatchA(appCtx, hostClassLoader) }
                    runStage1BatchSafely("B") { runMainStage1BatchB(appCtx, hostClassLoader) }
                    runStage1BatchSafely("C") { runMainStage1BatchC(appCtx, hostClassLoader) }
                    runStage1BatchSafely("D") { runMainStage1BatchD(appCtx, hostClassLoader) }
                    runStage1BatchSafely("E") { runMainStage1BatchEPrewarm(hostClassLoader, triggerPrewarmIfNeeded) }
                }
                if (resumedActivity != null || triggerPrewarmIfNeeded) {
                    scheduleDelayedLauncherRetroAttach(hostClassLoader, resumedActivity)
                }
            }.onFailure {
                mainBetaFeaturesInstalled.set(false)
                mainStage1Started.set(false)
                if (BuildConfig.DEBUG) {
                    WxLog.e(TAG, "主进程内测功能 Hook 装配失败", it)
                }
            }
        }

        /**
         * 延迟内测激活后在主线程安排一次存活 `LauncherUI` 回溯补挂，确保错过 `onCreate`/`onAttachedToWindow`
         * 的底栏、分组 TAB 与侧边栏无需重启或切页即可即时生效。
         *
         * @param hostClassLoader 微信宿主 ClassLoader。
         * @param resumedActivity 触发延迟激活时的当前已恢复 Activity，可为空。
         */
        private fun scheduleDelayedLauncherRetroAttach(
            hostClassLoader: ClassLoader,
            resumedActivity: Activity?
        ) {
            mainHandler.post {
                runCatching {
                    HomeTabBarHook.retroAttachToActivity(resumedActivity, hostClassLoader)
                }
                runCatching {
                    LiquidGlassBottomBarHook.retroAttachToLiveActivity(resumedActivity, hostClassLoader)
                }
                runCatching {
                    LeftSidebarHook.retroAttachToActivity(resumedActivity, hostClassLoader)
                }
            }
        }

        /**
         * 核心入口 Hook 装配（与其余批次在最早时期同步一次性触发）。
         *
         * @param context 微信宿主 Application Context。
         * @param hostClassLoader 统一解析后的宿主 ClassLoader。
         */
        private fun installMainStage0ImmediateHooks(
            context: Context,
            hostClassLoader: ClassLoader
        ) {
            HomeTabBarHook.init(context, hostClassLoader)
            LiquidGlassBottomBarHook.init(
                context = context,
                classLoader = hostClassLoader,
                allowDexKitScan = false
            )
            MainTabBackgroundHook.init(
                context = context,
                classLoader = hostClassLoader,
                allowDexKitScan = false
            )
            AvatarShapeRenderer.init(hostClassLoader)
            GlobalAvatarShapeHook.init(hostClassLoader)
            HomeConversationAvatarShapeHook.init(hostClassLoader)
            CloseFriendHookEntry.init(context, hostClassLoader)
            ChatFoldHookEntry.init(context, hostClassLoader)
            ChatRecallBlockHook.init(
                context = context,
                classLoader = hostClassLoader,
                enableChatUiRefresh = true
            )
            MessageBlockHook.init(context, hostClassLoader)
            AutoPayClaimHook.init(context, hostClassLoader)
        }

        /**
         * 在 `LauncherUI` 完成首帧提交后（或 550ms 兜底窗口到达时）启动 Stage 1 时间片微批装配。
         *
         * @param context 微信宿主 Application Context。
         * @param hostClassLoader 统一解析后的宿主 ClassLoader。
         * @param triggerPrewarmIfNeeded 是否在全部 Provider 注册完成后强制启动预热核验。
         */
        private fun scheduleMainStage1AfterFirstFrame(
            context: Context,
            hostClassLoader: ClassLoader,
            triggerPrewarmIfNeeded: Boolean
        ) {
            fun kickOffStage1Once() {
                if (!mainStage1Started.compareAndSet(false, true)) return
                HostActivityLifecycleRegistry.unregister(STAGE1_FIRST_FRAME_LISTENER_ID)
                mainHandler.post {
                    runStage1BatchSafely("A") { runMainStage1BatchA(context, hostClassLoader) }
                    mainHandler.post {
                        runStage1BatchSafely("B") { runMainStage1BatchB(context, hostClassLoader) }
                        mainHandler.post {
                            runStage1BatchSafely("C") { runMainStage1BatchC(context, hostClassLoader) }
                            mainHandler.post {
                                runStage1BatchSafely("D") { runMainStage1BatchD(context, hostClassLoader) }
                                mainHandler.post {
                                    runStage1BatchSafely("E") {
                                        runMainStage1BatchEPrewarm(hostClassLoader, triggerPrewarmIfNeeded)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            runCatching {
                HostActivityLifecycleRegistry.registerResume(
                    id = STAGE1_FIRST_FRAME_LISTENER_ID
                ) { activity ->
                    if (mainStage1Started.get()) return@registerResume true
                    if (activity.javaClass.name == LAUNCHER_UI_CLASS_NAME) {
                        val decor = runCatching { activity.window?.decorView }.getOrNull()
                        if (decor != null) {
                            decor.post { kickOffStage1Once() }
                        } else {
                            mainHandler.post { kickOffStage1Once() }
                        }
                        return@registerResume true
                    }
                    false
                }
            }

            // 兜底：若由通知/分享拉起非 LauncherUI 页面或 LauncherUI 已提前完成 onResume，仍保证 550ms 内启动 Stage 1。
            mainHandler.postDelayed({ kickOffStage1Once() }, STAGE1_FALLBACK_DELAY_MS)
        }

        /**
         * 在独立异常边界内执行单个 Stage 1 微批，确保单批异常绝不阻断其余批次或影响宿主主线程。
         *
         * @param batchName 批次诊断代号。
         * @param block 批次装配逻辑。
         */
        private inline fun runStage1BatchSafely(batchName: String, block: () -> Unit) {
            runCatching(block).onFailure { err ->
                if (BuildConfig.DEBUG) {
                    WxLog.e(TAG, "主进程 Stage 1 批次[$batchName] 装配失败，继续执行后续批次", err)
                }
            }
        }

        /**
         * Stage 1 批次 A：首页菜单/侧边栏、通知守卫、语音通话拦截与全局快捷键 Hook。
         *
         * @param context 微信宿主 Application Context。
         * @param hostClassLoader 微信宿主 ClassLoader。
         */
        private fun runMainStage1BatchA(context: Context, hostClassLoader: ClassLoader) {
            ConversationReadAllHook.init(context = context, classLoader = hostClassLoader)
            OutgoingCallRingtoneBlockHook.init(hostClassLoader)
            VoipAutoRejectHook.init(context, hostClassLoader)
            VideoPlaybackDuringVoiceCallHook.init(hostClassLoader)
            CustomNotificationHook.init(
                context = context,
                classLoader = hostClassLoader,
                isMainProcess = true
            )
            NotificationQuickReplyHook.init(
                context = context,
                classLoader = hostClassLoader,
                isMainProcess = true
            )
            // 通知 @ 守卫仅涉及主进程 m0.a -> ym.a0.h -> rp.l.a 链路（:push 轻推 e0.f 已自行守卫）
            NotificationAtGuardHook.init(context = context, classLoader = hostClassLoader)
            LeftSidebarHook.init(
                context = context,
                classLoader = hostClassLoader,
                allowDexKitScan = false
            )
            HomePlusLiquidGlassMenuHook.init(context = context, classLoader = hostClassLoader)
            ConversationLiquidGlassMenuHook.init(hostClassLoader)
            ModuleSettingsHotkeyHook.init()
        }

        /**
         * Stage 1 批次 B：聊天页消息绑定、气泡/动效/字体、语音增强、底栏面板与转账/@ 守卫 Hook。
         *
         * @param context 微信宿主 Application Context。
         * @param hostClassLoader 微信宿主 ClassLoader。
         */
        private fun runMainStage1BatchB(context: Context, hostClassLoader: ClassLoader) {
            ChatQuickActionBarHook.init()
            ChatInputHintHook.initSettings()
            HostAiAssistantSettings.init()
            ChatBubbleColorHook.init(context = context, classLoader = hostClassLoader)
            ChatAnimationResolver.warmupFromCacheOnly(hostClassLoader)
            ChatInputTypingAnimationHook.init(hostClassLoader)
            ChatMessageAnimationHook.init(hostClassLoader)
            ChatMessageDissolveHook.init(context, hostClassLoader)
            ChatAvatarShapeHook.init(hostClassLoader)
            ChatTextColorHook.init(hostClassLoader)
            ChatMessageTimestampHook.init(context = context, classLoader = hostClassLoader)
            ChatMessageGestureHook.init(hostClassLoader)
            ChatRepeatHook.init(hostClassLoader)
            ChatLiquidGlassMenuHook.init(hostClassLoader)
            ChatRecordForwardHook.init(context, hostClassLoader)
            ChatTypingHideHook.init(classLoader = hostClassLoader, allowDexKitScan = false)
            ChatInputHintHook.init(classLoader = hostClassLoader, allowDexKitScan = false)
            ChatVoiceEnhanceHook.init(
                context = context,
                classLoader = hostClassLoader,
                allowDexKitScan = false
            )
            ChatVoiceForwardHook.init(
                context = context,
                classLoader = hostClassLoader,
                allowDexKitScan = false
            )
            // 群聊 @ / @所有人 重复未读守卫与假转账红点守卫：冷启动只读缓存
            ChatAtUnreadGuardHook.init(context = context, classLoader = hostClassLoader)
            ChatTransferGuardHook.init(context = context, classLoader = hostClassLoader)
            ChatMessageBindHook.init(classLoader = hostClassLoader, allowDexKitScan = false)
            // 聊天页胶囊毛玻璃：锚点全部为未混淆精确类名，只安装 ChatFooter 构造器 Hook
            ChatCapsuleGlassHook.init(context = context, classLoader = hostClassLoader)
            ChatLiquidGlassPanelHook.init(context = context, classLoader = hostClassLoader)
            ChatFooterGroupMenuHook.init(hostClassLoader)
            ChatFooterAiPanelHook.init(hostClassLoader)
            ChatMessageAiReplyMenuHook.init(hostClassLoader)
            ChatVoiceSendMenuHook.init(hostClassLoader)
            ChatEmojiContextMenuExportHook.init(hostClassLoader)
        }

        /**
         * Stage 1 批次 C：朋友圈、通讯录、群聊统计与好友关系相关 Hook。
         *
         * @param context 微信宿主 Application Context。
         * @param hostClassLoader 微信宿主 ClassLoader。
         */
        private fun runMainStage1BatchC(context: Context, hostClassLoader: ClassLoader) {
            FriendDeletePassiveHook.init(context, hostClassLoader)
            AutoFriendHook.init(context, hostClassLoader)
            WxidProfileAndSearchHook.init(context, hostClassLoader)
            GroupLeaveDetectHook.init(context)
            GroupActivityStatsHook.init(context, hostClassLoader)
            BizListModeHook.init(context, hostClassLoader)
            AddressBookAvatarShapeHook.init(hostClassLoader)
            SnsProfileAvatarShapeHook.init(hostClassLoader)
            SnsTimelineAvatarShapeHook.init(hostClassLoader)
            SnsAdBlockHook.init(classLoader = hostClassLoader, allowDexKitScan = false)
            SnsTimelineBackgroundHook.init(context, hostClassLoader)
            SnsNotifyHook.init(context, hostClassLoader)
            SnsDeleteBlockHook.init(
                context = context,
                classLoader = hostClassLoader,
                installTimelineHooks = true
            )
            SnsHistoryHook.init(context = context, classLoader = hostClassLoader)
            SnsRepostHook.init(
                context = context,
                classLoader = hostClassLoader,
                allowDexKitScan = false
            )
            SnsLiquidGlassHook.init(hostClassLoader)
            SnsAutoAutomationHook.init(context, hostClassLoader)
            SnsFakeInteractHook.init(context, hostClassLoader)
        }

        /**
         * Stage 1 批次 D：二级工具页（扫一扫、相册、运动、拍一拍、网页、表情、收藏、定时发送、备份导出加速）。
         *
         * @param context 微信宿主 Application Context。
         * @param hostClassLoader 微信宿主 ClassLoader。
         */
        private fun runMainStage1BatchD(context: Context, hostClassLoader: ClassLoader) {
            ScanGalleryCameraSimulationHook.init(hostClassLoader)
            WeChatRewardJumpHook.init(hostClassLoader)
            ExtDeviceLoginAutoConfirmHook.init(hostClassLoader)
            LocalBalanceHook.init(context, hostClassLoader)
            ScheduledSendHostUiHook.init(context, hostClassLoader)
            ScheduledSendScheduler.init(context, hostClassLoader)
            SportStepHook.init(context, hostClassLoader)
            SportAutoLikeHook.init(context, hostClassLoader)
            CustomEmojiLimitHook.init(context, hostClassLoader)
            PatControlHook.init(context, hostClassLoader)
            GalleryLimitHook.init(context, hostClassLoader)
            GalleryAutoOriginalHook.init(
                context = context,
                classLoader = hostClassLoader,
                allowDexKitScan = false
            )
            WebViewEnhancementHook.init(context, hostClassLoader)
            // 收藏语音导出/转发：冷启动只读缓存，扫描交给统一预热。
            FavVoiceHook.init(classLoader = hostClassLoader, allowDexKitScan = false)
            EmojiExportHook.init(classLoader = hostClassLoader, allowDexKitScan = false)
            EmojiGameHook.init(
                context = context,
                classLoader = hostClassLoader,
                allowDexKitScan = false
            )
            EmojiStoreAlbumExportHook.init(hostClassLoader)
            EmojiPanelScrollPerfHook.init(classLoader = hostClassLoader, allowDexKitScan = false)
            HostMediaDownloadHook.init(context, hostClassLoader)
            BackupExportSpeedHook.init(context, hostClassLoader)
        }

        /**
         * Stage 1 批次 E：统一注册全部业务 DexKit 预热 Provider 并调度单次零反射后台缓存核验。
         *
         * @param hostClassLoader 微信宿主 ClassLoader。
         * @param triggerPrewarmIfNeeded 是否需要重置自启动器并强制发起一次预热核验。
         */
        private fun runMainStage1BatchEPrewarm(
            hostClassLoader: ClassLoader,
            triggerPrewarmIfNeeded: Boolean
        ) {
            EmojiExportHook.registerDexKitPrewarmProvider()
            WeChatConversationResolver.registerDexKitPrewarmProvider()
            ConversationReadAllHook.registerDexKitPrewarmProvider()
            ChatRecallBlockHook.registerDexKitPrewarmProvider()
            ChatTextColorHook.registerDexKitPrewarmProvider()
            ChatTypingHideHook.registerDexKitPrewarmProvider()
            ChatVoiceEnhanceHook.registerDexKitPrewarmProvider()
            ChatVoiceForwardHook.registerDexKitPrewarmProvider()
            FavVoiceHook.registerDexKitPrewarmProvider()
            ChatMessageGestureHook.registerDexKitPrewarmProvider()
            ChatRepeatHook.registerDexKitPrewarmProvider()
            ChatRecordForwardHook.registerDexKitPrewarmProvider()
            ChatMessageBindHook.registerDexKitPrewarmProvider()
            ChatAvatarShapeHook.registerDexKitPrewarmProvider()
            ChatBubbleColorHook.registerDexKitPrewarmProvider()
            ChatVoiceBubbleResolver.registerDexKitPrewarmProvider()
            ChatAnimationResolver.registerDexKitPrewarmProvider()
            ChatMessageDissolveHook.registerDexKitPrewarmProvider()
            HomeConversationAvatarShapeHook.registerDexKitPrewarmProvider()
            BizListModeHook.registerDexKitPrewarmProvider()
            AddressBookAvatarShapeHook.registerDexKitPrewarmProvider()
            SnsProfileAvatarShapeHook.registerDexKitPrewarmProvider()
            SnsTimelineAvatarShapeHook.registerDexKitPrewarmProvider()
            AvatarShapeRenderer.registerDexKitPrewarmProvider()
            GlobalAvatarShapeHook.registerDexKitPrewarmProvider()
            SnsAdBlockHook.registerDexKitPrewarmProvider()
            SnsDeleteBlockHook.registerDexKitPrewarmProvider()
            SnsHistoryHook.registerDexKitPrewarmProvider()
            SnsRepostHook.registerDexKitPrewarmProvider()
            SnsTimelineBackgroundHook.registerDexKitPrewarmProvider()
            OutgoingCallRingtoneBlockHook.registerDexKitPrewarmProvider()
            VoipAutoRejectHook.registerDexKitPrewarmProvider()
            GroupLeaveDetectHook.registerDexKitPrewarmProvider()
            GroupActivityStatsHook.registerDexKitPrewarmProvider()
            ChatQuickActionBarHook.registerDexKitPrewarmProvider()
            ChatInputHintHook.registerDexKitPrewarmProvider()
            AppBrandAdBlockHook.registerDexKitPrewarmProvider()
            ChatOriginalImageDownloadHook.registerDexKitPrewarmProvider()
            GalleryAutoOriginalResolver.registerDexKitPrewarmProvider()
            VideoPlaybackDuringVoiceCallHook.registerDexKitPrewarmProvider()
            ChatEmojiSender.registerDexKitPrewarmProvider()
            EmojiGameHook.registerDexKitPrewarmProvider()
            EmojiPanelScrollPerfHook.registerDexKitPrewarmProvider()
            LiquidGlassBottomBarHook.registerDexKitPrewarmProvider()
            LeftSidebarHook.registerDexKitPrewarmProvider()
            MainTabBackgroundHook.registerDexKitPrewarmProvider()
            AutoPayClaimHook.registerDexKitPrewarmProvider()
            LocalBalanceHook.registerDexKitPrewarmProvider()
            NotificationQuickReplyHook.registerDexKitPrewarmProvider()
            NotificationAtGuardHook.registerDexKitPrewarmProvider()
            com.mfxiao.wxhelper.lsp.hook.notification.CustomNotificationHostMuteResolver.registerDexKitPrewarmProvider()
            ChatAtUnreadGuardHook.registerDexKitPrewarmProvider()
            ChatTransferGuardHook.registerDexKitPrewarmProvider()
            CloseFriendHookEntry.registerDexKitPrewarmProvider()
            ChatFoldHookEntry.registerDexKitPrewarmProvider()
            FriendDeletePassiveHook.registerDexKitPrewarmProvider()
            AutoFriendHook.registerDexKitPrewarmProvider()
            ScanGalleryCameraSimulationHook.registerDexKitPrewarmProvider()
            WeChatRewardJumpHook.registerDexKitPrewarmProvider()
            ExtDeviceLoginAutoConfirmHook.registerDexKitPrewarmProvider()
            MessageBlockHook.registerDexKitPrewarmProvider()
            HostMediaDownloadHook.registerDexKitPrewarmProvider()
            BackupExportSpeedHook.registerDexKitPrewarmProvider()
            ScheduledSendResolver.registerDexKitPrewarmProvider()
            SportStepHook.registerDexKitPrewarmProvider()
            FriendAddTimeResolver.registerDexKitPrewarmProvider()
            SportAutoLikeHook.registerDexKitPrewarmProvider()
            CustomEmojiLimitHook.registerDexKitPrewarmProvider()
            PatControlHook.registerDexKitPrewarmProvider()
            SnsNotifyHook.registerDexKitPrewarmProvider()
            ChatLiquidGlassMenuResolver.registerDexKitPrewarmProvider()
            ConversationLiquidGlassMenuResolver.registerDexKitPrewarmProvider()
            SnsLiquidGlassResolver.registerDexKitPrewarmProvider()
            SnsAutoAutomationHook.registerDexKitPrewarmProvider()
            SnsFakeInteractHook.registerDexKitPrewarmProvider()
            HomeTabBarHook.registerDexKitPrewarmProvider()

            if (triggerPrewarmIfNeeded) {
                DyDexKitAutoPrewarmStarter.resetForNextHostResume("beta_activated")
            }
            DyDexKitPrewarmRegistry.startOnce(hostClassLoader)
            if (BuildConfig.DEBUG) {
                WxLog.d(TAG, "主进程全部内测功能 Hook 分阶段装配完成")
            }
        }

        /**
         * 在 `:push`、`:appbrand*`、`:tools` 等微信子进程按进程职责精确装配受内测保护的功能 Hook。
         *
         * 严格隔离各子进程所需能力，彻底避免在无 UI 的 `:push` 进程挂载 `ChatFooter`/表情/网页 Hook，
         * 以及在 `:appbrand*` 小程序进程挂载聊天/撤回/通知 Hook，显著降低子进程内存与 `LinearAlloc` 开销。
         * 入口内部二次独立核验运行期完整性摘要与 Native 签发的 64 位会话能力凭证。
         *
         * @param context 子进程宿主 Context。
         * @param hostClassLoader 宿主 ClassLoader。
         * @param processName 当前微信子进程名称。
         * @param permit 由 [ProtectedHookGuard.acquireFeaturePermit] 签发的能力凭证。
         */
        private fun installSubprocessBetaFeatures(
            context: Context,
            hostClassLoader: ClassLoader,
            processName: String,
            permit: ProtectedHookGuard.FeaturePermit
        ) {
            if (HookPointIntegrityGuard.computeIntegrityDigest(forceFullCheck = true) == 0L) return
            if (!ProtectedHookGuard.verifyFeaturePermit(permit, "bootstrap_")) return
            if (!subprocessBetaFeaturesInstalled.compareAndSet(false, true)) return
            val pkg = wechatPackageName()
            val isPushProcess = processName == "$pkg:push"
            val isAppBrandProcess = AppBrandAdBlockHook.isAppBrandProcess(processName)
            val isToolsProcess = processName == "$pkg:tools" || processName == "$pkg:toolsmp"
            runCatching {
                when {
                    isPushProcess -> {
                        ChatRecallBlockHook.init(
                            context = context,
                            classLoader = hostClassLoader,
                            enableChatUiRefresh = false
                        )
                        SnsDeleteBlockHook.init(
                            context = context,
                            classLoader = hostClassLoader,
                            installTimelineHooks = false
                        )
                        NotificationQuickReplyHook.init(
                            context = context,
                            classLoader = hostClassLoader,
                            isMainProcess = false
                        )
                        CustomNotificationHook.init(
                            context = context,
                            classLoader = hostClassLoader,
                            isMainProcess = false
                        )
                        VoipAutoRejectHook.init(context, hostClassLoader)
                    }
                    isAppBrandProcess -> {
                        AppBrandAdBlockHook.init(hostClassLoader, processName)
                        EmojiStoreAlbumExportHook.init(hostClassLoader)
                        ModuleSettingsHotkeyHook.init()
                    }
                    isToolsProcess -> {
                        WebViewEnhancementHook.init(context, hostClassLoader)
                        EmojiExportHook.init(
                            classLoader = hostClassLoader,
                            allowDexKitScan = false
                        )
                        EmojiStoreAlbumExportHook.init(hostClassLoader)
                        ModuleSettingsHotkeyHook.init()
                    }
                }
                if (BuildConfig.DEBUG) {
                    WxLog.d(TAG, "子进程内测功能 Hook 按职责装配完成：process=$processName")
                }
            }.onFailure {
                subprocessBetaFeaturesInstalled.set(false)
                if (BuildConfig.DEBUG) {
                    WxLog.e(TAG, "子进程内测功能 Hook 装配失败：process=$processName", it)
                }
            }
        }

        /**
         * 生成不包含加载路径的 ClassLoader 诊断标识。
         *
         * @param classLoader 待描述的加载器；为空时返回 `null`。
         * @return 加载器类名与进程内身份哈希，便于判断 Tinker 是否替换了加载器。
         */
        private fun describeClassLoader(classLoader: ClassLoader?): String {
            if (classLoader == null) return "null"
            return "${classLoader.javaClass.name}@${System.identityHashCode(classLoader)}"
        }
    }
}

/**
 * 按微信完成 Tinker 注入后的可信度选择宿主 ClassLoader。
 *
 * 该纯逻辑边界不直接依赖 Android Context，便于验证加载器优先级并防止 Hook 各自重新选取旧实例。
 */
internal object WeChatHostClassLoaderResolver {
    private val bootClassLoader: ClassLoader? = Any::class.java.classLoader
    private val moduleClassLoader: ClassLoader? = WeChatHostClassLoaderResolver::class.java.classLoader
    private const val BOOT_CLASS_LOADER_NAME = "java.lang.BootClassLoader"

    /**
     * 判断给定 [ClassLoader] 是否可能承载微信宿主类。
     *
     * 系统 `BootClassLoader`（常见于 `DecorView`、`FrameLayout` 等系统控件的 `javaClass.classLoader`）
     * 无法加载微信业务类；当已知全局宿主加载器且与之不同时，模块自身类加载器同样不能用于解析宿主类。
     *
     * @param candidate 待校验的类加载器。
     * @param knownHostClassLoader 已确认的微信宿主类加载器，可为空。
     * @return 允许作为宿主类加载器使用时返回 true。
     */
    fun isUsableHostClassLoader(
        candidate: ClassLoader?,
        knownHostClassLoader: ClassLoader? = null
    ): Boolean {
        if (candidate == null) return false
        if (bootClassLoader != null && candidate === bootClassLoader) return false
        if (candidate.javaClass.name == BOOT_CLASS_LOADER_NAME) return false
        if (knownHostClassLoader != null &&
            moduleClassLoader != null &&
            knownHostClassLoader !== moduleClassLoader &&
            candidate === moduleClassLoader
        ) {
            return false
        }
        return true
    }

    /**
     * 在候选加载器与兜底宿主加载器之间选择可用于解析微信类的加载器。
     *
     * 若首选加载器为空或属于 `BootClassLoader`/模块加载器，则自动回退到已确认的宿主加载器或
     * Context 加载器，防止 UI 边界 Hook 把系统 View 的加载器透传到门禁与 DexKit 缓存层。
     *
     * @param preferred 调用方传入的加载器，可为空。
     * @param fallbackHostClassLoader 模块记录的全局微信宿主加载器，可为空。
     * @param contextClassLoader 兜底宿主 Context 持有的加载器，可为空。
     * @return 可用的宿主类加载器；均不可用时返回 null。
     */
    fun selectEffectiveHostClassLoader(
        preferred: ClassLoader?,
        fallbackHostClassLoader: ClassLoader?,
        contextClassLoader: ClassLoader? = null
    ): ClassLoader? {
        val knownHost = fallbackHostClassLoader?.takeIf {
            isUsableHostClassLoader(it)
        }
        if (isUsableHostClassLoader(preferred, knownHost)) return preferred
        if (knownHost != null) return knownHost
        if (isUsableHostClassLoader(contextClassLoader)) return contextClassLoader
        return null
    }

    /**
     * 选择所有微信 Hook 共用的宿主 ClassLoader。
     *
     * `Application.attach` 返回后，Context 和线程加载器会被 Tinker 更新，因此优先级均高于
     * LSPosed 在 loadPackage 阶段记录的加载器；后者只用于兼容未替换加载器的宿主。
     *
     * @param contextClassLoader attach 参数 Context 当前持有的加载器，可为空。
     * @param threadClassLoader 当前线程上下文加载器，可为空。
     * @param loadPackageClassLoader LSPosed 初始加载器，仅作为最后降级，可为空。
     * @return 第一个可用加载器；三者均为空时返回 null，由入口停止模块初始化。
     */
    fun resolve(
        contextClassLoader: ClassLoader?,
        threadClassLoader: ClassLoader?,
        loadPackageClassLoader: ClassLoader?
    ): ClassLoader? {
        return contextClassLoader ?: threadClassLoader ?: loadPackageClassLoader
    }
}

/**
 * 延迟内测激活的重试与节流纯策略边界。
 *
 * 将时间窗口、远端校验停止条件与重试阶梯从 Android `Handler`/Xposed 回调中抽离，
 * 避免在宿主冷启动前期因核心存储未挂载而只检测一次后永久失活，并便于 JVM 单测直接覆盖边界。
 */
internal object DelayedBetaBootstrapPolicy {
    /** 主进程冷启动等待宿主 `MMKernel` 挂载账号存储的有界阶梯重试延迟（毫秒）。 */
    val MAIN_RETRY_DELAYS_MS: LongArray =
        longArrayOf(600L, 1_200L, 2_000L, 3_000L, 5_000L, 8_000L, 12_000L, 20_000L, 30_000L)

    /** `:push` 子进程等待主进程落盘跨进程内测密封缓存的有界阶梯重试延迟（毫秒）。 */
    val SUBPROCESS_RETRY_DELAYS_MS: LongArray = longArrayOf(3_000L, 8_000L, 20_000L)

    /** `Activity.onResume` 复检账号就绪状态的最小节流间隔（毫秒）。 */
    const val ACTIVITY_RESUME_RECHECK_COOLDOWN_MS: Long = 1_000L

    /**
     * 判断远端白名单刷新返回后是否应停止后续冷启动定时重试。
     *
     * 当服务器明确返回未开通（`!isBeta`）且无网络/解析错误（`error == null`）时停止定时重试，
     * 避免无谓轮询；若为网络失败（`error != null`）则保留后续重试机会。
     *
     * @param isBeta 远端刷新返回的内测开通状态。
     * @param error 刷新过程产生的错误信息；为 null 表示成功拿到明确名单结论。
     * @return 应停止后续冷启动定时重试时返回 true。
     */
    fun shouldStopTimerRetriesAfterRemoteRefresh(isBeta: Boolean, error: String?): Boolean {
        return !isBeta && error == null
    }

    /**
     * 判断两次 `Activity.onResume` 延迟复检之间是否处于冷却节流窗口内。
     *
     * @param lastAttemptMs 上次触发复检的系统毫秒时间戳；0 表示尚未触发过。
     * @param nowMs 当前系统毫秒时间戳。
     * @param cooldownMs 冷却间隔，默认取 [ACTIVITY_RESUME_RECHECK_COOLDOWN_MS]。
     * @return 处于冷却期且应跳过本次重复触发时返回 true。
     */
    fun shouldThrottleResumeRecheck(
        lastAttemptMs: Long,
        nowMs: Long,
        cooldownMs: Long = ACTIVITY_RESUME_RECHECK_COOLDOWN_MS
    ): Boolean {
        if (lastAttemptMs <= 0L || nowMs < lastAttemptMs) return false
        return (nowMs - lastAttemptMs) < cooldownMs
    }
}
