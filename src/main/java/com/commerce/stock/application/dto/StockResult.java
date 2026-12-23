package com.commerce.stock.application.dto;

/** @param soldOut 구매자에게 품절로 보이는지 */
public record StockResult(Long productId, int stockQuantity, boolean soldOut) {
}
