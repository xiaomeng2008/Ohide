# -*- coding: utf-8 -*-
src = r"D:\deepseekharrnes\work\mm\session_20261222-merge\wxh\WEIXINDAOCHU-master\app\src\main\java\com\mfxiao\wxhelper\lsp\hook\hide\ModuleHidePolicy.kt"
dst = r"D:\deepseekharrnes\work\mm\module\app\src\main\java\dev\probe\normsg\HidePolicy.kt"
t = open(src, encoding="utf-8").read()

t = t.replace("package com.mfxiao.wxhelper.lsp.hook.hide", "package dev.probe.normsg", 1)
t = t.replace("import com.mfxiao.wxhelper.BuildConfig\n", "", 1)
t = t.replace(
    "internal object ModuleHidePolicy {",
    "internal object HidePolicy {\n\n    /** coexist 模式（与作者模块共存）：只隐藏本模块自身，避免干扰作者模块。 */\n    @Volatile\n    var coexistMode: Boolean = false",
    1,
)
t = t.replace(
    'const val SELF_PACKAGE_NAME: String = BuildConfig.APPLICATION_ID',
    'const val SELF_PACKAGE_NAME: String = "dev.probe.normsg"',
    1,
)
t = t.replace(
    '''        "me.bmax.apatch"
    )''',
    '''        "me.bmax.apatch",
        // 我们的扩展（保留超集）
        "org.frknkrc44.hma_oss",
        "com.sukisu.ultra",
        "com.sukisu.nova",
        "have.fun",
        "com.luckyzyx.luckytool",
        "com.suqi8.oshin",
        "com.eta.afb",
        "bin.mt.plus.canary",
        "bin.mt.termex",
        "com.termux",
        "moe.shizuku.privileged.api",
        "rikka.appops"
    )''',
    1,
)
t = t.replace(
    '''        "LSPHooker_"
    ).distinct()

    /**
     * `Class.forName`''',
    '''        "LSPHooker_",
        "org.luckypray.dexkit.",
        "org.frknkrc44.hma_oss."
    ).distinct()

    /**
     * `Class.forName`''',
    1,
)
t = t.replace(
    '''        "lsposed",
        "LSPHooker"
    )''',
    '''        "lsposed",
        "LSPHooker",
        "com.zte.heartyservice",
        "org.frknkrc44.hma_oss",
        "sukisu",
        "org.luckypray.dexkit"
    )''',
    1,
)
open(dst, "w", encoding="utf-8", newline="\n").write(t)
print("wrote", len(t))
