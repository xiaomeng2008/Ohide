#pragma once

#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <pthread.h>

/**
 * @brief `zygisk-hide` 纯逻辑与跨平台可测核心命名空间。
 *
 * 仅依赖标准 C++17 头文件与 POSIX 常量（无第三方库、无异常、无 RTTI），
 * 同时被 NDK `arm64-v8a` 生产代码与宿主 `tests/unit/` 单元测试直接包含，
 * 确保测试覆盖的是真实生产算法而非镜像副本。
 */
namespace wxh_core {

/**
 * @brief 编译期单字节滚动 XOR 字符串混淆容器（不含末尾空字符）。
 * @tparam N 原始字符串长度（不含 '\0'）。
 * @tparam Key 初始 XOR 密钥字节。
 */
template <size_t N, uint8_t Key>
struct ObfuscatedLiteral {
    uint8_t data[N]{};

    /**
     * @brief 在调用方提供的固定长度缓冲区中还原明文字符串并追加 '\0'。
     * @param out 目标字符数组，长度固定为 `N + 1`。
     */
    void Decode(char (&out)[N + 1]) const {
        // 使用 volatile 指针读取混淆字节，防止编译器在常量折叠阶段把明文重新放回 `.rodata`。
        const volatile uint8_t *ptr = data;
        for (size_t i = 0; i < N; ++i) {
            out[i] = static_cast<char>(ptr[i] ^ static_cast<uint8_t>(Key + i * 17U));
        }
        out[N] = '\0';
    }

    /**
     * @brief 在任意大小缓冲区中还原明文字符串并追加 '\0'。
     * @param out 目标缓冲区指针。
     * @param outSize 目标缓冲区总字节数（至少为 `N + 1`）。
     * @return 成功还原返回 true，缓冲区不足返回 false。
     */
    bool DecodeTo(char *out, size_t outSize) const {
        if (out == nullptr || outSize <= N) return false;
        const volatile uint8_t *ptr = data;
        for (size_t i = 0; i < N; ++i) {
            out[i] = static_cast<char>(ptr[i] ^ static_cast<uint8_t>(Key + i * 17U));
        }
        out[N] = '\0';
        return true;
    }
};

/**
 * @brief 将字符串字面量在编译期转换为 `ObfuscatedLiteral`，避免明文敏感词落入 `.rodata`。
 * @tparam Key 初始 XOR 密钥字节。
 * @tparam NPlus1 含末尾 '\0' 的字面量数组长度。
 * @param str 源字符串字面量。
 * @return 编译期生成的混淆字节容器。
 */
template <uint8_t Key, size_t NPlus1>
constexpr auto MakeObf(const char (&str)[NPlus1]) {
    ObfuscatedLiteral<NPlus1 - 1, Key> obj{};
    for (size_t i = 0; i < NPlus1 - 1; ++i) {
        obj.data[i] = static_cast<uint8_t>(str[i]) ^ static_cast<uint8_t>(Key + i * 17U);
    }
    return obj;
}

/**
 * @brief 混淆特征词轻量引用描述符，用于预解码与按需逐字节比对。
 */
struct ObfMarkerRef {
    const uint8_t *data;
    size_t len;
    uint8_t key;
};

/**
 * @brief 将单个 ASCII 大写字母折算为小写，非大写字符原样返回。
 * @param c 输入字符。
 * @return 小写化后的字符。
 */
inline char ToAsciiLower(char c) {
    return (c >= 'A' && c <= 'Z') ? static_cast<char>(c | 0x20) : c;
}

/**
 * @brief 判断字符是否为 ASCII 英文字母。
 * @param c 输入字符。
 * @return 是 `'a'..'z'` 或 `'A'..'Z'` 返回 true。
 */
inline bool IsAsciiAlpha(char c) {
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
}

/**
 * @brief 判断字符是否为 ASCII 字母或数字。
 * @param c 输入字符。
 * @return 是字母或数字返回 true。
 */
inline bool IsAsciiAlnum(char c) {
    return IsAsciiAlpha(c) || (c >= '0' && c <= '9');
}

/**
 * @brief 以忽略 ASCII 大小写的方式逐字节解密并匹配编译期混淆特征词。
 * @param haystack 待扫描文本指针。
 * @param haystackLen 待扫描文本字节长度。
 * @param marker 混淆特征词引用描述符。
 * @return 命中特征词返回 true，否则返回 false。
 */
inline bool ContainsIgnoreCaseObf(const char *haystack, size_t haystackLen, const ObfMarkerRef &marker) {
    if (!haystack || !marker.data || marker.len == 0 || haystackLen < marker.len) return false;
    for (size_t i = 0; i <= haystackLen - marker.len; ++i) {
        size_t j = 0;
        for (; j < marker.len; ++j) {
            const char a = ToAsciiLower(haystack[i + j]);
            const char b = ToAsciiLower(
                static_cast<char>(marker.data[j] ^ static_cast<uint8_t>(marker.key + j * 17U)));
            if (a != b) break;
        }
        if (j == marker.len) return true;
    }
    return false;
}

/**
 * @brief 忽略 ASCII 大小写判断文本与编译期混淆名称是否完全相等。
 * @param text 待比较文本。
 * @param len 文本长度。
 * @param name 混淆名称描述符。
 * @return 完全相等返回 true。
 */
inline bool EqualsIgnoreCaseObf(const char *text, size_t len, const ObfMarkerRef &name) {
    if (!text || !name.data || len != name.len) return false;
    for (size_t i = 0; i < len; ++i) {
        const char a = ToAsciiLower(text[i]);
        const char b = ToAsciiLower(
            static_cast<char>(name.data[i] ^ static_cast<uint8_t>(name.key + i * 17U)));
        if (a != b) return false;
    }
    return true;
}

/**
 * @brief 忽略 ASCII 大小写判断文本是否以编译期混淆名称开头。
 * @param text 待比较文本。
 * @param len 文本长度。
 * @param prefix 混淆前缀描述符。
 * @return 命中前缀返回 true。
 */
inline bool StartsWithIgnoreCaseObf(const char *text, size_t len, const ObfMarkerRef &prefix) {
    if (!text || !prefix.data || prefix.len == 0 || len < prefix.len) return false;
    for (size_t i = 0; i < prefix.len; ++i) {
        const char a = ToAsciiLower(text[i]);
        const char b = ToAsciiLower(
            static_cast<char>(prefix.data[i] ^ static_cast<uint8_t>(prefix.key + i * 17U)));
        if (a != b) return false;
    }
    return true;
}

/**
 * @brief 忽略 ASCII 大小写判断 `text` 是否以 `suffix` 结尾。
 * @param text 待检查字符串。
 * @param suffix 目标后缀。
 * @return 命中后缀返回 true。
 */
inline bool EndsWithIgnoreCase(const char *text, const char *suffix) {
    if (!text || !suffix) return false;
    const size_t textLen = std::strlen(text);
    const size_t suffixLen = std::strlen(suffix);
    if (suffixLen == 0 || suffixLen > textLen) return false;
    const char *tail = text + textLen - suffixLen;
    for (size_t i = 0; i < suffixLen; ++i) {
        if (ToAsciiLower(tail[i]) != ToAsciiLower(suffix[i])) return false;
    }
    return true;
}

/**
 * @brief 忽略 ASCII 大小写的明文子串查找。
 * @param haystack 待搜索字符串。
 * @param needle 目标子串。
 * @return 命中返回 true。
 */
inline bool ContainsIgnoreCasePlain(const char *haystack, const char *needle) {
    if (haystack == nullptr || needle == nullptr) return false;
    const size_t needleLen = std::strlen(needle);
    if (needleLen == 0) return false;
    for (size_t i = 0; haystack[i] != '\0'; ++i) {
        size_t j = 0;
        while (j < needleLen && haystack[i + j] != '\0') {
            if (ToAsciiLower(haystack[i + j]) != ToAsciiLower(needle[j])) break;
            ++j;
        }
        if (j == needleLen) return true;
    }
    return false;
}

/**
 * @brief 将非负整数格式化为十进制 C 字符串。
 * @param val 待格式化整数（小于等于 0 时输出 `"0"`）。
 * @param buf 输出缓冲区（至少 24 字节）。
 * @return 写入字符数（不含末尾 '\0'）。
 */
inline size_t FormatUint(long val, char *buf) {
    if (buf == nullptr) return 0;
    if (val <= 0) {
        buf[0] = '0';
        buf[1] = '\0';
        return 1;
    }
    char tmp[24];
    size_t n = 0;
    while (val > 0 && n < sizeof(tmp)) {
        tmp[n++] = static_cast<char>('0' + (val % 10));
        val /= 10;
    }
    for (size_t i = 0; i < n; ++i) buf[i] = tmp[n - 1 - i];
    // 调用方普遍把结果直接当 C 字符串拼进 `/proc/self/fd/<n>`，必须显式补结尾 0。
    buf[n] = '\0';
    return n;
}

/**
 * @brief 将 SHA-256 摘要的前 16 字节编码为 32 位小写十六进制串（含末尾 '\0'）。
 * @param digest 32 字节摘要。
 * @param outHex 长度至少 33 的输出缓冲区。
 */
inline void FormatHex16(const uint8_t digest[32], char outHex[33]) {
    static constexpr char kHex[] = "0123456789abcdef";
    for (size_t i = 0; i < 16; ++i) {
        outHex[i * 2] = kHex[digest[i] >> 4U];
        outHex[i * 2 + 1] = kHex[digest[i] & 0x0FU];
    }
    outHex[32] = '\0';
}

namespace detail {

/**
 * @brief `.bss` 预解码特征词项，携带字符位掩码用于热路径 O(1) 预剪枝。
 */
struct DecodedMarker {
    char str[32]{};
    size_t len = 0;
    uint32_t charMask = 0;
};

/**
 * @brief 计算小写字符串的特征字符位掩码（`'a'..'z'`、`'/'`、`'.'`、`'-'`、`'_'`）。
 * @param s 小写字符串。
 * @param len 长度。
 * @return 32 位字符位掩码。
 */
inline uint32_t ComputeCharMask(const char *s, size_t len) {
    uint32_t mask = 0;
    for (size_t i = 0; i < len; ++i) {
        const char c = s[i];
        if (c >= 'a' && c <= 'z') mask |= (1U << static_cast<unsigned>(c - 'a'));
        else if (c == '/') mask |= (1U << 26U);
        else if (c == '.') mask |= (1U << 27U);
        else if (c == '-') mask |= (1U << 28U);
        else if (c == '_') mask |= (1U << 29U);
    }
    return mask;
}

/**
 * @brief 解码混淆特征词至 `.bss` 槽位并转为小写，同时计算长度与位掩码。
 * @param ref 混淆特征词引用。
 * @param out 目标解码结构。
 */
inline void InitDecodedMarker(const ObfMarkerRef &ref, DecodedMarker *out) {
    if (!out || !ref.data || ref.len >= sizeof(out->str)) return;
    const volatile uint8_t *ptr = ref.data;
    for (size_t i = 0; i < ref.len; ++i) {
        out->str[i] = ToAsciiLower(
            static_cast<char>(ptr[i] ^ static_cast<uint8_t>(ref.key + i * 17U)));
    }
    out->str[ref.len] = '\0';
    out->len = ref.len;
    out->charMask = ComputeCharMask(out->str, ref.len);
}

/**
 * @brief 集中保存一次性预解码后的全部路径/文本隐藏特征词表（`.bss`，进程内共享）。
 */
struct HiddenTextTables {
    static constexpr size_t kSubMarkerCount = 22;
    static constexpr size_t kRootDirCount = 2;
    static constexpr size_t kRootExactCount = 10;
    static constexpr size_t kRootPrefixCount = 2;

    DecodedMarker subMarkers[kSubMarkerCount]{};
    DecodedMarker apatchMarker{};
    DecodedMarker memfdPerfCacheMarker{};
    DecodedMarker rootDirs[kRootDirCount]{};
    DecodedMarker rootExact[kRootExactCount]{};
    DecodedMarker rootPrefixes[kRootPrefixCount]{};
};

/**
 * @brief 获取经 `pthread_once` 安全初始化后的 `.bss` 隐藏特征词表。
 * @return 只读词表引用。
 */
inline const HiddenTextTables &GetHiddenTextTables() {
    static HiddenTextTables tables{};
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() {
        static constexpr auto kM0 = MakeObf<0x21>("com.mfxiao.wxhelper");
        static constexpr auto kM1 = MakeObf<0x33>("wxhelper");
        static constexpr auto kM2 = MakeObf<0x45>("zygisk_wxhide");
        static constexpr auto kM3 = MakeObf<0x57>("lsposed");
        static constexpr auto kM4 = MakeObf<0x69>("zygisk");
        static constexpr auto kM5 = MakeObf<0x7B>("magisk");
        static constexpr auto kM6 = MakeObf<0x8D>("riru");
        static constexpr auto kM7 = MakeObf<0x9F>("edxposed");
        static constexpr auto kM8 = MakeObf<0xB1>("frida");
        static constexpr auto kM9 = MakeObf<0xC3>("xposed");
        static constexpr auto kM10 = MakeObf<0xD5>("lspd");
        static constexpr auto kM11 = MakeObf<0xE7>("kernelsu");
        static constexpr auto kM12 = MakeObf<0x19>("apatch");
        static constexpr auto kM13 = MakeObf<0x2B>("/data/adb");
        static constexpr auto kM14 = MakeObf<0x3D>("wauxv");
        static constexpr auto kM15 = MakeObf<0x4F>("qauxv");
        static constexpr auto kM16 = MakeObf<0x61>("/bin/su");
        static constexpr auto kM17 = MakeObf<0x73>("/sbin/su");
        static constexpr auto kM18 = MakeObf<0x85>("linjector");
        static constexpr auto kM19 = MakeObf<0x97>("tricky_store");
        static constexpr auto kM20 = MakeObf<0xA9>("hybrid_mount");
        static constexpr auto kM21 = MakeObf<0xBB>("gum-js-loop");
        static constexpr auto kM22 = MakeObf<0xCD>("perf_syncd");
        static constexpr auto kMemfd = MakeObf<0x53>("memfd:perf-cache");

        static constexpr ObfMarkerRef kSubRefs[HiddenTextTables::kSubMarkerCount] = {
            {kM0.data, sizeof(kM0.data), 0x21},
            {kM1.data, sizeof(kM1.data), 0x33},
            {kM2.data, sizeof(kM2.data), 0x45},
            {kM3.data, sizeof(kM3.data), 0x57},
            {kM4.data, sizeof(kM4.data), 0x69},
            {kM5.data, sizeof(kM5.data), 0x7B},
            {kM6.data, sizeof(kM6.data), 0x8D},
            {kM7.data, sizeof(kM7.data), 0x9F},
            {kM8.data, sizeof(kM8.data), 0xB1},
            {kM9.data, sizeof(kM9.data), 0xC3},
            {kM10.data, sizeof(kM10.data), 0xD5},
            {kM11.data, sizeof(kM11.data), 0xE7},
            {kM13.data, sizeof(kM13.data), 0x2B},
            {kM14.data, sizeof(kM14.data), 0x3D},
            {kM15.data, sizeof(kM15.data), 0x4F},
            {kM16.data, sizeof(kM16.data), 0x61},
            {kM17.data, sizeof(kM17.data), 0x73},
            {kM18.data, sizeof(kM18.data), 0x85},
            {kM19.data, sizeof(kM19.data), 0x97},
            {kM20.data, sizeof(kM20.data), 0xA9},
            {kM21.data, sizeof(kM21.data), 0xBB},
            {kM22.data, sizeof(kM22.data), 0xCD},
        };
        for (size_t i = 0; i < HiddenTextTables::kSubMarkerCount; ++i) {
            InitDecodedMarker(kSubRefs[i], &tables.subMarkers[i]);
        }
        InitDecodedMarker({kM12.data, sizeof(kM12.data), 0x19}, &tables.apatchMarker);
        InitDecodedMarker({kMemfd.data, sizeof(kMemfd.data), 0x53}, &tables.memfdPerfCacheMarker);

        static constexpr auto kDirDebugRamdisk = MakeObf<0x2D>("/debug_ramdisk");
        static constexpr auto kDirSbinMagisk = MakeObf<0x3F>("/sbin/.magisk");
        InitDecodedMarker({kDirDebugRamdisk.data, sizeof(kDirDebugRamdisk.data), 0x2D}, &tables.rootDirs[0]);
        InitDecodedMarker({kDirSbinMagisk.data, sizeof(kDirSbinMagisk.data), 0x3F}, &tables.rootDirs[1]);

        static constexpr auto kN0 = MakeObf<0x11>("su");
        static constexpr auto kN1 = MakeObf<0x23>("busybox");
        static constexpr auto kN2 = MakeObf<0x35>("daemonsu");
        static constexpr auto kN3 = MakeObf<0x47>("supersu");
        static constexpr auto kN4 = MakeObf<0x59>("supolicy");
        static constexpr auto kN5 = MakeObf<0x6B>("resetprop");
        static constexpr auto kN6 = MakeObf<0x7D>("ksud");
        static constexpr auto kN7 = MakeObf<0x8F>("apd");
        static constexpr auto kN8 = MakeObf<0xA1>("shamiko");
        static constexpr auto kN9 = MakeObf<0xB3>("suinit");
        static constexpr auto kN10 = MakeObf<0xC5>("magisk");
        static constexpr auto kN11 = MakeObf<0xD7>("ksu");
        static constexpr ObfMarkerRef kExactRefs[HiddenTextTables::kRootExactCount] = {
            {kN0.data, sizeof(kN0.data), 0x11},
            {kN1.data, sizeof(kN1.data), 0x23},
            {kN2.data, sizeof(kN2.data), 0x35},
            {kN3.data, sizeof(kN3.data), 0x47},
            {kN4.data, sizeof(kN4.data), 0x59},
            {kN5.data, sizeof(kN5.data), 0x6B},
            {kN6.data, sizeof(kN6.data), 0x7D},
            {kN7.data, sizeof(kN7.data), 0x8F},
            {kN8.data, sizeof(kN8.data), 0xA1},
            {kN9.data, sizeof(kN9.data), 0xB3},
        };
        for (size_t i = 0; i < HiddenTextTables::kRootExactCount; ++i) {
            InitDecodedMarker(kExactRefs[i], &tables.rootExact[i]);
        }
        InitDecodedMarker({kN10.data, sizeof(kN10.data), 0xC5}, &tables.rootPrefixes[0]);
        InitDecodedMarker({kN11.data, sizeof(kN11.data), 0xD7}, &tables.rootPrefixes[1]);
    });
    return tables;
}

/**
 * @brief 在已小写化的缓冲区内执行 `memchr + memcmp` 快速子串查找。
 * @param lowerBuf 小写文本缓冲区。
 * @param len 缓冲区长度。
 * @param m 目标解码特征词。
 * @return 命中返回 true。
 */
inline bool ContainsLowerMarker(const char *lowerBuf, size_t len, const DecodedMarker &m) {
    if (len < m.len || m.len == 0) return false;
    const char *p = lowerBuf;
    const char *limit = lowerBuf + (len - m.len);
    while (p <= limit) {
        const void *hit = std::memchr(p, m.str[0], static_cast<size_t>(limit - p + 1));
        if (!hit) return false;
        const char *cand = static_cast<const char *>(hit);
        if (m.len == 1 || std::memcmp(cand + 1, m.str + 1, m.len - 1) == 0) return true;
        p = cand + 1;
    }
    return false;
}

/**
 * @brief 带路径/词边界感知的 `apatch` 匹配，放行 `JavaPatch`/`DataPatch` 等正常业务词。
 *
 * 允许左侧为行首（仅限首窗 `isWindowStart == true`）、非字母数字分隔符（如 `/data/adb/apatch`、
 * `me.bmax.apatch`）或独立 `lib` 前缀（如 `libapatch.so`），避免子串匹配或续接滑动窗口误杀
 * `*aPatch` / `*libapatch` 类名与文件名。
 *
 * @param lowerBuf 已小写化的文本缓冲区。
 * @param len 缓冲区长度。
 * @param apatch 已解码的 `apatch` 特征词描述。
 * @param isWindowStart 当前窗口是否位于整段文本起始偏移 `0`。
 * @return 命中真实 APatch 特征返回 true。
 */
inline bool ContainsBoundaryApatch(
    const char *lowerBuf, size_t len, const DecodedMarker &apatch, bool isWindowStart = true) {
    if (len < apatch.len || apatch.len < 2) return false;
    // 续接窗口（offset = 480 * k > 0）的前 4 字节完整落在前一窗口内部且拥有完整左上下文，
    // 从 pos = 4 开始扫描即可消除续接窗口把局部 idx == 0..3 误判为行首的假阳性。
    const size_t startPos = isWindowStart ? 0U : 4U;
    for (size_t pos = startPos; pos + apatch.len <= len;) {
        const void *hit = std::memchr(lowerBuf + pos, apatch.str[0], len - apatch.len - pos + 1);
        if (!hit) break;
        const size_t idx = static_cast<const char *>(hit) - lowerBuf;
        if (std::memcmp(lowerBuf + idx + 1, apatch.str + 1, apatch.len - 1) == 0) {
            const bool leftOk =
                (isWindowStart && idx == 0) ||
                (idx > 0 && !IsAsciiAlnum(lowerBuf[idx - 1])) ||
                (idx >= 3 && std::memcmp(lowerBuf + idx - 3, "lib", 3) == 0 &&
                 ((isWindowStart && idx == 3) || (idx >= 4 && !IsAsciiAlnum(lowerBuf[idx - 4]))));
            if (leftOk) return true;
        }
        pos = idx + 1;
    }
    return false;
}

/**
 * @brief 在小写化文本窗口内执行全部子串特征词与边界 `apatch` 检查。
 * @param lowerBuf 小写文本缓冲区。
 * @param len 长度。
 * @param textMask 该缓冲区的字符位掩码。
 * @param tables 预解码词表。
 * @param isWindowStart 当前窗口是否位于整段文本起始偏移 `0`。
 * @return 命中返回 true。
 */
inline bool MatchWindowMarkers(
    const char *lowerBuf,
    size_t len,
    uint32_t textMask,
    const HiddenTextTables &tables,
    bool isWindowStart = true) {
    if (len >= 4) {
        for (size_t i = 0; i < HiddenTextTables::kSubMarkerCount; ++i) {
            const DecodedMarker &m = tables.subMarkers[i];
            if ((textMask & m.charMask) != m.charMask) continue;
            if (ContainsLowerMarker(lowerBuf, len, m)) return true;
        }
        if ((textMask & tables.apatchMarker.charMask) == tables.apatchMarker.charMask &&
            ContainsBoundaryApatch(lowerBuf, len, tables.apatchMarker, isWindowStart)) {
            return true;
        }
    }
    return false;
}

/**
 * @brief 检查已分离好的小写路径前缀与小写 basename 是否属于 Root 产物。
 * @param headLower 路径前段小写内容（至少覆盖前 14 字节）。
 * @param headLen 前段长度。
 * @param baseLower basename 小写内容。
 * @param baseLen basename 长度。
 * @param tables 预解码词表。
 * @return 属于 Root 产物返回 true。
 */
inline bool IsRootArtifactParts(
    const char *headLower, size_t headLen,
    const char *baseLower, size_t baseLen,
    const HiddenTextTables &tables) {
    for (size_t i = 0; i < HiddenTextTables::kRootDirCount; ++i) {
        const DecodedMarker &d = tables.rootDirs[i];
        if (headLen >= d.len && std::memcmp(headLower, d.str, d.len) == 0) return true;
    }
    if (baseLen == 0) return false;
    for (size_t i = 0; i < HiddenTextTables::kRootExactCount; ++i) {
        const DecodedMarker &e = tables.rootExact[i];
        if (baseLen == e.len && std::memcmp(baseLower, e.str, e.len) == 0) return true;
    }
    for (size_t i = 0; i < HiddenTextTables::kRootPrefixCount; ++i) {
        const DecodedMarker &p = tables.rootPrefixes[i];
        if (baseLen >= p.len && std::memcmp(baseLower, p.str, p.len) == 0) return true;
    }
    return false;
}

} // namespace detail

/**
 * @brief 判断路径（或目录项名）是否指向 Root 方案产物。
 * @param path 待判断路径或目录项名。
 * @param len 文本长度。
 * @return 属于 Root 产物返回 true。
 */
inline bool IsRootArtifactPath(const char *path, size_t len) {
    if (!path || len == 0) return false;
    const auto &tables = detail::GetHiddenTextTables();

    char headLower[32]{};
    const size_t headLen = len < sizeof(headLower) ? len : sizeof(headLower);
    for (size_t i = 0; i < headLen; ++i) headLower[i] = ToAsciiLower(path[i]);

    size_t lastSlash = 0;
    for (size_t i = 0; i < len; ++i) {
        if (path[i] == '/') lastSlash = i + 1;
    }
    const size_t baseLen = len - lastSlash;
    char baseLower[32]{};
    const size_t baseCopy = baseLen < sizeof(baseLower) ? baseLen : sizeof(baseLower);
    for (size_t i = 0; i < baseCopy; ++i) baseLower[i] = ToAsciiLower(path[lastSlash + i]);

    return detail::IsRootArtifactParts(headLower, headLen, baseLower, baseLen, tables);
}

/**
 * @brief 判断路径或 `/proc` 文本行是否包含需要隐藏的敏感特征词。
 *
 * 首次调用通过 `pthread_once` 将 XOR 特征词一次性解码至 `.bss`，热路径采用单趟 ASCII 小写化 +
 * 位掩码预筛 + `memchr`/`memcmp`，并在 `len > 512` 时使用带 32 字节重叠的滑动窗口，消除堆分配与重复解密开销。
 *
 * @param text 待检查文本。
 * @param len 文本长度。
 * @return 包含任意隐藏特征词返回 true，否则返回 false。
 */
inline bool ShouldHideText(const char *text, size_t len) {
    if (!text || len == 0) return false;
    const auto &tables = detail::GetHiddenTextTables();

    constexpr size_t kWindow = 512;
    constexpr size_t kOverlap = 32;
    if (len <= kWindow) {
        char lowerBuf[kWindow];
        uint32_t textMask = 0;
        size_t lastSlash = 0;
        for (size_t i = 0; i < len; ++i) {
            unsigned char uc = static_cast<unsigned char>(text[i]);
            if (uc >= 'A' && uc <= 'Z') uc |= 0x20U;
            const char c = static_cast<char>(uc);
            lowerBuf[i] = c;
            if (c >= 'a' && c <= 'z') textMask |= (1U << static_cast<unsigned>(c - 'a'));
            else if (c == '/') {
                textMask |= (1U << 26U);
                lastSlash = i + 1;
            } else if (c == '.') textMask |= (1U << 27U);
            else if (c == '-') textMask |= (1U << 28U);
            else if (c == '_') textMask |= (1U << 29U);
        }
        if (detail::MatchWindowMarkers(lowerBuf, len, textMask, tables, true)) return true;
        return detail::IsRootArtifactParts(
            lowerBuf, len, lowerBuf + lastSlash, len - lastSlash, tables);
    }

    // 超长文本走 512B 滑动窗口（步长 480B、重叠 32B，覆盖最长 19B 特征词跨窗边界场景）。
    char lowerBuf[kWindow];
    char headLower[32]{};
    const size_t headLen = len < sizeof(headLower) ? len : sizeof(headLower);
    for (size_t i = 0; i < headLen; ++i) headLower[i] = ToAsciiLower(text[i]);

    size_t lastSlash = 0;
    for (size_t offset = 0; offset < len;) {
        const size_t winLen = (len - offset) < kWindow ? (len - offset) : kWindow;
        uint32_t winMask = 0;
        for (size_t i = 0; i < winLen; ++i) {
            unsigned char uc = static_cast<unsigned char>(text[offset + i]);
            if (uc >= 'A' && uc <= 'Z') uc |= 0x20U;
            const char c = static_cast<char>(uc);
            lowerBuf[i] = c;
            if (c >= 'a' && c <= 'z') winMask |= (1U << static_cast<unsigned>(c - 'a'));
            else if (c == '/') {
                winMask |= (1U << 26U);
                lastSlash = offset + i + 1;
            } else if (c == '.') winMask |= (1U << 27U);
            else if (c == '-') winMask |= (1U << 28U);
            else if (c == '_') winMask |= (1U << 29U);
        }
        if (detail::MatchWindowMarkers(lowerBuf, winLen, winMask, tables, offset == 0)) return true;
        if (offset + winLen == len) break;
        offset += (kWindow - kOverlap);
    }

    const size_t baseLen = len - lastSlash;
    char baseLower[32]{};
    const size_t baseCopy = baseLen < sizeof(baseLower) ? baseLen : sizeof(baseLower);
    for (size_t i = 0; i < baseCopy; ++i) baseLower[i] = ToAsciiLower(text[lastSlash + i]);
    return detail::IsRootArtifactParts(headLower, headLen, baseLower, baseLen, tables);
}

/**
 * @brief 获取经混淆预解码的 `memfd:perf-cache` 目标串（不含明文入 `.rodata`）。
 * @return `"memfd:perf-cache"` 字符串指针，偏移 `+6` 即为 `"perf-cache"`。
 */
inline const char *GetDecodedMemfdPerfCacheName() {
    return detail::GetHiddenTextTables().memfdPerfCacheMarker.str;
}

/**
 * @brief 判断 `readlink` 返还目标是否暴露了模块创建的 `memfd:perf-cache`（忽略 ASCII 大小写）。
 * @param target 链接目标文本。
 * @param len 文本长度。
 * @return 命中 `memfd:perf-cache` 返回 true。
 */
inline bool IsMemfdPerfCacheTarget(const char *target, size_t len) {
    if (!target || len == 0) return false;
    const auto &m = detail::GetHiddenTextTables().memfdPerfCacheMarker;
    if (len < m.len) return false;
    for (size_t i = 0; i <= len - m.len; ++i) {
        size_t j = 0;
        for (; j < m.len; ++j) {
            if (ToAsciiLower(target[i + j]) != m.str[j]) break;
        }
        if (j == m.len) return true;
    }
    return false;
}

/**
 * @brief 判断路径是否为需要做文本清洗的 `/proc` 伪文件。
 * @param path 待检查路径。
 * @return 需要清洗返回 true。
 */
inline bool IsSanitizedProcFile(const char *path) {
    if (!path) return false;
    if (std::strncmp(path, "/proc/", 6) != 0) return false;
    static constexpr const char *kSuffixes[] = {
        "/maps",
        "/smaps",
        "/smaps_rollup",
        "/mounts",
        "/mountinfo",
        "/status",
        "/stat",
        "/uid_map",
        "/cmdline",
        "/environ",
        "/attr/prev",
        "/comm",
    };
    for (const char *suffix : kSuffixes) {
        if (EndsWithIgnoreCase(path, suffix)) return true;
    }
    return false;
}

/**
 * @brief 判断 `/proc` 伪文件是否采用 NUL (`'\0'`) 分隔记录（`/environ` 与 `/cmdline`）。
 * @param path 伪文件路径。
 * @return 采用 NUL 分隔返回 true。
 */
inline bool IsNulDelimitedProcFile(const char *path) {
    if (!path) return false;
    return EndsWithIgnoreCase(path, "/environ") || EndsWithIgnoreCase(path, "/cmdline");
}

/**
 * @brief 判断路径是否位于 `/proc/<pid>/task/<tid>/` 之下并以指定叶子名结尾。
 * @param path 原始打开路径。
 * @param leaf 叶子名（如 `"/stat"`、`"/status"`）。
 * @return 命中返回 true。
 */
inline bool IsTaskLeafPath(const char *path, const char *leaf) {
    if (path == nullptr || leaf == nullptr) return false;
    if (std::strstr(path, "/task/") == nullptr) return false;
    return EndsWithIgnoreCase(path, leaf);
}

/**
 * @brief 判断路径是否为本进程的 `/proc/<self|thread-self|pid>/mem`。
 * @param path 待检查路径。
 * @param selfPid 当前进程 PID。
 * @return 命中本进程 mem 路径返回 true。
 */
inline bool IsSelfMemPath(const char *path, long selfPid) {
    if (!path) return false;
    constexpr char kProcPrefix[] = "/proc/";
    constexpr size_t kProcPrefixLen = sizeof(kProcPrefix) - 1;
    if (std::strncmp(path, kProcPrefix, kProcPrefixLen) != 0) return false;

    const size_t len = std::strlen(path);
    if (len < kProcPrefixLen + 5) return false;
    if (std::strcmp(path + len - 4, "/mem") != 0) return false;

    const char *pidText = path + kProcPrefixLen;
    const size_t pidLen = len - kProcPrefixLen - 4;
    if (pidLen == 4 && std::strncmp(pidText, "self", 4) == 0) return true;
    if (pidLen == 11 && std::strncmp(pidText, "thread-self", 11) == 0) return true;

    char selfBuf[24];
    const size_t selfLen = FormatUint(selfPid, selfBuf);
    return pidLen == selfLen && std::strncmp(pidText, selfBuf, selfLen) == 0;
}

/**
 * @brief 检查路径前缀是否指向本进程的 `/proc/<self|thread-self|pid>/`。
 * @param path 待检查路径。
 * @param selfPid 当前进程 PID。
 * @param prefixLenOut 可选，输出紧接在 `<pid>/` 后的子路径起始偏移。
 * @return 命中本进程 `/proc` 前缀返回 true。
 */
inline bool IsSelfProcPathPrefix(const char *path, long selfPid, size_t *prefixLenOut = nullptr) {
    if (!path) return false;
    constexpr char kProcPrefix[] = "/proc/";
    constexpr size_t kProcPrefixLen = sizeof(kProcPrefix) - 1;
    if (std::strncmp(path, kProcPrefix, kProcPrefixLen) != 0) return false;

    const char *rest = path + kProcPrefixLen;
    if (std::strncmp(rest, "self/", 5) == 0) {
        if (prefixLenOut) *prefixLenOut = kProcPrefixLen + 5;
        return true;
    }
    if (std::strncmp(rest, "thread-self/", 12) == 0) {
        if (prefixLenOut) *prefixLenOut = kProcPrefixLen + 12;
        return true;
    }
    char selfBuf[24];
    const size_t selfLen = FormatUint(selfPid, selfBuf);
    if (std::strncmp(rest, selfBuf, selfLen) == 0 && rest[selfLen] == '/') {
        if (prefixLenOut) *prefixLenOut = kProcPrefixLen + selfLen + 1;
        return true;
    }
    return false;
}

/**
 * @brief 判断目录路径是否为本进程的 `/proc/<self|thread-self|pid>/fd`。
 * @param dirPath 目录路径。
 * @param selfPid 当前进程 PID。
 * @return 命中返回 true。
 */
inline bool IsSelfProcFdDir(const char *dirPath, long selfPid) {
    if (!dirPath) return false;
    size_t subOff = 0;
    if (!IsSelfProcPathPrefix(dirPath, selfPid, &subOff)) return false;
    return std::strcmp(dirPath + subOff, "fd") == 0;
}

/**
 * @brief 将 `dirfd` 对应的目录路径与相对路径拼接为规范路径（供 `openat`/`fstatat`/`readlinkat`/`faccessat` 共用）。
 * @param dirPath `dirfd` 解析得到的目录绝对路径（可为 nullptr）。
 * @param pathname 调用方传入的 `pathname`。
 * @param out 输出拼接缓冲区。
 * @param outSize 输出缓冲区大小。
 * @return 成功拼接返回 `out`，无需拼接（如绝对路径或缓冲区不足）原样返回 `pathname`。
 */
inline const char *ComposeDirfdPath(const char *dirPath, const char *pathname, char *out, size_t outSize) {
    if (!pathname || pathname[0] == '\0' || pathname[0] == '/' ||
        !dirPath || dirPath[0] == '\0' || !out || outSize < 4) {
        return pathname;
    }
    const char *rel = pathname;
    while (rel[0] == '.' && rel[1] == '/') rel += 2;
    const size_t dirLen = std::strlen(dirPath);
    const size_t relLen = std::strlen(rel);
    const bool needSlash = (dirLen > 0 && dirPath[dirLen - 1] != '/' && relLen > 0);
    const size_t total = dirLen + (needSlash ? 1U : 0U) + relLen;
    if (total >= outSize) return pathname;

    std::memcpy(out, dirPath, dirLen);
    size_t pos = dirLen;
    if (needSlash) out[pos++] = '/';
    if (relLen > 0) {
        std::memcpy(out + pos, rel, relLen);
        pos += relLen;
    }
    out[pos] = '\0';
    return out;
}

/**
 * @brief 解析纯数字十进制 fd 号（限定 `0..999999`）。
 * @param digits 纯数字 C 字符串。
 * @param outFd 输出解析结果。
 * @return 合法返回 true。
 */
inline bool ParseNonNegativeFdDigits(const char *digits, int *outFd) {
    if (!digits || !outFd || digits[0] < '0' || digits[0] > '9') return false;
    int value = 0;
    size_t i = 0;
    while (digits[i] >= '0' && digits[i] <= '9') {
        value = value * 10 + (digits[i] - '0');
        if (value > 999999) return false;
        ++i;
    }
    if (digits[i] != '\0') return false;
    *outFd = value;
    return true;
}

/**
 * @brief 解析本进程 `/proc/<self|thread-self|pid>/fd/<N>`（或 `dirfd` 相对路径）查询的目标 fd。
 * @param dirPathOrNull `dirfd` 目录路径（绝对路径场景传 nullptr）。
 * @param pathname 原始或已解析路径。
 * @param selfPid 当前进程 PID。
 * @param outFd 命中时写入目标 fd。
 * @return 解析成功返回 true。
 */
inline bool ParseProcFdQuery(const char *dirPathOrNull, const char *pathname, long selfPid, int *outFd) {
    if (!pathname || !outFd) return false;
    char joined[512];
    const char *effective =
        (pathname[0] == '/' || dirPathOrNull == nullptr)
            ? pathname
            : ComposeDirfdPath(dirPathOrNull, pathname, joined, sizeof(joined));
    size_t subOff = 0;
    if (!IsSelfProcPathPrefix(effective, selfPid, &subOff)) return false;
    if (std::strncmp(effective + subOff, "fd/", 3) != 0) return false;
    return ParseNonNegativeFdDigits(effective + subOff + 3, outFd);
}

/**
 * @brief 判断已解析路径是否指向任意进程的 `/proc/<self|thread-self|pid>/fd/<N>`。
 * @param effectivePath 已解析的完整路径。
 * @return 命中返回 true。
 */
inline bool IsAnyProcFdTargetQuery(const char *effectivePath) {
    if (!effectivePath) return false;
    constexpr char kProcPrefix[] = "/proc/";
    constexpr size_t kProcPrefixLen = sizeof(kProcPrefix) - 1;
    if (std::strncmp(effectivePath, kProcPrefix, kProcPrefixLen) != 0) return false;

    const char *p = effectivePath + kProcPrefixLen;
    if (std::strncmp(p, "self/fd/", 8) == 0) {
        p += 8;
    } else if (std::strncmp(p, "thread-self/fd/", 15) == 0) {
        p += 15;
    } else {
        if (*p < '0' || *p > '9') return false;
        while (*p >= '0' && *p <= '9') ++p;
        if (std::strncmp(p, "/fd/", 4) != 0) return false;
        p += 4;
    }
    int dummy = -1;
    return ParseNonNegativeFdDigits(p, &dummy);
}

/**
 * @brief 从 `/proc/.../task/<tid>/...` 路径提取十进制线程 TID。
 * @param sourcePath 路径字符串（可为 nullptr）。
 * @param outTid 输出提取出的 TID（未命中时为 0）。
 * @return 成功提取到非空数字 TID 返回 true。
 */
inline bool ExtractTaskTid(const char *sourcePath, uint32_t *outTid) {
    if (outTid) *outTid = 0;
    if (!sourcePath) return false;
    const char *taskPos = std::strstr(sourcePath, "/task/");
    if (!taskPos) return false;
    const char *p = taskPos + 6;
    if (*p < '0' || *p > '9') return false;
    uint32_t tidVal = 0;
    while (*p >= '0' && *p <= '9') {
        tidVal = tidVal * 10U + static_cast<uint32_t>(*p - '0');
        ++p;
    }
    if (outTid) *outTid = tidVal;
    return true;
}

/**
 * @brief 基于进程种子与 TID 生成稳定的中性线程名（严格 `<= 15` 字节 + NUL）。
 * @param processSeed 进程级随机种子（0 时自动回退到非零常量）。
 * @param tidVal 线程 TID。
 * @param workerOnly true 时仅生成 worker 类命名（排除 `AsyncTask #` 与 `Binder:`，供看门狗使用）。
 * @param out 输出缓冲区（长度至少 16）。
 * @param outSize 输出缓冲区大小。
 * @return 写入字符数（不含末尾 '\0'）。
 */
inline size_t BuildNeutralThreadNameForTid(
    uint32_t processSeed, uint32_t tidVal, bool workerOnly, char *out, size_t outSize) {
    if (out == nullptr || outSize < 16) return 0;
    const uint32_t seed = processSeed != 0 ? processSeed : 0x9E3779B9U;

    uint32_t h = seed ^ (tidVal * 0x85EBCA6BU);
    h ^= h >> 16;
    h *= 0x7FEB352DU;
    h ^= h >> 15;

    const uint32_t pattern = workerOnly ? (h % 3U) : (h % 5U);
    int written = 0;
    if (workerOnly) {
        switch (pattern) {
            case 0:
                written = std::snprintf(out, outSize, "Thread-%u", 1000U + ((h >> 4) % 9000U));
                break;
            case 1:
                written = std::snprintf(out, outSize, "pool-%u-t-%u",
                                        1U + ((h >> 4) % 32U), 1U + ((h >> 12) % 9U));
                break;
            default:
                written = std::snprintf(out, outSize, "worker-%u", 1000U + ((h >> 4) % 9000U));
                break;
        }
    } else {
        switch (pattern) {
            case 0:
                written = std::snprintf(out, outSize, "Thread-%u", 1000U + ((h >> 4) % 9000U));
                break;
            case 1:
                written = std::snprintf(out, outSize, "pool-%u-t-%u",
                                        1U + ((h >> 4) % 32U), 1U + ((h >> 12) % 9U));
                break;
            case 2:
                written = std::snprintf(out, outSize, "AsyncTask #%u", 1U + ((h >> 4) % 64U));
                break;
            case 3:
                written = std::snprintf(out, outSize, "worker-%u", 1000U + ((h >> 4) % 9000U));
                break;
            default:
                written = std::snprintf(out, outSize, "Binder:%u_%u",
                                        100U + ((h >> 4) % 900U), 1U + ((h >> 16) % 9U));
                break;
        }
    }
    if (written <= 0) {
        std::memcpy(out, "Thread-1", 9);
        return 8;
    }
    const size_t len = static_cast<size_t>(written);
    if (len >= outSize) {
        out[outSize - 1] = '\0';
        return outSize - 1;
    }
    return len;
}

/**
 * @brief 归一化 `/proc/<pid>/status` 中的调试附加痕迹（`TracerPid`）。
 * @param line 行缓冲区（可写）。
 * @param len 当前行长度。
 * @param cap 行缓冲区总容量。
 * @return 调整后的行长。
 */
inline size_t NormalizeProcTextLine(char *line, size_t len, size_t cap) {
    static constexpr auto kPrefix = MakeObf<0x17>("TracerPid:");
    static constexpr auto kReplacement = MakeObf<0x29>("TracerPid:\t0\n");
    constexpr size_t kPrefixLen = sizeof(kPrefix.data);
    constexpr size_t kReplacementLen = sizeof(kReplacement.data);
    if (!line || len < kPrefixLen || cap < kReplacementLen) return len;

    char prefixBuf[kPrefixLen + 1]{};
    kPrefix.Decode(prefixBuf);
    if (std::strncmp(line, prefixBuf, kPrefixLen) != 0) return len;

    char replacementBuf[kReplacementLen + 1]{};
    kReplacement.Decode(replacementBuf);
    std::memcpy(line, replacementBuf, kReplacementLen);
    return kReplacementLen;
}

/**
 * @brief 使用预先生成的中性线程名把 `/proc/<pid>/task/<tid>/stat` 行内的 `(comm)` 改写。
 * @param neutral 中性线程名。
 * @param neutralLen 中性线程名长度。
 * @param line 行缓冲，原地修改。
 * @param len 原始长度。
 * @param cap 行缓冲区容量。
 * @param outReplaced 可选，输出是否成功定位并替换了 `(comm)`。
 * @return 改写后的长度；无法安全改写时返回原长度。
 */
inline size_t NeutralizeTaskStatCommWithName(
    const char *neutral,
    size_t neutralLen,
    char *line,
    size_t len,
    size_t cap,
    bool *outReplaced = nullptr) {
    if (outReplaced) *outReplaced = false;
    if (!neutral || neutralLen == 0 || !line || len == 0) return len;
    char *open = static_cast<char *>(std::memchr(line, '(', len));
    if (open == nullptr) return len;
    char *close = nullptr;
    for (size_t i = len; i > 0; --i) {
        if (line[i - 1] == ')') {
            close = line + i - 1;
            break;
        }
    }
    if (close == nullptr || close <= open) return len;

    const size_t prefixLen = static_cast<size_t>(open - line) + 1;
    const size_t suffixLen = len - static_cast<size_t>(close - line);
    const size_t newLen = prefixLen + neutralLen + suffixLen;
    if (newLen > cap || newLen >= 2048) return len;

    char rebuilt[2048];
    std::memcpy(rebuilt, line, prefixLen);
    std::memcpy(rebuilt + prefixLen, neutral, neutralLen);
    std::memcpy(rebuilt + prefixLen + neutralLen, close, suffixLen);
    std::memcpy(line, rebuilt, newLen);
    if (outReplaced) *outReplaced = true;
    return newLen;
}

/**
 * @brief 使用预先生成的中性线程名把 `/proc/<pid>/task/<tid>/status` 的 `Name:` 行改写。
 * @param neutral 中性线程名。
 * @param neutralLen 中性线程名长度。
 * @param line 行缓冲，原地修改。
 * @param len 原始长度。
 * @param cap 行缓冲区容量。
 * @param outReplaced 可选，输出是否命中并改写了 `Name:` 行（避免等长替换时被误判为未命中）。
 * @return 改写后的长度；未命中 `Name:` 时返回原长度。
 */
inline size_t NeutralizeTaskStatusNameWithName(
    const char *neutral,
    size_t neutralLen,
    char *line,
    size_t len,
    size_t cap,
    bool *outReplaced = nullptr) {
    if (outReplaced) *outReplaced = false;
    static constexpr char kPrefix[] = "Name:";
    constexpr size_t kPrefixLen = sizeof(kPrefix) - 1;
    if (!neutral || neutralLen == 0 || !line || len < kPrefixLen) return len;
    if (std::strncmp(line, kPrefix, kPrefixLen) != 0) return len;

    const size_t newLen = kPrefixLen + 1 + neutralLen + 1;
    if (newLen > cap || newLen >= 128) return len;

    char rebuilt[128];
    std::memcpy(rebuilt, kPrefix, kPrefixLen);
    rebuilt[kPrefixLen] = '\t';
    std::memcpy(rebuilt + kPrefixLen + 1, neutral, neutralLen);
    rebuilt[kPrefixLen + 1 + neutralLen] = '\n';
    std::memcpy(line, rebuilt, newLen);
    if (outReplaced) *outReplaced = true;
    return newLen;
}

/**
 * @brief 按 `/proc` 伪文件分隔语义清洗字节流（区分 `'\0'` 与 `'\n'` 记录）。
 *
 * `/environ` 与 `/cmdline` 以 `'\0'` 分隔记录：使用 32KB 记录缓冲按 NUL 逐条过滤，
 * 对超出缓冲上限的极罕见长记录保留 32B 尾部重叠并传播 `overflowSkip`，防止敏感词跨块撕裂或破坏 NUL 分隔；
 * 其余伪文件按 `'\n'` 逐行过滤并处理 `/comm`、`task/<tid>/stat` 与 `task/<tid>/status`。
 *
 * @tparam ReadFn 读取回调 `ssize_t(void *buf, size_t count)`。
 * @tparam WriteFn 写出回调 `void(const void *buf, size_t count)`。
 * @param sourcePath 原始 `/proc` 路径。
 * @param neutralComm 已生成的中性线程名（不含 '\n'）。
 * @param neutralCommLen 中性线程名长度。
 * @param readFn 源字节读取回调。
 * @param writeFn 清洗结果写出回调。
 */
template <typename ReadFn, typename WriteFn>
inline void SanitizeProcStream(
    const char *sourcePath,
    const char *neutralComm,
    size_t neutralCommLen,
    ReadFn readFn,
    WriteFn writeFn) {
    const bool isNulDelimited = IsNulDelimitedProcFile(sourcePath);
    const bool isThreadComm = sourcePath != nullptr && EndsWithIgnoreCase(sourcePath, "/comm");
    const bool isTaskStat = IsTaskLeafPath(sourcePath, "/stat");
    const bool isTaskStatus = IsTaskLeafPath(sourcePath, "/status");

    constexpr size_t kTailOverlap = 32;
    char readBuf[2048];
    char lineBuf[32768];
    size_t lineLen = 0;

    if (isNulDelimited) {
        bool overflowSkip = false;
        bool emittedPartial = false;
        while (true) {
            const long n = static_cast<long>(readFn(readBuf, sizeof(readBuf)));
            if (n <= 0) break;
            for (long i = 0; i < n; ++i) {
                const char ch = readBuf[i];
                if (ch == '\0') {
                    if (overflowSkip) {
                        // 若此前已溢出写出过干净前缀，则须补齐 1 字节 '\0' 维持后续记录 NUL 分隔；
                        // 若整条记录因首段命中而从未写出任何字节，则不输出多余 '\0'。
                        if (emittedPartial) {
                            const char nul = '\0';
                            writeFn(&nul, 1);
                        }
                        overflowSkip = false;
                        emittedPartial = false;
                        lineLen = 0;
                        continue;
                    }
                    if (lineLen < sizeof(lineBuf)) lineBuf[lineLen++] = '\0';
                    const size_t textLen = lineLen > 0 ? lineLen - 1 : 0;
                    if (!ShouldHideText(lineBuf, textLen)) {
                        writeFn(lineBuf, lineLen);
                    } else if (emittedPartial) {
                        const char nul = '\0';
                        writeFn(&nul, 1);
                    }
                    emittedPartial = false;
                    lineLen = 0;
                } else if (!overflowSkip) {
                    if (lineLen < sizeof(lineBuf) - 1) {
                        lineBuf[lineLen++] = ch;
                    } else {
                        // 超出 32KB 缓冲时保留 32B 尾部重叠，避免跨缓冲边界的敏感词被切半放行。
                        if (ShouldHideText(lineBuf, lineLen)) {
                            overflowSkip = true;
                            lineLen = 0;
                        } else {
                            const size_t emitLen = lineLen - kTailOverlap;
                            writeFn(lineBuf, emitLen);
                            emittedPartial = true;
                            std::memmove(lineBuf, lineBuf + emitLen, kTailOverlap);
                            lineLen = kTailOverlap;
                            lineBuf[lineLen++] = ch;
                        }
                    }
                }
            }
        }
        if (!overflowSkip && lineLen > 0) {
            if (!ShouldHideText(lineBuf, lineLen)) {
                writeFn(lineBuf, lineLen);
            }
        }
        return;
    }

    auto emitLine = [&](char *buf, size_t n) {
        if (!ShouldHideText(buf, n)) {
            writeFn(buf, n);
            return;
        }
        const char *safeComm = (neutralComm != nullptr && neutralCommLen > 0) ? neutralComm : "Thread-1";
        const size_t safeCommLen = (neutralComm != nullptr && neutralCommLen > 0) ? neutralCommLen : 8U;
        if (isThreadComm) {
            char commOut[32];
            const size_t copyLen = safeCommLen < sizeof(commOut) - 1 ? safeCommLen : sizeof(commOut) - 1;
            std::memcpy(commOut, safeComm, copyLen);
            commOut[copyLen] = '\n';
            writeFn(commOut, copyLen + 1);
            return;
        }
        if (isTaskStat) {
            bool replacedStat = false;
            n = NeutralizeTaskStatCommWithName(
                safeComm, safeCommLen, buf, n, sizeof(lineBuf), &replacedStat);
            if (replacedStat) writeFn(buf, n);
            return;
        }
        if (isTaskStatus) {
            bool replacedName = false;
            const size_t adjusted = NeutralizeTaskStatusNameWithName(
                safeComm, safeCommLen, buf, n, sizeof(lineBuf), &replacedName);
            if (replacedName) writeFn(buf, adjusted);
        }
    };

    bool lineOverflowSkip = false;
    bool lineEmittedPartial = false;
    while (true) {
        const long n = static_cast<long>(readFn(readBuf, sizeof(readBuf)));
        if (n <= 0) break;
        for (long i = 0; i < n; ++i) {
            const char ch = readBuf[i];
            if (ch == '\n') {
                if (lineOverflowSkip) {
                    if (lineEmittedPartial) {
                        const char nl = '\n';
                        writeFn(&nl, 1);
                    }
                    lineOverflowSkip = false;
                    lineEmittedPartial = false;
                    lineLen = 0;
                    continue;
                }
                if (lineLen < sizeof(lineBuf) - 1) lineBuf[lineLen++] = '\n';
                lineLen = NormalizeProcTextLine(lineBuf, lineLen, sizeof(lineBuf));
                if (lineEmittedPartial) {
                    if (!ShouldHideText(lineBuf, lineLen)) {
                        writeFn(lineBuf, lineLen);
                    } else {
                        const char nl = '\n';
                        writeFn(&nl, 1);
                    }
                } else {
                    emitLine(lineBuf, lineLen);
                }
                lineEmittedPartial = false;
                lineLen = 0;
            } else if (!lineOverflowSkip) {
                if (lineLen < sizeof(lineBuf) - 1) {
                    lineBuf[lineLen++] = ch;
                } else {
                    if (ShouldHideText(lineBuf, lineLen)) {
                        lineOverflowSkip = true;
                        lineLen = 0;
                    } else {
                        const size_t emitLen = lineLen - kTailOverlap;
                        writeFn(lineBuf, emitLen);
                        lineEmittedPartial = true;
                        std::memmove(lineBuf, lineBuf + emitLen, kTailOverlap);
                        lineLen = kTailOverlap;
                        lineBuf[lineLen++] = ch;
                    }
                }
            }
        }
    }
    if (!lineOverflowSkip && lineLen > 0) {
        lineLen = NormalizeProcTextLine(lineBuf, lineLen, sizeof(lineBuf));
        if (lineEmittedPartial) {
            if (!ShouldHideText(lineBuf, lineLen)) {
                writeFn(lineBuf, lineLen);
            }
        } else {
            emitLine(lineBuf, lineLen);
        }
    }
}

/**
 * @brief 判断 `open`/`openat` 标志位是否要求读取第 3/4 个可变参数 `mode`。
 *
 * Linux 上 `O_TMPFILE` 包含 `O_DIRECTORY` 比特；必须使用 `(flags & O_TMPFILE) == O_TMPFILE`
 * 而非按位与，避免普通 `O_DIRECTORY` 调用误触发 `va_arg` 未定义行为。
 *
 * @param flags `open`/`openat` 标志位。
 * @return 需要读取 `mode` 参数返回 true。
 */
inline bool NeedsOpenModeArg(int flags) {
#ifdef O_TMPFILE
    return (flags & O_CREAT) != 0 || (flags & O_TMPFILE) == O_TMPFILE;
#else
    return (flags & O_CREAT) != 0;
#endif
}

/**
 * @brief 将 `getdents64` 的 `size_t count` 安全夹紧至内核批缓冲区大小，消除 `uint32_t` 截断绕过。
 * @param count 调用方请求的缓冲区字节数。
 * @param batchMax 内部批缓冲最大字节数（例如 `4096`）。
 * @return 夹紧后的正整数读取长度（`<= batchMax`）。
 */
inline unsigned int ClampGetdentsCount(size_t count, size_t batchMax) {
    const size_t clamped = count < batchMax ? count : batchMax;
    return static_cast<unsigned int>(clamped);
}

/** @brief Linux `getdents64` 返回的目录项布局（AArch64 / x86_64 通用，无对齐填充）。 */
struct __attribute__((packed)) LinuxDirent64 {
    uint64_t d_ino;
    int64_t d_off;
    unsigned short d_reclen;
    unsigned char d_type;
    char d_name[];
};

constexpr size_t kDirent64HeaderSize = 19;
constexpr size_t kDirentFilterBatchSize = 4096;

/**
 * @brief 纯目录项批过滤核心：按特征词剔除敏感条目，并通过回调过滤 `/fd` 与 `/task` 目录项。
 * @tparam FdHideFn `/fd` 目录项判定回调 `bool(const char *dirPath, const char *name)`。
 * @tparam TaskHideFn `/task` 目录项判定回调 `bool(const char *dirPath, const char *name)`。
 * @param dirPath 目录路径（可为 nullptr）。
 * @param src 原始目录项批缓冲区。
 * @param len 原始批长度。
 * @param dst 输出压缩缓冲区（允许与调用方目标缓冲相同）。
 * @param fdHideFn `/fd` 隐藏判定回调。
 * @param taskHideFn `/task` 隐藏判定回调。
 * @return 保留字节数。
 */
template <typename FdHideFn, typename TaskHideFn>
inline size_t FilterDirentBatchCore(
    const char *dirPath,
    const uint8_t *src,
    size_t len,
    uint8_t *dst,
    FdHideFn fdHideFn,
    TaskHideFn taskHideFn) {
    if (!src || !dst) return 0;
    // 剥离目录路径末尾多余斜杠（保留 "/" 本身），确保 "/proc/<pid>/fd/" 也能命中 /fd 与 /task 过滤。
    char normalizedDir[512]{};
    const char *effectiveDir = dirPath;
    if (dirPath != nullptr) {
        size_t dirLen = std::strlen(dirPath);
        if (dirLen > 1 && dirPath[dirLen - 1] == '/') {
            while (dirLen > 1 && dirPath[dirLen - 1] == '/') --dirLen;
            if (dirLen < sizeof(normalizedDir)) {
                std::memcpy(normalizedDir, dirPath, dirLen);
                normalizedDir[dirLen] = '\0';
                effectiveDir = normalizedDir;
            }
        }
    }
    const bool fdDir = effectiveDir && EndsWithIgnoreCase(effectiveDir, "/fd");
    const bool taskDir = effectiveDir && EndsWithIgnoreCase(effectiveDir, "/task");
    size_t readPos = 0;
    size_t writePos = 0;
    while (readPos + kDirent64HeaderSize <= len) {
        const auto *entry = reinterpret_cast<const LinuxDirent64 *>(src + readPos);
        if (entry->d_reclen < kDirent64HeaderSize + 1 || readPos + entry->d_reclen > len) break;

        const size_t nameMax = static_cast<size_t>(entry->d_reclen) - kDirent64HeaderSize;
        const char *name = reinterpret_cast<const char *>(src + readPos + kDirent64HeaderSize);
        size_t nameLen = 0;
        while (nameLen < nameMax && name[nameLen] != '\0') ++nameLen;

        bool keep = !ShouldHideText(name, nameLen);
        if (keep && fdDir && nameLen < nameMax) {
            if (fdHideFn(effectiveDir, name)) keep = false;
        } else if (keep && taskDir && nameLen < nameMax) {
            if (taskHideFn(effectiveDir, name)) keep = false;
        }
        if (keep) {
            if (dst + writePos != src + readPos) {
                std::memmove(dst + writePos, src + readPos, entry->d_reclen);
            }
            writePos += entry->d_reclen;
        }
        readPos += entry->d_reclen;
    }
    return writePos;
}

/**
 * @brief 将 `fopen` 模式串解析为 `openat` 标志位及只读标识。
 * @param mode `fopen` 模式字符串（如 `"r"`, `"rb"`, `"r+"`, `"we"`, `"ax"`）。
 * @param outFlags 输出 `O_*` 标志组合。
 * @param outIsReadOnly 可选，仅当纯只读模式（`r` 且无 `+`）时置为 true。
 * @return 模式合法返回 true，空串或未知首字符返回 false。
 */
inline bool FopenModeToFlags(const char *mode, int *outFlags, bool *outIsReadOnly = nullptr) {
    if (!mode || mode[0] == '\0' || !outFlags) return false;
    int base = 0;
    bool isRead = false;
    bool isWrite = false;
    switch (mode[0]) {
        case 'r':
            base = O_RDONLY;
            isRead = true;
            break;
        case 'w':
            base = O_WRONLY | O_CREAT | O_TRUNC;
            isWrite = true;
            break;
        case 'a':
            base = O_WRONLY | O_CREAT | O_APPEND;
            break;
        default:
            return false;
    }

    bool hasPlus = false;
    int extra = 0;
    for (size_t i = 1; mode[i] != '\0'; ++i) {
        switch (mode[i]) {
            case '+':
                hasPlus = true;
                break;
            case 'e':
                extra |= O_CLOEXEC;
                break;
            case 'x':
                if (isWrite) extra |= O_EXCL;
                break;
            case 'b':
            case 't':
            case 'm':
            case 'c':
                break;
            default:
                return false;
        }
    }
    if (hasPlus) {
        base = (base & ~O_ACCMODE) | O_RDWR;
    }
    *outFlags = base | extra;
    if (outIsReadOnly) *outIsReadOnly = (isRead && !hasPlus);
    return true;
}

/**
 * @brief 按动态系统页大小（4KB / 16KB 等）向上/向下对齐虚拟地址区间。
 * @param lo 区间起始地址。
 * @param hi 区间结束地址（须大于 `lo`）。
 * @param pageSize 2 的幂页大小（至少 4096）。
 * @param outStart 输出向下对齐后的页起始地址。
 * @param outEnd 输出向上对齐后的页结束地址。
 * @return 参数合法返回 true。
 */
inline bool AlignPageRange(
    uintptr_t lo, uintptr_t hi, size_t pageSize, uintptr_t *outStart, uintptr_t *outEnd) {
    if (!outStart || !outEnd || lo >= hi || pageSize < 4096U || (pageSize & (pageSize - 1U)) != 0) {
        return false;
    }
    const uintptr_t mask = static_cast<uintptr_t>(pageSize - 1U);
    if (hi > UINTPTR_MAX - mask) return false;
    *outStart = lo & ~mask;
    *outEnd = (hi + mask) & ~mask;
    return true;
}

/** @brief 已修补 `svc #0` 站点记录，用于将内存读取结果还原成补丁前的原始指令。 */
struct InlinePatchedSite {
    uintptr_t addr;
    uint32_t origInsn;
};

/**
 * @brief 把按文件偏移读到的缓冲区中、被补丁覆盖的代码段字节还原为原始 `svc #0`。
 * @param buf 读取结果缓冲区。
 * @param fileOffset 本次读取起始虚拟地址/文件偏移。
 * @param len 实际读取字节数。
 * @param sites 已修补站点数组。
 * @param siteCount 有效站点数量。
 */
inline void RewritePatchedBytesInBuffer(
    uint8_t *buf, uint64_t fileOffset, size_t len,
    const InlinePatchedSite *sites, size_t siteCount) {
    if (!buf || len == 0 || !sites || siteCount == 0) return;
    for (size_t si = 0; si < siteCount; ++si) {
        const uint64_t siteAddr = sites[si].addr;
        const uint32_t origInsn = sites[si].origInsn;
        for (size_t byteIdx = 0; byteIdx < 4; ++byteIdx) {
            const uint64_t addr = siteAddr + byteIdx;
            if (addr < fileOffset) continue;
            const uint64_t delta = addr - fileOffset;
            if (delta >= len) continue;
            buf[delta] = static_cast<uint8_t>((origInsn >> (byteIdx * 8U)) & 0xFFU);
        }
    }
}

/**
 * @brief 解析 `persist.sys.wxh.jni` 位掩码字符串，保持 `0..7` 向后兼容语义。
 * @param buf 属性值字符串（可为 nullptr）。
 * @param len 有效字符长度。
 * @return 合法 `0..7` 值；空串、含非数字字符或越界值一律回落为默认 `7`。
 */
inline int ParseJniHookMask(const char *buf, int len) {
    if (buf == nullptr || len <= 0) return 7;
    int actualLen = len;
    while (actualLen > 0 &&
           (buf[actualLen - 1] == '\0' || buf[actualLen - 1] == '\n' ||
            buf[actualLen - 1] == '\r' || buf[actualLen - 1] == ' ')) {
        --actualLen;
    }
    if (actualLen <= 0) return 7;
    int v = 0;
    for (int i = 0; i < actualLen; ++i) {
        if (buf[i] < '0' || buf[i] > '9') return 7;
        v = v * 10 + (buf[i] - '0');
        if (v > 7) return 7;
    }
    return v;
}

/**
 * @brief 解析细粒度 JNI 功能开关位掩码（`persist.sys.wxh.jni_feat`，支持十进制与 `0x` 十六进制）。
 * @param buf 属性值字符串（可为 nullptr）。
 * @param len 有效长度。
 * @return 解析后的功能掩码；空串或非法格式回落为 `0xFFU`（全开）。
 */
inline uint32_t ParseJniFeatureMask(const char *buf, int len) {
    if (buf == nullptr || len <= 0) return 0xFFU;
    int actualLen = len;
    while (actualLen > 0 &&
           (buf[actualLen - 1] == '\0' || buf[actualLen - 1] == '\n' ||
            buf[actualLen - 1] == '\r' || buf[actualLen - 1] == ' ')) {
        --actualLen;
    }
    if (actualLen <= 0) return 0xFFU;

    int start = 0;
    uint32_t base = 10U;
    if (actualLen > 2 && buf[0] == '0' && (buf[1] == 'x' || buf[1] == 'X')) {
        start = 2;
        base = 16U;
    }
    uint32_t v = 0;
    for (int i = start; i < actualLen; ++i) {
        const char c = buf[i];
        uint32_t d = 0;
        if (c >= '0' && c <= '9') d = static_cast<uint32_t>(c - '0');
        else if (base == 16U && c >= 'a' && c <= 'f') d = static_cast<uint32_t>(c - 'a' + 10);
        else if (base == 16U && c >= 'A' && c <= 'F') d = static_cast<uint32_t>(c - 'A' + 10);
        else return 0xFFU;
        v = v * base + d;
    }
    return v;
}

/**
 * @brief 判断进程名是否匹配目标包名（及可选子进程冒号后缀）。
 * @param niceName 当前进程名。
 * @param pkg 目标包名。
 * @param allowSubprocess 是否允许 `<pkg>:<subproc>` 形式。
 * @return 匹配返回 true。
 */
inline bool MatchesProcess(const char *niceName, const char *pkg, bool allowSubprocess) {
    if (!niceName || !pkg) return false;
    const size_t len = std::strlen(pkg);
    if (len == 0) return false;
    if (std::strncmp(niceName, pkg, len) != 0) return false;
    if (niceName[len] == '\0') return true;
    return allowSubprocess && niceName[len] == ':';
}

/**
 * @brief 校验自定义作用域包名是否满足合法 Android 包名格式。
 *
 * 要求：长度 `3..128` 字节，至少包含一个点号分隔符，各段非空且以 ASCII 字母开头，
 * 仅允许字母、数字、下划线与点号；拒绝通配符、路径字符或空白，防止错误配置导致全局注入。
 *
 * @param pkg 待校验包名缓冲区。
 * @param len 包名字节长度。
 * @return 合法返回 true，否则返回 false。
 */
inline bool IsValidScopePackageName(const char *pkg, size_t len) {
    if (!pkg || len < 3U || len > 128U) return false;
    bool hasDot = false;
    bool segmentStart = true;
    for (size_t i = 0; i < len; ++i) {
        const char c = pkg[i];
        if (c == '.') {
            if (segmentStart) return false;
            hasDot = true;
            segmentStart = true;
            continue;
        }
        if (segmentStart) {
            if (!IsAsciiAlpha(c)) return false;
            segmentStart = false;
        } else {
            if (!IsAsciiAlnum(c) && c != '_') return false;
        }
    }
    return hasDot && !segmentStart;
}

/**
 * @brief 解析 `scope.list` 文本内容并判断当前进程名是否命中任意合法自定义作用域包名。
 *
 * 规则：按行切分（兼容 LF/CRLF），自动裁剪首尾空白并忽略空行与 `#` 注释行；
 * 仅对通过 `IsValidScopePackageName` 校验的条目按主进程及 `:subprocess` 子进程匹配。
 *
 * @param niceName 当前 App 进程名（来自 `AppSpecializeArgs::nice_name`）。
 * @param scopeBuf `scope.list` 原始 UTF-8 字节缓冲区。
 * @param scopeLen 缓冲区字节长度。
 * @return 命中任意合法包名返回 true，否则返回 false。
 */
inline bool MatchesScopeListText(const char *niceName, const char *scopeBuf, size_t scopeLen) {
    if (!niceName || niceName[0] == '\0' || !scopeBuf || scopeLen == 0U) return false;
    size_t pos = 0U;
    while (pos < scopeLen) {
        size_t lineEnd = pos;
        while (lineEnd < scopeLen && scopeBuf[lineEnd] != '\n' && scopeBuf[lineEnd] != '\0') {
            ++lineEnd;
        }
        size_t start = pos;
        size_t end = lineEnd;
        while (start < end && (scopeBuf[start] == ' ' || scopeBuf[start] == '\t' || scopeBuf[start] == '\r')) {
            ++start;
        }
        while (end > start && (scopeBuf[end - 1U] == ' ' || scopeBuf[end - 1U] == '\t' || scopeBuf[end - 1U] == '\r')) {
            --end;
        }
        const size_t trimmedLen = end - start;
        if (trimmedLen > 0U && scopeBuf[start] != '#' && IsValidScopePackageName(scopeBuf + start, trimmedLen)) {
            char pkgBuf[129]{};
            std::memcpy(pkgBuf, scopeBuf + start, trimmedLen);
            pkgBuf[trimmedLen] = '\0';
            if (MatchesProcess(niceName, pkgBuf, true)) {
                return true;
            }
        }
        pos = (lineEnd < scopeLen) ? (lineEnd + 1U) : scopeLen;
    }
    return false;
}

/**
 * @brief 判断 JNI 方法签名返回值是否为字符串数组或集合（用于校验 `getDexPaths`/`getEnabledListenerPackages`）。
 * @param sig JNI 方法签名。
 * @return 返回值为 `[Ljava/lang/String;`、`Ljava/util/List;`、`Ljava/util/Set;` 或 `Ljava/util/Collection;` 返回 true。
 */
inline bool HasStringCollectionReturnSig(const char *sig) {
    if (!sig) return false;
    const char *rparen = std::strchr(sig, ')');
    if (!rparen) return false;
    const char *ret = rparen + 1;
    return std::strcmp(ret, "[Ljava/lang/String;") == 0 ||
           std::strcmp(ret, "Ljava/util/List;") == 0 ||
           std::strcmp(ret, "Ljava/util/Set;") == 0 ||
           std::strcmp(ret, "Ljava/util/Collection;") == 0;
}

/**
 * @brief 判断 `getEnabledListenerPackages` 签名是否满足“无参或单 `Context` 参数 + 字符串集合返回值”。
 *
 * 将参数上限锁定在 0..1 个（远小于 AArch64 链式跳板寄存器变参上限 5），防止多栈参方法进入后置过滤分支。
 *
 * @param sig JNI 方法签名。
 * @return 参数与返回值签名均合法返回 true。
 */
inline bool HasEnabledListenersSignature(const char *sig) {
    if (!sig) return false;
    const bool validParams =
        (std::strncmp(sig, "()", 2) == 0) ||
        (std::strncmp(sig, "(Landroid/content/Context;)", 27) == 0);
    return validParams && HasStringCollectionReturnSig(sig);
}

/** @brief 可执行 VMA 地址区间 `[start, end)`。 */
struct ExecRange {
    uintptr_t start;
    uintptr_t end;
};

/** @brief Android Bionic `[anon:cfi shadow]` 常量（256KB 粒度、2B 槽位、`1` 非检查标记）。 */
constexpr uint32_t kCfiShadowAlignBits = 18U;
constexpr uintptr_t kCfiShadowGranuleSize = uintptr_t{1} << kCfiShadowAlignBits;
constexpr size_t kCfiShadowEntrySize = sizeof(uint16_t);
constexpr uint16_t kCfiUncheckedShadow = 1U;
constexpr uint16_t kCfiInvalidShadow = 0U;

/**
 * @brief 剥离 AArch64 PAC/TBI 指针顶部标记位（保留低 56 位虚拟地址）。
 * @param pc 原始返回地址。
 * @return 规范化后的虚拟地址。
 */
inline uintptr_t StripArm64Tag(uintptr_t pc) {
    return pc & 0x00FFFFFFFFFFFFFFULL;
}

/**
 * @brief 判断 `/proc/self/maps` 行尾路径标签是否为精确的 `[anon:cfi shadow]`。
 * @param suffix 行尾切片（跳过 inode 与前导空白后的字符串）。
 * @return 精确匹配 `[anon:cfi shadow]`（允许尾部换行或空白）返回 true。
 */
inline bool IsCfiShadowMapsTag(const char *suffix) {
    if (suffix == nullptr) return false;
    static constexpr auto kObfCfiTag = MakeObf<0x59>("[anon:cfi shadow]");
    static char tagBuf[sizeof(kObfCfiTag.data) + 1]{};
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() { kObfCfiTag.Decode(tagBuf); });
    static constexpr size_t kTagLen = sizeof(kObfCfiTag.data);
    if (std::strncmp(suffix, tagBuf, kTagLen) != 0) return false;
    const char tail = suffix[kTagLen];
    return tail == '\0' || tail == '\n' || tail == '\r' || tail == ' ' || tail == '\t';
}

/**
 * @brief 计算指定代码段 `[codeStart, codeEnd)` 在 `[anon:cfi shadow]` 区域中对应的写入字节区间。
 *
 * Bionic `__cfi_slowpath` 以 `(StripTag(target) >> 18) * 2` 索引 `[anon:cfi shadow]` 中的 16 位槽位；
 * 若目标地址所属影子页未由 `linker64` 登记（处于 `PROT_NONE` 状态），跨 DSO CFI 间接调用会直接触发 `SIGSEGV (SEGV_ACCERR)`。
 * 本函数计算需写入 `kCfiUncheckedShadow (1)` 的 `[outWriteStart, outWriteEnd)` 字节边界并做越界保护。
 *
 * @param shadowBase `[anon:cfi shadow]` 映射基址（对应虚拟地址 `0`）。
 * @param shadowEnd 覆盖目标槽位的 `[anon:cfi shadow]` 连续映射结束地址。
 * @param codeStart 待登记可执行段起始地址。
 * @param codeEnd 待登记可执行段结束地址（须大于 `codeStart`）。
 * @param outWriteStart 输出待写入影子内存的起始地址（2 字节对齐）。
 * @param outWriteEnd 输出待写入影子内存的结束地址（2 字节对齐）。
 * @return 参数合法且影子区间完整落在 `[shadowBase, shadowEnd)` 内返回 true。
 */
inline bool ComputeCfiShadowWriteSpan(
    uintptr_t shadowBase,
    uintptr_t shadowEnd,
    uintptr_t codeStart,
    uintptr_t codeEnd,
    uintptr_t *outWriteStart,
    uintptr_t *outWriteEnd) {
    if (outWriteStart == nullptr || outWriteEnd == nullptr) return false;
    if (shadowBase == 0 || shadowEnd <= shadowBase) return false;
    if (codeEnd <= codeStart) return false;

    const uintptr_t cleanStart = StripArm64Tag(codeStart);
    const uintptr_t cleanLast = StripArm64Tag(codeEnd - 1U);
    if (cleanLast < cleanStart) return false;

    const uintptr_t firstGranule = cleanStart >> kCfiShadowAlignBits;
    const uintptr_t lastGranule = cleanLast >> kCfiShadowAlignBits;
    const uintptr_t maxBytes = shadowEnd - shadowBase;
    if (firstGranule > maxBytes / kCfiShadowEntrySize) return false;
    if (lastGranule + 1U > maxBytes / kCfiShadowEntrySize) return false;

    const uintptr_t startOff = firstGranule * kCfiShadowEntrySize;
    const uintptr_t endOff = (lastGranule + 1U) * kCfiShadowEntrySize;
    if (endOff <= startOff) return false;

    *outWriteStart = shadowBase + startOff;
    *outWriteEnd = shadowBase + endOff;
    return true;
}

/**
 * @brief 判断规范化返回地址是否落入任一 `libwechatnormsg.so` 可执行 VMA 区间。
 * @param callerPc 调用方返回地址。
 * @param ranges 可执行区间数组。
 * @param count 区间数量。
 * @return 命中任意区间返回 true。
 */
inline bool IsNormsgRangeMatch(uintptr_t callerPc, const ExecRange *ranges, size_t count) {
    const uintptr_t pc = StripArm64Tag(callerPc);
    if (pc == 0 || !ranges || count == 0) return false;
    for (size_t i = 0; i < count; ++i) {
        if (pc >= ranges[i].start && pc < ranges[i].end) return true;
    }
    return false;
}

/**
 * @brief 判断字段名与签名是否同时命中 Xposed 回调表静态字段（线程安全 `pthread_once` 预解码）。
 * @param name 字段名。
 * @param sig JNI 签名。
 * @return 命中返回 true。
 */
inline bool IsBlockedXposedField(const char *name, const char *sig) {
    if (name == nullptr || sig == nullptr) return false;
    static constexpr auto kObfHookCallbacksField = MakeObf<0xF1>("sHookedMethodCallbacks");
    static constexpr auto kObfHookCallbacksSig = MakeObf<0xF3>("Ljava/util/Map;");
    static char fieldName[sizeof(kObfHookCallbacksField.data) + 1]{};
    static char fieldSig[sizeof(kObfHookCallbacksSig.data) + 1]{};
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() {
        kObfHookCallbacksField.Decode(fieldName);
        kObfHookCallbacksSig.Decode(fieldSig);
    });
    return std::strcmp(name, fieldName) == 0 && std::strcmp(sig, fieldSig) == 0;
}

/**
 * @brief 判断类名是否属于需要拦截的 Xposed 桥类（线程安全 `pthread_once` 预解码）。
 * @param name JNI 类名（`/` 分隔）。
 * @return 命中返回 true。
 */
inline bool IsBlockedXposedClassName(const char *name) {
    if (name == nullptr) return false;
    static constexpr auto kBlockedClsXposedBridge = MakeObf<0x1B>("de/robv/android/xposed/XposedBridge");
    static constexpr auto kBlockedClsXposedHelpers = MakeObf<0x2D>("de/robv/android/xposed/XposedHelpers");
    static constexpr auto kBlockedClsMethodHook = MakeObf<0x3F>("de/robv/android/xposed/XC_MethodHook");
    static char bridgeName[sizeof(kBlockedClsXposedBridge.data) + 1]{};
    static char helpersName[sizeof(kBlockedClsXposedHelpers.data) + 1]{};
    static char methodHookName[sizeof(kBlockedClsMethodHook.data) + 1]{};
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() {
        kBlockedClsXposedBridge.Decode(bridgeName);
        kBlockedClsXposedHelpers.Decode(helpersName);
        kBlockedClsMethodHook.Decode(methodHookName);
    });
    return std::strcmp(name, bridgeName) == 0 ||
           std::strcmp(name, helpersName) == 0 ||
           std::strcmp(name, methodHookName) == 0;
}

/**
 * @brief 判断 Java 类名（`.` 或 `/` 分隔）是否属于需要向宿主隐藏的模块或框架类（线程安全预解码）。
 * @param name 待检查类名。
 * @return 命中返回 true。
 */
inline bool IsBlockedJavaClassName(const char *name) {
    if (name == nullptr || name[0] == '\0') return false;
    char norm[256];
    size_t i = 0;
    for (; name[i] != '\0' && i + 1 < sizeof(norm); ++i) {
        norm[i] = (name[i] == '/') ? '.' : name[i];
    }
    norm[i] = '\0';

    static constexpr auto kObfJavaPrefixXposed = MakeObf<0x41>("de.robv.android.xposed.");
    static constexpr auto kObfJavaPrefixLsposed = MakeObf<0x43>("org.lsposed.");
    static constexpr auto kObfJavaPrefixLibxposed = MakeObf<0x45>("io.github.libxposed.");
    static constexpr auto kObfJavaPrefixWxhelper = MakeObf<0x47>("com.mfxiao.wxhelper.");
    static char p0[sizeof(kObfJavaPrefixXposed.data) + 1]{};
    static char p1[sizeof(kObfJavaPrefixLsposed.data) + 1]{};
    static char p2[sizeof(kObfJavaPrefixLibxposed.data) + 1]{};
    static char p3[sizeof(kObfJavaPrefixWxhelper.data) + 1]{};
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() {
        kObfJavaPrefixXposed.Decode(p0);
        kObfJavaPrefixLsposed.Decode(p1);
        kObfJavaPrefixLibxposed.Decode(p2);
        kObfJavaPrefixWxhelper.Decode(p3);
    });
    return std::strncmp(norm, p0, sizeof(kObfJavaPrefixXposed.data)) == 0 ||
           std::strncmp(norm, p1, sizeof(kObfJavaPrefixLsposed.data)) == 0 ||
           std::strncmp(norm, p2, sizeof(kObfJavaPrefixLibxposed.data)) == 0 ||
           std::strncmp(norm, p3, sizeof(kObfJavaPrefixWxhelper.data)) == 0;
}

/**
 * @brief 判断 `ClassLoader` 类名或实例名是否属于 LSPosed/模块可信注入加载器（线程安全预解码）。
 * @param cname 类加载器名称或运行时类名。
 * @return 命中返回 true。
 */
inline bool IsTrustedLoaderName(const char *cname) {
    if (cname == nullptr || cname[0] == '\0') return false;
    static constexpr auto kL0 = MakeObf<0x61>("lsposed");
    static constexpr auto kL1 = MakeObf<0x63>("InjectedClassLoader");
    static constexpr auto kL2 = MakeObf<0x65>("LSPHooker");
    static char b0[sizeof(kL0.data) + 1]{};
    static char b1[sizeof(kL1.data) + 1]{};
    static char b2[sizeof(kL2.data) + 1]{};
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, []() {
        kL0.Decode(b0);
        kL1.Decode(b1);
        kL2.Decode(b2);
    });
    return ContainsIgnoreCasePlain(cname, b0) ||
           ContainsIgnoreCasePlain(cname, b1) ||
           ContainsIgnoreCasePlain(cname, b2);
}

// --- 自包含 SHA-256、Base64url、RSA-2048 验签与控制路径解析 ---

/**
 * @brief 32 位循环右移辅助函数（供 SHA-256 压缩函数使用）。
 */
inline uint32_t Rotr32(uint32_t v, uint32_t n) { return (v >> n) | (v << (32U - n)); }

/**
 * @brief 计算任意字节序列的 SHA-256 摘要（零堆分配、无第三方依赖）。
 * @param data 输入数据。
 * @param len 输入长度。
 * @param outDigest 输出 32 字节摘要。
 */
inline void Sha256Raw(const uint8_t *data, size_t len, uint8_t outDigest[32]) {
    static constexpr uint32_t kSha256K[64] = {
        0x428a2f98U, 0x71374491U, 0xb5c0fbcfU, 0xe9b5dba5U, 0x3956c25bU, 0x59f111f1U, 0x923f82a4U, 0xab1c5ed5U,
        0xd807aa98U, 0x12835b01U, 0x243185beU, 0x550c7dc3U, 0x72be5d74U, 0x80deb1feU, 0x9bdc06a7U, 0xc19bf174U,
        0xe49b69c1U, 0xefbe4786U, 0x0fc19dc6U, 0x240ca1ccU, 0x2de92c6fU, 0x4a7484aaU, 0x5cb0a9dcU, 0x76f988daU,
        0x983e5152U, 0xa831c66dU, 0xb00327c8U, 0xbf597fc7U, 0xc6e00bf3U, 0xd5a79147U, 0x06ca6351U, 0x14292967U,
        0x27b70a85U, 0x2e1b2138U, 0x4d2c6dfcU, 0x53380d13U, 0x650a7354U, 0x766a0abbU, 0x81c2c92eU, 0x92722c85U,
        0xa2bfe8a1U, 0xa81a664bU, 0xc24b8b70U, 0xc76c51a3U, 0xd192e819U, 0xd6990624U, 0xf40e3585U, 0x106aa070U,
        0x19a4c116U, 0x1e376c08U, 0x2748774cU, 0x34b0bcb5U, 0x391c0cb3U, 0x4ed8aa4aU, 0x5b9cca4fU, 0x682e6ff3U,
        0x748f82eeU, 0x78a5636fU, 0x84c87814U, 0x8cc70208U, 0x90befffaU, 0xa4506cebU, 0xbef9a3f7U, 0xc67178f2U
    };

    uint32_t state[8] = {
        0x6a09e667U, 0xbb67ae85U, 0x3c6ef372U, 0xa54ff53aU,
        0x510e527fU, 0x9b05688cU, 0x1f83d9abU, 0x5be0cd19U
    };
    uint8_t block[64]{};
    size_t blockLen = 0;
    const uint64_t totalBits = static_cast<uint64_t>(len) * 8ULL;

    auto transform = [&]() {
        uint32_t m[64]{};
        for (size_t i = 0, j = 0; i < 16; ++i, j += 4) {
            m[i] = (static_cast<uint32_t>(block[j]) << 24U) |
                   (static_cast<uint32_t>(block[j + 1]) << 16U) |
                   (static_cast<uint32_t>(block[j + 2]) << 8U) |
                   static_cast<uint32_t>(block[j + 3]);
        }
        for (size_t i = 16; i < 64; ++i) {
            const uint32_t s0 = Rotr32(m[i - 15], 7) ^ Rotr32(m[i - 15], 18) ^ (m[i - 15] >> 3U);
            const uint32_t s1 = Rotr32(m[i - 2], 17) ^ Rotr32(m[i - 2], 19) ^ (m[i - 2] >> 10U);
            m[i] = m[i - 16] + s0 + m[i - 7] + s1;
        }
        uint32_t a = state[0], b = state[1], c = state[2], d = state[3];
        uint32_t e = state[4], f = state[5], g = state[6], h = state[7];
        for (size_t i = 0; i < 64; ++i) {
            const uint32_t S1 = Rotr32(e, 6) ^ Rotr32(e, 11) ^ Rotr32(e, 25);
            const uint32_t ch = (e & f) ^ ((~e) & g);
            const uint32_t temp1 = h + S1 + ch + kSha256K[i] + m[i];
            const uint32_t S0 = Rotr32(a, 2) ^ Rotr32(a, 13) ^ Rotr32(a, 22);
            const uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
            const uint32_t temp2 = S0 + maj;
            h = g; g = f; f = e; e = d + temp1;
            d = c; c = b; b = a; a = temp1 + temp2;
        }
        state[0] += a; state[1] += b; state[2] += c; state[3] += d;
        state[4] += e; state[5] += f; state[6] += g; state[7] += h;
    };

    for (size_t i = 0; i < len; ++i) {
        block[blockLen++] = data[i];
        if (blockLen == 64) { transform(); blockLen = 0; }
    }
    block[blockLen++] = 0x80;
    if (blockLen > 56) {
        while (blockLen < 64) block[blockLen++] = 0;
        transform();
        blockLen = 0;
    }
    while (blockLen < 56) block[blockLen++] = 0;
    for (int i = 7; i >= 0; --i) {
        block[blockLen++] = static_cast<uint8_t>((totalBits >> (i * 8)) & 0xFFU);
    }
    transform();

    for (size_t i = 0; i < 8; ++i) {
        outDigest[i * 4] = static_cast<uint8_t>((state[i] >> 24U) & 0xFFU);
        outDigest[i * 4 + 1] = static_cast<uint8_t>((state[i] >> 16U) & 0xFFU);
        outDigest[i * 4 + 2] = static_cast<uint8_t>((state[i] >> 8U) & 0xFFU);
        outDigest[i * 4 + 3] = static_cast<uint8_t>(state[i] & 0xFFU);
    }
}

namespace detail {

constexpr size_t kRsaLimbs = 64;

/** @brief 比较两个小端序大整数 limb 数组是否满足 `a >= b`。 */
inline bool LimbsGe(const uint32_t *a, const uint32_t *b, size_t n) {
    for (size_t i = n; i-- > 0;) {
        if (a[i] != b[i]) return a[i] > b[i];
    }
    return true;
}

/** @brief 大整数原地减法 `a -= b`。 */
inline void LimbsSub(uint32_t *a, const uint32_t *b, size_t n) {
    uint64_t borrow = 0;
    for (size_t i = 0; i < n; ++i) {
        const uint64_t diff = static_cast<uint64_t>(a[i]) - b[i] - borrow;
        a[i] = static_cast<uint32_t>(diff);
        borrow = (diff >> 63U) & 1U;
    }
}

/** @brief 计算 Montgomery 常数 `-n[0]^(-1) mod 2^32`。 */
inline uint32_t ComputeN0Inv(uint32_t n0) {
    uint32_t inv = 1;
    for (int i = 0; i < 5; ++i) inv *= 2U - n0 * inv;
    return ~inv + 1U;
}

/** @brief 执行 2048 位 Montgomery 模乘 `out = a * b * R^(-1) mod n`。 */
inline void MonPro(
    const uint32_t a[kRsaLimbs],
    const uint32_t b[kRsaLimbs],
    const uint32_t n[kRsaLimbs],
    uint32_t n0inv,
    uint32_t out[kRsaLimbs]) {
    uint32_t t[kRsaLimbs + 2]{};
    for (size_t i = 0; i < kRsaLimbs; ++i) {
        uint64_t carry = 0;
        for (size_t j = 0; j < kRsaLimbs; ++j) {
            const uint64_t prod = static_cast<uint64_t>(a[j]) * b[i] + t[j] + carry;
            t[j] = static_cast<uint32_t>(prod);
            carry = prod >> 32U;
        }
        const uint64_t sum = static_cast<uint64_t>(t[kRsaLimbs]) + carry;
        t[kRsaLimbs] = static_cast<uint32_t>(sum);
        t[kRsaLimbs + 1] = static_cast<uint32_t>(sum >> 32U);

        const uint32_t m = t[0] * n0inv;
        carry = (static_cast<uint64_t>(t[0]) + static_cast<uint64_t>(m) * n[0]) >> 32U;
        for (size_t j = 1; j < kRsaLimbs; ++j) {
            const uint64_t prod = static_cast<uint64_t>(m) * n[j] + t[j] + carry;
            t[j - 1] = static_cast<uint32_t>(prod);
            carry = prod >> 32U;
        }
        const uint64_t sum2 = static_cast<uint64_t>(t[kRsaLimbs]) + carry;
        t[kRsaLimbs - 1] = static_cast<uint32_t>(sum2);
        t[kRsaLimbs] = t[kRsaLimbs + 1] + static_cast<uint32_t>(sum2 >> 32U);
        t[kRsaLimbs + 1] = 0;
    }

    if (t[kRsaLimbs] != 0 || LimbsGe(t, n, kRsaLimbs)) {
        LimbsSub(t, n, kRsaLimbs);
    }
    std::memcpy(out, t, kRsaLimbs * sizeof(uint32_t));
}

/** @brief 大端 256 字节数组转小端 64 limb。 */
inline void BytesToLimbsBE(const uint8_t bytes[256], uint32_t limbs[kRsaLimbs]) {
    for (size_t i = 0; i < kRsaLimbs; ++i) {
        const size_t off = (kRsaLimbs - 1 - i) * 4;
        limbs[i] = (static_cast<uint32_t>(bytes[off]) << 24U) |
                   (static_cast<uint32_t>(bytes[off + 1]) << 16U) |
                   (static_cast<uint32_t>(bytes[off + 2]) << 8U) |
                   static_cast<uint32_t>(bytes[off + 3]);
    }
}

/** @brief 小端 64 limb 转大端 256 字节数组。 */
inline void LimbsToBytesBE(const uint32_t limbs[kRsaLimbs], uint8_t bytes[256]) {
    for (size_t i = 0; i < kRsaLimbs; ++i) {
        const size_t off = (kRsaLimbs - 1 - i) * 4;
        bytes[off] = static_cast<uint8_t>((limbs[i] >> 24U) & 0xFFU);
        bytes[off + 1] = static_cast<uint8_t>((limbs[i] >> 16U) & 0xFFU);
        bytes[off + 2] = static_cast<uint8_t>((limbs[i] >> 8U) & 0xFFU);
        bytes[off + 3] = static_cast<uint8_t>(limbs[i] & 0xFFU);
    }
}

} // namespace detail

/**
 * @brief 使用指定 RSA-2048 公钥模数（`e = 65537`）验证 PKCS#1 v1.5 SHA-256 签名。
 * @param msg 原始消息字节。
 * @param msgLen 消息长度。
 * @param sig 256 字节大端签名。
 * @param modulus 256 字节大端 RSA 模数（最低比特须为 1）。
 * @return 验签通过返回 true。
 */
inline bool VerifyRsa2048Sha256WithModulus(
    const uint8_t *msg, size_t msgLen, const uint8_t sig[256], const uint8_t modulus[256]) {
    if (!msg || !sig || !modulus || (modulus[255] & 1U) == 0U) return false;
    uint32_t n[detail::kRsaLimbs]{}, s[detail::kRsaLimbs]{};
    detail::BytesToLimbsBE(modulus, n);
    detail::BytesToLimbsBE(sig, s);
    if (detail::LimbsGe(s, n, detail::kRsaLimbs)) return false;

    const uint32_t n0inv = detail::ComputeN0Inv(n[0]);
    uint32_t r2[detail::kRsaLimbs]{};
    r2[0] = 1;
    for (int i = 0; i < 4096; ++i) {
        uint32_t carry = 0;
        for (size_t j = 0; j < detail::kRsaLimbs; ++j) {
            const uint32_t nextCarry = r2[j] >> 31U;
            r2[j] = (r2[j] << 1U) | carry;
            carry = nextCarry;
        }
        if (carry != 0 || detail::LimbsGe(r2, n, detail::kRsaLimbs)) {
            detail::LimbsSub(r2, n, detail::kRsaLimbs);
        }
    }

    uint32_t sMont[detail::kRsaLimbs]{}, acc[detail::kRsaLimbs]{};
    detail::MonPro(s, r2, n, n0inv, sMont);
    std::memcpy(acc, sMont, sizeof(acc));
    for (int i = 0; i < 16; ++i) detail::MonPro(acc, acc, n, n0inv, acc);
    detail::MonPro(acc, sMont, n, n0inv, acc);

    uint32_t one[detail::kRsaLimbs]{}, res[detail::kRsaLimbs]{};
    one[0] = 1;
    detail::MonPro(acc, one, n, n0inv, res);

    uint8_t em[256]{};
    detail::LimbsToBytesBE(res, em);
    if (em[0] != 0x00 || em[1] != 0x01) return false;
    for (size_t i = 2; i < 204; ++i) {
        if (em[i] != 0xFF) return false;
    }
    if (em[204] != 0x00) return false;

    static constexpr uint8_t kDigestInfo[19] = {
        0x30, 0x31, 0x30, 0x0D, 0x06, 0x09, 0x60, 0x86, 0x48, 0x01,
        0x65, 0x03, 0x04, 0x02, 0x01, 0x05, 0x00, 0x04, 0x20
    };
    if (std::memcmp(em + 205, kDigestInfo, sizeof(kDigestInfo)) != 0) return false;

    uint8_t msgDigest[32]{};
    Sha256Raw(msg, msgLen, msgDigest);
    uint8_t diff = 0;
    for (size_t i = 0; i < 32; ++i) diff |= static_cast<uint8_t>(em[224 + i] ^ msgDigest[i]);
    return diff == 0;
}

/**
 * @brief 将单个 Base64url 字符映射为 0..63 数值。
 * @param ch 输入字符。
 * @return 合法返回 0..63，非法字符返回 -1。
 */
inline int Base64UrlCharVal(char ch) {
    if (ch >= 'A' && ch <= 'Z') return ch - 'A';
    if (ch >= 'a' && ch <= 'z') return ch - 'a' + 26;
    if (ch >= '0' && ch <= '9') return ch - '0' + 52;
    if (ch == '-') return 62;
    if (ch == '_') return 63;
    return -1;
}

/**
 * @brief 解码两段拼接的 342 字符无填充 Base64url 签名至 256 字节。
 * @param p1 第一段指针。
 * @param l1 第一段长度。
 * @param p2 第二段指针。
 * @param l2 第二段长度。
 * @param out 输出 256 字节缓冲区。
 * @return 解码且长度精确匹配返回 true。
 */
inline bool DecodeBase64Url256(const char *p1, size_t l1, const char *p2, size_t l2, uint8_t out[256]) {
    if (!p1 || !p2 || !out || l1 + l2 != 342) return false;
    uint32_t acc = 0;
    int bits = 0;
    size_t outIdx = 0;
    auto feed = [&](char ch) -> bool {
        const int v = Base64UrlCharVal(ch);
        if (v < 0) return false;
        acc = (acc << 6U) | static_cast<uint32_t>(v);
        bits += 6;
        if (bits >= 8) {
            bits -= 8;
            if (outIdx >= 256) return false;
            out[outIdx++] = static_cast<uint8_t>((acc >> bits) & 0xFFU);
        }
        return true;
    };
    for (size_t i = 0; i < l1; ++i) if (!feed(p1[i])) return false;
    for (size_t i = 0; i < l2; ++i) if (!feed(p2[i])) return false;
    return outIdx == 256;
}

/** @brief 签名控制路径切片视图（零拷贝引用原始路径）。 */
struct ControlPathView {
    char mode = '\0';
    const char *nonce = nullptr;
    size_t nonceLen = 0;
    const char *p1 = nullptr;
    size_t l1 = 0;
    const char *p2 = nullptr;
    size_t l2 = 0;
};

/**
 * @brief 解析 `/proc/self/wxhb/<mode>/<nonce>/<b64_p1>/<b64_p2>` 控制路径切片。
 * @param path 输入路径。
 * @param prefix 控制前缀（如 `"/proc/self/wxhb/"`）。
 * @param prefixLen 控制前缀长度。
 * @param out 输出切片结构。
 * @return 结构合法（单字符模式且 nonce 长度 1..32）返回 true。
 */
inline bool ParseControlPath(
    const char *path, const char *prefix, size_t prefixLen, ControlPathView *out) {
    if (!path || !prefix || !out || prefixLen == 0) return false;
    const size_t pathLen = std::strlen(path);
    if (pathLen <= prefixLen || std::strncmp(path, prefix, prefixLen) != 0) return false;

    const char *cur = path + prefixLen;
    const char *s1 = std::strchr(cur, '/');
    if (!s1) return false;
    const size_t modeLen = static_cast<size_t>(s1 - cur);

    const char *nonce = s1 + 1;
    const char *s2 = std::strchr(nonce, '/');
    if (!s2) return false;
    const size_t nonceLen = static_cast<size_t>(s2 - nonce);

    const char *p1 = s2 + 1;
    const char *s3 = std::strchr(p1, '/');
    if (!s3) return false;
    const size_t l1 = static_cast<size_t>(s3 - p1);

    const char *p2 = s3 + 1;
    const size_t l2 = std::strlen(p2);

    if (modeLen != 1 || nonceLen == 0 || nonceLen > 32) return false;
    out->mode = cur[0];
    out->nonce = nonce;
    out->nonceLen = nonceLen;
    out->p1 = p1;
    out->l1 = l1;
    out->p2 = p2;
    out->l2 = l2;
    return true;
}

} // namespace wxh_core
