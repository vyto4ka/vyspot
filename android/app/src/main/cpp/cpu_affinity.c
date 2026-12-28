#define _GNU_SOURCE
#include <jni.h>
#include <sched.h>
#include <stdio.h>
#include <unistd.h>

/* Moves calling Flutter UI/Raster thread off the slowest efficiency cores on big.LITTLE SoCs.
 * If all cores share the same max frequency or cpufreq is unreadable, leaves affinity untouched. */
JNIEXPORT jboolean JNICALL
Java_com_vyto4ka_vyspot_NativeHelper_nativeAvoidEfficiencyCores(JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    long count = sysconf(_SC_NPROCESSORS_CONF);
    if (count <= 1 || count > CPU_SETSIZE) return JNI_FALSE;

    long speeds[CPU_SETSIZE];
    long min = 0, max = 0;
    for (long i = 0; i < count; i++) {
        char path[96];
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%ld/cpufreq/cpuinfo_max_freq", i);
        speeds[i] = 0;
        FILE *f = fopen(path, "re");
        if (f) {
            if (fscanf(f, "%ld", &speeds[i]) != 1) speeds[i] = 0;
            fclose(f);
        }
        if (speeds[i] <= 0) continue;
        if (min == 0 || speeds[i] < min) min = speeds[i];
        if (speeds[i] > max) max = speeds[i];
    }
    if (min == 0 || min == max) return JNI_FALSE;

    cpu_set_t set;
    CPU_ZERO(&set);
    for (long i = 0; i < count; i++) {
        if (speeds[i] > min) CPU_SET((int)i, &set);
    }
    /* pid 0 targets the calling thread rather than the whole process */
    return sched_setaffinity(0, sizeof(set), &set) == 0 ? JNI_TRUE : JNI_FALSE;
}
