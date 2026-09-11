package com.alodra.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.UUID;

import com.alodra.entity.Address;

public class AddressDto {

    public record Request(
            @Size(max = 40) String label,
            @NotBlank String recipientName,
            @NotBlank String phone,
            @NotBlank String line1,
            String line2,
            @NotBlank String city,
            @NotBlank String state,
            @NotBlank String postalCode,
            @NotBlank @Size(min = 2, max = 2) String country,
            boolean isDefault
    ) {}

    public record Response(
            UUID id,
            String label,
            String recipientName,
            String phone,
            String line1,
            String line2,
            String city,
            String state,
            String postalCode,
            String country,
            boolean isDefault
    ) {
        public static Response from(Address a) {
            return new Response(a.getId(), a.getLabel(), a.getRecipientName(), a.getPhone(),
                    a.getLine1(), a.getLine2(), a.getCity(), a.getState(), a.getPostalCode(),
                    a.getCountry(), a.isDefault());
        }
    }
}
