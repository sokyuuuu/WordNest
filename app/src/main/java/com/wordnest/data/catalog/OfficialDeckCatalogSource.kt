package com.wordnest.data.catalog

/** Tài liệu thô đọc từ một nguồn danh mục trước khi validate theo hợp đồng 004. */
data class RawCatalogDocument(
    val deckId: String,
    val data: Map<String, Any?>,
)

/** Kết quả đọc danh mục trực tuyến đã lọc và xác thực từng bộ. */
data class RemoteCatalogFetchResult(
    val decks: List<OfficialDeckDto>,
    val droppedInvalidCount: Int = 0,
)

/**
 * Cổng đọc chỉ-đọc (read-only) của Kho Tổ chính thức 004.
 * Không cung cấp bất kỳ thao tác ghi nào từ phía ứng dụng Android.
 */
interface OfficialDeckCatalogSource {
    suspend fun fetchVisible(): RemoteCatalogFetchResult
}
