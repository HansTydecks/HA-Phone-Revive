/* Android 4.4 (API 19) exportiert getpagesize() nicht; TFLite 2.16 braucht es. */
int getpagesize(void) { return 4096; }
