/* Minimal stand-in for the CUPS raster API, so the upstream CUPS filters build on Android unchanged. */
#ifndef RZ_CUPS_RASTER_H
#define RZ_CUPS_RASTER_H
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <stdlib.h>

typedef struct cups_page_header2_s {
    char MediaType[64];
    unsigned HWResolution[2];
    unsigned PageSize[2];
    unsigned Margins[2];
    unsigned MediaPosition;
    unsigned Duplex, Tumble;
    int Orientation;
    unsigned cupsWidth, cupsHeight, cupsMediaType;
    unsigned cupsBitsPerColor, cupsBitsPerPixel, cupsBytesPerLine;
    unsigned cupsCompression, cupsRowCount;
    unsigned cupsInteger[16];
    float cupsPageSize[2];
    float cupsImagingBBox[4];
} cups_page_header2_t;

typedef struct rz_raster_s cups_raster_t;
typedef enum { CUPS_RASTER_READ = 0 } cups_mode_t;
typedef int cups_orient_t;

cups_raster_t *cupsRasterOpen(int fd, cups_mode_t mode);
unsigned cupsRasterReadHeader2(cups_raster_t *r, cups_page_header2_t *h);
unsigned cupsRasterReadPixels(cups_raster_t *r, unsigned char *p, unsigned len);
void cupsRasterClose(cups_raster_t *r);
#endif
