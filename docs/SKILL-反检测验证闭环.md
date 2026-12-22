# 反检测验证闭环（Skill / 检查清单）

> 教训来源：曾基于"静态报告 + 一次动态抓取"就声称"已覆盖"，而那次抓取里目标库只跑到
> `/proc/self/status`，属性与 JNI 反射探测根本没触发。后来对手（mfxiao）用机器码逐函数扫，
> 挖出 JNI 表读 `accessFlags`/`getArtMethod`/`getDexPaths`/线程名等一大批点。
>
> **铁律：任何"已覆盖"必须同时满足 ①静态位置 ②运行时实际触发 ③过滤后的值确实是对方拿到的值。
> 缺任一项，只能标"待验证"。**

## 0. 三条判断基准

1. **静态有位置**：函数地址 / 指令地址 / 字符串解密点可复现。
2. **运行时被触发**：在真实场景里抓到了这次调用（JNI/属性/syscall/文件），有日志证据。
3. **输出被验证**：对方拿到的返回值确实是我们的伪装值（不是"我们以为拦了"）。

## 1. 动态采集（ground truth，最重要）

在目标进程（微信）内置全链路记录器，按需开关（文件存在即启用），全部去重：

| 层 | 记录点 | 说明 |
|---|---|---|
| JNI 函数表 | `GetMethodID/GetFieldID/GetStaticFieldID/GetStaticMethodID/FindClass` 的名字+签名 | 抓 ART 反射类检测（accessFlags/artMethod/getDexPaths/sHookedMethodCallbacks） |
| 系统属性 | `__system_property_get/find/read_callback` 的 key | 补静态解不出的属性名 |
| 系统调用 | 内联 svc dispatcher：nr + 路径（**只对 56/48/78/79 用 a1、43 用 a0；44/61 的 a0 是 fd 绝不能当指针**） | 文件/挂载/内存比对 |
| dlsym/dlopen | 解析的符号名 | 绕过 PLT 的路径 |
| 文件层 | open/read/popen/pread/fstat/opendir | 兜底 |
| 线程 | `/proc/self/task/*/comm` 的读取 | 线程名泄漏 |
| 内存 | `process_vm_readv` 调用的 addr/len | 磁盘-内存比对 |

## 2. 场景矩阵（一次跑全）

冷启动 / 登录 / 聊天列表 / 进聊天 / 朋友圈 / 视频号 / 支付·钱包 / 小程序 / 「我」-设置 /
通讯录 / 抢红包 / 扫一扫 / 清缓存后再启动。

**对抗式触发**（逼出隐藏探测）：飞行模式开关、换 SIM/网络、USB 调试开关、装/卸 Magisk 类应用、
开无障碍/通知监听、改时区/语言/模拟定位、冷启动 vs 热启动。

## 3. 静态补全（机制性）

- 枚举目标库**完整导入表**（dynsym），逐符号核对"拦没拦"；运行时 dlsym 解析的符号也要进清单。
- 用解码器（cdec/armemu/属性名 join）跑**所有**字符串解密循环 → 候选检测字符串全集。
- 每条字符串/符号反查引用点，形成"静态可能检测面"。

## 4. 检测面矩阵（唯一真相，禁止口说"覆盖"）

| 检测点 | 静态证据 | 运行时证据 | 当前对抗 | 状态 |
|---|---|---|---|---|
| 示例：ART artMethod 反射 | 0x2e26cc | JNI: artMethod \| J | JNI 表 Hook | ✅ 已验证 |
| 示例：DEX 路径 | 0x146f2c | pathList/dexElements | 待实现 | ⚠️ 未覆盖 |

状态只允许：`✅已验证` / `⚠️未覆盖` / `⏳待验证` / `❌静态未定位` 四种。

## 5. 回归与持续对抗

- 每次改动后重放场景矩阵，diff 探测清单（新增点立刻入矩阵）。
- 对手（红队）每报一个点 → 按 §0 三步验证 → 才允许写入"已覆盖"。
- 记录每次验证用的日志文件路径与时间，便于复现。

## 6. 稳定性红线（本设备实测教训）

- 改 dispatcher/trace 后**必须**先做"启动后 60 秒 0 崩溃"验证：清日志 → 启动微信 → 统计
  `Process com.tencent.mm (pid` 死亡条数，必须为 0；再看 FATAL/signal。
- 崩溃定位：`/data/tombstones/tombstone_N` → `grep -A25 backtrace` → 用
  `llvm-addr2line -f -C -e obj/local/arm64-v8a/libnormsg_hide.so <offset>`（**必须用 obj 目录未剥离的 so**，
  `libs/` 里的已 strip）。
- 与其它 Zygisk 模块（HMA OSS 等）共存时，注意崩溃可能发生在 zygote 阶段，报错不一定指向自己。
- 版本回滚包常备：`环境伪装-zygisk-v1.9.1.zip`（已验证稳定）。
