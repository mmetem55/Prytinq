/* Portability shim, NOT part of CUPS: a synthetic PPD (model name, page size) in place of a generated one. */
#ifndef GP_CUPS_SHIM_PPD_H
#define GP_CUPS_SHIM_PPD_H
#include <cups/cups.h>
#ifdef __cplusplus
extern "C" {
#endif
typedef struct ppd_option_s { char keyword[41]; char defchoice[41]; } ppd_option_t;
typedef struct ppd_size_s { int marked; char name[41]; float width, length, left, bottom, right, top; } ppd_size_t;
typedef struct ppd_file_s {
    char *modelname; char *nickname; char *default_pagesize; char *marked_pagesize;
    ppd_size_t size; ppd_option_t opt;
} ppd_file_t;
ppd_file_t *ppdOpenFile(const char *filename);
void ppdClose(ppd_file_t *ppd);
void ppdMarkDefaults(ppd_file_t *ppd);
int cupsMarkOptions(ppd_file_t *ppd, int num_options, cups_option_t *options);
ppd_size_t *ppdPageSize(ppd_file_t *ppd, const char *name);
ppd_option_t *ppdFindOption(ppd_file_t *ppd, const char *keyword);
#ifdef __cplusplus
}
#endif
#endif
