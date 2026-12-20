package com.swaralab.domain

import com.swaralab.domain.model.SessionKind
import com.swaralab.domain.usecase.CreateSession
import com.swaralab.domain.usecase.ImportBackingTrack
import com.swaralab.domain.usecase.ListSessions
import com.swaralab.domain.usecase.StartSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class StartSessionTest {
    @Test
    fun reusesRecentEmptySessionWithoutBacking() = runBlocking {
        val (_, reducer) = testReducer(ManualClock(System.currentTimeMillis()))
        val store = InMemorySessions()
        val start = StartSession(CreateSession(reducer, store), ListSessions(store))

        val first = start(SessionKind.SONG)

        assertEquals(first, start(SessionKind.SONG))
    }

    @Test
    fun neverReusesAnImportedSongSession() = runBlocking {
        val (_, reducer) = testReducer(ManualClock(System.currentTimeMillis()))
        val store = InMemorySessions()
        val start = StartSession(CreateSession(reducer, store), ListSessions(store))
        val imported = start(SessionKind.SONG, reuseRecentEmpty = false)
        ImportBackingTrack(reducer, store)(imported, "media/backing/a.mp3", 30_000L, "Song A")

        assertNotEquals(imported, start(SessionKind.SONG))
        assertNotEquals(imported, start(SessionKind.SONG, reuseRecentEmpty = false))
    }

    @Test
    fun importFlowsAlwaysGetAFreshSession() = runBlocking {
        val (_, reducer) = testReducer(ManualClock(System.currentTimeMillis()))
        val store = InMemorySessions()
        val start = StartSession(CreateSession(reducer, store), ListSessions(store))
        val empty = start(SessionKind.SONG)

        assertNotEquals(empty, start(SessionKind.SONG, reuseRecentEmpty = false))
    }
}
