package io.github.mangi.eta.agent.proactive

import androidx.room.Room
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.ProactiveGoalEntity
import io.github.mangi.eta.data.db.ProactiveRunEntity
import io.github.mangi.eta.data.model.ProactiveGoalStatus
import io.github.mangi.eta.data.model.ProactiveGoalStep
import io.github.mangi.eta.data.model.ProactiveMessageMeta
import io.github.mangi.eta.data.model.ProactiveRunStatus
import io.github.mangi.eta.data.model.ProactiveSettings
import io.github.mangi.eta.data.model.ProactiveTurnOrigin
import io.github.mangi.eta.data.model.ProactivityLevel
import io.github.mangi.eta.data.model.RoutineMeta
import io.github.mangi.eta.data.repository.ProactiveGoalRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProactiveTurnPostProcessorTest {
    @Test
    fun goalCheckPersistsAttentionOnlyForItsOwnActiveGoalAndSurfacesItDespiteQuiet() = runBlocking {
        withDatabase { database ->
            val dao = database.proactiveDao()
            val settings = ProactiveSettings(proactivityLevel = ProactivityLevel.LOW)
            val steps = ProactiveGoalRepository.encodeSteps(listOf(ProactiveGoalStep("Check availability")))
            val requested = ProactiveGoalEntity("mine", "Release", stepsJson = steps,
                nextCheckAt = 1200, createdAt = 100, updatedAt = 100)
            val unrelated = requested.copy(id = "other", title = "Unrelated")
            dao.saveGoal(requested)
            dao.saveGoal(unrelated)
            val output = """
                [quiet]
                ```eta-goal-update
                {"goal_id":"other","progress":100,"status":"done","note":"Wrong goal"}
                ```
                ```nanomuse-goal-update
                {"goal_id":"mine","progress":42,"status":"attention","note":"A dependency is blocked","completed_steps":[1,2]}
                ```
                ```eta-goal
                {"title":"Unrequested goal","steps":["Check"]}
                ```
            """.trimIndent()
            val meta = ProactiveTurnPostProcessor.process(
                database, settings, "run", output, ProactiveTurnOrigin.GOAL_CHECK, "mine", now = 1000,
            )
            val card = meta.goalUpdates.single()
            assertEquals("Release", card.goalTitle)
            assertEquals(ProactiveGoalStatus.ATTENTION, card.status)
            assertEquals(listOf(1), card.completedSteps)
            assertTrue(meta.goalsCreated.isEmpty())
            assertEquals(unrelated, dao.goal("other"))
            val updated = requireNotNull(dao.goal("mine"))
            assertEquals(ProactiveGoalStatus.ATTENTION, updated.status)
            assertEquals(42, updated.progress)
            assertEquals("A dependency is blocked", updated.lastNote)
            assertTrue(ProactiveGoalRepository.steps(updated).single().completed)
            assertEquals(setOf("mine", "other"), dao.activeGoals().map { it.id }.toSet())
            assertFalse(ProactiveRunner.shouldSuppressDelivery("", meta, quiet = true, allowQuiet = true, silent = false))

            dao.saveGoal(updated.copy(status = ProactiveGoalStatus.PAUSED))
            val paused = ProactiveTurnPostProcessor.process(
                database, settings, "other-run", output, ProactiveTurnOrigin.GOAL_CHECK, "mine", now = 1100,
            )
            assertTrue(paused.isEmpty)
            assertEquals(ProactiveGoalStatus.PAUSED, dao.goal("mine")?.status)
            assertEquals(listOf("other"), dao.activeGoals().map { it.id })
        }
    }

    @Test
    fun routineMetadataAloneCannotDeliverBlankOutput() {
        val meta = ProactiveMessageMeta(routine = RoutineMeta("routine", "Nightly summary"))
        assertTrue(ProactiveRunner.shouldSuppressDelivery(" \n", meta, quiet = false, allowQuiet = false, silent = false))
        assertFalse(ProactiveRunner.shouldSuppressDelivery("New result", meta, quiet = false, allowQuiet = true, silent = false))
    }

    @Test
    fun runHistoryRetainsOnlyTheMostRecentTwoHundredRows() = runBlocking {
        withDatabase { database ->
            val dao = database.proactiveDao()
            for (index in 0..204) {
                dao.saveRun(ProactiveRunEntity("run-$index", "feed", "feed", "Feed",
                    status = ProactiveRunStatus.DELIVERED.wireValue, startedAt = index.toLong()))
            }
            val rows = dao.observeRuns(300).first()
            assertEquals((204 downTo 5).map { "run-$it" }, rows.map { it.id })
            assertNull(dao.run("run-4"))
        }
    }

    private suspend fun withDatabase(block: suspend (EtaDatabase) -> Unit) {
        val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), EtaDatabase::class.java).build()
        try {
            block(database)
        } finally {
            database.close()
        }
    }
}
