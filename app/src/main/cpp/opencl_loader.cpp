#include <CL/cl.h>
#include <dlfcn.h>

#include <cstdio>
#include <cstdlib>
#include <stdexcept>
#include <string>

namespace {
void* loadOpenCL() {
#ifdef KATAGO_CLVK
    const char* candidates[] = {"libkatago_clvk.so"};
#else
    // Both names must be explicitly exposed by Android's application namespace.
    const char* candidates[] = {"libOpenCL.so", "libOpenCL_system.so"};
#endif
    std::string errors;
    for (const char* candidate : candidates) {
        void* library = dlopen(candidate, RTLD_NOW | RTLD_LOCAL);
        if (library && dlsym(library, "clGetPlatformIDs")) return library;
        const char* reason = dlerror();
        errors += std::string(candidate) + ": " + (reason ? reason : "missing OpenCL entry points") + "\n";
        if (library) dlclose(library);
    }
    throw std::runtime_error(errors);
}

void* driver() {
    static void* library = loadOpenCL();
    return library;
}

template<class Function>
Function resolve(const char* name) {
    void* library = driver();
    auto function = reinterpret_cast<Function>(dlsym(library, name));
    if (!function)
        throw std::runtime_error(std::string("OpenCL entry point is missing: ") + name);
    return function;
}
}

cl_int CL_API_CALL clBuildProgram(
    cl_program program,
    cl_uint num_devices,
    const cl_device_id * device_list,
    const char * options,
    void (CL_CALLBACK * pfn_notify)(cl_program program, void * user_data),
    void * user_data
) {
    static const auto function = resolve<decltype(&clBuildProgram)>("clBuildProgram");
    return function(program, num_devices, device_list, options, pfn_notify, user_data);
}

cl_mem CL_API_CALL clCreateBuffer(
    cl_context context,
    cl_mem_flags flags,
    size_t size,
    void * host_ptr,
    cl_int * errcode_ret
) {
    static const auto function = resolve<decltype(&clCreateBuffer)>("clCreateBuffer");
    return function(context, flags, size, host_ptr, errcode_ret);
}

CL_API_PREFIX__VERSION_1_2_DEPRECATED cl_command_queue CL_API_CALL clCreateCommandQueue(
    cl_context context,
    cl_device_id device,
    cl_command_queue_properties properties,
    cl_int * errcode_ret
) {
    static const auto function = resolve<decltype(&clCreateCommandQueue)>("clCreateCommandQueue");
    return function(context, device, properties, errcode_ret);
}

cl_context CL_API_CALL clCreateContext(
    const cl_context_properties * properties,
    cl_uint num_devices,
    const cl_device_id * devices,
    void (CL_CALLBACK * pfn_notify)(const char * errinfo, const void * private_info, size_t cb, void * user_data),
    void * user_data,
    cl_int * errcode_ret
) {
    static const auto function = resolve<decltype(&clCreateContext)>("clCreateContext");
    return function(properties, num_devices, devices, pfn_notify, user_data, errcode_ret);
}

cl_kernel CL_API_CALL clCreateKernel(
    cl_program program,
    const char * kernel_name,
    cl_int * errcode_ret
) {
    static const auto function = resolve<decltype(&clCreateKernel)>("clCreateKernel");
    return function(program, kernel_name, errcode_ret);
}

cl_program CL_API_CALL clCreateProgramWithSource(
    cl_context context,
    cl_uint count,
    const char ** strings,
    const size_t * lengths,
    cl_int * errcode_ret
) {
    static const auto function = resolve<decltype(&clCreateProgramWithSource)>("clCreateProgramWithSource");
    return function(context, count, strings, lengths, errcode_ret);
}

cl_int CL_API_CALL clEnqueueNDRangeKernel(
    cl_command_queue command_queue,
    cl_kernel kernel,
    cl_uint work_dim,
    const size_t * global_work_offset,
    const size_t * global_work_size,
    const size_t * local_work_size,
    cl_uint num_events_in_wait_list,
    const cl_event * event_wait_list,
    cl_event * event
) {
    static const auto function = resolve<decltype(&clEnqueueNDRangeKernel)>("clEnqueueNDRangeKernel");
#ifdef KATAGO_CLVK
    // Keep only one kernel outstanding on the compatibility driver. The
    // previous asynchronous path reported a later policy read as the culprit.
    cl_event completion = nullptr;
    cl_int status = function(command_queue, kernel, work_dim, global_work_offset, global_work_size,
                             local_work_size, num_events_in_wait_list, event_wait_list, &completion);
    if (status == CL_SUCCESS) {
        status = clWaitForEvents(1, &completion);
        if (event) *event = completion;
        else clReleaseEvent(completion);
    }
    if (status != CL_SUCCESS) {
        char name[160] = {};
        static const auto info = resolve<decltype(&clGetKernelInfo)>("clGetKernelInfo");
        info(kernel, CL_KERNEL_FUNCTION_NAME, sizeof(name), name, nullptr);
        const std::string detail = std::string("Vulkan kernel failed: ") + name +
            " (OpenCL " + std::to_string(status) + ")";
        if (const char* path = std::getenv("KATAGO_MOBILE_GPU_LOG")) {
            if (auto* file = std::fopen(path, "a")) {
                std::fprintf(file, "%s\n", detail.c_str());
                std::fclose(file);
            }
        }
        throw std::runtime_error(detail);
    }
    return status;
#else
    return function(command_queue, kernel, work_dim, global_work_offset, global_work_size, local_work_size, num_events_in_wait_list, event_wait_list, event);
#endif
}

cl_int CL_API_CALL clEnqueueReadBuffer(
    cl_command_queue command_queue,
    cl_mem buffer,
    cl_bool blocking_read,
    size_t offset,
    size_t size,
    void * ptr,
    cl_uint num_events_in_wait_list,
    const cl_event * event_wait_list,
    cl_event * event
) {
    static const auto function = resolve<decltype(&clEnqueueReadBuffer)>("clEnqueueReadBuffer");
    return function(command_queue, buffer, blocking_read, offset, size, ptr, num_events_in_wait_list, event_wait_list, event);
}

cl_int CL_API_CALL clEnqueueWriteBuffer(
    cl_command_queue command_queue,
    cl_mem buffer,
    cl_bool blocking_write,
    size_t offset,
    size_t size,
    const void * ptr,
    cl_uint num_events_in_wait_list,
    const cl_event * event_wait_list,
    cl_event * event
) {
    static const auto function = resolve<decltype(&clEnqueueWriteBuffer)>("clEnqueueWriteBuffer");
    return function(command_queue, buffer, blocking_write, offset, size, ptr, num_events_in_wait_list, event_wait_list, event);
}

cl_int CL_API_CALL clFinish(
    cl_command_queue command_queue
) {
    static const auto function = resolve<decltype(&clFinish)>("clFinish");
    return function(command_queue);
}

cl_int CL_API_CALL clFlush(
    cl_command_queue command_queue
) {
    static const auto function = resolve<decltype(&clFlush)>("clFlush");
    return function(command_queue);
}

cl_int CL_API_CALL clGetDeviceIDs(
    cl_platform_id platform,
    cl_device_type device_type,
    cl_uint num_entries,
    cl_device_id * devices,
    cl_uint * num_devices
) {
    static const auto function = resolve<decltype(&clGetDeviceIDs)>("clGetDeviceIDs");
    return function(platform, device_type, num_entries, devices, num_devices);
}

cl_int CL_API_CALL clGetDeviceInfo(
    cl_device_id device,
    cl_device_info param_name,
    size_t param_value_size,
    void * param_value,
    size_t * param_value_size_ret
) {
    static const auto function = resolve<decltype(&clGetDeviceInfo)>("clGetDeviceInfo");
    return function(device, param_name, param_value_size, param_value, param_value_size_ret);
}

cl_int CL_API_CALL clGetEventProfilingInfo(
    cl_event event,
    cl_profiling_info param_name,
    size_t param_value_size,
    void * param_value,
    size_t * param_value_size_ret
) {
    static const auto function = resolve<decltype(&clGetEventProfilingInfo)>("clGetEventProfilingInfo");
    return function(event, param_name, param_value_size, param_value, param_value_size_ret);
}

cl_int CL_API_CALL clGetPlatformIDs(
    cl_uint num_entries,
    cl_platform_id * platforms,
    cl_uint * num_platforms
) {
    static const auto function = resolve<decltype(&clGetPlatformIDs)>("clGetPlatformIDs");
    return function(num_entries, platforms, num_platforms);
}

cl_int CL_API_CALL clGetPlatformInfo(
    cl_platform_id platform,
    cl_platform_info param_name,
    size_t param_value_size,
    void * param_value,
    size_t * param_value_size_ret
) {
    static const auto function = resolve<decltype(&clGetPlatformInfo)>("clGetPlatformInfo");
    return function(platform, param_name, param_value_size, param_value, param_value_size_ret);
}

cl_int CL_API_CALL clGetProgramBuildInfo(
    cl_program program,
    cl_device_id device,
    cl_program_build_info param_name,
    size_t param_value_size,
    void * param_value,
    size_t * param_value_size_ret
) {
    static const auto function = resolve<decltype(&clGetProgramBuildInfo)>("clGetProgramBuildInfo");
    return function(program, device, param_name, param_value_size, param_value, param_value_size_ret);
}

cl_int CL_API_CALL clReleaseCommandQueue(
    cl_command_queue command_queue
) {
    static const auto function = resolve<decltype(&clReleaseCommandQueue)>("clReleaseCommandQueue");
    return function(command_queue);
}

cl_int CL_API_CALL clReleaseContext(
    cl_context context
) {
    static const auto function = resolve<decltype(&clReleaseContext)>("clReleaseContext");
    return function(context);
}

cl_int CL_API_CALL clReleaseEvent(
    cl_event event
) {
    static const auto function = resolve<decltype(&clReleaseEvent)>("clReleaseEvent");
    return function(event);
}

cl_int CL_API_CALL clReleaseKernel(
    cl_kernel kernel
) {
    static const auto function = resolve<decltype(&clReleaseKernel)>("clReleaseKernel");
    return function(kernel);
}

cl_int CL_API_CALL clReleaseMemObject(
    cl_mem memobj
) {
    static const auto function = resolve<decltype(&clReleaseMemObject)>("clReleaseMemObject");
    return function(memobj);
}

cl_int CL_API_CALL clReleaseProgram(
    cl_program program
) {
    static const auto function = resolve<decltype(&clReleaseProgram)>("clReleaseProgram");
    return function(program);
}

cl_int CL_API_CALL clSetKernelArg(
    cl_kernel kernel,
    cl_uint arg_index,
    size_t arg_size,
    const void * arg_value
) {
    static const auto function = resolve<decltype(&clSetKernelArg)>("clSetKernelArg");
    return function(kernel, arg_index, arg_size, arg_value);
}

cl_int CL_API_CALL clWaitForEvents(
    cl_uint num_events,
    const cl_event * event_list
) {
    static const auto function = resolve<decltype(&clWaitForEvents)>("clWaitForEvents");
    return function(num_events, event_list);
}
