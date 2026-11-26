package io.github.mangi.eta.agent.memory.openviking

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PersistableBundle
import io.github.mangi.eta.data.repository.OpenVikingPayloadCipher
import io.github.mangi.eta.data.repository.OpenVikingSecretsUnavailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class OpenVikingSyncSchedulerTest {
    @Test fun replacesPendingJobWhenMeteredPolicyChangesEvenIfDueTimeDoesNotMoveEarlier() {
        val app = RuntimeEnvironment.getApplication()
        val scheduler = app.getSystemService(JobScheduler::class.java)!!
        val jobId = OpenVikingSyncScheduler.JOB_ID
        val now = 1_000_000L
        val legacyDue = now + 1_000L
        val due = legacyDue + 1_000L
        val legacy = JobInfo.Builder(jobId, ComponentName(app, OpenVikingSyncJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setMinimumLatency(legacyDue - now)
            .setPersisted(true)
            .setExtras(PersistableBundle().apply {
                putString("connection", "fixture")
                putLong("due_at", legacyDue)
            })
            .build()
        assertEquals(JobScheduler.RESULT_SUCCESS, scheduler.schedule(legacy))

        OpenVikingSyncScheduler.scheduleIfNeeded(app, scheduler, "fixture", due, now, force = false, allowMeteredSync = true)
        val meteredJob = scheduler.getPendingJob(jobId)!!
        assertTrue(meteredJob.requiredNetwork!!.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        assertFalse(meteredJob.requiredNetwork!!.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))

        val later = due + 1_000L
        OpenVikingSyncScheduler.scheduleIfNeeded(app, scheduler, "fixture", later, now, force = false, allowMeteredSync = true)
        assertEquals(due, scheduler.getPendingJob(jobId)!!.extras.getLong("due_at"))

        OpenVikingSyncScheduler.scheduleIfNeeded(app, scheduler, "fixture", later, now, force = false, allowMeteredSync = false)
        assertTrue(scheduler.getPendingJob(jobId)!!.requiredNetwork!!.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    }

    @Test fun networkGuardAllowsValidatedCellularOnlyWhenMeteredSyncIsEnabled() {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(ConnectivityManager::class.java)!!
        val network = manager.activeNetwork!!
        val capabilities = manager.getNetworkCapabilities(network)!!
        assertTrue(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
        val shadow = shadowOf(capabilities)
        shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

        assertTrue(OpenVikingSyncScheduler.networkAllowed(app, allowMeteredSync = true))
        assertFalse(OpenVikingSyncScheduler.networkAllowed(app, allowMeteredSync = false))

        shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        assertTrue(OpenVikingSyncScheduler.networkAllowed(app, allowMeteredSync = false))

        shadow.removeCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        assertFalse(OpenVikingSyncScheduler.networkAllowed(app, allowMeteredSync = true))
        shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        shadow.removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        assertFalse(OpenVikingSyncScheduler.networkAllowed(app, allowMeteredSync = true))
        shadowOf(manager).setActiveNetworkInfo(null)
        assertFalse(OpenVikingSyncScheduler.networkAllowed(app, allowMeteredSync = true))
    }

    @Test fun plansUploadIdleCommitAndSparseTaskPollingThenStopsWhenIdle() = runBlocking(Dispatchers.IO) {
        OpenVikingTestFixture(RuntimeEnvironment.getApplication()).use { f ->
            assertNull(OpenVikingSyncScheduler.nextDue(f.database, f.settings, f.clock.get()))
            f.add()
            assertEquals(f.clock.get() + 1000, OpenVikingSyncScheduler.nextDue(f.database, f.settings, f.clock.get()))
            val api = FakeOpenVikingApi()
            f.coordinator.sync(f.settings, api)
            val session = f.database.openVikingDao().sessions(f.connection).single()
            assertEquals(session.lastAppendAt + f.settings.idleCommitMinutes * 60_000L,
                OpenVikingSyncScheduler.nextDue(f.database, f.settings, f.clock.get()))
            f.coordinator.sync(f.settings, api, force = true)
            val operation = f.database.openVikingDao().activeOperations(f.connection).single()
            assertEquals(operation.nextAttemptAt, OpenVikingSyncScheduler.nextDue(f.database, f.settings, f.clock.get()))
            f.clock.set(operation.nextAttemptAt + 1)
            f.coordinator.sync(f.settings, api, pollOnly = true)
            assertNull(OpenVikingSyncScheduler.nextDue(f.database, f.settings, f.clock.get()))
        }
    }
    @Test fun uncertainAndAuthenticationFailuresNeverCreateAnAutomaticReplayLoop() = runBlocking(Dispatchers.IO) {
        OpenVikingTestFixture(RuntimeEnvironment.getApplication()).use { f ->
            f.add()
            val api = FakeOpenVikingApi().apply { batchFailure = OpenVikingApiException(OpenVikingErrorCode.TIMEOUT, mayHaveReachedServer = true) }
            f.coordinator.sync(f.settings, api)
            assertNull(OpenVikingSyncScheduler.nextDue(f.database, f.settings, f.clock.get()))
            val state = f.database.openVikingDao().syncState(f.connection)!!
            f.database.openVikingDao().updateSyncState(state.copy(pausedReason = "AUTH_FAILED"))
            assertNull(OpenVikingSyncScheduler.nextDue(f.database, f.settings, f.clock.get(), force = true))
            assertEquals(1, api.batches.get())
        }
    }
    @Test fun missingPayloadKeyPausesBackgroundWorkAndPreservesPendingCiphertext() = runBlocking(Dispatchers.IO) {
        OpenVikingTestFixture(RuntimeEnvironment.getApplication()).use { f ->
            f.add()
            val session = f.database.openVikingDao().sessions(f.connection).single()
            f.database.openVikingDao().updateSession(session.copy(remoteCreated = true))
            val unavailable = object : OpenVikingPayloadCipher {
                override fun encrypt(plaintext: ByteArray, aad: String): ByteArray = error("Not used")
                override fun decrypt(ciphertext: ByteArray, aad: String): ByteArray = throw OpenVikingSecretsUnavailable()
            }
            try {
                OpenVikingSyncCoordinator(OpenVikingOutboxRepository(f.database, unavailable, f.clock::get), f.clock::get)
                    .sync(f.settings, FakeOpenVikingApi())
                fail("Missing payload key must be surfaced")
            } catch (_: OpenVikingSecretsUnavailable) { }
            assertEquals("ENCRYPTION_UNAVAILABLE", f.database.openVikingDao().syncState(f.connection)!!.pausedReason)
            assertNull(OpenVikingSyncScheduler.nextDue(f.database, f.settings, f.clock.get()))
            assertTrue(f.database.openVikingDao().pending(session.id).single().payloadCipher.isNotEmpty())
        }
    }
    @Test fun interruptedSendingOperationWakesAfterLeaseAndIsQuarantinedWithoutReplay() = runBlocking(Dispatchers.IO) {
        OpenVikingTestFixture(RuntimeEnvironment.getApplication()).use { f ->
            f.add()
            val session = f.database.openVikingDao().sessions(f.connection).single()
            assertTrue(f.outbox.acquireLease(f.connection, "crashed-worker"))
            f.outbox.claimBatch(session)
            val lease = f.database.openVikingDao().syncState(f.connection)!!.leaseUntil
            assertEquals(lease + 1_000, OpenVikingSyncScheduler.nextDue(f.database, f.settings, f.clock.get()))
            f.clock.set(lease + 1_000)
            val api = FakeOpenVikingApi()
            assertEquals(OpenVikingSyncOutcome.UNCERTAIN, f.coordinator.sync(f.settings, api))
            assertEquals(0, api.batches.get())
            assertNull(OpenVikingSyncScheduler.nextDue(f.database, f.settings, f.clock.get()))
        }
    }
}
