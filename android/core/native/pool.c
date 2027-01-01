// A network is some seventy short steps, a few hundred microseconds each, so handing out work has to be quick. Helpers wait
// for the next step with their eyes open for a moment before they go to sleep. Cores of one phone can differ a lot in speed,
// so each takes the next small part whenever it is free.
#include "pool.h"

#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <unistd.h>

#define MOST 4
#define LOOKS 6000  // how often a helper checks for work before it goes to sleep

#if defined __x86_64__ || defined __i386__
#define PAUSE() __builtin_ia32_pause()
#elif defined __aarch64__ || defined __arm__
#define PAUSE() __asm__ volatile("isb")  // `yield` does nothing on most phones, this waits for about as long as `pause` does
#else
#define PAUSE() ((void)0)
#endif

static void (*work)(const void*, int, int);
static const void* what;
// Which step it is, how many parts it has, and the next part nobody has taken: 32, 16 and 16 bits. They change together,
// so a helper that wakes up late can never mix up two steps.
static _Atomic uint64_t ticket;
static atomic_int done, sleepers;
static atomic_flag used = ATOMIC_FLAG_INIT;
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t wake = PTHREAD_COND_INITIALIZER;
static pthread_once_t once = PTHREAD_ONCE_INIT;
static int size = 1;

static int open_parts(uint64_t t) { return (int)(t & 0xffff) < (int)(t >> 16 & 0xffff); }

static void take(int core) {
  uint64_t t = atomic_load(&ticket);
  while (open_parts(t))
    if (atomic_compare_exchange_weak(&ticket, &t, t + 1)) {
      work(what, (int)(t & 0xffff), core);  // the step can't end before this part is done, so these two stay as they are
      atomic_fetch_add(&done, 1);
      t = atomic_load(&ticket);
    }
}

static void* helper(void* core) {
  for (;;) {
    int i = 0;
    while (i < LOOKS && !open_parts(atomic_load_explicit(&ticket, memory_order_relaxed))) { PAUSE(); i++; }
    if (i == LOOKS) {
      pthread_mutex_lock(&lock);
      atomic_fetch_add(&sleepers, 1);
      while (!open_parts(atomic_load(&ticket))) pthread_cond_wait(&wake, &lock);
      atomic_fetch_sub(&sleepers, 1);
      pthread_mutex_unlock(&lock);
    }
    take((int)(intptr_t)core);
  }
  return 0;
}

static void start(void) {
  long n = sysconf(_SC_NPROCESSORS_CONF);
  int want = n <= 2 ? (int)n : n - 1 < MOST ? (int)n - 1 : MOST;  // leave one for the camera and the screen
  for (int i = 1; i < want; i++) {
    pthread_t t;
    if (pthread_create(&t, 0, helper, (void*)(intptr_t)i)) break;
    pthread_detach(t);
    size = i + 1;
  }
}

int pool_size(void) {
  pthread_once(&once, start);
  return size;
}

void pool_run(void (*fn)(const void*, int, int), const void* job, int parts) {
  if (parts > 1 && parts < 0xffff && pool_size() > 1 && !atomic_flag_test_and_set(&used)) {
    work = fn;
    what = job;
    atomic_store(&done, 0);
    uint64_t step = (atomic_load(&ticket) >> 32) + 1;
    atomic_store(&ticket, step << 32 | (uint64_t)parts << 16);
    if (atomic_load(&sleepers)) {
      pthread_mutex_lock(&lock);
      pthread_cond_broadcast(&wake);
      pthread_mutex_unlock(&lock);
    }
    take(0);
    for (int i = 0; atomic_load(&done) < parts; i++) if (i < LOOKS) PAUSE(); else usleep(50);
    atomic_flag_clear(&used);
  } else for (int i = 0; i < parts; i++) fn(job, i, 0);
}
