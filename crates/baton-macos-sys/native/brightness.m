#include <dlfcn.h>
#include <math.h>

#include "deskbaton_native.h"
#include "external_display.h"

static bool (*can_change)(CGDirectDisplayID);
static int32_t (*get_brightness)(CGDirectDisplayID, float *);
static int32_t (*set_brightness)(CGDirectDisplayID, float);

static int32_t brightness_display(uint32_t display_index, CGDirectDisplayID *id) {
    // 私有接口可能随系统版本缺失。函数指针在进程内复用，框架保持加载。
    static dispatch_once_t once;
    dispatch_once(&once, ^{
        void *framework = dlopen("/System/Library/PrivateFrameworks/DisplayServices.framework/DisplayServices",
                                 RTLD_LAZY | RTLD_LOCAL);
        if (framework) {
            can_change = dlsym(framework, "DisplayServicesCanChangeBrightness");
            get_brightness = dlsym(framework, "DisplayServicesGetBrightness");
            set_brightness = dlsym(framework, "DisplayServicesSetBrightness");
        }
    });
    if (!can_change || !get_brightness || !set_brightness) return DESKBATON_ERR_UNIMPLEMENTED;
    int32_t rc = deskbaton_cg_display(display_index, id);
    if (rc != DESKBATON_OK) return rc;
    return can_change(*id) ? DESKBATON_OK : DESKBATON_ERR_UNIMPLEMENTED;
}

int32_t deskbaton_brightness_get(uint32_t display_index, float *level) {
    CGDirectDisplayID id;
    int32_t rc = brightness_display(display_index, &id);
    if (rc != DESKBATON_OK) return rc;
    if (get_brightness(id, level) != 0 || !isfinite(*level) || *level < 0 || *level > 1) {
        return DESKBATON_ERR_IO;
    }
    return DESKBATON_OK;
}

int32_t deskbaton_brightness_set(uint32_t display_index, float level) {
    CGDirectDisplayID id;
    int32_t rc = brightness_display(display_index, &id);
    if (rc != DESKBATON_OK) return rc;
    return set_brightness(id, level) == 0 ? DESKBATON_OK : DESKBATON_ERR_IO;
}
