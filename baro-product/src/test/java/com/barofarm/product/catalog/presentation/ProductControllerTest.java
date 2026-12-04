package com.barofarm.product.catalog.presentation;

import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.barofarm.dto.ResponseDto;
import com.barofarm.product.catalog.application.ProductService;
import com.barofarm.product.catalog.application.dto.ProductInfo;
import com.barofarm.product.config.BaseControllerTest;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

class ProductControllerTest extends BaseControllerTest {

    @MockitoBean
    private ProductService productService;

    @Nested
    @DisplayName("상품 목록 조회")
    class FindProducts {

        @Test
        @DisplayName("상품과 주문 가능한 재고를 반환한다")
        void success() throws Exception {
            UUID productId = UUID.randomUUID();
            UUID inventoryId = UUID.randomUUID();
            given(productService.findProducts()).willReturn(ResponseDto.ok(List.of(
                new ProductInfo(productId, "사과", "FRUIT", UUID.randomUUID(), 5000L,
                    List.of(new ProductInfo.InventoryInfo(inventoryId, 10L, 0L, 10L, 1)))
            )));

            mockMvc.perform(get("/api/v1/products").header("Origin", "http://localhost:5173"))
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].productId").value(productId.toString()))
                .andExpect(jsonPath("$.data[0].name").value("사과"))
                .andExpect(jsonPath("$.data[0].price").value(5000))
                .andExpect(jsonPath("$.data[0].inventories[0].inventoryId").value(inventoryId.toString()))
                .andExpect(jsonPath("$.data[0].inventories[0].availableQuantity").value(10));
        }

        @Test
        @DisplayName("상품이 없으면 빈 목록을 반환한다")
        void empty() throws Exception {
            given(productService.findProducts()).willReturn(ResponseDto.ok(List.of()));

            mockMvc.perform(get("/api/v1/products"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        }
    }
}
