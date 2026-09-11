package com.alodra.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

import com.alodra.dto.AddressDto;
import com.alodra.service.AddressService;

@RestController
@RequestMapping("/api/v1/addresses")
@RequiredArgsConstructor
public class AddressController {

    private final AddressService addressService;

    @GetMapping
    public List<AddressDto.Response> list(Authentication authentication) {
        return addressService.list(userId(authentication));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AddressDto.Response create(Authentication authentication, @Valid @RequestBody AddressDto.Request request) {
        return addressService.create(userId(authentication), request);
    }

    @PutMapping("/{id}")
    public AddressDto.Response update(Authentication authentication, @PathVariable UUID id,
                                       @Valid @RequestBody AddressDto.Request request) {
        return addressService.update(userId(authentication), id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(Authentication authentication, @PathVariable UUID id) {
        addressService.delete(userId(authentication), id);
    }

    private UUID userId(Authentication authentication) {
        return UUID.fromString((String) authentication.getPrincipal());
    }
}
