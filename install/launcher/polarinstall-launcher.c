/*
 * PolarInstall launcher for Linux x64.
 *
 * Starts <dir>/jre/bin/java -jar <dir>/polarinstall-gui.jar [args...], where <dir> is the
 * directory this binary lives in. Libc only; no shell is involved, so paths may contain spaces.
 *
 * Build: gcc -O2 -Wall -Wextra -Werror -static-pie -o PolarInstall polarinstall-launcher.c
 *        (falls back to a dynamic build without -static-pie), then strip.
 */
#include <errno.h>
#include <limits.h>
#include <stdio.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>

#define MISSING_JRE_MSG \
    "PolarInstall: unpack the whole archive first (jre/ is missing next to PolarInstall)"

/* Writes the directory of /proc/self/exe (no trailing slash; empty for a file in /) to dir. */
static int app_dir(char *dir, size_t size) {
    char exe[PATH_MAX];
    ssize_t n = readlink("/proc/self/exe", exe, sizeof exe - 1);
    if (n <= 0)
        return -1;
    exe[n] = '\0';
    char *slash = strrchr(exe, '/');
    if (slash == NULL)
        return -1;
    *slash = '\0';
    if (strlen(exe) >= size)
        return -1;
    strcpy(dir, exe);
    return 0;
}

static void show_missing_jre_dialog(void) {
    char *const args[] = {
        "zenity", "--error", "--title=PolarInstall", "--text=" MISSING_JRE_MSG, NULL,
    };
    pid_t pid = fork();
    if (pid < 0)
        return;
    if (pid == 0) {
        execvp("zenity", args);
        _exit(127); /* zenity not installed: the stderr message below is the fallback */
    }
    while (waitpid(pid, NULL, 0) < 0 && errno == EINTR) {
    }
}

int main(int argc, char **argv) {
    char dir[PATH_MAX], java[PATH_MAX], jar[PATH_MAX];

    if (app_dir(dir, sizeof dir) != 0) {
        fputs("PolarInstall: cannot locate the launcher directory\n", stderr);
        return 1;
    }
    if ((size_t)snprintf(java, sizeof java, "%s/jre/bin/java", dir) >= sizeof java ||
        (size_t)snprintf(jar, sizeof jar, "%s/polarinstall-gui.jar", dir) >= sizeof jar) {
        fputs("PolarInstall: install path is too long\n", stderr);
        return 1;
    }

    if (access(java, X_OK) != 0) {
        show_missing_jre_dialog();
        fputs(MISSING_JRE_MSG "\n", stderr);
        return 1;
    }

    /* "java", "-jar", jar, argv[1..argc-1], NULL */
    char *child_argv[argc + 3];
    child_argv[0] = "java";
    child_argv[1] = "-jar";
    child_argv[2] = jar;
    for (int i = 1; i < argc; i++)
        child_argv[i + 2] = argv[i];
    child_argv[argc + 2] = NULL;

    execv(java, child_argv);
    fprintf(stderr, "PolarInstall: cannot start %s: %s\n", java, strerror(errno));
    return 1;
}
