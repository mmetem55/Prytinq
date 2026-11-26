/* Portability shim, NOT part of CUPS: the few CUPS option/PPD calls Gutenprint's rastertogutenprint filter uses. */
#ifndef GP_CUPS_SHIM_CUPS_H
#define GP_CUPS_SHIM_CUPS_H
#include <cups/raster.h>
#ifdef __cplusplus
extern "C" {
#endif
#define CUPS_VERSION_MAJOR 2
#define CUPS_VERSION_MINOR 4
typedef struct cups_option_s { char *name; char *value; } cups_option_t;
int cupsParseOptions(const char *arg, int num_options, cups_option_t **options);
const char *cupsGetOption(const char *name, int num_options, cups_option_t *options);
void cupsFreeOptions(int num_options, cups_option_t *options);
#ifdef __cplusplus
}
#endif
#endif
