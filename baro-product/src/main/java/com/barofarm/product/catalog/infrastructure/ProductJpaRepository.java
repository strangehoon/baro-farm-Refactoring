package com.barofarm.product.catalog.infrastructure;

import com.barofarm.product.catalog.domain.Product;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProductJpaRepository extends JpaRepository<Product, java.util.UUID> {
}
