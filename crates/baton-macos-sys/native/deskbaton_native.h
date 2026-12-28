#ifndef DESKBATON_NATIVE_H
#define DESKBATON_NATIVE_H

#include <stdint.h>

uint64_t deskbaton_clipboard_revision(void);

/* 返回值约定：0 成功，负数为错误码。 */
#define DESKBATON_OK 0
#define DESKBATON_ERR_UNIMPLEMENTED (-1)
#define DESKBATON_ERR_NOT_FOUND (-2)
#define DESKBATON_ERR_IO (-3)

/* DDC/CI（Apple Silicon，经 IOAVService） */
typedef struct {
    char edid_uuid[64];
    char vendor[16];
    char model[64];
    char serial[64];
} deskbaton_display_info;

/* 枚举外接显示器，最多写入 capacity 项；返回实际台数（可能大于 capacity）。 */
int32_t deskbaton_ddc_list(deskbaton_display_info *out, uint32_t capacity);
/* display_index 为 deskbaton_ddc_list 中的序号；data 为不含主机源地址的 DDC/CI 报文。
 * 同一报文连发 write_cycles 次，每次前等 10 毫秒。 */
int32_t deskbaton_ddc_write(uint32_t display_index, const uint8_t *data, uint32_t len,
                            uint32_t write_cycles);
/* 在同一 IOAVService 上按 deskbaton_ddc_write 的方式发请求，等 reply_delay_ms 后读一次回包。 */
int32_t deskbaton_ddc_transact(uint32_t display_index, const uint8_t *data, uint32_t data_len,
                               uint32_t write_cycles, uint32_t reply_delay_ms, uint8_t *out,
                               uint32_t out_len);

/* 屏幕当前模式；width / height 为逻辑分辨率，pixel_* 为渲染分辨率，refresh_hz 为 0 表示未知。 */
typedef struct {
    uint32_t width;
    uint32_t height;
    uint32_t pixel_width;
    uint32_t pixel_height;
    double refresh_hz;
} deskbaton_screen_mode_info;

/* display_index 同 deskbaton_ddc_list；显示器不在 CoreGraphics 的在线列表中时返回 NOT_FOUND。 */
int32_t deskbaton_screen_mode(uint32_t display_index, deskbaton_screen_mode_info *out);

/* 指定外接屏的系统亮度，level 为 0–1。 */
int32_t deskbaton_brightness_get(uint32_t display_index, float *level);
int32_t deskbaton_brightness_set(uint32_t display_index, float level);

/* 默认输出设备。level 为 0–1，读取 muted 时 -1 表示不支持静音。 */
int32_t deskbaton_audio_get(float *level, int32_t *muted);
int32_t deskbaton_audio_output(char *name, uint32_t capacity);
int32_t deskbaton_audio_set_level(float level);
int32_t deskbaton_audio_set_mute(uint32_t muted);

/* 软件调光。gamma 表三个通道等长，取值 0–1；display_index 同 deskbaton_ddc_list。
 * get 最多写入 capacity 项，返回实际项数。 */
int32_t deskbaton_gamma_get(uint32_t display_index, float *red, float *green, float *blue,
                            uint32_t capacity);
int32_t deskbaton_gamma_set(uint32_t display_index, const float *red, const float *green,
                            const float *blue, uint32_t count);
/* 把所有显示器的 gamma 恢复为用户 ColorSync 描述文件中的值。 */
void deskbaton_gamma_restore_all(void);

/* 电源：begin 持有防空闲睡眠与防显示器睡眠断言，end 释放；两者都可重复调用。合盖睡眠由 Rust 侧经 pmset 控制。 */
int32_t deskbaton_stay_awake_begin(void);
int32_t deskbaton_stay_awake_end(void);
/* 声明一次本地用户活动，点亮显示输出。 */
int32_t deskbaton_wake_display(void);
int32_t deskbaton_request_sleep(void);
void deskbaton_device_status(int32_t *ac, int32_t *battery, int32_t *charging, int32_t *locked);
/* 唤醒时间戳（微秒），读取失败返回 -1。 */
int64_t deskbaton_wake_time(void);
/* 在当前线程跑 CFRunLoop。进入睡眠前传 1，恢复完整唤醒或取消睡眠传 0。 */
typedef void (*deskbaton_wake_cb)(int32_t sleeping, int64_t wake_time);
int32_t deskbaton_watch_wake(deskbaton_wake_cb cb);

/* 在主线程运行 NSApplication 事件循环（不显示 Dock 图标），全局热键依赖它分发事件；不返回。 */
void deskbaton_run_app_loop(void);

/* 弹出系统通知；message 为 UTF-8。 */
int32_t deskbaton_notify(const char *message);
/* 同上；用户点击通知时在访达中选中 path（UTF-8 文件路径）。 */
int32_t deskbaton_notify_reveal(const char *message, const char *path);

/* 服务菜单「用 DeskBaton 发送」：paths 为 count 个 UTF-8 文件路径，只在回调期间有效。 */
typedef void (*deskbaton_send_cb)(const char *const *paths, uint32_t count);
/* 在主线程登记服务提供者，对应 Info.plist 中 NSServices 的 NSMessage = sendFiles。 */
int32_t deskbaton_register_send_service(deskbaton_send_cb cb);

/* 安装版登录项与特权助手（SMAppService）。status：0 未登记，1 已启用，2 待用户允许。 */
int32_t deskbaton_login_item_status(void);
int32_t deskbaton_login_item_set(int32_t enabled);
int32_t deskbaton_helper_enabled(void);
int32_t deskbaton_helper_register(void);
int32_t deskbaton_helper_set_sleep_disabled(int32_t disabled);

#endif
