#ifndef RZ_CUPS_SIDECHANNEL_H
#define RZ_CUPS_SIDECHANNEL_H
typedef enum { CUPS_SC_STATUS_OK = 1, CUPS_SC_STATUS_IO_ERROR, CUPS_SC_STATUS_TIMEOUT } cups_sc_status_t;
typedef enum { CUPS_SC_CMD_DRAIN_OUTPUT = 2, CUPS_SC_CMD_GET_DEVICE_ID = 4 } cups_sc_command_t;
cups_sc_status_t cupsSideChannelDoRequest(cups_sc_command_t command, char *data, int *datalen, double timeout);
#endif
