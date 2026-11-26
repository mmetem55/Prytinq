/* Prytinq: macros that HPLIP's jccolor.c / jdatadbf.c took from the old IJG jinclude.h and libjpeg-turbo no longer provides. */
#ifndef PRYTINQ_JCOMPAT_H
#define PRYTINQ_JCOMPAT_H
#ifndef SIZEOF
#define SIZEOF(object) (sizeof(object))
#endif
#ifndef MEMZERO
#include <string.h>
#define MEMZERO(target,size) memset((void *)(target), 0, (size_t)(size))
#define MEMCOPY(dest,src,size) memcpy((void *)(dest), (const void *)(src), (size_t)(size))
#endif
#endif
