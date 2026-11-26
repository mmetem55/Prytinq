// Original code for this Android project — NOT from HPLIP.
#include "common_utils.h"
#include <cstdlib>
#include <cstring>

int createTempFile(char *szFileName, FILE **pFilePtr)
{
    if (szFileName == nullptr || szFileName[0] == '\0' || pFilePtr == nullptr) {
        return 0;
    }
    if (strstr(szFileName, "XXXXXX") == nullptr) {
        strcat(szFileName, "_XXXXXX");
    }
    int fd = mkstemp(szFileName);
    if (fd == -1) {
        return 0;
    }
    *pFilePtr = fdopen(fd, "w+");
    return fd;
}

// ---- Added for the full hpcups class set (see docs/THIRD-PARTY.md) -------------------------------------------------
#include <dlfcn.h>
int getHPLogLevel() { return 0; }
unsigned char IsChromeOs(void) { return 0; }
// HP's closed-source plugins (lj.so, hbpl1.so, ...) are not shipped; classes that need them fail to load here and are disabled in the catalog.
void *load_library(const char *szLibName) { return szLibName ? dlopen(szLibName, RTLD_NOW) : nullptr; }
void *load_plugin_library(enum UTILS_PLUGIN_LIBRARY_TYPE, const char *szPluginName) { return load_library(szPluginName); }
void *get_library_symbol(void *h, const char *sym) { return h ? dlsym(h, sym) : nullptr; }
void unload_library(void *h) { if (h) dlclose(h); }
enum UTILS_CONF_RESULT get_conf(const char *, const char *, char *, int) { return UTILS_CONF_FILE_NOT_FOUND; }
enum UTILS_CONF_RESULT get_key_value(const char *, const char *, const char *, char *, int) { return UTILS_CONF_FILE_NOT_FOUND; }
enum UTILS_PLUGIN_STATUS validate_plugin_version() { return UTILS_PLUGIN_STATUS_NOT_INSTALLED; }
