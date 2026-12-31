#ifndef RZ_CUPS_CUPS_H
#define RZ_CUPS_CUPS_H
#include <sys/types.h>
#include <unistd.h>
#include <signal.h>
#include "raster.h"
typedef struct { char *name; char *value; } cups_option_t;
int cupsParseOptions(const char *arg, int num, cups_option_t **options);
const char *cupsGetOption(const char *name, int num, cups_option_t *options);
ssize_t cupsBackChannelRead(char *buffer, size_t bytes, double timeout);
#endif
