#include <assert.h>
#include <stdio.h>
#include "../native/server.c"

int main(void) {
    xpc_object_t msg = xpc_dictionary_create(NULL, NULL, 0);
    assert(sleep_option(msg) == -1);
    xpc_dictionary_set_bool(msg, "disablesleep", false);
    assert(sleep_option(msg) == -1);
    xpc_dictionary_set_string(msg, "disablesleep", "1");
    assert(sleep_option(msg) == -1);
    xpc_dictionary_set_uint64(msg, "disablesleep", 1);
    assert(sleep_option(msg) == -1);
    xpc_dictionary_set_int64(msg, "disablesleep", 2);
    assert(sleep_option(msg) == -1);
    xpc_dictionary_set_int64(msg, "disablesleep", 0);
    assert(sleep_option(msg) == 0);
    xpc_dictionary_set_int64(msg, "disablesleep", 1);
    assert(sleep_option(msg) == 1);
    assert(!authorized(msg));
    const char *helper = "/Applications/DeskBaton.app/Contents/MacOS/deskbaton-sleep-helper";
    assert(same_bundle(helper, "/Applications/DeskBaton.app/Contents/MacOS/deskbaton-gui"));
    assert(same_bundle(helper, "/Applications/DeskBaton.app/Contents/MacOS/deskbaton"));
    assert(!same_bundle(helper, "/Applications/DeskBaton.app/Contents/MacOS/other"));
    assert(!same_bundle(helper, "/tmp/DeskBaton.app/Contents/MacOS/deskbaton-gui"));
    xpc_release(msg);
    puts("XPC 参数与安装目录检查通过");
}
