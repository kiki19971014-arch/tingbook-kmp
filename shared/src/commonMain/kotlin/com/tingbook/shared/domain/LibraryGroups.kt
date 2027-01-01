package com.tingbook.shared.domain

import com.tingbook.shared.model.Book
import com.tingbook.shared.model.ListenProgress

/**
 * 平移自 F:/tingbook-android/app/src/main/java/com/tingbook/app/data/LibraryGroups.kt
 * 纯函数、不碰 bookId / Track.id / 进度 key；升级只改变分组展示，收听进度不受影响。
 */
const val UNGROUPED_GROUP = "未分组"

private const val GROUP_SEP = "/"

data class BookGroup(
    val id: String,
    val title: String,
    val path: List<String>,
    val books: List<Book>,
    val children: List<BookGroup>,
    val recentBook: Book?,
    val recentProgress: ListenProgress?,
    val trackCount: Int
) {
    val allBooks: List<Book> get() = books + children.flatMap { it.allBooks }
    val bookCount: Int get() = allBooks.size
    val updatedAt: Long get() = recentProgress?.updatedAt ?: 0L
}

sealed interface LibraryItem {
    data class Folder(val group: BookGroup) : LibraryItem
    data class BookItem(val book: Book) : LibraryItem
}

private class DirNode(
    val title: String,
    val path: List<String>,
    val sourceName: String
) {
    val directBooks = mutableListOf<Book>()
    val children = LinkedHashMap<String, DirNode>()
}

fun buildLibraryItems(
    books: List<Book>,
    progressMap: Map<String, ListenProgress>
): Pair<List<LibraryItem>, Map<String, BookGroup>> {
    val roots = LinkedHashMap<String, DirNode>()

    books.forEach { book ->
        val segments = book.group.split(GROUP_SEP)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(UNGROUPED_GROUP) }
        val sourceName = book.source.name

        var level = roots
        var path = emptyList<String>()
        segments.forEachIndexed { index, seg ->
            path = path + seg
            val key = if (index == 0) "$sourceName|$seg" else seg
            val node = level.getOrPut(key) { DirNode(seg, path, sourceName) }
            level = node.children
        }
        var leaf = roots.getValue("$sourceName|${segments.first()}")
        for (i in 1 until segments.size) leaf = leaf.children.getValue(segments[i])
        leaf.directBooks.add(book)
    }

    val groups = LinkedHashMap<String, BookGroup>()

    fun buildGroup(node: DirNode): BookGroup {
        val children = node.children.values.map(::buildGroup)
            .sortedByDescending { it.updatedAt }
        val all = node.directBooks + children.flatMap { it.allBooks }
        val recent = all.mapNotNull { book ->
            progressMap[book.id]?.takeIf { it.hasProgress }?.let { book to it }
        }.maxByOrNull { it.second.updatedAt }
        val group = BookGroup(
            id = "group:${node.sourceName}:${node.path.joinToString(GROUP_SEP)}",
            title = node.title,
            path = node.path,
            books = node.directBooks.sortedByDescending { progressMap[it.id]?.updatedAt ?: 0L },
            children = children,
            recentBook = recent?.first,
            recentProgress = recent?.second,
            trackCount = all.sumOf { it.trackCount }
        )
        groups[group.id] = group
        return group
    }

    val topItems = roots.values.map { LibraryItem.Folder(buildGroup(it)) }
    return sortLibraryItems(topItems, progressMap, emptyMap()) to groups
}

fun buildFolderItems(
    group: BookGroup,
    progressMap: Map<String, ListenProgress>
): List<LibraryItem> {
    val items: List<LibraryItem> = group.children.map { LibraryItem.Folder(it) } +
        group.books.map { LibraryItem.BookItem(it) }
    return sortLibraryItems(items, progressMap, emptyMap())
}

fun buildFlatLibraryItems(
    books: List<Book>,
    progressMap: Map<String, ListenProgress>
): List<LibraryItem> = books
    .sortedByDescending { progressMap[it.id]?.updatedAt ?: 0L }
    .map { LibraryItem.BookItem(it) }

fun sortLibraryItems(
    items: List<LibraryItem>,
    progressMap: Map<String, ListenProgress>,
    groups: Map<String, BookGroup>
): List<LibraryItem> = items.sortedByDescending { item ->
    when (item) {
        is LibraryItem.Folder -> (groups[item.group.id] ?: item.group).updatedAt
        is LibraryItem.BookItem -> progressMap[item.book.id]?.updatedAt ?: 0L
    }
}
