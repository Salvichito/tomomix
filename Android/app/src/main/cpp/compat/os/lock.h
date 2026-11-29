/* Android stand-in for Apple's <os/lock.h>, so TamaLib's hal_ios.c builds
 * unchanged. A plain mutex is all it needs: short critical sections. */
#ifndef TOMOMIX_COMPAT_OS_LOCK_H
#define TOMOMIX_COMPAT_OS_LOCK_H
#include <pthread.h>
typedef pthread_mutex_t os_unfair_lock;
#define OS_UNFAIR_LOCK_INIT PTHREAD_MUTEX_INITIALIZER
static inline void os_unfair_lock_lock(os_unfair_lock *l) { pthread_mutex_lock(l); }
static inline void os_unfair_lock_unlock(os_unfair_lock *l) { pthread_mutex_unlock(l); }
#endif
