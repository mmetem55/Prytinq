/*
 * Re-entrant session API around Epson's ESC/P-R library (GPL-2.0-or-later, see COPYING and
 * docs/THIRD-PARTY.md). It is the Linux CUPS filter (epson-inkjet-printer-escpr src/filter.c) turned
 * from "read raster pages from stdin, write ESC/P-R to stdout" into "caller pushes raster lines,
 * the ESC/P-R byte stream goes to a sink callback". No CUPS, no stdin/stdout, no exit().
 *
 * One session at a time per process (the library keeps its job state in globals). escpr_open()
 * fails with ESCPR_ERR_BUSY while another session is open; escpr_close() releases it.
 * A session may be driven from different threads one call after another, never concurrently.
 */
#ifndef ESCPR_SESSION_H
#define ESCPR_SESSION_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Return values are the library's EPS_ERR_* codes (0 = ok, negative = error) plus: */
#define ESCPR_ERR_BUSY        (-9001)  /* another session is open */
#define ESCPR_ERR_BAD_STATE   (-9002)  /* call made in the wrong order */
#define ESCPR_ERR_BAD_ARG     (-9003)  /* unknown dpi / media / quality string, bad size */
#define ESCPR_ERR_UNSUPPORTED (-9004)  /* unknown duplex keyword */
#define ESCPR_ERR_SINK        (-9005)  /* the sink callback refused data (job aborted) */

/* Receives ESC/P-R bytes in order. Return non-zero to continue, 0 to abort the job. */
typedef int (*escpr_sink_fn)(void* ctx, const uint8_t* data, uint32_t len);

typedef struct escpr_session escpr_session;

/*
 * model printer model name (kept for diagnostics; the library does not need it for ESC/P-R) width_px/height_px size of the raster the caller will push,
 * in pixels at `dpi` dpi 360, 720, 300 or 600 (the filter's HWResolution values) color non-zero: RGB.
 */
escpr_session* escpr_open(const char* model, long width_px, long height_px, int dpi, int color,
                          const char* media, const char* quality, const char* duplex, const char* inputslot,
                          int brightness, int contrast, int saturation, int quiet,
                          escpr_sink_fn sink, void* sink_ctx);

/* Pages_remaining: how many pages follow this one (0 for the last or only page). */
int escpr_start_page(escpr_session* s, int pages_remaining);
/* One input row: width_px*3 bytes (RGB) or width_px bytes (gray). Rows are scaled to the printable area. */
int escpr_write_line(escpr_session* s, const uint8_t* line, int bytes);
int escpr_end_page(escpr_session* s, int last);
int escpr_end_job(escpr_session* s);
/* Ends the open page and the job (best effort) so the printer is left in a sane state. */
int escpr_cancel(escpr_session* s);
/* Frees the session and releases the single-session slot. Safe after any error; cancels an open job. */
void escpr_close(escpr_session* s);

int escpr_last_error(void);

#ifdef __cplusplus
}
#endif

#endif
