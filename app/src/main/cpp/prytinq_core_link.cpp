// C-linkage shim so the Rust core can invoke HPCupsFilter.cpp's C++ entrypoint cleanly.
int PrytinqRunFilter(const char *ppdPath, const char *rasterPath, const char *options, const char *user, const char *title);

extern "C" int prytinq_hpcups_run_filter(
    const char *ppdPath,
    const char *rasterPath,
    const char *options,
    const char *user,
    const char *title
) {
    return PrytinqRunFilter(ppdPath, rasterPath, options, user, title);
}
