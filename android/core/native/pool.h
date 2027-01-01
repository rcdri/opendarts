// Shares one piece of work between processor cores.
#pragma once

// The most cores that will work at the same time, this one included.
int pool_size(void);
// Calls fn(job, part, core) for every part from 0 up to `parts`, and returns when all are done. `core` is below pool_size().
// When another thread is already using the pool, the caller does everything by itself.
void pool_run(void (*fn)(const void* job, int part, int core), const void* job, int parts);
