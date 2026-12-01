#pragma once

#include <atomic>
#include <cstdint>
#include <memory>
#include <string>

class MobileEngine {
public:
    MobileEngine(const std::string& model, const std::string& cache, int threads, const std::string& seed,
                 const std::string& provider = "", const std::string& runtime = "");
    ~MobileEngine();
    MobileEngine(const MobileEngine&) = delete;
    MobileEngine& operator=(const MobileEngine&) = delete;
    std::string command(const std::string& request);
    void cancel(std::int64_t generation);
private:
    struct Impl;
    std::unique_ptr<Impl> impl;
    std::atomic<std::int64_t> cancelledThrough{-1};
};
