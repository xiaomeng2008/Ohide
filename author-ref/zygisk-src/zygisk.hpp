#pragma once

#include <cstddef>
#include <cstdint>
#include <jni.h>
#include <sys/types.h>

#define ZYGISK_API_VERSION 4

namespace zygisk {

struct Api;
struct AppSpecializeArgs;
struct ServerSpecializeArgs;

class ModuleBase {
public:
    virtual void onLoad([[maybe_unused]] Api *api, [[maybe_unused]] JNIEnv *env) {}
    virtual void preAppSpecialize([[maybe_unused]] AppSpecializeArgs *args) {}
    virtual void postAppSpecialize([[maybe_unused]] const AppSpecializeArgs *args) {}
    virtual void preServerSpecialize([[maybe_unused]] ServerSpecializeArgs *args) {}
    virtual void postServerSpecialize([[maybe_unused]] const ServerSpecializeArgs *args) {}
};

struct AppSpecializeArgs {
    jint &uid;
    jint &gid;
    jintArray &gids;
    jint &runtime_flags;
    jobjectArray &rlimits;
    jint &mount_external;
    jstring &se_info;
    jstring &nice_name;
    jstring &instruction_set;
    jstring &app_data_dir;

    jintArray *const fds_to_ignore;
    jboolean *const is_child_zygote;
    jboolean *const is_top_app;
    jobjectArray *const pkg_data_info_list;
    jobjectArray *const whitelisted_data_info_list;
    jboolean *const mount_data_dirs;
    jboolean *const mount_storage_dirs;

    AppSpecializeArgs() = delete;
};

struct ServerSpecializeArgs {
    jint &uid;
    jint &gid;
    jintArray &gids;
    jint &runtime_flags;
    jlong &permitted_capabilities;
    jlong &effective_capabilities;

    ServerSpecializeArgs() = delete;
};

namespace internal {
struct api_table;
template <class T> void entry_impl(api_table *, JNIEnv *);
} // namespace internal

enum Option : int {
    FORCE_DENYLIST_UNMOUNT = 0,
    DLCLOSE_MODULE_LIBRARY = 1,
};

enum StateFlag : uint32_t {
    PROCESS_GRANTED_ROOT = (1u << 0),
    PROCESS_ON_DENYLIST = (1u << 1),
};

struct Api {
    long (*connectCompanion)();
    int (*getModuleDir)();
    void (*setOption)(Option opt);
    uint32_t (*getFlags)();
    bool (*exemptFd)(int fd);
    void (*pltHookRegister)(dev_t dev, ino_t inode, const char *symbol, void *newFunc, void **oldFunc);
    bool (*pltHookCommit)();
    void (*hookJniNativeMethods)(JNIEnv *env, const char *className, JNINativeMethod *methods, int numMethods);
};

namespace internal {

struct module_abi {
    long api_version;
    ModuleBase *impl;

    void (*preAppSpecialize)(ModuleBase *, AppSpecializeArgs *);
    void (*postAppSpecialize)(ModuleBase *, const AppSpecializeArgs *);
    void (*preServerSpecialize)(ModuleBase *, ServerSpecializeArgs *);
    void (*postServerSpecialize)(ModuleBase *, const ServerSpecializeArgs *);

    module_abi(ModuleBase *module) : api_version(ZYGISK_API_VERSION), impl(module) {
        preAppSpecialize = [](auto m, auto args) { m->preAppSpecialize(args); };
        postAppSpecialize = [](auto m, auto args) { m->postAppSpecialize(args); };
        preServerSpecialize = [](auto m, auto args) { m->preServerSpecialize(args); };
        postServerSpecialize = [](auto m, auto args) { m->postServerSpecialize(args); };
    }
};

/**
 * @brief Zygisk API v4 原生函数指针表（与 Magisk / Zygisk Next / ReZygisk 官方 ABI 字节级对齐）。
 *
 * 槽位顺序属于硬性 ABI 契约，严禁调换：
 * `0x00 impl`, `0x08 registerModule`, `0x10 hookJniNativeMethods`, `0x18 pltHookRegister`,
 * `0x20 exemptFd`, `0x28 pltHookCommit`, `0x30 connectCompanion`, `0x38 setOption`,
 * `0x40 getModuleDir`, `0x48 getFlags`。
 */
struct api_table {
    void *impl;
    bool (*registerModule)(api_table *, module_abi *);

    void (*hookJniNativeMethods)(JNIEnv *, const char *, JNINativeMethod *, int);
    void (*pltHookRegister)(dev_t, ino_t, const char *, void *, void **);
    bool (*exemptFd)(int);
    bool (*pltHookCommit)();
    int (*connectCompanion)(void *);
    void (*setOption)(void *, Option);
    int (*getModuleDir)(void *);
    uint32_t (*getFlags)(void *);
};

static_assert(offsetof(api_table, impl) == 0 * sizeof(void *), "Zygisk v4 ABI: impl 槽位必须为 0");
static_assert(offsetof(api_table, registerModule) == 1 * sizeof(void *), "Zygisk v4 ABI: registerModule 槽位必须为 1");
static_assert(offsetof(api_table, hookJniNativeMethods) == 2 * sizeof(void *), "Zygisk v4 ABI: hookJniNativeMethods 槽位必须为 2");
static_assert(offsetof(api_table, pltHookRegister) == 3 * sizeof(void *), "Zygisk v4 ABI: pltHookRegister 槽位必须为 3");
static_assert(offsetof(api_table, exemptFd) == 4 * sizeof(void *), "Zygisk v4 ABI: exemptFd 槽位必须为 4");
static_assert(offsetof(api_table, pltHookCommit) == 5 * sizeof(void *), "Zygisk v4 ABI: pltHookCommit 槽位必须为 5");
static_assert(offsetof(api_table, connectCompanion) == 6 * sizeof(void *), "Zygisk v4 ABI: connectCompanion 槽位必须为 6");
static_assert(offsetof(api_table, setOption) == 7 * sizeof(void *), "Zygisk v4 ABI: setOption 槽位必须为 7");
static_assert(offsetof(api_table, getModuleDir) == 8 * sizeof(void *), "Zygisk v4 ABI: getModuleDir 槽位必须为 8");
static_assert(offsetof(api_table, getFlags) == 9 * sizeof(void *), "Zygisk v4 ABI: getFlags 槽位必须为 9");

/**
 * @brief Zygisk 模块入口适配模板：向宿主注册 `module_abi` 并把原生 `api_table` 封装为 `zygisk::Api`。
 * @tparam T 继承自 `zygisk::ModuleBase` 的具体模块实现类。
 * @param table 宿主传入的 Zygisk API v4 函数指针表。
 * @param env 当前 JNI 环境指针。
 */
template <class T>
void entry_impl(api_table *table, JNIEnv *env) {
    static Api api;
    static T module;
    static module_abi abi(&module);

    if (!table->registerModule(table, &abi)) {
        return;
    }

    struct Wrapper {
        static api_table *&tbl() {
            static api_table *t = nullptr;
            return t;
        }
    };
    Wrapper::tbl() = table;

    api.connectCompanion = []() -> long { return Wrapper::tbl()->connectCompanion(Wrapper::tbl()->impl); };
    api.getModuleDir = []() -> int { return Wrapper::tbl()->getModuleDir(Wrapper::tbl()->impl); };
    api.setOption = [](Option opt) { Wrapper::tbl()->setOption(Wrapper::tbl()->impl, opt); };
    api.getFlags = []() -> uint32_t { return Wrapper::tbl()->getFlags(Wrapper::tbl()->impl); };
    api.exemptFd = [](int fd) -> bool { return Wrapper::tbl()->exemptFd(fd); };
    api.pltHookRegister = [](dev_t dev, ino_t inode, const char *symbol, void *newFunc, void **oldFunc) {
        Wrapper::tbl()->pltHookRegister(dev, inode, symbol, newFunc, oldFunc);
    };
    api.pltHookCommit = []() -> bool { return Wrapper::tbl()->pltHookCommit(); };
    api.hookJniNativeMethods = [](JNIEnv *e, const char *cls, JNINativeMethod *m, int n) {
        Wrapper::tbl()->hookJniNativeMethods(e, cls, m, n);
    };

    module.onLoad(&api, env);
}

} // namespace internal

} // namespace zygisk

#define REGISTER_ZYGISK_MODULE(clazz)                                                               \
    extern "C" [[gnu::visibility("default")]] void zygisk_module_entry(                             \
        zygisk::internal::api_table *table, JNIEnv *env) {                                          \
        zygisk::internal::entry_impl<clazz>(table, env);                                            \
    }

#define REGISTER_ZYGISK_COMPANION(func)                                                             \
    extern "C" [[gnu::visibility("default")]] void zygisk_companion_entry(int client) {             \
        func(client);                                                                               \
    }
