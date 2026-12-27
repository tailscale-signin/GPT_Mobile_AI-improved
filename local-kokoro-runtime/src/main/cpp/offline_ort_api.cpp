#include <onnxruntime_c_api.h>

// No allocator, session, C++ type or ownership crosses the library boundary.
extern "C" __attribute__((visibility("default"))) const OrtApiBase* nexus_photo_cpu_runtime() noexcept {
    return OrtGetApiBase();
}
