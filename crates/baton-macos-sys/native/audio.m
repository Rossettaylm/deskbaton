#import <AudioToolbox/AudioHardwareService.h>
#include "deskbaton_native.h"

static const AudioObjectPropertyAddress mute_address = {
    kAudioDevicePropertyMute, kAudioDevicePropertyScopeOutput, kAudioObjectPropertyElementMain
};

static AudioDeviceID default_output(void) {
    AudioObjectPropertyAddress address = {
        kAudioHardwarePropertyDefaultOutputDevice, kAudioObjectPropertyScopeGlobal,
        kAudioObjectPropertyElementMain
    };
    AudioDeviceID device = kAudioObjectUnknown;
    UInt32 size = sizeof device;
    if (AudioObjectGetPropertyData(kAudioObjectSystemObject, &address, 0, NULL,
                                   &size, &device) != noErr) {
        return kAudioObjectUnknown;
    }
    return device;
}

int32_t deskbaton_audio_output(char *name, uint32_t capacity) {
    AudioDeviceID device = default_output();
    if (device == kAudioObjectUnknown) return DESKBATON_ERR_NOT_FOUND;
    AudioObjectPropertyAddress address = {
        kAudioObjectPropertyName, kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain
    };
    CFStringRef value = NULL;
    UInt32 size = sizeof(value);
    if (AudioObjectGetPropertyData(device, &address, 0, NULL, &size, &value) != noErr || !value)
        return DESKBATON_ERR_IO;
    Boolean ok = CFStringGetCString(value, name, capacity, kCFStringEncodingUTF8);
    CFRelease(value);
    return ok ? DESKBATON_OK : DESKBATON_ERR_IO;
}

static bool writable(AudioDeviceID device, const AudioObjectPropertyAddress *address) {
    Boolean settable = false;
    return AudioObjectHasProperty(device, address) &&
           AudioObjectIsPropertySettable(device, address, &settable) == noErr && settable;
}

static bool volume_address(AudioDeviceID device, AudioObjectPropertyAddress *address) {
    *address = (AudioObjectPropertyAddress){
        kAudioDevicePropertyVolumeScalar, kAudioDevicePropertyScopeOutput,
        kAudioObjectPropertyElementMain
    };
    if (writable(device, address)) {
        return true;
    }
    /* 只有分声道音量时，虚拟主音量保持声道间的平衡。 */
    address->mSelector = kAudioHardwareServiceDeviceProperty_VirtualMainVolume;
    return writable(device, address);
}

int32_t deskbaton_audio_get(float *level, int32_t *muted) {
    AudioDeviceID device = default_output();
    if (device == kAudioObjectUnknown) return DESKBATON_ERR_NOT_FOUND;
    AudioObjectPropertyAddress address;
    if (!volume_address(device, &address)) return DESKBATON_ERR_UNIMPLEMENTED;
    UInt32 size = sizeof *level;
    if (AudioObjectGetPropertyData(device, &address, 0, NULL, &size, level) != noErr) {
        return DESKBATON_ERR_IO;
    }

    UInt32 value = 0;
    size = sizeof value;
    *muted = -1;
    if (writable(device, &mute_address) &&
        AudioObjectGetPropertyData(device, &mute_address, 0, NULL, &size, &value) == noErr) {
        *muted = value != 0;
    }
    return DESKBATON_OK;
}

int32_t deskbaton_audio_set_level(float level) {
    AudioDeviceID device = default_output();
    if (device == kAudioObjectUnknown) return DESKBATON_ERR_NOT_FOUND;
    AudioObjectPropertyAddress address;
    if (!volume_address(device, &address)) return DESKBATON_ERR_UNIMPLEMENTED;
    return AudioObjectSetPropertyData(device, &address, 0, NULL, sizeof level, &level) == noErr
        ? DESKBATON_OK : DESKBATON_ERR_IO;
}

int32_t deskbaton_audio_set_mute(uint32_t muted) {
    AudioDeviceID device = default_output();
    if (device == kAudioObjectUnknown) return DESKBATON_ERR_NOT_FOUND;
    if (!writable(device, &mute_address)) return DESKBATON_ERR_UNIMPLEMENTED;
    return AudioObjectSetPropertyData(device, &mute_address, 0, NULL, sizeof muted, &muted) == noErr
        ? DESKBATON_OK : DESKBATON_ERR_IO;
}
