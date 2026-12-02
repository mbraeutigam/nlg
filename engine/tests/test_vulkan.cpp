// Vulkan basics: create a device and run the compute self-test via the C interface.
#include <dirent.h>
#include <signal.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>

#include <cstdio>
#include <string>
#include <vector>

#include "core/diag.h"
#include "nlg/nlg.h"
#include "nlg_test.h"

TEST(vulkan_engine_create_and_selftest) {
    char message[512] = {};
    nlg_engine* engine = nullptr;
    const nlg_result created = nlg_engine_create(&engine, message, sizeof(message));
    CHECK_MSG(created == NLG_OK, message);
    if (created != NLG_OK) return;

    nlg_engine_info info{};
    CHECK(nlg_engine_get_info(engine, &info) == NLG_OK);
    std::printf("    Device: %s, Vulkan %s, Engine %s\n", info.device_name, info.vulkan_version, info.engine_version);
    CHECK(std::string(info.device_name).size() > 0);

    const nlg_result tested = nlg_engine_selftest(engine, message, sizeof(message));
    std::printf("    %s\n", message);
    CHECK_MSG(tested == NLG_OK, message);
    nlg_engine_destroy(engine);
}

TEST(invalid_arguments_are_rejected) {
    CHECK(nlg_engine_create(nullptr, nullptr, 0) == NLG_ERROR_INVALID);
    CHECK(nlg_engine_get_info(nullptr, nullptr) == NLG_ERROR_INVALID);
    nlg_engine_destroy(nullptr);  // must not crash
}

// Crash reports (M6): handler on, write a report without a crash, off again
TEST(crash_reports_write_locally) {
    const char* dir = "/data/local/tmp/nlg_crash_test";
    mkdir(dir, 0700);
    CHECK(nlg_crash_reports_test_write() == 0);  // off: nothing
    nlg_crash_reports(dir);
    CHECK(nlg_crash_reports_test_write() == 1);
    nlg_crash_reports(nullptr);
    CHECK(nlg_crash_reports_test_write() == 0);
    DIR* d = opendir(dir);
    int found = 0;
    if (d) {
        while (dirent* e = readdir(d))
            if (std::string(e->d_name).rfind("native_", 0) == 0) ++found;
        closedir(d);
    }
    CHECK(found >= 1);
}

// Real crash in a child process: the handler writes the report and passes the signal on (here to the default action),
// so the child dies by SIGSEGV. Addresses inside the test binary appear as <name>+0x<offset>.
TEST(crash_reports_chain_to_previous_handler) {
    const std::string dir = "/data/local/tmp/nlg_crash_chain_test";
    mkdir(dir.c_str(), 0700);
    auto reports = [&] {
        std::vector<std::string> out;
        if (DIR* d = opendir(dir.c_str())) {
            while (dirent* e = readdir(d))
                if (std::string(e->d_name).rfind("native_", 0) == 0) out.push_back(dir + "/" + e->d_name);
            closedir(d);
        }
        return out;
    };
    for (const auto& f : reports()) std::remove(f.c_str());
    nlg_crash_reports(dir.c_str());  // library lookup (dladdr) in the parent, not after fork
    nlg_crash_reports(nullptr);
    std::fflush(stdout);
    const pid_t pid = fork();
    CHECK(pid >= 0);
    if (pid < 0) return;
    if (pid == 0) {
        signal(SIGSEGV, SIG_DFL);  // previous handler: default action (no debuggerd tombstone)
        nlg_crash_reports(dir.c_str());
        raise(SIGSEGV);
        _exit(0);  // not reached if the signal is passed on
    }
    int status = 0;
    CHECK(waitpid(pid, &status, 0) == pid);
    CHECK(WIFSIGNALED(status) && WTERMSIG(status) == SIGSEGV);
    const auto list = reports();
    CHECK(list.size() == 1);
    if (list.empty()) return;
    std::FILE* f = std::fopen(list[0].c_str(), "r");
    CHECK(f != nullptr);
    if (!f) return;
    char buf[4096] = {};
    const size_t n = std::fread(buf, 1, sizeof buf - 1, f);
    std::fclose(f);
    const std::string text(buf, n);
    CHECK(text.find("SIGSEGV") != std::string::npos);
    CHECK(text.find("Engine: ") != std::string::npos);
    CHECK(text.find("nlg_engine_tests+0x") != std::string::npos);
}

// GPU messages (diag.h): only with crash reports enabled into a file, messages of one incident together
TEST(gpu_notes_written_only_when_enabled) {
    const std::string dir = "/data/local/tmp/nlg_gpu_note_test";
    mkdir(dir.c_str(), 0700);
    auto files = [&] {
        std::vector<std::string> out;
        if (DIR* d = opendir(dir.c_str())) {
            while (dirent* e = readdir(d))
                if (std::string(e->d_name).rfind("gpu_", 0) == 0) out.push_back(dir + "/" + e->d_name);
            closedir(d);
        }
        return out;
    };
    for (const auto& f : files()) std::remove(f.c_str());
    nlg::diag::gpu_note("off: logcat only");
    CHECK(files().empty());
    nlg_crash_reports(dir.c_str());
    nlg::diag::gpu_note("first message %d", 1);
    nlg::diag::gpu_note("second message");
    nlg_crash_reports(nullptr);
    nlg::diag::gpu_note("off again");
    const auto list = files();
    CHECK(list.size() == 1);
    if (list.size() != 1) return;
    std::FILE* f = std::fopen(list[0].c_str(), "r");
    CHECK(f != nullptr);
    if (!f) return;
    char buf[1024] = {};
    const size_t n = std::fread(buf, 1, sizeof buf - 1, f);
    std::fclose(f);
    const std::string text(buf, n);
    CHECK(text.find("first message 1") != std::string::npos);
    CHECK(text.find("second message") != std::string::npos);
    CHECK(text.find("off again") == std::string::npos);
}
