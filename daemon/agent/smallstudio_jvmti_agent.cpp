// Small Android Studio v2.5 — Zero-Dependency ARM64 ART JVMTI Apply Changes Agent (v5)
// - Single attach-agent call processes ALL changed 1-class DEX files (';'-separated)
// - Calls Compose Recomposer.saveStateAndDisposeForHotReload$runtime() -> loadStateAndComposeForHotReload$runtime()
//   EXACTLY ONCE at the end, inside JNI PushLocalFrame/PopLocalFrame (zero ref leaks across 100+ swaps!)
// - Zero glibc dependencies (-nostdlib) so Android bionic dlopen() loads it cleanly on arm64-v8a (API 28+).

#include <jni.h>
#include <jvmti.h>
#include <stdint.h>
#include <stddef.h>

static inline long sys_call4(long nr, long a0, long a1, long a2, long a3) {
    register long x8 __asm__("x8") = nr;
    register long x0 __asm__("x0") = a0;
    register long x1 __asm__("x1") = a1;
    register long x2 __asm__("x2") = a2;
    register long x3 __asm__("x3") = a3;
    __asm__ volatile("svc #0"
                     : "+r"(x0)
                     : "r"(x8), "r"(x1), "r"(x2), "r"(x3)
                     : "memory");
    return x0;
}

static inline long sys_call6(long nr, long a0, long a1, long a2, long a3, long a4, long a5) {
    register long x8 __asm__("x8") = nr;
    register long x0 __asm__("x0") = a0;
    register long x1 __asm__("x1") = a1;
    register long x2 __asm__("x2") = a2;
    register long x3 __asm__("x3") = a3;
    register long x4 __asm__("x4") = a4;
    register long x5 __asm__("x5") = a5;
    __asm__ volatile("svc #0"
                     : "+r"(x0)
                     : "r"(x8), "r"(x1), "r"(x2), "r"(x3), "r"(x4), "r"(x5)
                     : "memory");
    return x0;
}

static constexpr long SYS_OPENAT = 56;
static constexpr long SYS_CLOSE  = 57;
static constexpr long SYS_LSEEK  = 62;
static constexpr long SYS_READ   = 63;
static constexpr long SYS_WRITE  = 64;
static constexpr long SYS_MMAP   = 222;
static constexpr long SYS_MUNMAP = 215;

static constexpr long AT_FDCWD_VAL = -100;
static constexpr long O_RDONLY_VAL = 0;
static constexpr long O_WRONLY_CREAT_TRUNC = 01 | 0100 | 01000;
static constexpr long SEEK_END_VAL = 2;
static constexpr long SEEK_SET_VAL = 0;
static constexpr long PROT_RW      = 1 | 2;
static constexpr long MAP_PRIV_ANON = 0x02 | 0x20;

static size_t my_strlen(const char* s) {
    size_t n = 0;
    if (!s) return 0;
    while (s[n]) n++;
    return n;
}

static bool my_streq(const char* a, const char* b) {
    if (!a || !b) return false;
    while (*a && *b) {
        if (*a != *b) return false;
        a++;
        b++;
    }
    return *a == *b;
}

static uint32_t read_u32(const uint8_t* p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static uint32_t read_uleb128(const uint8_t*& p, const uint8_t* end) {
    uint32_t result = 0;
    uint32_t shift = 0;
    while (p < end) {
        uint8_t byte = *p++;
        result |= (uint32_t)(byte & 0x7Fu) << shift;
        if ((byte & 0x80u) == 0) break;
        shift += 7;
        if (shift >= 35) break;
    }
    return result;
}

static bool dex_contains_class(const uint8_t* dex, size_t dex_len, const char* target_sig) {
    if (dex_len < 112) return false;
    if (dex[0] != 'd' || dex[1] != 'e' || dex[2] != 'x' || dex[3] != '\n') return false;

    uint32_t string_ids_size = read_u32(dex + 56);
    uint32_t string_ids_off  = read_u32(dex + 60);
    uint32_t type_ids_size   = read_u32(dex + 64);
    uint32_t type_ids_off    = read_u32(dex + 68);
    uint32_t class_defs_size = read_u32(dex + 96);
    uint32_t class_defs_off  = read_u32(dex + 100);

    if ((uint64_t)class_defs_off + (uint64_t)class_defs_size * 32 > dex_len) return false;
    if ((uint64_t)type_ids_off + (uint64_t)type_ids_size * 4 > dex_len) return false;
    if ((uint64_t)string_ids_off + (uint64_t)string_ids_size * 4 > dex_len) return false;

    for (uint32_t i = 0; i < class_defs_size; i++) {
        uint32_t class_idx = read_u32(dex + class_defs_off + i * 32);
        if (class_idx >= type_ids_size) continue;
        uint32_t desc_idx = read_u32(dex + type_ids_off + class_idx * 4);
        if (desc_idx >= string_ids_size) continue;
        uint32_t str_data_off = read_u32(dex + string_ids_off + desc_idx * 4);
        if (str_data_off >= dex_len) continue;

        const uint8_t* p = dex + str_data_off;
        const uint8_t* end = dex + dex_len;
        (void)read_uleb128(p, end);
        if (p < end && my_streq((const char*)p, target_sig)) {
            return true;
        }
    }
    return false;
}

static void write_status_file(const char* status_path, const char* msg) {
    if (!status_path || !status_path[0]) return;
    long fd = sys_call4(SYS_OPENAT, AT_FDCWD_VAL, (long)status_path, O_WRONLY_CREAT_TRUNC, 0600);
    if (fd >= 0) {
        sys_call4(SYS_WRITE, fd, (long)msg, (long)my_strlen(msg), 0);
        sys_call4(SYS_CLOSE, fd, 0, 0, 0);
    }
}

static bool trigger_compose_hot_reload(
    JNIEnv* env,
    jclass recomposerCls,
    jclass hotReloaderCls
) {
    if (!env) return false;
    if (env->PushLocalFrame(64) < 0) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return false;
    }

    bool ok = false;
    if (recomposerCls) {
        jfieldID compField = env->GetStaticFieldID(
            recomposerCls, "Companion", "Landroidx/compose/runtime/Recomposer$Companion;"
        );
        if (!env->ExceptionCheck() && compField) {
            jobject comp = env->GetStaticObjectField(recomposerCls, compField);
            if (!env->ExceptionCheck() && comp) {
                jclass compCls = env->GetObjectClass(comp);
                jmethodID enableM = env->GetMethodID(compCls, "setHotReloadEnabled$runtime", "(Z)V");
                if (env->ExceptionCheck() || !enableM) {
                    env->ExceptionClear();
                    enableM = env->GetMethodID(compCls, "setHotReloadEnabled$runtime_release", "(Z)V");
                }
                if (!env->ExceptionCheck() && enableM) {
                    env->CallVoidMethod(comp, enableM, (jboolean)JNI_TRUE);
                }
                if (env->ExceptionCheck()) env->ExceptionClear();

                jmethodID saveM = env->GetMethodID(
                    compCls, "saveStateAndDisposeForHotReload$runtime", "()Ljava/lang/Object;"
                );
                if (env->ExceptionCheck() || !saveM) {
                    env->ExceptionClear();
                    saveM = env->GetMethodID(
                        compCls, "saveStateAndDisposeForHotReload$runtime_release", "()Ljava/lang/Object;"
                    );
                }
                jmethodID loadM = env->GetMethodID(
                    compCls, "loadStateAndComposeForHotReload$runtime", "(Ljava/lang/Object;)V"
                );
                if (env->ExceptionCheck() || !loadM) {
                    env->ExceptionClear();
                    loadM = env->GetMethodID(
                        compCls, "loadStateAndComposeForHotReload$runtime_release", "(Ljava/lang/Object;)V"
                    );
                }
                if (!env->ExceptionCheck() && saveM && loadM) {
                    jobject saved = env->CallObjectMethod(comp, saveM);
                    if (!env->ExceptionCheck() && saved) {
                        env->CallVoidMethod(comp, loadM, saved);
                        if (!env->ExceptionCheck()) {
                            ok = true;
                        }
                    }
                }
            }
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    if (!ok && hotReloaderCls) {
        jfieldID companionField = env->GetStaticFieldID(
            hotReloaderCls, "Companion", "Landroidx/compose/runtime/HotReloader$Companion;"
        );
        if (!env->ExceptionCheck() && companionField) {
            jobject companion = env->GetStaticObjectField(hotReloaderCls, companionField);
            if (!env->ExceptionCheck() && companion) {
                jclass compCls = env->GetObjectClass(companion);
                jmethodID simMethod = env->GetMethodID(
                    compCls, "simulateHotReload$runtime", "(Ljava/lang/Object;)V"
                );
                if (env->ExceptionCheck() || !simMethod) {
                    env->ExceptionClear();
                    simMethod = env->GetMethodID(
                        compCls, "simulateHotReload$runtime_release", "(Ljava/lang/Object;)V"
                    );
                }
                if (!env->ExceptionCheck() && simMethod) {
                    env->CallVoidMethod(companion, simMethod, companion);
                    if (!env->ExceptionCheck()) {
                        ok = true;
                    }
                }
            }
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    env->PopLocalFrame(nullptr);
    return ok;
}

typedef jvmtiError (*StructuralRedefineFn)(jvmtiEnv*, jint, const jvmtiClassDefinition*);

static int swap_single_dex_file(
    jvmtiEnv* jvmti,
    StructuralRedefineFn structural_redefine,
    jclass* classes,
    jint class_count,
    const char* dex_path,
    int* out_last_err
) {
    long fd = sys_call4(SYS_OPENAT, AT_FDCWD_VAL, (long)dex_path, O_RDONLY_VAL, 0);
    if (fd < 0) return 0;

    long dex_size = sys_call4(SYS_LSEEK, fd, 0, SEEK_END_VAL, 0);
    sys_call4(SYS_LSEEK, fd, 0, SEEK_SET_VAL, 0);
    if (dex_size <= 112 || dex_size > 16 * 1024 * 1024) {
        sys_call4(SYS_CLOSE, fd, 0, 0, 0);
        return 0;
    }

    long mem = sys_call6(SYS_MMAP, 0, dex_size, PROT_RW, MAP_PRIV_ANON, -1, 0);
    if (mem < 0 || mem == -1) {
        sys_call4(SYS_CLOSE, fd, 0, 0, 0);
        return 0;
    }
    uint8_t* dex_buf = (uint8_t*)mem;
    long total_read = 0;
    while (total_read < dex_size) {
        long r = sys_call4(SYS_READ, fd, (long)(dex_buf + total_read), dex_size - total_read, 0);
        if (r <= 0) break;
        total_read += r;
    }
    sys_call4(SYS_CLOSE, fd, 0, 0, 0);

    int swapped = 0;
    bool matched_any = false;
    for (jint c = 0; c < class_count; c++) {
        char* sig = nullptr;
        if (jvmti->GetClassSignature(classes[c], &sig, nullptr) == JVMTI_ERROR_NONE && sig) {
            bool match = dex_contains_class(dex_buf, (size_t)total_read, sig);
            jvmti->Deallocate((unsigned char*)sig);
            if (match) {
                matched_any = true;
                // Skip obsolete/retired class copies left in GetLoadedClasses() by prior structural redefinitions!
                jboolean is_mod = JNI_TRUE;
                if (jvmti->IsModifiableClass(classes[c], &is_mod) == JVMTI_ERROR_NONE && !is_mod) {
                    continue;
                }
                jvmtiClassDefinition def;
                def.klass = classes[c];
                def.class_byte_count = (jint)total_read;
                def.class_bytes = dex_buf;
                jvmtiError err = jvmti->RedefineClasses(1, &def);
                if (err != JVMTI_ERROR_NONE && structural_redefine) {
                    err = structural_redefine(jvmti, 1, &def);
                }
                if (err == JVMTI_ERROR_NONE) {
                    swapped++;
                    if (out_last_err) *out_last_err = 0;
                    break; // Successfully redefined the LIVE class instance!
                } else if (out_last_err) {
                    *out_last_err = (int)err;
                }
                // Do NOT break on failure: an obsolete class from a previous structural redefine may precede the live class!
            }
        }
    }
    if (!matched_any && out_last_err && *out_last_err == 0) {
        *out_last_err = -1; // class not loaded in VM yet
    }

    sys_call4(SYS_MUNMAP, (long)dex_buf, dex_size, 0, 0);
    return swapped;
}

extern "C" __attribute__((visibility("default")))
jint Agent_OnAttach(JavaVM* vm, char* options, void* reserved) {
    (void)reserved;
    if (!vm || !options || !options[0]) return JNI_ERR;

    // options format: "<dex1>[;<dex2>;...],<status_path>"
    char dex_list[4096];
    char status_path[512];
    size_t i = 0;
    while (options[i] && options[i] != ',' && i < sizeof(dex_list) - 1) {
        dex_list[i] = options[i];
        i++;
    }
    dex_list[i] = '\0';

    size_t j = 0;
    if (options[i] == ',') {
        i++;
        while (options[i] && j < sizeof(status_path) - 1) {
            status_path[j++] = options[i++];
        }
    }
    status_path[j] = '\0';

    jvmtiEnv* jvmti = nullptr;
    if (vm->GetEnv((void**)&jvmti, JVMTI_VERSION_1_2) != JNI_OK || !jvmti) {
        write_status_file(status_path, "ERR_JVMTI_ENV\n");
        return JNI_ERR;
    }

    jvmtiCapabilities caps = {};
    caps.can_redefine_classes = 1;
    caps.can_retransform_classes = 1;
    jvmti->AddCapabilities(&caps);

    StructuralRedefineFn structural_redefine = nullptr;
    jint ext_count = 0;
    jvmtiExtensionFunctionInfo* ext_funcs = nullptr;
    if (jvmti->GetExtensionFunctions(&ext_count, &ext_funcs) == JVMTI_ERROR_NONE && ext_funcs) {
        for (jint e = 0; e < ext_count; e++) {
            if (my_streq(ext_funcs[e].id, "com.android.art.class.structurally_redefine_classes")) {
                structural_redefine = (StructuralRedefineFn)ext_funcs[e].func;
            }
            if (ext_funcs[e].id) jvmti->Deallocate((unsigned char*)ext_funcs[e].id);
            if (ext_funcs[e].short_description) jvmti->Deallocate((unsigned char*)ext_funcs[e].short_description);
            if (ext_funcs[e].params) jvmti->Deallocate((unsigned char*)ext_funcs[e].params);
            if (ext_funcs[e].errors) jvmti->Deallocate((unsigned char*)ext_funcs[e].errors);
        }
        jvmti->Deallocate((unsigned char*)ext_funcs);
    }

    jint class_count = 0;
    jclass* classes = nullptr;
    if (jvmti->GetLoadedClasses(&class_count, &classes) != JVMTI_ERROR_NONE || !classes) {
        write_status_file(status_path, "ERR_GET_CLASSES\n");
        return JNI_ERR;
    }

    jclass recomposerCls = nullptr;
    jclass hotReloaderCls = nullptr;
    for (jint c = 0; c < class_count; c++) {
        char* sig = nullptr;
        if (jvmti->GetClassSignature(classes[c], &sig, nullptr) == JVMTI_ERROR_NONE && sig) {
            if (!recomposerCls && my_streq(sig, "Landroidx/compose/runtime/Recomposer;")) {
                recomposerCls = classes[c];
            } else if (!hotReloaderCls && my_streq(sig, "Landroidx/compose/runtime/HotReloader;")) {
                hotReloaderCls = classes[c];
            }
            jvmti->Deallocate((unsigned char*)sig);
        }
    }

    // Swap all ';'-separated 1-class DEX files in a single attach-agent pass!
    int total_swapped = 0;
    int last_err = 0;
    char one_path[512];
    size_t pos = 0;
    while (dex_list[pos]) {
        size_t k = 0;
        while (dex_list[pos] && dex_list[pos] != ';' && k < sizeof(one_path) - 1) {
            one_path[k++] = dex_list[pos++];
        }
        one_path[k] = '\0';
        if (dex_list[pos] == ';') pos++;
        if (k > 0) {
            total_swapped += swap_single_dex_file(
                jvmti, structural_redefine, classes, class_count, one_path, &last_err
            );
        }
    }

    jvmti->Deallocate((unsigned char*)classes);

    // Call Compose Recomposer EXACTLY ONCE after all classes are redefined!
    bool recomposed = false;
    JNIEnv* jni_env = nullptr;
    if (total_swapped > 0 && vm->GetEnv((void**)&jni_env, JNI_VERSION_1_6) == JNI_OK && jni_env) {
        recomposed = trigger_compose_hot_reload(jni_env, recomposerCls, hotReloaderCls);
    }

    char out[96] = "OK_SWAPPED:";
    int p = 11;
    if (total_swapped >= 100) out[p++] = (char)('0' + (total_swapped / 100) % 10);
    if (total_swapped >= 10)  out[p++] = (char)('0' + (total_swapped / 10) % 10);
    out[p++] = (char)('0' + (total_swapped % 10));
    if (recomposed) {
        const char* suf = ":RECOMPOSED";
        for (int s = 0; suf[s]; s++) out[p++] = suf[s];
    }
    if (last_err != 0) {
        const char* ep = ":ERR=";
        for (int s = 0; ep[s]; s++) out[p++] = ep[s];
        int v = last_err;
        if (v < 0) {
            out[p++] = '-';
            v = -v;
        }
        if (v >= 100) out[p++] = (char)('0' + (v / 100) % 10);
        if (v >= 10)  out[p++] = (char)('0' + (v / 10) % 10);
        out[p++] = (char)('0' + (v % 10));
    }
    out[p++] = '\n';
    out[p] = '\0';
    write_status_file(status_path, out);
    return JNI_OK;
}
