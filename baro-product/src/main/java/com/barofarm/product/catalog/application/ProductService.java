package com.barofarm.product.catalog.application;

import com.barofarm.dto.ResponseDto;
import com.barofarm.product.catalog.application.dto.ProductInfo;
import com.barofarm.product.catalog.domain.Product;
import com.barofarm.product.catalog.infrastructure.ProductJpaRepository;
import com.barofarm.product.inventory.domain.Inventory;
import com.barofarm.product.inventory.domain.InventoryRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ProductService {

    private final ProductJpaRepository productRepository;
    private final InventoryRepository inventoryRepository;

    @Transactional(readOnly = true)
    public ResponseDto<List<ProductInfo>> findProducts() {
        List<ProductInfo> products = productRepository.findAll().stream()
            .map(this::toInfo)
            .toList();
        return ResponseDto.ok(products);
    }

    private ProductInfo toInfo(Product product) {
        List<ProductInfo.InventoryInfo> inventories = inventoryRepository.findAllByProductId(product.getId())
            .stream()
            .map(this::toInventoryInfo)
            .toList();
        return new ProductInfo(product.getId(), product.getName(), product.getCategoryCode(),
            product.getSellerId(), product.getPrice(), inventories);
    }

    private ProductInfo.InventoryInfo toInventoryInfo(Inventory inventory) {
        return new ProductInfo.InventoryInfo(inventory.getId(), inventory.getQuantity(),
            inventory.getReservedQuantity(), inventory.getQuantity() - inventory.getReservedQuantity(),
            inventory.getUnit());
    }
}
