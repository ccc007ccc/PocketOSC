#pragma once

// The pinned ggml backend uses Vulkan-Hpp's dynamic dispatcher plus these
// four C entry points. Resolve all of them only in the private GPU process.
// CPU inference stays available even on a ROM with no system Vulkan loader.
#define VK_NO_PROTOTYPES
#include <vulkan/vulkan_core.h>
#include <dlfcn.h>
#include <type_traits>

inline PFN_vkGetInstanceProcAddr vkGetInstanceProcAddr = nullptr;
inline PFN_vkGetDeviceProcAddr vkGetDeviceProcAddr = nullptr;
inline PFN_vkGetPhysicalDeviceFeatures2 vkGetPhysicalDeviceFeatures2 = nullptr;
inline PFN_vkCmdCopyBuffer vkCmdCopyBuffer = nullptr;

inline bool loadVulkan() {
    // ggml's registry lives until process exit. Its function pointers must remain valid too.
    void *library = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!library) return false;
    auto load = [library](auto &function, const char *name) {
        function = reinterpret_cast<std::decay_t<decltype(function)>>(dlsym(library, name));
        return function != nullptr;
    };
    return load(vkGetInstanceProcAddr, "vkGetInstanceProcAddr") &&
           load(vkGetDeviceProcAddr, "vkGetDeviceProcAddr") &&
           load(vkGetPhysicalDeviceFeatures2, "vkGetPhysicalDeviceFeatures2") &&
           load(vkCmdCopyBuffer, "vkCmdCopyBuffer");
}
