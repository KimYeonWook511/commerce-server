package com.commerce.stock.application.dto;

import java.util.List;

/** 상품의 재고 변경 이력 한 페이지. 최신순이다 */
public record StockHistoryPageResult(long totalCount, long totalPages, List<StockHistoryResult> histories) {
}
