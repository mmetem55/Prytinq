/*
 * Platform layer for the Epson ESC/P-R library on Android (Bionic).
 *
 * Derived from epson-inkjet-printer-escpr-1.x src/linux_cmn.c
 *   Copyright (c) 2007 Seiko Epson Corporation  All rights reserved.
 *   Licensed GPL-2.0-or-later together with the rest of the driver (see COPYING).
 * Prytinq changes: the terminal helpers (_kbhit/_getch/termios) were dropped, the clock is
 * CLOCK_MONOTONIC in milliseconds, and the lock is a statically initialised mutex.
 */
#include <pthread.h>
#include <stdlib.h>
#include <time.h>
#include <unistd.h>

#include "lib/epson-typedefs.h"
#include "lib/epson-escpr-def.h"
#include "lib/epson-escpr-err.h"

static pthread_mutex_t g_mutex = PTHREAD_MUTEX_INITIALIZER;

void* epsmpMemAlloc(size_t s) { return malloc(s); }

void epsmpMemFree(void* p) { free(p); }

EPS_INT32 epsmpSleep(EPS_UINT32 t) { usleep(t); return 0; }

EPS_UINT32 epsmpGetTime(void)
{
	struct timespec ts;
	clock_gettime(CLOCK_MONOTONIC, &ts);
	return (EPS_UINT32)(ts.tv_sec * 1000u + ts.tv_nsec / 1000000u);
}

EPS_UINT32 epsmpGetLocalTime(EPS_LOCAL_TIME* epsTime)
{
	epsTime->year = 1900;
	epsTime->mon  = 1;
	epsTime->day  = 1;
	epsTime->hour = 1;
	epsTime->min  = 1;
	epsTime->sec  = 1;
	return 0;
}

EPS_INT32 epsmpLockSync(void)   { return pthread_mutex_lock(&g_mutex); }

EPS_INT32 epsmpUnlockSync(void) { return pthread_mutex_unlock(&g_mutex); }
