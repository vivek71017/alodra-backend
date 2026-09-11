package com.alodra.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Embeddable
@Getter
@Setter
@NoArgsConstructor
public class ShippingAddress {

    @Column(name = "recipient_name", length = 120, nullable = false)
    private String recipientName;

    @Column(name = "phone", length = 20, nullable = false)
    private String phone;

    @Column(name = "line1", length = 200, nullable = false)
    private String line1;

    @Column(name = "line2", length = 200)
    private String line2;

    @Column(name = "city", length = 100, nullable = false)
    private String city;

    @Column(name = "state", length = 100, nullable = false)
    private String state;

    @Column(name = "postal_code", length = 20, nullable = false)
    private String postalCode;

    @Column(name = "country", length = 2, nullable = false)
    private String country; // ISO 3166-1 alpha-2

    public record Request(
            @NotBlank String recipientName,
            @NotBlank String phone,
            @NotBlank String line1,
            String line2,
            @NotBlank String city,
            @NotBlank String state,
            @NotBlank String postalCode,
            @NotBlank String country
    ) {
        public ShippingAddress toEntity() {
            ShippingAddress addr = new ShippingAddress();
            addr.setRecipientName(recipientName);
            addr.setPhone(phone);
            addr.setLine1(line1);
            addr.setLine2(line2);
            addr.setCity(city);
            addr.setState(state);
            addr.setPostalCode(postalCode);
            addr.setCountry(country);
            return addr;
        }
    }
}
