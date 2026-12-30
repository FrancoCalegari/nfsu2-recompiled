// CPU placement and ADPF frame hints for the guest. Guest threads run one at a
// time under the machine lock, so each one looks lightly loaded to the kernel
// scheduler even when together they fill a core. MediaTek's scheduler then
// leaves them on the little cores. Fast cores (everything above the lowest
// capacity/frequency tier) get guest threads, and the frame thread reports its
// work times (plus dxvk-submit when present) via ADPF (Android 12/13+).
#pragma once
#include "runtime_log.h"
#include <dirent.h>
#include <dlfcn.h>
#include <sched.h>
#include <unistd.h>
#include <algorithm>
#include <atomic>
#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

inline long readCpuValue(unsigned cpu, const char* file) {
    char path[96];
    std::snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%u/%s", cpu, file);
    long value = -1;
    if (FILE* input = std::fopen(path, "r")) {
        if (std::fscanf(input, "%ld", &value) != 1) value = -1;
        std::fclose(input);
    }
    return value;
}

inline int readCpuClusterId(unsigned cpu) {
    for (const char* file : {"cpufreq/related_cpus", "topology/core_siblings_list"}) {
        char path[96];
        std::snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%u/%s", cpu, file);
        if (FILE* input = std::fopen(path, "r")) {
            int first = -1;
            if (std::fscanf(input, "%d", &first) != 1) first = -1;
            std::fclose(input);
            if (first >= 0) return first;
        }
    }
    return -1;
}

enum class CorePolicy { none, mainThread, allThreads };
enum class CoreAffinityOverride { autoPolicy = 0, mainOnly = 1, off = 2 };

struct CpuCoreInfo {
    unsigned cpu = 0;
    int clusterId = -1;
    long capacity = -1;
    long maxFreq = -1;
};

struct CoreSelection {
    std::vector<unsigned> fastCpus;
    CorePolicy policy = CorePolicy::none;
    const char* source = "none";
};

inline CoreSelection selectPerformanceCores(const std::vector<CpuCoreInfo>& cores,
                                            CoreAffinityOverride overrideMode = CoreAffinityOverride::autoPolicy) {
    CoreSelection result;
    if (overrideMode == CoreAffinityOverride::off || cores.empty()) {
        result.source = "disabled";
        return result;
    }

    auto hasDistinctPositive = [&](auto getter) {
        long first = -1;
        bool distinct = false;
        for (const auto& c : cores) {
            long v = getter(c);
            if (v <= 0) return false;
            if (first < 0) first = v;
            else if (v != first) distinct = true;
        }
        return distinct;
    };

    bool useCapacity = hasDistinctPositive([](const CpuCoreInfo& c) { return c.capacity; });
    bool useFreq = !useCapacity && hasDistinctPositive([](const CpuCoreInfo& c) { return c.maxFreq; });
    if (!useCapacity && !useFreq) {
        result.source = "homogeneous";
        return result;
    }
    result.source = useCapacity ? "cpu_capacity" : "cpuinfo_max_freq";

    auto rawScore = [&](const CpuCoreInfo& c) {
        return useCapacity ? c.capacity : c.maxFreq;
    };

    // Group by clusterId when available so cores in the same clock domain stay together.
    auto clusterScore = [&](const CpuCoreInfo& c) {
        long best = rawScore(c);
        if (c.clusterId < 0) return best;
        for (const auto& other : cores) {
            if (other.clusterId == c.clusterId) best = std::max(best, rawScore(other));
        }
        return best;
    };

    long minScore = clusterScore(cores.front());
    for (const auto& c : cores) {
        minScore = std::min(minScore, clusterScore(c));
    }

    for (const auto& c : cores) {
        if (clusterScore(c) > minScore) result.fastCpus.push_back(c.cpu);
    }
    if (result.fastCpus.empty() || result.fastCpus.size() >= cores.size()) {
        result.fastCpus.clear();
        result.policy = CorePolicy::none;
        return result;
    }

    if (overrideMode == CoreAffinityOverride::mainOnly) {
        result.policy = CorePolicy::mainThread;
    } else {
        result.policy = result.fastCpus.size() >= 4 ? CorePolicy::allThreads : CorePolicy::mainThread;
    }
    return result;
}

inline std::atomic<int> g_coreAffinityOverride{0};

inline void setCoreAffinityOverride(int mode) {
    g_coreAffinityOverride.store(mode < 0 ? 0 : mode > 2 ? 2 : mode, std::memory_order_relaxed);
}

inline const cpu_set_t& performanceCores(CorePolicy* policy = nullptr) {
    static CorePolicy chosenPolicy = CorePolicy::none;
    static const cpu_set_t set = [] {
        constexpr unsigned maximum = 32;
        std::vector<CpuCoreInfo> cores;
        std::string report;
        for (unsigned cpu = 0; cpu < maximum; ++cpu) {
            long cap = readCpuValue(cpu, "cpu_capacity");
            long freq = readCpuValue(cpu, "cpufreq/cpuinfo_max_freq");
            if (cap <= 0 && freq <= 0) continue;
            int cluster = readCpuClusterId(cpu);
            cores.push_back(CpuCoreInfo{cpu, cluster, cap, freq});
            if (!report.empty()) report += ' ';
            report += std::to_string(cap > 0 ? cap : freq);
        }

        auto overrideMode = static_cast<CoreAffinityOverride>(g_coreAffinityOverride.load(std::memory_order_relaxed));
        CoreSelection sel = selectPerformanceCores(cores, overrideMode);
        cpu_set_t chosen;
        CPU_ZERO(&chosen);
        for (unsigned cpu : sel.fastCpus) CPU_SET(cpu, &chosen);
        chosenPolicy = sel.policy;
        NFS_RUNTIME_LOG(ANDROID_LOG_INFO, "NFSU2", "CPU cores (%s): %s; %zu fast; %s",
                        sel.source, report.c_str(), sel.fastCpus.size(),
                        chosenPolicy == CorePolicy::allThreads ? "guest threads on the fast cores" :
                        chosenPolicy == CorePolicy::mainThread ? "main guest thread on the fast cores" :
                        "no affinity");
        return chosen;
    }();
    if (policy) *policy = chosenPolicy;
    return set;
}

inline void stayOnPerformanceCores(bool mainThread = false) {
    CorePolicy policy = CorePolicy::none;
    const cpu_set_t& set = performanceCores(&policy);
    bool pin = policy == CorePolicy::allThreads || (policy == CorePolicy::mainThread && mainThread);
    if (pin && sched_setaffinity(0, sizeof set, &set)) {
        NFS_RUNTIME_LOG(ANDROID_LOG_WARN, "NFSU2", "Guest thread affinity refused: errno %d", errno);
    }
}

inline int64_t sanitizeAdpfWorkDurationNs(int64_t workNs) {
    // Drop pause/resume or long stall frames (> 500 ms) and cap spikes at 200 ms.
    if (workNs <= 0 || workNs > 500000000ll) return 0;
    return std::min<int64_t>(workNs, 200000000ll);
}

inline int32_t findThreadTidByName(const char* prefix) {
    if (!prefix || !*prefix) return -1;
    DIR* dir = opendir("/proc/self/task");
    if (!dir) return -1;
    int32_t found = -1;
    size_t prefixLen = std::strlen(prefix);
    while (struct dirent* entry = readdir(dir)) {
        if (entry->d_name[0] < '0' || entry->d_name[0] > '9') continue;
        char path[96];
        std::snprintf(path, sizeof path, "/proc/self/task/%s/comm", entry->d_name);
        if (FILE* f = std::fopen(path, "r")) {
            char comm[64]{};
            if (std::fgets(comm, sizeof comm, f)) {
                if (std::strncmp(comm, prefix, prefixLen) == 0) {
                    found = static_cast<int32_t>(std::atoi(entry->d_name));
                }
            }
            std::fclose(f);
        }
        if (found > 0) break;
    }
    closedir(dir);
    return found;
}

// How long the drawing thread may watch for its turn before it sleeps, in microseconds
// (guest_machine.h). Watching keeps a core busy, so only with four or more fast cores of
// 2.5 GHz or more; phones with fewer or slower ones (2+6 designs, eight little cores) sleep at once.
inline unsigned machineSpinFor(){
    const cpu_set_t& fast=performanceCores();long fastest=0;
    for(unsigned cpu=0;cpu<32;++cpu)fastest=std::max(fastest,readCpuValue(cpu,"cpufreq/cpuinfo_max_freq"));
    const unsigned spin=CPU_COUNT(&fast)>=4&&fastest>=2500000?100:0;
    NFS_RUNTIME_LOG(ANDROID_LOG_INFO,"NFSU2","Guest threads: fastest core %ld MHz, turn watch %u us",fastest/1000,spin);
    return spin;
}

// APerformanceHint is API 33 in the NDK headers' sense; this APK starts at API 29.
class FrameWorkHint {
    using Manager = struct APerformanceHintManager;
    using Session = struct APerformanceHintSession;
    int (*report_)(Session*, int64_t) = nullptr;
    int (*updateTarget_)(Session*, int64_t) = nullptr;
    Session* session_ = nullptr;
    int64_t lastTargetNs_ = 0;
    bool tried_ = false;
public:
    void reportFrame(int64_t workNanoseconds, int64_t targetNanoseconds) {
        if (!tried_) {
            tried_ = true;
            void* library = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);
            auto getManager = library ? reinterpret_cast<Manager* (*)()>(dlsym(library, "APerformanceHint_getManager")) : nullptr;
            auto create = library ? reinterpret_cast<Session* (*)(Manager*, const int32_t*, size_t, int64_t)>(dlsym(library, "APerformanceHint_createSession")) : nullptr;
            report_ = library ? reinterpret_cast<int (*)(Session*, int64_t)>(dlsym(library, "APerformanceHint_reportActualWorkDuration")) : nullptr;
            updateTarget_ = library ? reinterpret_cast<int (*)(Session*, int64_t)>(dlsym(library, "APerformanceHint_updateTargetWorkDuration")) : nullptr;
            int32_t self = gettid();
            int32_t submitTid = findThreadTidByName("dxvk-submit");
            int32_t tids[2] = {self, submitTid};
            size_t count = (submitTid > 0 && submitTid != self) ? 2 : 1;
            Manager* manager = getManager ? getManager() : nullptr;
            if (manager && create && report_ && targetNanoseconds > 0) {
                session_ = create(manager, tids, count, targetNanoseconds);
                lastTargetNs_ = targetNanoseconds;
            }
            NFS_RUNTIME_LOG(ANDROID_LOG_INFO, "NFSU2", "ADPF frame hints: %s (threads=%zu, dxvk-submit=%d)",
                            session_ ? "on" : "not available", count, int(submitTid));
        }
        if (!session_) return;
        if (updateTarget_ && targetNanoseconds > 0 && targetNanoseconds != lastTargetNs_) {
            if (updateTarget_(session_, targetNanoseconds) == 0) {
                lastTargetNs_ = targetNanoseconds;
            }
        }
        int64_t sanitized = sanitizeAdpfWorkDurationNs(workNanoseconds);
        if (sanitized > 0) report_(session_, sanitized);
    }
};
