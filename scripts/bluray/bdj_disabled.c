/* Title reading never starts a JVM or BD-J storage. */
#include <stdlib.h>
#include <string.h>
#include "libbluray/bdj/bdj.h"
BDJAVA *bdj_open(const char *path, struct bluray *bd, const char *id, BDJ_CONFIG *config) {
    (void)path; (void)bd; (void)id; (void)config; return NULL;
}
void bdj_close(BDJAVA *bdjava) { (void)bdjava; }
int bdj_process_event(BDJAVA *bdjava, unsigned event, unsigned parameter) {
    (void)bdjava; (void)event; (void)parameter; return 0;
}
int bdj_jvm_available(BDJ_CONFIG *config) { (void)config; return BDJ_CHECK_NO_JVM; }
void bdj_config_cleanup(BDJ_CONFIG *config) {
    free(config->persistent_root); free(config->cache_root); free(config->java_home);
    free(config->classpath[0]); free(config->classpath[1]); memset(config, 0, sizeof(*config));
}
