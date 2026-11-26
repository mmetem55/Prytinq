// Original code for this Android project — NOT from CUPS or HPLIP.
#include <cups/raster.h>
#include <cups/ppd.h>
#include <unistd.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include <stdint.h>
#include <errno.h>

struct cups_raster_s {
    int fd;
    int swap;
    int version;
    unsigned remaining;   // bytes left of the current page's pixels
};

static int readFully(int fd, void *buf, size_t len)
{
    unsigned char *p = (unsigned char *) buf;
    size_t got = 0;
    while (got < len) {
        ssize_t n = read(fd, p + got, len - got);
        if (n < 0) { if (errno == EINTR) continue; return -1; }
        if (n == 0) return got == 0 ? 0 : -1;
        got += (size_t) n;
    }
    return 1;
}

cups_raster_t *cupsRasterOpen(int fd, cups_mode_t mode)
{
    if (mode != CUPS_RASTER_READ) return NULL;
    uint32_t sync;
    if (readFully(fd, &sync, 4) != 1) return NULL;
    cups_raster_t *r = (cups_raster_t *) calloc(1, sizeof(*r));
    r->fd = fd;
    switch (sync) {
        case 0x52615333: r->swap = 0; r->version = 3; break; // "RaS3"
        case 0x33536152: r->swap = 1; r->version = 3; break; // "3SaR"
        case 0x52615332: r->swap = 0; r->version = 2; break; // "RaS2"
        case 0x32536152: r->swap = 1; r->version = 2; break; // "2SaR"
        default: free(r); return NULL;
    }
    return r;
}

static void swap32(void *p, int n) {
    unsigned char *b = (unsigned char *) p;
    for (int i = 0; i < n; i++, b += 4) { unsigned char t = b[0]; b[0] = b[3]; b[3] = t; t = b[1]; b[1] = b[2]; b[2] = t; }
}

unsigned cupsRasterReadHeader2(cups_raster_t *r, cups_page_header2_t *h)
{
    if (!r) return 0;
    // Skip what is left of the previous page, if the caller did not read it all.
    unsigned char scratch[4096];
    while (r->remaining) { unsigned n = r->remaining < sizeof scratch ? r->remaining : sizeof scratch; if (readFully(r->fd, scratch, n) != 1) return 0; r->remaining -= n; }
    if (readFully(r->fd, h, sizeof(*h)) != 1) return 0;
    if (r->swap) {
        // Everything after the four 64-byte strings up to cupsMarkerType is 32-bit words (ints and floats).
        swap32(&h->AdvanceDistance, (int) ((offsetof(cups_page_header2_t, cupsString) + 16 * 64 - offsetof(cups_page_header2_t, AdvanceDistance)) / 4));
        // cupsString/cupsMarkerType/... are bytes; nothing else to swap.
    }
    r->remaining = h->cupsBytesPerLine * h->cupsHeight;
    return 1;
}

unsigned cupsRasterReadPixels(cups_raster_t *r, unsigned char *p, unsigned len)
{
    if (!r || len > r->remaining) return 0;
    if (readFully(r->fd, p, len) != 1) return 0;
    r->remaining -= len;
    return len;
}

unsigned cupsRasterWriteHeader2(cups_raster_t *, cups_page_header2_t *) { return 0; }
unsigned cupsRasterWritePixels(cups_raster_t *, unsigned char *, unsigned) { return 0; }
void cupsRasterClose(cups_raster_t *r) { free(r); }

// ---- PPD attributes ------------------------------------------------------------------------------------------

ppd_file_t *ppdOpenFile(const char *filename)
{
    if (!filename) return NULL;
    FILE *f = fopen(filename, "r");
    if (!f) return NULL;
    ppd_file_t *ppd = (ppd_file_t *) calloc(1, sizeof(*ppd));
    int cap = 0;
    char *line = NULL; size_t lcap = 0;
    while (getline(&line, &lcap, f) > 0) {
        if (line[0] != '*' || line[1] == '%') continue;
        char *colon = strchr(line, ':');
        if (!colon) continue;
        // Header: "*Name[ Spec][/Text]" before the colon.
        char head[200]; size_t hl = (size_t) (colon - line - 1); if (hl >= sizeof head) hl = sizeof head - 1;
        memcpy(head, line + 1, hl); head[hl] = 0;
        char *slash = strchr(head, '/');
        char text[81] = ""; if (slash) { strncpy(text, slash + 1, 80); *slash = 0; }
        char name[41] = "", spec[41] = "";
        char *sp = strchr(head, ' ');
        if (sp) { *sp = 0; strncpy(spec, sp + 1, 40); }
        strncpy(name, head, 40);
        char *v = colon + 1;
        while (*v == ' ' || *v == '\t') v++;
        size_t vl = strlen(v); while (vl && (v[vl - 1] == '\n' || v[vl - 1] == '\r')) v[--vl] = 0;
        if (vl >= 2 && v[0] == '"' && v[vl - 1] == '"') { v[--vl] = 0; v++; }
        ppd_attr_t *a = (ppd_attr_t *) calloc(1, sizeof(*a));
        strcpy(a->name, name); strcpy(a->spec, spec); strcpy(a->text, text); a->value = strdup(v);
        if (ppd->num_attrs == cap) { cap = cap ? cap * 2 : 64; ppd->attrs = (ppd_attr_t **) realloc(ppd->attrs, cap * sizeof(*ppd->attrs)); }
        ppd->attrs[ppd->num_attrs++] = a;
    }
    free(line); fclose(f);
    return ppd;
}

void ppdClose(ppd_file_t *ppd)
{
    if (!ppd) return;
    for (int i = 0; i < ppd->num_attrs; i++) { free(ppd->attrs[i]->value); free(ppd->attrs[i]); }
    free(ppd->attrs); free(ppd);
}

ppd_attr_t *ppdFindAttr(ppd_file_t *ppd, const char *name, const char *spec)
{
    if (!ppd || !name) return NULL;
    for (int i = 0; i < ppd->num_attrs; i++) {
        ppd_attr_t *a = ppd->attrs[i];
        if (!strcmp(a->name, name) && (!spec || !strcmp(a->spec, spec))) return a;
    }
    return NULL;
}
ppd_attr_t *ppdFindNextAttr(ppd_file_t *, const char *, const char *) { return NULL; }
