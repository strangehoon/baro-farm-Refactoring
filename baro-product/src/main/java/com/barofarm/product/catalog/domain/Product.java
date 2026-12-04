package com.barofarm.product.catalog.domain;

import com.barofarm.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "catalog_product")
public class Product extends BaseEntity {

    @Id
    @Column(columnDefinition = "BINARY(16)")
    private UUID id;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(name = "category_code", nullable = false, length = 60)
    private String categoryCode;

    @Column(name = "seller_id", nullable = false, columnDefinition = "BINARY(16)")
    private UUID sellerId;

    @Column(nullable = false)
    private Long price;

    private Product(UUID id, String name, String categoryCode, UUID sellerId, Long price) {
        this.id = id;
        this.name = name;
        this.categoryCode = categoryCode;
        this.sellerId = sellerId;
        this.price = price;
    }

    public static Product create(UUID id, String name, String categoryCode, UUID sellerId, Long price) {
        return new Product(id, name, categoryCode, sellerId, price);
    }
}
