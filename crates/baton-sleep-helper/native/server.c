#include <Security/Security.h>
#include <dispatch/dispatch.h>
#include <limits.h>
#include <mach-o/dyld.h>
#include <stdlib.h>
#include <string.h>
#include <spawn.h>
#include <sys/wait.h>
#include <xpc/xpc.h>

extern char **environ;

static int run_pmset(int disabled) {
    pid_t pid = 0;
    const char *argv[] = {"/usr/bin/pmset", "-a", "disablesleep", disabled ? "1" : "0", NULL};
    if (posix_spawn(&pid, argv[0], NULL, NULL, (char *const *)argv, environ) != 0) {
        return -1;
    }
    int status = 0;
    if (waitpid(pid, &status, 0) < 0) {
        return -1;
    }
    return WIFEXITED(status) ? WEXITSTATUS(status) : -1;
}

static bool same_bundle(const char *helper, const char *client) {
    const char *suffix = "/Contents/MacOS/deskbaton-sleep-helper";
    size_t len = strlen(helper);
    if (len <= strlen(suffix) + 4) return false;
    size_t root = len - strlen(suffix);
    return strcmp(helper + root - 4, ".app/Contents/MacOS/deskbaton-sleep-helper") == 0 &&
           strncmp(helper, client, root) == 0 &&
           (strcmp(client + root, "/Contents/MacOS/deskbaton-gui") == 0 ||
            strcmp(client + root, "/Contents/MacOS/deskbaton") == 0);
}

// ad-hoc 签名没有固定 Team ID，按消息发送进程和本助手所在安装目录核对。
static bool authorized(xpc_object_t message) {
    SecCodeRef sender = NULL;
    if (SecCodeCreateWithXPCMessage(message, kSecCSDefaultFlags, &sender) != errSecSuccess)
        return false;
    CFDictionaryRef info = NULL;
    bool allowed = false;
    if (SecCodeCheckValidity(sender, kSecCSDefaultFlags, NULL) == errSecSuccess &&
        SecCodeCopySigningInformation((SecStaticCodeRef)sender, kSecCSDefaultFlags, &info) == errSecSuccess) {
        CFURLRef url = CFDictionaryGetValue(info, kSecCodeInfoMainExecutable);
        char path[PATH_MAX], helper[PATH_MAX], client[PATH_MAX];
        uint32_t size = sizeof(path);
        allowed = url && CFGetTypeID(url) == CFURLGetTypeID() &&
            _NSGetExecutablePath(path, &size) == 0 && realpath(path, helper) &&
            CFURLGetFileSystemRepresentation(url, true, (UInt8 *)path, sizeof(path)) &&
            realpath(path, client) && same_bundle(helper, client);
        CFRelease(info);
    }
    CFRelease(sender);
    return allowed;
}

static int sleep_option(xpc_object_t event) {
    xpc_object_t value = xpc_dictionary_get_value(event, "disablesleep");
    if (!value || xpc_get_type(value) != XPC_TYPE_INT64) return -1;
    int64_t disabled = xpc_int64_get_value(value);
    return disabled == 0 || disabled == 1 ? (int)disabled : -1;
}

static void handle_request(xpc_object_t event, xpc_connection_t peer) {
    if (xpc_get_type(event) != XPC_TYPE_DICTIONARY) return;
    int disabled = sleep_option(event);
    int rc = disabled < 0 || !authorized(event) ? -3 : run_pmset(disabled);
    xpc_object_t reply = xpc_dictionary_create_reply(event);
    if (reply) {
        xpc_dictionary_set_int64(reply, "rc", rc);
        xpc_connection_send_message(peer, reply);
        xpc_release(reply);
    }
}

void deskbaton_sleep_helper_serve(void) {
    xpc_connection_t service = xpc_connection_create_mach_service(
        "io.github.rossettaylm.deskbaton.sleep", dispatch_get_main_queue(),
        XPC_CONNECTION_MACH_SERVICE_LISTENER);
    if (!service) {
        return;
    }
    xpc_connection_set_event_handler(service, ^(xpc_object_t peer_object) {
        if (xpc_get_type(peer_object) != XPC_TYPE_CONNECTION) {
            return;
        }
        xpc_connection_t peer = (xpc_connection_t)peer_object;
        xpc_connection_set_event_handler(peer, ^(xpc_object_t event) {
            handle_request(event, peer);
        });
        xpc_connection_resume(peer);
    });
    xpc_connection_resume(service);
    dispatch_main();
}
