#include "../android/app/src/main/cpp/host_performance.h"
#include <cstdio>
#include <cstdlib>
#include <vector>

static void require(bool ok, const char* message) {
    if (!ok) {
        std::fprintf(stderr, "FAIL: %s\n", message);
        std::exit(1);
    }
}

int main() {
    // 1. 2+6 Helio G99 with cpu_capacity: 6x516 + 2x1024 -> 2 fast cores, mainThread
    {
        std::vector<CpuCoreInfo> cores;
        for (unsigned i = 0; i < 6; ++i) cores.push_back({i, 0, 516, 2000000});
        for (unsigned i = 6; i < 8; ++i) cores.push_back({i, 6, 1024, 2200000});
        auto sel = selectPerformanceCores(cores);
        require(sel.fastCpus == std::vector<unsigned>({6, 7}), "2+6 capacity selects 2 big cores");
        require(sel.policy == CorePolicy::mainThread, "2+6 uses mainThread policy");
    }

    // 2. 2+6 WITHOUT cpu_capacity (2.0 GHz vs 1.8 GHz -> 90% ratio would fail old >=60% check!)
    {
        std::vector<CpuCoreInfo> cores;
        for (unsigned i = 0; i < 6; ++i) cores.push_back({i, 0, -1, 1800000});
        for (unsigned i = 6; i < 8; ++i) cores.push_back({i, 6, -1, 2000000});
        auto sel = selectPerformanceCores(cores);
        require(sel.fastCpus == std::vector<unsigned>({6, 7}), "2+6 freq-only selects 2 big cores");
        require(sel.policy == CorePolicy::mainThread, "2+6 freq-only uses mainThread policy");
    }

    // 3. 4+4 Snapdragon 665 without capacity -> 4 big cores, allThreads
    {
        std::vector<CpuCoreInfo> cores;
        for (unsigned i = 0; i < 4; ++i) cores.push_back({i, 0, -1, 1804800});
        for (unsigned i = 4; i < 8; ++i) cores.push_back({i, 4, -1, 2016000});
        auto sel = selectPerformanceCores(cores);
        require(sel.fastCpus == std::vector<unsigned>({4, 5, 6, 7}), "4+4 selects 4 big cores");
        require(sel.policy == CorePolicy::allThreads, "4+4 uses allThreads policy");
    }

    // 4. 1+3+4 tri-cluster (300x4, 580x3, 1024x1): must include Prime + Performance (4..7), NOT just 1 Prime!
    {
        std::vector<CpuCoreInfo> cores;
        for (unsigned i = 0; i < 4; ++i) cores.push_back({i, 0, 300, 2000000});
        for (unsigned i = 4; i < 7; ++i) cores.push_back({i, 4, 580, 2800000});
        cores.push_back({7, 7, 1024, 3300000});
        auto sel = selectPerformanceCores(cores);
        require(sel.fastCpus == std::vector<unsigned>({4, 5, 6, 7}), "1+3+4 selects Prime + Performance (4 cores)");
        require(sel.policy == CorePolicy::allThreads, "1+3+4 uses allThreads policy");
    }

    // 5. 1+5+2 (Snapdragon 8 Gen 3): 2 little + 5 perf + 1 prime -> 6 fast cores
    {
        std::vector<CpuCoreInfo> cores;
        for (unsigned i = 0; i < 2; ++i) cores.push_back({i, 0, 320, 2260000});
        for (unsigned i = 2; i < 7; ++i) cores.push_back({i, 2, 700, 3150000});
        cores.push_back({7, 7, 1024, 3300000});
        auto sel = selectPerformanceCores(cores);
        require(sel.fastCpus.size() == 6, "1+5+2 selects 6 fast cores (excludes 2 little)");
        require(sel.policy == CorePolicy::allThreads, "1+5+2 uses allThreads policy");
    }

    // 6. Homogeneous & Overrides
    {
        std::vector<CpuCoreInfo> homo;
        for (unsigned i = 0; i < 4; ++i) homo.push_back({i, 0, 1024, 2000000});
        require(selectPerformanceCores(homo).policy == CorePolicy::none, "homogeneous has no affinity");

        std::vector<CpuCoreInfo> octo;
        for (unsigned i = 0; i < 4; ++i) octo.push_back({i, 0, 300, 1800000});
        for (unsigned i = 4; i < 8; ++i) octo.push_back({i, 4, 1024, 2400000});
        require(selectPerformanceCores(octo, CoreAffinityOverride::mainOnly).policy == CorePolicy::mainThread, "mainOnly override respected");
        require(selectPerformanceCores(octo, CoreAffinityOverride::off).policy == CorePolicy::none, "off override respected");
    }

    // 7. ADPF work duration sanitization
    {
        require(sanitizeAdpfWorkDurationNs(0) == 0, "0 ns dropped");
        require(sanitizeAdpfWorkDurationNs(-100) == 0, "negative dropped");
        require(sanitizeAdpfWorkDurationNs(12000000ll) == 12000000ll, "12 ms preserved");
        require(sanitizeAdpfWorkDurationNs(250000000ll) == 200000000ll, "250 ms clamped to 200 ms");
        require(sanitizeAdpfWorkDurationNs(600000000ll) == 0, "600 ms pause/resume spike dropped");
    }

    std::puts("HostPerformance passed: 2+6/4+4/1+3+4/1+5+2 clusters, overrides, ADPF sanitization");
    return 0;
}
