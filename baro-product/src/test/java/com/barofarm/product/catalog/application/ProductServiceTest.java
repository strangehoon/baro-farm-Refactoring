package com.barofarm.product.catalog.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.barofarm.product.catalog.application.dto.ProductInfo;
import com.barofarm.product.catalog.domain.Product;
import com.barofarm.product.catalog.infrastructure.ProductJpaRepository;
import com.barofarm.product.config.BaseServiceTest;
import com.barofarm.product.inventory.domain.InventoryRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@Transactional
class ProductServiceTest extends BaseServiceTest {

    @Autowired
    private ProductJpaRepository productRepository;

    @Autowired
    private ProductService productService;

    @Autowired
    private InventoryRepository inventoryRepository;

    @Nested
    @DisplayName("상품 목록 조회")
    class FindProducts {

        @Test
        @DisplayName("등록된 상품과 사용 가능한 재고를 함께 반환한다")
        void success() {
            UUID productId = UUID.randomUUID();
            UUID sellerId = UUID.randomUUID();
            productRepository.save(Product.create(productId, "사과", "FRUIT", sellerId, 5000L));
            inventoryRepository.save(com.barofarm.product.inventory.domain.Inventory.of(productId, 12L, 1));

            List<ProductInfo> products = productService.findProducts().data();

            assertThat(products).hasSize(1);
            assertThat(products.get(0).name()).isEqualTo("사과");
            assertThat(products.get(0).price()).isEqualTo(5000L);
            assertThat(products.get(0).inventories()).singleElement()
                .satisfies(inventory -> assertThat(inventory.availableQuantity()).isEqualTo(12L));
        }

        @Test
        @DisplayName("상품이 없으면 빈 목록을 반환한다")
        void empty() {
            assertThat(productService.findProducts().data()).isEmpty();
        }
    }
}
