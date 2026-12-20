/*
 * Tiny executable that starts Node.js (libnode.so from nodejs-mobile).
 * It is packaged as libnodew.so so Android extracts it next to the app's native
 * libraries, where executing it is allowed. The app runs it like the `node` command.
 *
 * Native addons (rollup, esbuild helpers, tailwind, lightningcss ...) call napi_* functions
 * without linking to libnode.so, so those symbols must be in the process-wide symbol scope.
 * Libraries named in LD_PRELOAD are, so the launcher starts itself once more with
 * LD_PRELOAD=libnode.so and then removes the variable again so that child processes
 * (sh, esbuild ...) do not load the 60 MB library for nothing.
 */
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

extern int _ZN4node5StartEiPPc(int argc, char *argv[]); /* node::Start(int, char**) */

int main(int argc, char *argv[]) {
    if (getenv("NODEW_REEXEC") == NULL) {
        char self[PATH_MAX];
        ssize_t n = readlink("/proc/self/exe", self, sizeof(self) - 1);
        if (n > 0) {
            self[n] = '\0';
            char *slash = strrchr(self, '/');
            if (slash != NULL) {
                char lib[PATH_MAX + 16];
                *slash = '\0';
                snprintf(lib, sizeof(lib), "%s/libnode.so", self);
                *slash = '/';
                setenv("LD_PRELOAD", lib, 1);
                setenv("NODEW_REEXEC", "1", 1);
                execv(self, argv);
                /* exec failed: continue without the preload */
            }
        }
    } else {
        unsetenv("NODEW_REEXEC");
        unsetenv("LD_PRELOAD");
    }
    return _ZN4node5StartEiPPc(argc, argv);
}
