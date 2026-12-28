#import <CoreFoundation/CoreFoundation.h>
#import <Foundation/Foundation.h>
#import <CoreGraphics/CGSession.h>
#import <IOKit/ps/IOPowerSources.h>
#import <IOKit/ps/IOPSKeys.h>
#import <IOKit/IOKitLib.h>
#import <IOKit/IOMessage.h>
#import <IOKit/pwr_mgt/IOPMLib.h>
#include <sys/sysctl.h>
#include <sys/time.h>

#include "deskbaton_native.h"

static IOPMAssertionID g_idle_assertion = kIOPMNullAssertionID;
static IOPMAssertionID g_display_assertion = kIOPMNullAssertionID;
static IOPMAssertionID g_user_activity = kIOPMNullAssertionID;
static io_connect_t g_root_port = MACH_PORT_NULL;
static deskbaton_wake_cb g_wake_cb;

static void release_assertion(IOPMAssertionID *id) {
    if (*id != kIOPMNullAssertionID) {
        IOPMAssertionRelease(*id);
        *id = kIOPMNullAssertionID;
    }
}

int32_t deskbaton_stay_awake_begin(void) {
    if (g_idle_assertion == kIOPMNullAssertionID &&
        IOPMAssertionCreateWithName(kIOPMAssertPreventUserIdleSystemSleep, kIOPMAssertionLevelOn,
                                    CFSTR("DeskBaton stay awake"),
                                    &g_idle_assertion) != kIOReturnSuccess) {
        g_idle_assertion = kIOPMNullAssertionID;
        return DESKBATON_ERR_IO;
    }
    if (g_display_assertion == kIOPMNullAssertionID &&
        IOPMAssertionCreateWithName(kIOPMAssertPreventUserIdleDisplaySleep, kIOPMAssertionLevelOn,
                                    CFSTR("DeskBaton stay awake"),
                                    &g_display_assertion) != kIOReturnSuccess) {
        release_assertion(&g_idle_assertion);
        return DESKBATON_ERR_IO;
    }
    return DESKBATON_OK;
}

int32_t deskbaton_stay_awake_end(void) {
    release_assertion(&g_display_assertion);
    release_assertion(&g_idle_assertion);
    return DESKBATON_OK;
}

int32_t deskbaton_request_sleep(void) {
    io_connect_t port = IOPMFindPowerManagement(MACH_PORT_NULL);
    if (port == MACH_PORT_NULL) return DESKBATON_ERR_IO;
    IOReturn rc = IOPMSleepSystem(port);
    IOServiceClose(port);
    return rc == kIOReturnSuccess ? DESKBATON_OK : DESKBATON_ERR_IO;
}

int32_t deskbaton_wake_display(void) {
    IOReturn rc = IOPMAssertionDeclareUserActivity(CFSTR("DeskBaton take over"), kIOPMUserActiveLocal,
                                                   &g_user_activity);
    return rc == kIOReturnSuccess ? DESKBATON_OK : DESKBATON_ERR_IO;
}

int64_t deskbaton_wake_time(void) {
    struct timeval time = {0};
    size_t size = sizeof(time);
    if (sysctlbyname("kern.waketime", &time, &size, NULL, 0) != 0 || size != sizeof(time)) {
        return -1;
    }
    return (int64_t)time.tv_sec * 1000000 + time.tv_usec;
}

static void power_callback(void *refcon, io_service_t service, uint32_t messageType, void *arg) {
    (void)refcon;
    (void)service;
    switch (messageType) {
        case kIOMessageCanSystemSleep:
            IOAllowPowerChange(g_root_port, (long)arg);
            break;
        case kIOMessageSystemWillSleep:
            // 必须在同意睡眠之前采样，工作线程可能到暗唤醒时才有机会运行。
            if (g_wake_cb) {
                g_wake_cb(1, deskbaton_wake_time());
            }
            IOAllowPowerChange(g_root_port, (long)arg);
            break;
        case kIOMessageSystemWillNotSleep:
        case kIOMessageSystemHasPoweredOn:
            if (g_wake_cb) {
                g_wake_cb(0, deskbaton_wake_time());
            }
            break;
        default:
            break;
    }
}

int32_t deskbaton_watch_wake(deskbaton_wake_cb cb) {
    g_wake_cb = cb;
    IONotificationPortRef notify = NULL;
    io_object_t notifier = IO_OBJECT_NULL;
    g_root_port = IORegisterForSystemPower(NULL, &notify, power_callback, &notifier);
    if (g_root_port == MACH_PORT_NULL || notify == NULL) {
        return DESKBATON_ERR_IO;
    }
    CFRunLoopAddSource(CFRunLoopGetCurrent(), IONotificationPortGetRunLoopSource(notify),
                       kCFRunLoopDefaultMode);
    CFRunLoopRun();
    return DESKBATON_OK;
}

void deskbaton_device_status(int32_t *ac, int32_t *battery, int32_t *charging, int32_t *locked) {
    @autoreleasepool {
        *ac = *battery = *charging = *locked = -1;
        NSDictionary *session = CFBridgingRelease(CGSessionCopyCurrentDictionary());
        // 已登录的前台会话在解锁时通常没有 ScreenIsLocked 键。
        NSNumber *flag = session[@"CGSSessionScreenIsLocked"];
        if (flag) {
            *locked = flag.boolValue;
        } else if ([session[(__bridge NSString *)kCGSessionOnConsoleKey] boolValue] &&
                   [session[(__bridge NSString *)kCGSessionLoginDoneKey] boolValue]) {
            *locked = 0;
        }

        CFTypeRef info = IOPSCopyPowerSourcesInfo();
        if (!info) return;
        NSArray *sources = CFBridgingRelease(IOPSCopyPowerSourcesList(info));
        for (id source in sources) {
            NSDictionary *d = (__bridge NSDictionary *)IOPSGetPowerSourceDescription(info, (__bridge CFTypeRef)source);
            if (![d[@kIOPSTypeKey] isEqual:@kIOPSInternalBatteryType]) continue;
            NSString *state = d[@kIOPSPowerSourceStateKey];
            if ([state isEqual:@kIOPSACPowerValue]) *ac = 1;
            if ([state isEqual:@kIOPSBatteryPowerValue]) *ac = 0;
            NSNumber *value = d[@kIOPSCurrentCapacityKey];
            double maximum = [d[@kIOPSMaxCapacityKey] doubleValue];
            if (value && maximum > 0 && value.doubleValue >= 0 && value.doubleValue <= maximum)
                *battery = (int32_t)lround(100 * value.doubleValue / maximum);
            if (d[@kIOPSIsChargingKey]) *charging = [d[@kIOPSIsChargingKey] boolValue];
            break;
        }
        CFRelease(info);
    }
}
