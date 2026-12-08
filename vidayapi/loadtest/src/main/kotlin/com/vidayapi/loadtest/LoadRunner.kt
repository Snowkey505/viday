package com.vidayapi.loadtest

import com.vidayapi.loadtest.core.FailureDetector
import com.vidayapi.loadtest.core.LoadDispatcher
import com.vidayapi.loadtest.core.PlanState
import com.vidayapi.loadtest.core.PointWriter
import com.vidayapi.loadtest.http.LoadHttpClient
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

data class RunResult(
    val startedAt: Instant,
    val finishedAt: Instant,
    val earlyStopped: Boolean,
    val terminationReason: String,
)

class LoadRunner(
    private val config: LoadConfig,
    private val dispatcher: LoadDispatcher,
    private val points: PointWriter,
    private val failures: FailureDetector,
    private val http: LoadHttpClient,
    private val seed: SeedData,
) {
    /**
     * ЛР7: исходный метод имел Cyclomatic Complexity 12. Тела воркеров и
     * планировщика вынесены в helper'ы; порядок stop/join и сообщения не изменились.
     */
    suspend fun run(): RunResult = supervisorScope {
        val plan = config.plan()
        val state = AtomicReference(PlanState("starting", 0))
        val runState = RunState()
        val startedAt = Instant.now()
        val startedNanos = System.nanoTime()
        val session = UserSession(config, seed, http)

        val workers = (0 until config.coroutines).map { workerId ->
            launchWorker(workerId, state, session)
        }
        val scheduler = launchScheduler(plan, state, runState, startedNanos)
        scheduler.join()
        workers.joinAll()
        val finishedAt = Instant.now()
        RunResult(startedAt, finishedAt, runState.stopReason != null,
            runState.stopReason ?: "planned duration reached")
    }

    private class RunState(var stopReason: String? = null)

    private suspend fun kotlinx.coroutines.CoroutineScope.launchWorker(
        workerId: Int,
        state: AtomicReference<PlanState>,
        session: UserSession,
    ) = launch(dispatcher) {
        var iteration = 0L
        val random = Random(workerId * 1_000_003 + 17)
        while (true) {
            val current = state.get()
            if (current.done) break
            if (workerId >= current.vus) {
                delay(50)
                continue
            }
            session.execute(workerId, iteration++, current.phase)
            delay(random.nextLong(config.thinkMinMs, config.thinkMaxMs + 1))
        }
    }

    private suspend fun kotlinx.coroutines.CoroutineScope.launchScheduler(
        plan: com.vidayapi.loadtest.core.LoadPlan,
        state: AtomicReference<PlanState>,
        runState: RunState,
        startedNanos: Long,
    ) = launch(dispatcher) {
        var lastVusSecond = -1L
        while (true) {
            val elapsed = (System.nanoTime() - startedNanos) / 1_000_000_000L
            val failureReason = failures.failureReason(elapsed)
            val planned = plan.stateAt(elapsed, config.coroutines)
            if (failureReason != null || planned.done) {
                runState.stopReason = failureReason
                state.set(PlanState(planned.phase, 0, true))
                break
            }
            state.set(planned)
            if (elapsed != lastVusSecond) {
                points.vus(planned.vus)
                lastVusSecond = elapsed
            }
            delay(200)
        }
    }

}
