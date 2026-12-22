package com.commerce.product.infrastructure.persistence;

import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.commerce.product.domain.Product;
import com.commerce.product.domain.ProductStatus;

import jakarta.persistence.LockModeType;

public interface JpaProductRepository extends JpaRepository<Product, Long> {

	@Query("""
		select count(p)
		from Product p
		where p.deletedAt is null
		and p.status in :statuses
		and (:pattern is null or p.searchName like :pattern escape '\\')
		""")
	long countListed(@Param("statuses") List<ProductStatus> statuses, @Param("pattern") String pattern);

	@Query("""
		select p
		from Product p
		where p.deletedAt is null
		and p.status in :statuses
		and (:pattern is null or p.searchName like :pattern escape '\\')
		""")
	List<Product> findListed(
		@Param("statuses") List<ProductStatus> statuses,
		@Param("pattern") String pattern,
		Pageable pageable
	);

	@Query("""
		select p
		from Product p
		where p.id = :productId
		and p.deletedAt is null
		and p.status in :statuses
		""")
	Optional<Product> findVisibleProduct(
		@Param("productId") Long productId,
		@Param("statuses") List<ProductStatus> statuses
	);

	@Query("""
		select p
		from Product p
		where p.id = :productId
		and p.deletedAt is null
	""")
	Optional<Product> findNotDeletedProduct(@Param("productId") Long productId);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("""
		select p
		from Product p
		where p.id = :productId
		and p.deletedAt is null
		""")
	Optional<Product> findNotDeletedByIdForUpdate(@Param("productId") Long productId);
}
