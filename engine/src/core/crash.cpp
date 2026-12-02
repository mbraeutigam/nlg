// Crash reports of the engine (docs/12 M6, local and only on request): signal handler for native crashes. The handler
// uses only async-signal-safe calls (open/write/close, _Unwind_Backtrace); then it passes the signal to the previous handler.
#include <dlfcn.h>
#include <fcntl.h>
#include <link.h>
#include <signal.h>
#include <unistd.h>
#include <unwind.h>

#include <algorithm>
#include <atomic>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <mutex>

#ifdef __ANDROID__
#include <android/log.h>
#endif

#include "core/diag.h"
#include "nlg/nlg.h"

#ifndef NLG_VERSION
#define NLG_VERSION "0.0.0"
#endif

namespace {

constexpr int kSignals[] = {SIGSEGV, SIGABRT, SIGBUS, SIGFPE, SIGILL};
constexpr int kCount = sizeof(kSignals) / sizeof(kSignals[0]);
struct sigaction g_old[kCount];
char g_dir[512] = {0};
volatile sig_atomic_t g_active = 0;
std::atomic<bool> g_notes{false};  // GPU messages into files (diag.h) while crash reports are on
// Loaded range and load bias of this library (ASLR): addresses inside are written as <name>+0x<offset>, the offset
// being the ELF address for addr2line/llvm-symbolizer. Set once before the handler is installed.
uintptr_t g_lib_start = 0, g_lib_end = 0, g_lib_bias = 0;
char g_lib_name[128] = "libnlg_engine.so";

int find_segments(dl_phdr_info* info, size_t, void* arg) {
    const auto pc = *static_cast<uintptr_t*>(arg);
    uintptr_t lo = UINTPTR_MAX, hi = 0;
    for (int i = 0; i < info->dlpi_phnum; ++i) {
        const auto& ph = info->dlpi_phdr[i];
        if (ph.p_type != PT_LOAD) continue;
        lo = std::min<uintptr_t>(lo, info->dlpi_addr + ph.p_vaddr);
        hi = std::max<uintptr_t>(hi, info->dlpi_addr + ph.p_vaddr + ph.p_memsz);
    }
    if (pc < lo || pc >= hi) return 0;
    g_lib_start = lo;
    g_lib_bias = info->dlpi_addr;
    g_lib_end = hi;
    return 1;
}

// Once, outside the handler: name (dladdr), range and load bias (program headers) of the object that holds this code
void find_library() {
    if (g_lib_end) return;
    uintptr_t pc = reinterpret_cast<uintptr_t>(&find_library);
    Dl_info di{};
    if (dladdr(reinterpret_cast<void*>(pc), &di) && di.dli_fname) {
        const char* slash = strrchr(di.dli_fname, '/');
        const char* name = slash ? slash + 1 : di.dli_fname;
        if (*name) snprintf(g_lib_name, sizeof g_lib_name, "%s", name);
    }
    dl_iterate_phdr(find_segments, &pc);
}

// --- Text without heap and without stdio --------------------------------------------------------------------------
struct Out {
    int fd;
    void str(const char* s) {
        if (fd >= 0) (void)!write(fd, s, strlen(s));
    }
    void hex(uintptr_t v) {
        char b[2 + 16 + 1];
        b[0] = '0';
        b[1] = 'x';
        for (int i = 0; i < 16; ++i) b[2 + i] = "0123456789abcdef"[(v >> (60 - 4 * i)) & 0xF];
        b[18] = 0;
        str(b);
    }
    void dec(long v) {
        char b[24];
        int i = 23;
        b[i] = 0;
        const bool neg = v < 0;
        unsigned long u = neg ? 0UL - static_cast<unsigned long>(v) : static_cast<unsigned long>(v);
        do {
            b[--i] = char('0' + u % 10);
            u /= 10;
        } while (u && i > 1);
        if (neg) b[--i] = '-';
        str(b + i);
    }
};

struct Trace {
    uintptr_t pcs[32];
    int n = 0;
};

_Unwind_Reason_Code unwind_cb(struct _Unwind_Context* ctx, void* arg) {
    auto* t = static_cast<Trace*>(arg);
    const uintptr_t pc = _Unwind_GetIP(ctx);
    if (pc && t->n < 32) t->pcs[t->n++] = pc;
    return t->n < 32 ? _URC_NO_REASON : _URC_END_OF_STACK;
}

const char* signal_name(int sig) {
    switch (sig) {
        case SIGSEGV: return "SIGSEGV";
        case SIGABRT: return "SIGABRT";
        case SIGBUS: return "SIGBUS";
        case SIGFPE: return "SIGFPE";
        case SIGILL: return "SIGILL";
        default: return "Signal";
    }
}

void write_report(int sig, void* fault_addr) {
    char path[600];
    size_t n = strlen(g_dir);
    if (n == 0 || n > 500) return;
    memcpy(path, g_dir, n);
    const char* name = "/native_";
    memcpy(path + n, name, strlen(name));
    n += strlen(name);
    // Timestamp as file name (seconds since 1970)
    long t = long(time(nullptr));
    char digits[24];
    int i = 23;
    digits[i] = 0;
    do {
        digits[--i] = char('0' + t % 10);
        t /= 10;
    } while (t && i > 0);
    const size_t dl = strlen(digits + i);
    memcpy(path + n, digits + i, dl);
    n += dl;
    memcpy(path + n, ".txt", 5);
    Out o{open(path, O_WRONLY | O_CREAT | O_TRUNC, 0600)};
    if (o.fd < 0) return;
    o.str("NLG – native crash\nSignal: ");
    o.str(signal_name(sig));
    o.str(" (");
    o.dec(sig);
    o.str(")\nAddress: ");
    o.hex(reinterpret_cast<uintptr_t>(fault_addr));
    o.str("\nTime: ");
    o.dec(long(time(nullptr)));
    o.str("\nEngine: ");
    o.str(NLG_VERSION);
    o.str("\nLibrary: ");
    o.str(g_lib_name);
    o.str(" at ");
    o.hex(g_lib_bias);
    o.str("\nCall stack (return addresses):\n");
    Trace tr;
    _Unwind_Backtrace(unwind_cb, &tr);
    for (int k = 0; k < tr.n; ++k) {
        o.str("  #");
        o.dec(k);
        o.str(" ");
        const uintptr_t pc = tr.pcs[k];
        if (g_lib_end && pc >= g_lib_start && pc < g_lib_end) {
            o.str(g_lib_name);
            o.str("+");
            o.hex(pc - g_lib_bias);
        } else {
            o.hex(pc);
        }
        o.str("\n");
    }
    close(o.fd);
}

void handler(int sig, siginfo_t* info, void* ucontext) {
    if (g_active) {
        g_active = 0;  // only one report, even with follow-up errors in the handler
        write_report(sig, info ? info->si_addr : nullptr);
    }
    // pass on to the previous handler (system, debugger)
    for (int k = 0; k < kCount; ++k)
        if (kSignals[k] == sig) {
            sigaction(sig, &g_old[k], nullptr);
            if (g_old[k].sa_flags & SA_SIGINFO) {
                if (g_old[k].sa_sigaction) g_old[k].sa_sigaction(sig, info, ucontext);
            } else if (g_old[k].sa_handler != SIG_DFL && g_old[k].sa_handler != SIG_IGN) {
                g_old[k].sa_handler(sig);
            } else {
                raise(sig);
            }
            return;
        }
}

}  // namespace

extern "C" {

void nlg_crash_reports(const char* dir) {
    if (dir && *dir) {
        find_library();
        strncpy(g_dir, dir, sizeof(g_dir) - 1);
        if (!g_active) {
            struct sigaction sa {};
            sa.sa_sigaction = handler;
            sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
            sigemptyset(&sa.sa_mask);
            for (int k = 0; k < kCount; ++k) sigaction(kSignals[k], &sa, &g_old[k]);
        }
        g_active = 1;
        g_notes = true;
    } else {
        g_notes = false;
        if (g_active) {
            g_active = 0;
            for (int k = 0; k < kCount; ++k) sigaction(kSignals[k], &g_old[k], nullptr);
        }
    }
}

int nlg_crash_reports_test_write(void) {
    if (!g_active) return 0;
    write_report(0, nullptr);
    return 1;
}

}  // extern "C"

namespace nlg::diag {

void gpu_note(const char* fmt, ...) {
    char msg[512];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(msg, sizeof msg, fmt, ap);
    va_end(ap);
#ifdef __ANDROID__
    __android_log_print(ANDROID_LOG_ERROR, "nlg.gpu", "%s", msg);
#endif
    if (!g_notes) return;

    static std::mutex m;
    static char file[600] = {0};
    static time_t file_start = 0;
    std::lock_guard<std::mutex> lock(m);
    const time_t now = time(nullptr);
    struct tm lt {};
    localtime_r(&now, &lt);
    if (!file[0] || now - file_start > 60) {  // new file per incident
        char stamp[32];
        strftime(stamp, sizeof stamp, "%Y%m%d_%H%M%S", &lt);
        if (snprintf(file, sizeof file, "%s/gpu_%s.txt", g_dir, stamp) >= int(sizeof file)) return;
        file_start = now;
    }
    FILE* f = fopen(file, "a");
    if (!f) return;
    char clock[16];
    strftime(clock, sizeof clock, "%H:%M:%S", &lt);
    fprintf(f, "%s %s\n", clock, msg);
    fclose(f);
}

}  // namespace nlg::diag
