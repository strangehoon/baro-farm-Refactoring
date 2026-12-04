package com.barofarm.product.catalog.config;

import com.barofarm.product.catalog.domain.Product;
import com.barofarm.product.catalog.infrastructure.ProductJpaRepository;
import com.barofarm.product.inventory.domain.Inventory;
import com.barofarm.product.inventory.domain.InventoryRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.catalog.seed.enabled", havingValue = "true", matchIfMissing = true)
public class CatalogSeedConfiguration {

    private static final UUID SELLER_ID = UUID.fromString("00000000-0000-4000-8000-000000000001");

    private final ProductJpaRepository products;
    private final InventoryRepository inventories;

    @Bean
    ApplicationRunner seedCatalog() {
        return args -> {
            seedProduct("00000000-0000-4000-8000-000000000101", "사과", "FRUIT", 5000L, 30L);
            seedProduct("00000000-0000-4000-8000-000000000102", "감자", "VEGETABLE", 3000L, 40L);
            seedProduct("00000000-0000-4000-8000-000000000103", "쌀", "GRAIN", 12000L, 20L);
        };
    }

    private void seedProduct(String rawId, String name, String category, long price, long quantity) {
        UUID productId = UUID.fromString(rawId);
        if (!products.existsById(productId)) {
            products.save(Product.create(productId, name, category, SELLER_ID, price));
        }
        if (inventories.findAllByProductId(productId).isEmpty()) {
            inventories.save(Inventory.of(productId, quantity, 1));
        }
    }
}
