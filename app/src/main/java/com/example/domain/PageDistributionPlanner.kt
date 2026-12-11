package com.example.domain

data class PageAllocation<T>(
    val pageId: Int,
    val page: T,
    val code: String
)

data class PageDistributionResult<T>(
    val allocations: List<PageAllocation<T>>,
    val nextLastProcessedPageId: Int?
)

object PageDistributionPlanner {

    /**
     * Reorders [codes] using a 1-based priority list [customOrder] (e.g. [3, 1, 2] puts 3rd code first,
     * 1st code second, 2nd code third, and appends any remaining codes in arrival order).
     */
    fun reorderCodes(
        codes: List<String>,
        customOrder: List<Int>
    ): List<String> {
        if (codes.size <= 1 || customOrder.isEmpty()) return codes

        val usedIndices = LinkedHashSet<Int>()
        val reordered = ArrayList<String>(codes.size)

        for (oneBasedIndex in customOrder) {
            val idx = oneBasedIndex - 1
            if (idx in codes.indices && usedIndices.add(idx)) {
                reordered.add(codes[idx])
            }
        }
        for (i in codes.indices) {
            if (usedIndices.add(i)) {
                reordered.add(codes[i])
            }
        }
        return reordered
    }

    /**
     * Distributes copied [codes] across [eligiblePages] (sorted by pageId ascending):
     * - Applies [customOrder] (1-based code priority) when provided before allocating to pages.
     * - Strictly processes at most 1 code per page:
     *   If only 1 page is open and multiple codes exist, only 1 code runs on that page.
     * - If fewer codes than pages: processes only [codes.size] pages and stops.
     * - If codes arrive one by one: advances round-robin via [lastProcessedPageId] so each
     *   subsequent code is processed on the next different page.
     */
    fun <T> distribute(
        codes: List<String>,
        eligiblePages: List<Pair<Int, T>>,
        lastProcessedPageId: Int?,
        customOrder: List<Int> = emptyList()
    ): PageDistributionResult<T> {
        if (codes.isEmpty() || eligiblePages.isEmpty()) {
            return PageDistributionResult(
                allocations = emptyList(),
                nextLastProcessedPageId = lastProcessedPageId
            )
        }

        val orderedCodes = reorderCodes(codes, customOrder)
        val sortedPages = eligiblePages.sortedBy { it.first }
        val count = minOf(orderedCodes.size, sortedPages.size)
        val startIndex = if (lastProcessedPageId == null) {
            0
        } else {
            val nextIdx = sortedPages.indexOfFirst { it.first > lastProcessedPageId }
            if (nextIdx == -1) 0 else nextIdx
        }

        val allocations = ArrayList<PageAllocation<T>>(count)
        var updatedLastId = lastProcessedPageId

        for (i in 0 until count) {
            val (pageId, page) = sortedPages[(startIndex + i) % sortedPages.size]
            allocations.add(
                PageAllocation(
                    pageId = pageId,
                    page = page,
                    code = orderedCodes[i]
                )
            )
            updatedLastId = pageId
        }

        return PageDistributionResult(
            allocations = allocations,
            nextLastProcessedPageId = updatedLastId
        )
    }
}
