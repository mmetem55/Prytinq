// Portability shim — NOT part of CUPS, NOT part of HPLIP. Re-implements the tiny part of the CUPS
// raster API that HPLIP's hpcups filter uses (cupsRasterOpen / ReadHeader2 / ReadPixels / Close), with the
// same cups_page_header2_t layout as CUPS 2.x so a real CUPS raster stream (sync word "RaS3"/"3SaR", or
// "RaS2"/"2SaR" uncompressed) is read unchanged. See hpcups_bridge/cups_shim/cups_shim.cpp.
#ifndef PRYTINQ_CUPS_SHIM_RASTER_H
#define PRYTINQ_CUPS_SHIM_RASTER_H
#include <stddef.h>
#ifdef __cplusplus
extern "C" {
#endif

typedef enum { CUPS_RASTER_READ = 0, CUPS_RASTER_WRITE = 1, CUPS_RASTER_WRITE_COMPRESSED = 2, CUPS_RASTER_WRITE_PWG = 3 } cups_mode_t;
typedef enum { CUPS_CSPACE_W = 0, CUPS_CSPACE_RGB = 1, CUPS_CSPACE_RGBA = 2, CUPS_CSPACE_K = 3, CUPS_CSPACE_CMY = 4,
               CUPS_CSPACE_YMC = 5, CUPS_CSPACE_CMYK = 6, CUPS_CSPACE_YMCK = 7, CUPS_CSPACE_KCMY = 8, CUPS_CSPACE_KCMYcm = 9,
               CUPS_CSPACE_GMCK = 10, CUPS_CSPACE_GMCS = 11, CUPS_CSPACE_WHITE = 12, CUPS_CSPACE_GOLD = 13, CUPS_CSPACE_SILVER = 14,
               CUPS_CSPACE_CIEXYZ = 15, CUPS_CSPACE_CIELab = 16, CUPS_CSPACE_RGBW = 17, CUPS_CSPACE_SW = 18, CUPS_CSPACE_SRGB = 19,
               CUPS_CSPACE_ADOBERGB = 20 } cups_cspace_t;

typedef struct cups_page_header2_s {
    char MediaClass[64]; char MediaColor[64]; char MediaType[64]; char OutputType[64];
    unsigned AdvanceDistance; unsigned AdvanceMedia; unsigned Collate; unsigned CutMedia; unsigned Duplex;
    unsigned HWResolution[2]; unsigned ImagingBoundingBox[4]; unsigned InsertSheet; unsigned Jog; unsigned LeadingEdge;
    unsigned Margins[2]; unsigned ManualFeed; unsigned MediaPosition; unsigned MediaWeight; unsigned MirrorPrint;
    unsigned NegativePrint; unsigned NumCopies; unsigned Orientation; unsigned OutputFaceUp; unsigned PageSize[2];
    unsigned Separations; unsigned TraySwitch; unsigned Tumble; unsigned cupsWidth; unsigned cupsHeight;
    unsigned cupsMediaType; unsigned cupsBitsPerColor; unsigned cupsBitsPerPixel; unsigned cupsBytesPerLine;
    unsigned cupsColorOrder; unsigned cupsColorSpace; unsigned cupsCompression; unsigned cupsRowCount; unsigned cupsRowFeed;
    unsigned cupsRowStep; unsigned cupsNumColors; float cupsBorderlessScalingFactor; float cupsPageSize[2];
    float cupsImagingBBox[4]; unsigned cupsInteger[16]; float cupsReal[16]; char cupsString[16][64]; char cupsMarkerType[64];
    char cupsRenderingIntent[64]; char cupsPageSizeName[64];
} cups_page_header2_t;

typedef struct cups_raster_s cups_raster_t;

cups_raster_t *cupsRasterOpen(int fd, cups_mode_t mode);
unsigned cupsRasterReadHeader2(cups_raster_t *r, cups_page_header2_t *h);
unsigned cupsRasterReadPixels(cups_raster_t *r, unsigned char *p, unsigned len);
unsigned cupsRasterWriteHeader2(cups_raster_t *r, cups_page_header2_t *h);
unsigned cupsRasterWritePixels(cups_raster_t *r, unsigned char *p, unsigned len);
void cupsRasterClose(cups_raster_t *r);

#ifdef __cplusplus
}
#endif
#endif
