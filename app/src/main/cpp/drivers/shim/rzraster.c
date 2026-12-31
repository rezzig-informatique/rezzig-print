/*
 * The app feeds each filter a simple raster stream on stdin: per page a 4-byte magic "RZPG", a fixed block of 32-bit
 * little-endian fields, a 64-byte media name, then cupsHeight * cupsBytesPerLine bytes of pixels.
 * Back channel (printer -> filter) is the file descriptor in RZ_BACKFD (default 3); the printer's IEEE 1284 ID comes in RZ_DEVICE_ID.
 * GPL-3.0-or-later.
 */
#include <errno.h>
#include <poll.h>
#include <stdarg.h>
#include <cups/cups.h>
#include <cups/sidechannel.h>

struct rz_raster_s { int fd; };

static int read_all(int fd, void *buf, size_t n) {
    unsigned char *p = buf;
    while (n) {
        ssize_t r = read(fd, p, n);
        if (r < 0 && errno == EINTR) continue;
        if (r <= 0) return 0;
        p += r; n -= (size_t) r;
    }
    return 1;
}

cups_raster_t *cupsRasterOpen(int fd, cups_mode_t mode) {
    (void) mode;
    cups_raster_t *r = malloc(sizeof *r);
    if (r) r->fd = fd;
    return r;
}

unsigned cupsRasterReadHeader2(cups_raster_t *r, cups_page_header2_t *h) {
    char magic[4];
    int32_t v[40];
    if (!read_all(r->fd, magic, 4) || memcmp(magic, "RZPG", 4)) return 0;
    if (!read_all(r->fd, v, sizeof v)) return 0;
    memset(h, 0, sizeof *h);
    if (!read_all(r->fd, h->MediaType, 64)) return 0;
    h->MediaType[63] = 0;
    h->HWResolution[0] = v[0]; h->HWResolution[1] = v[1];
    h->PageSize[0] = v[2]; h->PageSize[1] = v[3];
    h->cupsPageSize[0] = (float) v[2]; h->cupsPageSize[1] = (float) v[3];
    h->cupsWidth = v[4]; h->cupsHeight = v[5]; h->cupsBytesPerLine = v[6];
    h->cupsBitsPerColor = v[7]; h->cupsBitsPerPixel = v[8];
    h->cupsMediaType = v[9]; h->cupsRowCount = v[10]; h->cupsCompression = v[11];
    for (int i = 0; i < 4; i++) h->cupsImagingBBox[i] = v[12 + i] / 1000.0f;
    for (int i = 0; i < 16; i++) h->cupsInteger[i] = v[16 + i];
    h->Margins[0] = v[32]; h->Margins[1] = v[33];
    return 1;
}

unsigned cupsRasterReadPixels(cups_raster_t *r, unsigned char *p, unsigned len) {
    return read_all(r->fd, p, len) ? len : 0;
}

void cupsRasterClose(cups_raster_t *r) { free(r); }

/* Options are "name=value" words separated by spaces. */
int cupsParseOptions(const char *arg, int num, cups_option_t **options) {
    char *copy = strdup(arg), *save = NULL;
    for (char *w = strtok_r(copy, " ", &save); w; w = strtok_r(NULL, " ", &save)) {
        char *eq = strchr(w, '=');
        if (eq) *eq++ = 0;
        *options = realloc(*options, (size_t) (num + 1) * sizeof **options);
        (*options)[num].name = strdup(w);
        (*options)[num].value = strdup(eq ? eq : "true");
        num++;
    }
    free(copy);
    return num;
}

const char *cupsGetOption(const char *name, int num, cups_option_t *o) {
    for (int i = 0; i < num; i++) if (!strcmp(o[i].name, name)) return o[i].value;
    return NULL;
}

ssize_t cupsBackChannelRead(char *buffer, size_t bytes, double timeout) {
    const char *e = getenv("RZ_BACKFD");
    int bfd = e ? atoi(e) : 3;
    struct pollfd p = { bfd, POLLIN, 0 };
    if (poll(&p, 1, (int) (timeout * 1000)) <= 0) return -1;
    ssize_t n = read(bfd, buffer, bytes);
    return n > 0 ? n : -1;
}

cups_sc_status_t cupsSideChannelDoRequest(cups_sc_command_t command, char *data, int *datalen, double timeout) {
    (void) timeout;
    if (command == CUPS_SC_CMD_GET_DEVICE_ID) {
        const char *id = getenv("RZ_DEVICE_ID");
        if (!id) return CUPS_SC_STATUS_IO_ERROR;
        int n = (int) strlen(id);
        if (n >= *datalen) n = *datalen - 1;
        memcpy(data, id, (size_t) n);
        *datalen = n;
        return CUPS_SC_STATUS_OK;
    }
    /* stdout is flushed by the caller and the app writes it to USB in order, so there is nothing to wait for. */
    *datalen = 0;
    return CUPS_SC_STATUS_OK;
}

void _cupsLangPrintError(const char *prefix, const char *message) { fprintf(stderr, "%s: %s\n", prefix, message); }

int _cupsLangPrintFilter(FILE *fp, const char *prefix, const char *message, ...) {
    va_list ap;
    fprintf(fp, "%s: ", prefix);
    va_start(ap, message);
    int n = vfprintf(fp, message, ap);
    va_end(ap);
    fputc('\n', fp);
    return n;
}
