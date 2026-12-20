#include <errno.h>
#include <string.h>
#include <unistd.h>

#include <cups/raster.h>

static void put_str(char *dst, size_t cap, const char *s) {
    if (!dst || cap == 0) return;
    if (!s) {
        dst[0] = '\0';
        return;
    }
    strncpy(dst, s, cap - 1);
    dst[cap - 1] = '\0';
}

static int write_all(int fd, const void *buf, size_t len) {
    const char *p = (const char *)buf;
    while (len > 0) {
        ssize_t n = write(fd, p, len);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        p += n;
        len -= (size_t)n;
    }
    return 0;
}

int gp_write_page_header(
    int fd,
    const char *page_size,
    const char *media_type,
    const char *input_slot,
    int page_w_pt,
    int page_h_pt,
    int width_px,
    int height_px,
    int dpi,
    int color,
    int res_idx,
    int q_idx,
    int duplex
) {
    cups_page_header2_t h;
    memset(&h, 0, sizeof(h));
    int bpp = color ? 3 : 1;
    put_str(h.MediaClass, sizeof(h.MediaClass), input_slot);
    put_str(h.MediaType, sizeof(h.MediaType), media_type);
    put_str(h.cupsPageSizeName, sizeof(h.cupsPageSizeName), page_size);
    h.HWResolution[0] = h.HWResolution[1] = (unsigned)dpi;
    h.NumCopies = 1;
    h.PageSize[0] = (unsigned)page_w_pt;
    h.PageSize[1] = (unsigned)page_h_pt;
    h.cupsPageSize[0] = (float)page_w_pt;
    h.cupsPageSize[1] = (float)page_h_pt;
    h.cupsImagingBBox[2] = (float)page_w_pt;
    h.cupsImagingBBox[3] = (float)page_h_pt;
    h.cupsBorderlessScalingFactor = 1.0f;
    h.cupsWidth = (unsigned)width_px;
    h.cupsHeight = (unsigned)height_px;
    h.cupsBitsPerColor = 8;
    h.cupsBitsPerPixel = (unsigned)(8 * bpp);
    h.cupsBytesPerLine = (unsigned)(width_px * bpp);
    h.cupsColorOrder = 0;
    h.cupsColorSpace = color ? CUPS_CSPACE_RGB : CUPS_CSPACE_K;
    h.cupsNumColors = (unsigned)bpp;
    h.cupsCompression = (unsigned)(res_idx + 1);
    h.cupsRowFeed = (unsigned)(q_idx + 1);
    if (duplex > 0) {
        h.Duplex = 1;
        h.Tumble = (duplex == 2) ? 1 : 0;
    }
    return write_all(fd, &h, sizeof(h));
}
