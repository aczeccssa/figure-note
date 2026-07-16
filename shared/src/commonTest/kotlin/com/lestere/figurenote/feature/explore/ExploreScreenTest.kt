package com.lestere.figurenote.feature.explore

import com.lestere.figurenote.contract.publicfeed.PublicAuthorDto
import com.lestere.figurenote.contract.publicfeed.PublicFeedItemDto
import com.lestere.figurenote.contract.publicfeed.PublicNoteDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ExploreScreenTest {
    @Test
    fun feedPresentationUsesServerStateWithoutInventingItems() {
        assertEquals(
            ExploreFeedPresentation.Loading,
            exploreFeedPresentation(emptyList(), isLoading = true, errorMessage = null),
        )
        assertEquals(
            ExploreFeedPresentation.Error("Network unavailable"),
            exploreFeedPresentation(
                emptyList(),
                isLoading = false,
                errorMessage = "Network unavailable",
            ),
        )
        assertEquals(
            ExploreFeedPresentation.Empty,
            exploreFeedPresentation(emptyList(), isLoading = false, errorMessage = null),
        )
        assertEquals(
            ExploreFeedPresentation.Loading,
            exploreFeedPresentation(
                emptyList(),
                isLoading = false,
                isRefreshing = true,
                errorMessage = "The previous request failed",
            ),
        )

        val item = feedItem()
        assertEquals(
            ExploreFeedPresentation.Content(listOf(item)),
            exploreFeedPresentation(
                listOf(item),
                isLoading = true,
                errorMessage = "The refresh failed",
            ),
        )
    }

    @Test
    fun detailLoaderForwardsTheIdAndPreservesTheServerNote() = runTest {
        val expected = PublicNoteDto(
            id = "note-1",
            author = PublicAuthorDto(
                handle = "real-author",
                displayName = "Real Author",
            ),
            title = "Server title",
            markdown = "# Server Markdown\n\nNothing local is substituted.",
            tags = listOf("kotlin", "notes"),
            publishedAt = "2026-07-17T08:00:00Z",
            updatedAt = "2026-07-17T09:00:00Z",
        )
        var requestedId: String? = null

        val result = loadPublicNoteDetail("note-1") { noteId ->
            requestedId = noteId
            expected
        }

        assertEquals("note-1", requestedId)
        assertEquals(PublicNoteDetailPresentation.Content(expected), result)
    }

    @Test
    fun detailLoaderMapsFailuresWithoutInventingAReplacementNote() = runTest {
        val result = loadPublicNoteDetail("missing") { error("Not found") }

        assertEquals(
            PublicNoteDetailPresentation.Error("Unable to load this public note."),
            result,
        )
    }

    @Test
    fun detailLoaderDoesNotTurnCancellationIntoAnErrorState() = runTest {
        val cancellation = CancellationException("Selection changed")
        var thrown: Throwable? = null

        try {
            loadPublicNoteDetail("note-1") { throw cancellation }
        } catch (failure: Throwable) {
            thrown = failure
        }

        assertTrue(thrown === cancellation)
    }

    private fun feedItem() = PublicFeedItemDto(
        noteId = "note-1",
        authorHandle = "real-author",
        authorDisplayName = "Real Author",
        title = "Server title",
        excerpt = "Server excerpt",
        tags = listOf("kotlin", "notes"),
        publishedAt = "2026-07-17T08:00:00Z",
    )
}
