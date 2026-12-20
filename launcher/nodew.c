/*
 * Tiny executable that starts Node.js (libnode.so from nodejs-mobile).
 * It is packaged as libnodew.so so Android extracts it next to the app's native
 * libraries, where executing it is allowed. The app runs it like the `node` command.
 */
extern int _ZN4node5StartEiPPc(int argc, char *argv[]); /* node::Start(int, char**) */

int main(int argc, char *argv[]) {
    return _ZN4node5StartEiPPc(argc, argv);
}
