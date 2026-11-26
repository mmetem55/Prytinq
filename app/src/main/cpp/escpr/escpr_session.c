/*
 * Re-entrant session API over Epson's ESC/P-R library (see escpr_session.h).
 *
 * Derived from epson-inkjet-printer-escpr src/filter.c
 *   Copyright (C) Seiko Epson Corporation 2002-2016.
 *   This program is free software; you can redistribute it and/or modify it under the terms of
 *   the GNU General Public License as published by the Free Software Foundation; either version 2
 *   of the License, or (at your option) any later version. It is distributed WITHOUT ANY WARRANTY.
 *
 * What was changed for Prytinq (Android):
 *  - main()/stdin/stdout/exit() replaced by escpr_open/start_page/write_line/end_page/end_job and
 *    a sink callback (the library's SendCommand() calls escprSinkWrite() below).
 *  - The filter pulled rows with read(); this pushes them. The vertical/horizontal scaling and
 *    the PrintBand() calls are the filter's, row for row (single-sided path).
 *  - Duplex: the library does the printer-side work (job attribute, DP/binding commands, blank back page for an
 *    odd page count). What the original filter added is a 180-degree turn of every even page for long-edge
 *    binding ("DuplexNoTumble"); that is NOT done here, the caller must push those pages already rotated
 *    (JobRenderer does: it draws the page upside down, so no page buffer is needed). Short-edge ("DuplexTumble") needs nothing.
 *  - Job state lives in the library's globals, so one session is open at a time (atomic slot).
 */
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>

#include "escpr_session.h"
#include "lib/epson-escpr-api.h"
#include "lib/epson-escpr-pvt.h"
#include "lib/epson-escpr-services.h"
#include "lib/epson-escpr-mem.h"
#include "lib/epson-protocol.h"
#include "src/pipsDef.h"
#include "src/optBase.h"
#include "src/custompage.h"

#define WIDTH_BYTES(bits) (((bits) + 31) / 32 * 4)
#define ESCPR_HEADER_LENGTH   10   /* ESC + CLASS + ParamLen + CmdName */
#define ESCPR_SEND_DATA_LENGTH 7

/* Library globals (defined in lib/epson-escpr-api.c and linux platform code). */
extern EPS_INT32      libStatus;
extern EPS_PRINT_JOB  printJob;
extern EPS_UINT32     sendDataBufSize;
extern EPS_UINT8*     sendDataBuf;
extern EPS_UINT32     tmpLineBufSize;
extern EPS_UINT8*     tmpLineBuf;
extern EPS_CMN_FUNC   epsCmnFnc;
extern EPS_JOB_FUNCS  jobFnc;

EPS_ERR_CODE SetupJobAttrib(const EPS_JOB_ATTRIB*);
EPS_ERR_CODE SendStartJob(EPS_BOOL);
EPS_ERR_CODE PrintBand(const EPS_UINT8*, EPS_UINT32, EPS_UINT32*);

void*      epsmpMemAlloc(size_t);
void       epsmpMemFree(void*);
EPS_INT32  epsmpSleep(EPS_UINT32);
EPS_UINT32 epsmpGetTime(void);
EPS_UINT32 epsmpGetLocalTime(EPS_LOCAL_TIME*);
EPS_INT32  epsmpLockSync(void);
EPS_INT32  epsmpUnlockSync(void);

struct escpr_session {
	escpr_sink_fn sink;
	void*         sink_ctx;
	int           sink_failed;

	long   width_px, height_px;     /* caller's raster */
	int    in_bpp;                  /* input bytes per pixel: 3 (RGB) or 1 (gray) */
	double x_mag, y_mag;
	long   area_x, area_y;          /* printable area in pixels (output raster) */
	unsigned char* band;            /* one output row, RGB, padded to 4 bytes */
	long   band_stride;

	int  job_open;                  /* header sent, job not ended */
	int  page_open;
	long y_count;                   /* input rows received on this page */
	long next_i;                    /* next output row to print */

	EPS_JOB_ATTRIB attr;
	EPS_PRINTER_INN printer_a;      /* used by SetupJobAttrib (as in the filter) */
	EPS_PRINTER_INN printer_b;      /* ESC/P-R + LPR job functions */
};

static atomic_flag g_slot = ATOMIC_FLAG_INIT;
static struct escpr_session* g_cur = NULL;
static int g_last_error = 0;

int escpr_last_error(void) { return g_last_error; }

/* Called from SendCommand() in lib/epson-escpr-api.c (EPS_FILTER build). */
int escprSinkWrite(const EPS_UINT8* data, EPS_UINT32 len)
{
	struct escpr_session* s = g_cur;
	if (!s || !s->sink) return 0;
	if (len == 0) return 1;
	if (!s->sink(s->sink_ctx, data, len)) { s->sink_failed = 1; return 0; }
	return 1;
}

static int media_size_id(const char* name)
{
	if (strncmp(name, "Custom.", 7) == 0) return PM_MSID_USER;
	for (int j = 0; mediaSizeData[j].value != END_ARRAY; j++)
		if (strcmp(mediaSizeData[j].rsc_name, name) == 0) return mediaSizeData[j].value;
	return 0;
}

static int media_type_id(const char* rsc)
{
	for (int j = 0; mediaTypeData[j].value != END_ARRAY; j++)
		if (strcmp(mediaTypeData[j].rsc_name, rsc) == 0) return mediaTypeData[j].value;
	return 0;
}

static void lib_init(struct escpr_session* s)
{
	EPS_CMN_FUNC f;
	memset(&f, 0, sizeof(f));
	f.version     = EPS_CMNFUNC_VER_CUR;
	f.findCallback = NULL;
	f.memAlloc    = &epsmpMemAlloc;
	f.memFree     = &epsmpMemFree;
	f.sleep       = &epsmpSleep;
	f.getTime     = &epsmpGetTime;
	f.getLocalTime = &epsmpGetLocalTime;
	f.lockSync    = &epsmpLockSync;
	f.unlockSync  = &epsmpUnlockSync;
	f.stateCallback = NULL;
	memcpy(&epsCmnFnc, &f, sizeof(f));

	memset(&printJob, 0, sizeof(EPS_PRINT_JOB));
	memset(&s->printer_a, 0, sizeof(s->printer_a));
	printJob.printer    = &s->printer_a;
	printJob.jobStatus  = EPS_STATUS_NOT_INITIALIZED;
	printJob.pageStatus = EPS_STATUS_NOT_INITIALIZED;
	printJob.findStatus = EPS_STATUS_NOT_INITIALIZED;
	printJob.bComm      = TRUE;
	printJob.platform   = 0x04;   /* linux */
	libStatus = EPS_STATUS_NOT_INITIALIZED;
	sendDataBufSize = 0; sendDataBuf = NULL;
	tmpLineBufSize = 0;  tmpLineBuf = NULL;
	printJob.contData.sendData = NULL;
	printJob.contData.sendDataSize = 0;
	obsClear();
	memInspectEndian();
	libStatus = EPS_STATUS_INITIALIZED;
	s->printer_a.language = EPS_LANG_ESCPR;
}

static EPS_ERR_CODE lib_buffers(void)
{
	sendDataBufSize = (EPS_UINT32)(ESCPR_HEADER_LENGTH + ESCPR_SEND_DATA_LENGTH + (printJob.printableAreaWidth * printJob.bpp));
	sendDataBuf = (EPS_UINT8*)malloc(sendDataBufSize);
	if (!sendDataBuf) { sendDataBufSize = 0; return EPS_ERR_MEMORY_ALLOCATION; }
	memset(sendDataBuf, 0xFF, sendDataBufSize);
	tmpLineBufSize = (EPS_UINT32)(printJob.printableAreaWidth * printJob.bpp) + 256;
	tmpLineBuf = (EPS_UINT8*)malloc(tmpLineBufSize);
	if (!tmpLineBuf) { tmpLineBufSize = 0; return EPS_ERR_MEMORY_ALLOCATION; }
	memset(tmpLineBuf, 0xFF, tmpLineBufSize);
	return EPS_ERR_NONE;
}

static void release_lib_buffers(void)
{
	free(sendDataBuf); sendDataBuf = NULL; sendDataBufSize = 0;
	free(tmpLineBuf);  tmpLineBuf = NULL;  tmpLineBufSize = 0;
}

static int fail(int code) { g_last_error = code; return code; }

escpr_session* escpr_open(const char* model, long width_px, long height_px, int dpi, int color,
                          const char* media, const char* quality, const char* duplex, const char* inputslot,
                          int brightness, int contrast, int saturation, int quiet,
                          escpr_sink_fn sink, void* sink_ctx)
{
	(void)model;
	g_last_error = 0;
	if (!media || !quality || !sink || width_px <= 0 || height_px <= 0) { fail(ESCPR_ERR_BAD_ARG); return NULL; }
	int duplex_attr = EPS_DUPLEX_NONE;
	if (duplex && duplex[0] && strcmp(duplex, "None") != 0) {
		if      (strcmp(duplex, "DuplexNoTumble") == 0) duplex_attr = EPS_DUPLEX_LONG;
		else if (strcmp(duplex, "DuplexTumble") == 0)   duplex_attr = EPS_DUPLEX_SHORT;
		else { fail(ESCPR_ERR_UNSUPPORTED); return NULL; }
	}

	/* quality = "<MediaType>_<Quality>" (the filter's PPD value), split at the last '_' */
	const char* q = strrchr(quality, '_');
	if (!q || !q[1] || q == quality) { fail(ESCPR_ERR_BAD_ARG); return NULL; }

	if (atomic_flag_test_and_set(&g_slot)) { fail(ESCPR_ERR_BUSY); return NULL; }

	struct escpr_session* s = (struct escpr_session*)calloc(1, sizeof(*s));
	if (!s) { atomic_flag_clear(&g_slot); fail(EPS_ERR_MEMORY_ALLOCATION); return NULL; }
	s->sink = sink; s->sink_ctx = sink_ctx;
	s->width_px = width_px; s->height_px = height_px;
	s->in_bpp = color ? 3 : 1;

	EPS_JOB_ATTRIB* a = &s->attr;

	char mediaType[64];
	size_t mlen = (size_t)(q - quality);
	if (mlen >= sizeof(mediaType)) { fail(ESCPR_ERR_BAD_ARG); goto bad; }
	memcpy(mediaType, quality, mlen); mediaType[mlen] = 0;
	a->mediaTypeIdx = media_type_id(mediaType);
	if (strcmp(q, "_DRAFT") == 0 || strcmp(q, "_SUPERDRAFT") == 0) a->printQuality = EPS_MQID_DRAFT;
	else if (strcmp(q, "_NORMAL") == 0) a->printQuality = EPS_MQID_NORMAL;
	else a->printQuality = EPS_MQID_HIGH;

	a->colorMode = color ? EPS_CM_COLOR : EPS_CM_MONOCHROME;
	a->duplex = duplex_attr;

	const char* slot = inputslot ? inputslot : "";
	if      (strcmp(slot, "RearPaperFeed") == 0) a->paperSource = EPS_MPID_REAR;
	else if (!strcmp(slot, "Upper") || !strcmp(slot, "Cassette1") || !strcmp(slot, "Cassette")) a->paperSource = EPS_MPID_FRONT1;
	else if (!strcmp(slot, "Lower") || !strcmp(slot, "Cassette2")) a->paperSource = EPS_MPID_FRONT2;
	else if (!strcmp(slot, "Cassette3")) a->paperSource = EPS_MPID_FRONT3;
	else if (!strcmp(slot, "Cassette4")) a->paperSource = EPS_MPID_FRONT4;
	else if (!strcmp(slot, "Rear") || !strcmp(slot, "ManualFeed")) a->paperSource = EPS_MPID_REARMANUAL;
	else if (!strcmp(slot, "DiskTray")) a->paperSource = EPS_MPID_CDTRAY;
	else a->paperSource = EPS_MPID_AUTO;

	a->brightness = brightness; a->contrast = contrast; a->saturation = saturation;
	a->quietmode = (quiet >= 0 && quiet <= 3) ? quiet : 0;

	a->apfAutoCorrect = EPS_APF_ACT_STANDARD;
	a->sharpness = 0;
	a->colorPlane = EPS_CP_FULLCOLOR;
	a->paletteSize = 0;
	a->paletteData = NULL;
	a->copies = 1;
	a->feedDirection = EPS_FEEDDIR_PORTRAIT;
	a->printDirection = 0;
	a->pageNum = 1;
	a->version = 4;

	/* media: leading 'T' = borderless */
	const char* paper = media;
	if (paper[0] == 'T') { paper++; a->printLayout = EPS_MLID_BORDERLESS; }
	else a->printLayout = EPS_MLID_BORDERS;
	a->mediaSizeIdx = media_size_id(paper);
	int custom = (a->mediaSizeIdx == PM_MSID_USER);

	int base_dpi;
	switch (dpi) {
	case 360: a->inputResolution = EPS_IR_360X360; base_dpi = 360; break;
	case 720: a->inputResolution = EPS_IR_720X720; base_dpi = 720; break;
	case 300: a->inputResolution = EPS_IR_300X300; base_dpi = 300; break;
	case 600: a->inputResolution = EPS_IR_600X600; base_dpi = 600; break;
	default: fail(ESCPR_ERR_BAD_ARG); goto bad;
	}

	if (custom) {
		EPS_FLOAT cw = 0, ch = 0;
		if (convert_custom_pagesize_to_dot(paper, &cw, &ch, base_dpi) != 0) { fail(ESCPR_ERR_BAD_ARG); goto bad; }
		a->userDefWidth = cw; a->userDefHeight = ch;
		a->mediaSizeIdx = EPS_MSID_USER;
	}

	g_cur = s;
	lib_init(s);
	EPS_ERR_CODE err = SetupJobAttrib(a);
	if (err) { fail(err); goto bad; }
	if ((err = lib_buffers()) != 0) { fail(err); goto bad; }

	memset(&s->printer_b, 0, sizeof(s->printer_b));
	s->printer_b.language = EPS_LANG_ESCPR;
	s->printer_b.protocol = EPS_PROTOCOL_LPR;
	printJob.printer = &s->printer_b;
	prtSetupJobFunctions(printJob.printer, &jobFnc);

	if ((err = SendStartJob(FALSE)) != 0) { fail(s->sink_failed ? ESCPR_ERR_SINK : err); goto bad; }
	printJob.jobStatus = EPS_STATUS_ESTABLISHED;
	s->job_open = 1;

	s->area_x = (long)printJob.printableAreaWidth;
	s->area_y = (long)printJob.printableAreaHeight;
	if (custom) { s->area_x = width_px; s->area_y = height_px; }   /* the filter keeps custom sizes 1:1 */
	s->band_stride = WIDTH_BYTES(s->area_x * 3 * 8);
	s->band = (unsigned char*)malloc((size_t)s->band_stride);
	if (!s->band) { fail(EPS_ERR_MEMORY_ALLOCATION); goto bad; }
	memset(s->band, 0xff, (size_t)s->band_stride);
	s->x_mag = (double)s->area_x / (double)width_px;
	s->y_mag = (double)s->area_y / (double)height_px;
	return s;

bad:
	escpr_close(s);
	return NULL;
}

int escpr_start_page(escpr_session* s, int pages_remaining)
{
	if (!s || !s->job_open || s->page_open) return ESCPR_ERR_BAD_STATE;
	if (s->sink_failed) return ESCPR_ERR_SINK;
	/* the filter received "pages still to come": 0, 1, or 2 meaning "more than one" */
	int n = pages_remaining < 0 ? 0 : (pages_remaining > 2 ? 2 : pages_remaining);
	int err = epsStartPage(NULL, (EPS_UINT32)n);
	if (err) return s->sink_failed ? ESCPR_ERR_SINK : err;
	printJob.verticalOffset = 0;
	s->page_open = 1;
	s->y_count = 0;
	s->next_i = 0;
	memset(s->band, 0xff, (size_t)s->band_stride);
	return 0;
}

static int emit_row(struct escpr_session* s, const uint8_t* line)
{
	const int copy = (s->in_bpp == 1) ? 3 : 1;
	unsigned char* out = s->band;
	if (s->x_mag == 1) {
		if (s->in_bpp == 1) {
			for (long j = 0; j < s->area_x; j++) { out[j * 3] = out[j * 3 + 1] = out[j * 3 + 2] = line[j]; }
		} else {
			memcpy(out, line, (size_t)(s->width_px * 3));
		}
	} else {
		long x_count = 0;
		for (long j = 0; j < s->area_x; j++) {
			while (x_count == 0 || j > s->x_mag * x_count) x_count++;
			long src = x_count > s->width_px ? s->width_px : x_count;
			for (int k = 0; k < copy; k++)
				memcpy(out + j * 3 + k, line + (src - 1) * s->in_bpp, (size_t)s->in_bpp);
		}
	}
	EPS_UINT32 h = 1;
	int err = PrintBand(out, (EPS_UINT32)s->band_stride, &h);
	if (err == EPS_OUT_OF_BOUNDS) return 0;
	if (err) return s->sink_failed ? ESCPR_ERR_SINK : err;
	return 0;
}

int escpr_write_line(escpr_session* s, const uint8_t* line, int bytes)
{
	if (!s || !s->page_open || !line) return ESCPR_ERR_BAD_STATE;
	if (s->sink_failed) return ESCPR_ERR_SINK;
	if (bytes != (int)(s->width_px * s->in_bpp)) return ESCPR_ERR_BAD_ARG;
	if (s->y_count >= s->height_px) return 0;          /* surplus rows are ignored */
	s->y_count++;
	/* Output row i keeps using the latest input row k while i <= y_mag*k - 1 (or k is the last row) */
	while (s->next_i < s->area_y &&
	       ((double)s->next_i <= s->y_mag * (double)s->y_count - 1 || s->y_count >= s->height_px)) {
		int err = emit_row(s, line);
		if (err) return err;
		s->next_i++;
	}
	return 0;
}

int escpr_end_page(escpr_session* s, int last)
{
	(void)last;   /* the filter ends every single-sided page with epsEndPage(0) */
	if (!s || !s->page_open) return ESCPR_ERR_BAD_STATE;
	s->page_open = 0;
	int err = epsEndPage(0);
	if (err) return s->sink_failed ? ESCPR_ERR_SINK : err;
	return 0;
}

int escpr_end_job(escpr_session* s)
{
	if (!s || !s->job_open || s->page_open) return ESCPR_ERR_BAD_STATE;
	s->job_open = 0;
	int err = epsEndJob();
	release_lib_buffers();
	if (err) return s->sink_failed ? ESCPR_ERR_SINK : err;
	return 0;
}

int escpr_cancel(escpr_session* s)
{
	if (!s) return ESCPR_ERR_BAD_STATE;
	int err = 0;
	if (s->page_open) { s->page_open = 0; err = epsEndPage(FALSE); }
	if (s->job_open)  { s->job_open = 0;  int e2 = epsEndJob(); if (!err) err = e2; release_lib_buffers(); }
	return err;
}

void escpr_close(escpr_session* s)
{
	if (!s) return;
	if (s->job_open || s->page_open) escpr_cancel(s);
	release_lib_buffers();
	free(s->band);
	if (g_cur == s) g_cur = NULL;
	free(s);
	atomic_flag_clear(&g_slot);
}
