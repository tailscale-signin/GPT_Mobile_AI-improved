# The pinned registry eagerly probes every compiled accelerator. Keep CPU startup
# independent of vendor drivers; JNI explicitly registers only the selected GPU.
set(registry "${SOURCE_DIR}/ggml/src/ggml-backend-reg.cpp")
file(READ "${registry}" original)
set(patched "${original}")
foreach(backend vk opencl)
    set(needle "register_backend(ggml_backend_${backend}_reg());")
    set(replacement "/* GPTMobile: explicit ${backend} registration in JNI. */")
    string(FIND "${patched}" "${needle}" found)
    string(FIND "${patched}" "${replacement}" already_patched)
    if(found EQUAL -1 AND already_patched EQUAL -1)
        message(FATAL_ERROR "Pinned backend registry changed: ${backend}")
    endif()
    string(REPLACE "${needle}" "${replacement}" patched "${patched}")
endforeach()
if(NOT patched STREQUAL original)
    file(WRITE "${registry}" "${patched}")
endif()

# Instrument the exact selected backend without globally intercepting OpenCL.
set(opencl "${SOURCE_DIR}/ggml/src/ggml-opencl/ggml-opencl.cpp")
file(READ "${opencl}" opencl_original)
set(opencl_marker "#include \"gptmobile-opencl-trace.h\"")
string(FIND "${opencl_original}" "${opencl_marker}" opencl_patched)
if(opencl_patched EQUAL -1)
    set(opencl_needle "#include <CL/cl.h>")
    string(FIND "${opencl_original}" "${opencl_needle}" opencl_found)
    if(opencl_found EQUAL -1)
        message(FATAL_ERROR "Pinned OpenCL declarations changed")
    endif()
    string(REPLACE "${opencl_needle}" "${opencl_needle}\n${opencl_marker}" opencl_content "${opencl_original}")
    file(WRITE "${opencl}" "${opencl_content}")
endif()
configure_file("${CMAKE_CURRENT_LIST_DIR}/gguf_opencl_trace.h" "${SOURCE_DIR}/ggml/src/ggml-opencl/gptmobile-opencl-trace.h" COPYONLY)

# Preserve the shader identity in the JNI error, rather than stderr alone. The
# recorded ErrorUnknown otherwise cannot identify which model operation failed.
set(vulkan "${SOURCE_DIR}/ggml/src/ggml-vulkan/ggml-vulkan.cpp")
file(READ "${vulkan}" vulkan_original)
set(vulkan_throw "throw std::runtime_error(std::string(\"GGUF_VULKAN_SHADER=\") + pipeline->name + \"; \" + e.what());")
set(vulkan_catch "std::cerr << \"ggml_vulkan: compute pipeline creation failed for \" << pipeline->name << \": \" << e.what() << std::endl;\n        throw;")
string(FIND "${vulkan_original}" "${vulkan_catch}" vulkan_found)
string(FIND "${vulkan_original}" "GGUF_VULKAN_SHADER=" vulkan_patched)
if(vulkan_found EQUAL -1 AND vulkan_patched EQUAL -1)
    message(FATAL_ERROR "Pinned Vulkan pipeline failure handler changed")
endif()
if(NOT vulkan_found EQUAL -1)
    string(REPLACE "${vulkan_catch}" "std::cerr << \"ggml_vulkan: compute pipeline creation failed for \" << pipeline->name << \": \" << e.what() << std::endl;\n        ${vulkan_throw}" vulkan_content "${vulkan_original}")
    file(WRITE "${vulkan}" "${vulkan_content}")
endif()

# The pinned generator emits one byte array per module. Apply both sides of
# the storage transformation together and fail closed on upstream drift.
set(shader_dir "${SOURCE_DIR}/ggml/src/ggml-vulkan")
configure_file("${CMAKE_CURRENT_LIST_DIR}/gguf_shader_storage.h" "${shader_dir}/gguf_shader_storage.h" COPYONLY)
function(patch_shader_storage path header anchor inserted marker)
    file(READ "${path}" original)
    string(FIND "${original}" "${anchor}" match)
    if(match EQUAL -1)
        message(FATAL_ERROR "Pinned Vulkan shader storage hook changed in ${path}")
    endif()
    string(FIND "${original}" "${marker}" already_patched)
    if(already_patched EQUAL -1)
        string(REPLACE "${anchor}" "${inserted}\n${anchor}" patched "${original}")
        file(WRITE "${path}" "#include \"${header}\"\n${patched}")
    endif()
endfunction()

patch_shader_storage("${shader_dir}/vulkan-shaders/vulkan-shaders-gen.cpp" "../gguf_shader_storage.h"
    [=[            src << "const uint64_t " << name << "_len = " << data.size()]=]
    [=[            data = gguf_shader_storage::pack(data);]=]
    "gguf_shader_storage::pack(")
patch_shader_storage("${vulkan}" "gguf_shader_storage.h"
    [=[    vk::ShaderModuleCreateInfo shader_module_create_info({}, spv_size, reinterpret_cast<const uint32_t *>(spv_data));]=]
    [=[    const auto decoded_spirv = gguf_shader_storage::unpack(spv_data, spv_size);
    spv_data = decoded_spirv.data();]=]
    "gguf_shader_storage::unpack(")
