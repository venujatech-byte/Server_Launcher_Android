package dev.serverlauncher.ui.screens

internal const val PROJECT_CPU_SECONDS = 60
internal const val PROJECT_CPU_MAX_READS = 13

/** Host clock is in centiseconds, CPU counter is nanoseconds. */
internal data class ProjectCpuReading(val project: String, val manager: String, val invocation: String,
                                      val clock: ULong, val cpu: ULong)

internal data class ProjectCpuInterval(val fromCs: Int, val toCs: Int, val average: Double)

internal enum class ProjectCpuStep { Baseline, Interval, Discontinuity, Complete }

/** A capture never silently follows a different service invocation or bridges a gap. */
internal class ProjectCpuSeries(private val project: String) {
    private var previous: ProjectCpuReading? = null
    private var firstClock: ULong? = null
    private var sealed = false
    private val captured = ArrayList<ProjectCpuInterval>(PROJECT_CPU_MAX_READS - 1)
    val values: List<ProjectCpuInterval> get() = captured.toList()

    private fun breakCapture(): ProjectCpuStep {
        sealed = true
        captured.clear()
        previous = null
        return ProjectCpuStep.Discontinuity
    }

    fun accept(sample: ProjectCpuReading): ProjectCpuStep {
        if (sealed) return ProjectCpuStep.Complete
        if (sample.project != project || sample.manager.isBlank() || sample.invocation.length != 32 ||
            sample.invocation.any { it !in '0'..'9' && it !in 'a'..'f' } ||
            sample.invocation.all { it == '0' } || sample.cpu == ULong.MAX_VALUE) return breakCapture()
        val old = previous
        val start = firstClock
        if (old == null || start == null) {
            firstClock = sample.clock
            previous = sample
            return ProjectCpuStep.Baseline
        }
        if (sample.manager != old.manager || sample.invocation != old.invocation || sample.clock <= old.clock ||
            sample.cpu < old.cpu) return breakCapture()
        val elapsedCs = sample.clock - old.clock
        if (elapsedCs !in 100uL..850uL) return breakCapture()
        val span = sample.clock - start
        if (span > (PROJECT_CPU_SECONDS * 100).toULong() || captured.size == PROJECT_CPU_MAX_READS - 1) {
            sealed = true
            return ProjectCpuStep.Complete
        }
        val elapsedNs = elapsedCs.toDouble() * 10_000_000.0
        val average = (sample.cpu - old.cpu).toDouble() * 100.0 / elapsedNs
        if (!average.isFinite()) return breakCapture()
        captured += ProjectCpuInterval((old.clock - start).toInt(), span.toInt(), average)
        previous = sample
        return ProjectCpuStep.Interval
    }
}
