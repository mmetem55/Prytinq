/* Original code for this Android project, NOT from Gutenprint or CUPS. */
#include <cups/ppd.h>
#include <unistd.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include <stdint.h>
#include <stddef.h>
#include <errno.h>

struct cups_raster_s { int fd; int swap; unsigned remaining; };

static int read_fully(int fd, void *buf, size_t len)
{
    unsigned char *p = (unsigned char *)buf; size_t got = 0;
    while (got < len) {
        ssize_t n = read(fd, p + got, len - got);
        if (n < 0) { if (errno == EINTR) continue; return -1; }
        if (n == 0) return got == 0 ? 0 : -1;
        got += (size_t)n;
    }
    return 1;
}

cups_raster_t *cupsRasterOpen(int fd, cups_mode_t mode)
{
    uint32_t sync; cups_raster_t *r;
    if (mode != CUPS_RASTER_READ || read_fully(fd, &sync, 4) != 1) return NULL;
    r = (cups_raster_t *)calloc(1, sizeof(*r)); r->fd = fd;
    switch (sync) {
    case 0x52615333: case 0x52615332: r->swap = 0; break;
    case 0x33536152: case 0x32536152: r->swap = 1; break;
    default: free(r); return NULL;
    }
    return r;
}

static void swap32(void *p, int n)
{
    unsigned char *b = (unsigned char *)p; int i;
    for (i = 0; i < n; i++, b += 4) { unsigned char t = b[0]; b[0] = b[3]; b[3] = t; t = b[1]; b[1] = b[2]; b[2] = t; }
}

unsigned cupsRasterReadHeader2(cups_raster_t *r, cups_page_header2_t *h)
{
    unsigned char scratch[4096];
    if (!r) return 0;
    while (r->remaining) {
        unsigned n = r->remaining < sizeof scratch ? r->remaining : (unsigned)sizeof scratch;
        if (read_fully(r->fd, scratch, n) != 1) return 0;
        r->remaining -= n;
    }
    if (read_fully(r->fd, h, sizeof(*h)) != 1) return 0;
    if (r->swap)
        swap32(&h->AdvanceDistance, (int)((offsetof(cups_page_header2_t, cupsString) + 16 * 64 - offsetof(cups_page_header2_t, AdvanceDistance)) / 4));
    r->remaining = h->cupsBytesPerLine * h->cupsHeight;
    return 1;
}

unsigned cupsRasterReadPixels(cups_raster_t *r, unsigned char *p, unsigned len)
{
    if (!r || len > r->remaining) return 0;
    if (read_fully(r->fd, p, len) != 1) return 0;
    r->remaining -= len;
    return len;
}
unsigned cupsRasterWriteHeader2(cups_raster_t *r, cups_page_header2_t *h) { (void)r; (void)h; return 0; }
unsigned cupsRasterWritePixels(cups_raster_t *r, unsigned char *p, unsigned n) { (void)r; (void)p; (void)n; return 0; }
void cupsRasterClose(cups_raster_t *r) { free(r); }

/* ---- options ---------------------------------------------------------------------------------------------- */

int cupsParseOptions(const char *arg, int num_options, cups_option_t **options)
{
    const char *p = arg ? arg : "";
    cups_option_t *o = (cups_option_t *)calloc(64, sizeof(*o)); int n = num_options;
    *options = o;
    while (*p && n < 64) {
        char name[128], value[256]; int ni = 0, vi = 0;
        while (*p == ' ') p++;
        if (!*p) break;
        while (*p && *p != '=' && *p != ' ' && ni < 127) name[ni++] = *p++;
        name[ni] = 0;
        if (*p == '=') {
            char q = 0; p++;
            while (*p && (q || *p != ' ') && vi < 255) {
                if (!q && (*p == '\'' || *p == '"')) { q = *p++; continue; }
                if (q && *p == q) { q = 0; p++; continue; }
                value[vi++] = *p++;
            }
        }
        value[vi] = 0;
        o[n].name = strdup(name); o[n].value = strdup(value); n++;
    }
    return n;
}

const char *cupsGetOption(const char *name, int num_options, cups_option_t *options)
{
    int i;
    for (i = 0; i < num_options; i++) if (!strcasecmp(options[i].name, name)) return options[i].value;
    return NULL;
}

void cupsFreeOptions(int num_options, cups_option_t *options)
{
    int i;
    for (i = 0; i < num_options; i++) { free(options[i].name); free(options[i].value); }
    free(options);
}

/* ---- PPD -------------------------------------------------------------------------------------------------- */

static char *grab(const char *line, const char *key)
{
    size_t kl = strlen(key); const char *v; char *out; size_t l;
    if (strncmp(line, key, kl) != 0) return NULL;
    v = strchr(line + kl, ':'); if (!v) return NULL;
    v++; while (*v == ' ' || *v == '\t') v++;
    if (*v == '"') v++;
    out = strdup(v); l = strlen(out);
    while (l && (out[l - 1] == '\n' || out[l - 1] == '\r' || out[l - 1] == '"')) out[--l] = 0;
    return out;
}

ppd_file_t *ppdOpenFile(const char *filename)
{
    FILE *f; char *line = NULL; size_t cap = 0; ppd_file_t *ppd; char *v;
    if (!filename || !(f = fopen(filename, "r"))) return NULL;
    ppd = (ppd_file_t *)calloc(1, sizeof(*ppd));
    while (getline(&line, &cap, f) > 0) {
        if (!ppd->modelname && (v = grab(line, "*ModelName"))) ppd->modelname = v;
        else if (!ppd->nickname && (v = grab(line, "*NickName"))) ppd->nickname = v;
        else if (!ppd->default_pagesize && (v = grab(line, "*DefaultPageSize"))) ppd->default_pagesize = v;
    }
    free(line); fclose(f);
    return ppd;
}

void ppdClose(ppd_file_t *ppd)
{
    if (!ppd) return;
    free(ppd->modelname); free(ppd->nickname); free(ppd->default_pagesize); free(ppd->marked_pagesize); free(ppd);
}

void ppdMarkDefaults(ppd_file_t *ppd)
{
    free(ppd->marked_pagesize);
    ppd->marked_pagesize = ppd->default_pagesize ? strdup(ppd->default_pagesize) : NULL;
}

int cupsMarkOptions(ppd_file_t *ppd, int num_options, cups_option_t *options)
{
    const char *ps = cupsGetOption("PageSize", num_options, options);
    if (!ps) ps = cupsGetOption("media", num_options, options);
    if (ps) { free(ppd->marked_pagesize); ppd->marked_pagesize = strdup(ps); }
    return 0;
}

ppd_size_t *ppdPageSize(ppd_file_t *ppd, const char *name)
{
    (void)name;
    if (!ppd || !ppd->marked_pagesize) return NULL;
    memset(&ppd->size, 0, sizeof(ppd->size));
    ppd->size.marked = 1;
    strncpy(ppd->size.name, ppd->marked_pagesize, sizeof(ppd->size.name) - 1);
    return &ppd->size;
}

/* Stp* options: see gp_defaults.c, which reproduces cups-genppd's default for each parameter. */
extern const char *gp_ppd_default(const char *option_name);
ppd_option_t *ppdFindOption(ppd_file_t *ppd, const char *keyword)
{
    const char *d = gp_ppd_default(keyword);
    if (!d) return NULL;
    strncpy(ppd->opt.keyword, keyword, sizeof(ppd->opt.keyword) - 1);
    strncpy(ppd->opt.defchoice, d, sizeof(ppd->opt.defchoice) - 1);
    ppd->opt.defchoice[sizeof(ppd->opt.defchoice) - 1] = 0;
    return &ppd->opt;
}
