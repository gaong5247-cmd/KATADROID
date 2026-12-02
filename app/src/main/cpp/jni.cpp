#include "engine.h"

#include <jni.h>
#include <mutex>
#include <stdexcept>
#include <unordered_map>

#if defined(KATAGO_CLVK)
#define KATAGO_JNI(name) Java_io_github_gaong5247_katago_NativeVulkan_##name
#elif defined(USE_OPENCL_BACKEND)
#define KATAGO_JNI(name) Java_io_github_gaong5247_katago_NativeGpu_##name
#elif defined(USE_ONNX_BACKEND)
#define KATAGO_JNI(name) Java_io_github_gaong5247_katago_NativeOnnx_##name
#else
#define KATAGO_JNI(name) Java_io_github_gaong5247_katago_NativeCpu_##name
#endif

namespace {
std::mutex sessionsMutex;
std::unordered_map<jlong, std::shared_ptr<MobileEngine>> sessions;
jlong nextSession = 1;

std::shared_ptr<MobileEngine> session(jlong id) {
    std::lock_guard lock(sessionsMutex);
    auto it = sessions.find(id);
    if (it == sessions.end()) throw std::runtime_error("Engine session has been closed");
    return it->second;
}

std::string readBytes(JNIEnv* env, jbyteArray bytes) {
    const auto length = env->GetArrayLength(bytes);
    std::string result(static_cast<size_t>(length), '\0');
    env->GetByteArrayRegion(bytes, 0, length, reinterpret_cast<jbyte*>(result.data()));
    if (env->ExceptionCheck()) throw std::runtime_error("Could not read engine input");
    return result;
}

jbyteArray writeBytes(JNIEnv* env, const std::string& value) {
    auto output = env->NewByteArray(static_cast<jsize>(value.size()));
    if (output != nullptr)
        env->SetByteArrayRegion(output, 0, static_cast<jsize>(value.size()),
                               reinterpret_cast<const jbyte*>(value.data()));
    return output;
}

void fail(JNIEnv* env, const std::exception& error) {
    if (!env->ExceptionCheck())
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL KATAGO_JNI(open)(
    JNIEnv* env, jobject, jbyteArray model, jbyteArray cache, jint threads, jbyteArray seed,
    jbyteArray provider, jbyteArray runtime
) {
    try {
        auto engine = std::make_shared<MobileEngine>(
            readBytes(env, model), readBytes(env, cache), threads, readBytes(env, seed),
            readBytes(env, provider), readBytes(env, runtime));
        std::lock_guard lock(sessionsMutex);
        auto id = nextSession++;
        sessions.emplace(id, std::move(engine));
        return id;
    } catch (const std::exception& e) {
        fail(env, e);
        return 0;
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL KATAGO_JNI(call)(
    JNIEnv* env, jobject, jlong id, jbyteArray request
) {
    try {
        return writeBytes(env, session(id)->command(readBytes(env, request)));
    } catch (const std::exception& e) {
        fail(env, e);
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL KATAGO_JNI(cancel)(JNIEnv*, jobject, jlong id, jlong generation) {
    std::shared_ptr<MobileEngine> engine;
    {
        std::lock_guard lock(sessionsMutex);
        auto it = sessions.find(id);
        if (it != sessions.end()) engine = it->second;
    }
    if (engine) engine->cancel(generation);
}

extern "C" JNIEXPORT void JNICALL KATAGO_JNI(close)(JNIEnv*, jobject, jlong id) {
    std::shared_ptr<MobileEngine> engine;
    {
        std::lock_guard lock(sessionsMutex);
        auto it = sessions.find(id);
        if (it == sessions.end()) return;
        engine = std::move(it->second);
        sessions.erase(it);
    }
}
