package com.barofarm.product.inventory.presentation;

import com.barofarm.dto.ResponseDto;
import com.barofarm.product.inventory.application.InventoryFacadeService;
import com.barofarm.product.inventory.presentation.dto.InventoryCancelRequest;
import com.barofarm.product.inventory.presentation.dto.InventoryReserveRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/inventories")
@RequiredArgsConstructor
public class InventoryInternalController {

    private final InventoryFacadeService inventoryFacadeService;

    @PostMapping("/reserve")
    public ResponseDto<Void> reserveInventory(@Valid @RequestBody InventoryReserveRequest request) {
        inventoryFacadeService.reserveInventory(request.toCommand());
        return ResponseDto.ok(null);
    }

    @PostMapping("/cancel")
    public ResponseDto<Void> cancelInventory(@Valid @RequestBody InventoryCancelRequest request) {
        inventoryFacadeService.cancelInventory(request.toCommand());
        return ResponseDto.ok(null);
    }
}
