package it.michele.diapason.audio.separation

import java.io.File

/**
 * How many threads the separation model gets. Phone processors mix fast and slow cores; the
 * model splits each step evenly among its threads, so a thread on a slow core keeps the others
 * waiting. Only the fast cores are used, at most 4 (more mostly add heat).
 */
object CpuCores {

    private const val MAX_THREADS = 4

    fun separationThreads(): Int = threadsFor(maxFrequencies())

    /** [maxKhz]: top speed of each core, 0 when unknown. */
    fun threadsFor(maxKhz: List<Long>): Int {
        val known = maxKhz.filter { it > 0 }
        if (known.isEmpty()) return Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_THREADS)
        // The slowest group of cores is the "little" one; the others are the fast cores.
        val slowest = known.min()
        val fast = known.count { it > slowest }
        // All cores alike: they are all good.
        return (if (fast > 0) fast else known.size).coerceIn(1, MAX_THREADS)
    }

    /** From Linux (/sys/devices/system/cpu/cpuN): the top speed of every core. */
    private fun maxFrequencies(): List<Long> {
        val cores = File("/sys/devices/system/cpu").listFiles { f -> f.name.matches(Regex("cpu\\d+")) }.orEmpty()
        return cores.map { core ->
            runCatching { File(core, "cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrDefault(0L)
        }
    }
}
