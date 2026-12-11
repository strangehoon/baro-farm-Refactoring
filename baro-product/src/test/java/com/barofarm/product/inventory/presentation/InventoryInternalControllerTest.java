package com.barofarm.product.inventory.presentation;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.barofarm.exception.CustomException;
import com.barofarm.product.inventory.application.InventoryFacadeService;
import com.barofarm.product.inventory.application.InventoryService;
import com.barofarm.product.inventory.application.dto.request.InventoryCancelCommand;
import com.barofarm.product.inventory.application.dto.request.InventoryReserveCommand;
import com.barofarm.product.inventory.exception.InventoryErrorCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@ActiveProfiles("test")
@WebMvcTest(InventoryInternalController.class)
class InventoryInternalControllerTest {
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @MockitoBean private InventoryFacadeService facade;
    @MockitoBean private InventoryService inventoryService;

    @Nested
    @DisplayName("재고 예약")
    class Reserve {
        private final InventoryReserveCommand command = new InventoryReserveCommand(UUID.randomUUID(),
            List.of(new InventoryReserveCommand.Item(UUID.randomUUID(), UUID.randomUUID(), 1L)));

        @Test
        @DisplayName("주문과 품목을 서비스에 전달한다")
        void reservesItems() throws Exception {
            mvc.perform(post("/internal/inventories/reserve").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(command))).andExpect(status().isOk());
            verify(facade).reserveInventory(command);
        }

        @ParameterizedTest
        @ValueSource(strings = {"{}", "{\"items\":[]}", "{\"orderId\":\"00000000-0000-0000-0000-000000000001\",\"items\":[]}"})
        @DisplayName("주문 번호 또는 예약 목록이 누락되면 거절한다")
        void rejectsInvalidRequest(String body) throws Exception {
            mvc.perform(post("/internal/inventories/reserve").contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isBadRequest());
            verifyNoInteractions(facade);
        }

        @Test
        @DisplayName("재고 부족이면 409를 반환한다")
        void rejectsInsufficientStock() throws Exception {
            doThrow(new CustomException(InventoryErrorCode.INSUFFICIENT_STOCK)).when(facade).reserveInventory(command);
            mvc.perform(post("/internal/inventories/reserve").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(command))).andExpect(status().isConflict());
        }
    }

    @Test
    @DisplayName("해제할 주문 번호를 서비스에 전달한다")
    void cancelsReservation() throws Exception {
        InventoryCancelCommand command = InventoryCancelCommand.of(UUID.randomUUID());
        mvc.perform(post("/internal/inventories/cancel").contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsBytes(command))).andExpect(status().isOk());
        verify(facade).cancelInventory(command);
    }
}
