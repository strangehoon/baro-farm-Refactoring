package com.barofarm.product.catalog.presentation;

import com.barofarm.dto.ResponseDto;
import com.barofarm.product.catalog.application.ProductService;
import com.barofarm.product.catalog.application.dto.ProductInfo;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("${api.v1}/products")
@RequiredArgsConstructor
public class ProductController {

    private final ProductService productService;

    @GetMapping
    public ResponseDto<List<ProductInfo>> findProducts() {
        return productService.findProducts();
    }
}
