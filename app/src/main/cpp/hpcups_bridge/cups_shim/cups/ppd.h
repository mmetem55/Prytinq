// Portability shim — see cups/raster.h. ppdOpenFile/ppdFindAttr/ppdClose over a plain-text list of
// `*Name Spec/Text: "value"` lines (a real PPD works unchanged; the app ships a trimmed attribute file).
#ifndef PRYTINQ_CUPS_SHIM_PPD_H
#define PRYTINQ_CUPS_SHIM_PPD_H
#ifdef __cplusplus
extern "C" {
#endif
typedef struct ppd_attr_s { char name[41]; char spec[41]; char text[81]; char *value; } ppd_attr_t;
typedef struct ppd_file_s { int num_attrs; ppd_attr_t **attrs; } ppd_file_t;
ppd_file_t *ppdOpenFile(const char *filename);
void ppdClose(ppd_file_t *ppd);
ppd_attr_t *ppdFindAttr(ppd_file_t *ppd, const char *name, const char *spec);
ppd_attr_t *ppdFindNextAttr(ppd_file_t *ppd, const char *name, const char *spec);
#ifdef __cplusplus
}
#endif
#endif
