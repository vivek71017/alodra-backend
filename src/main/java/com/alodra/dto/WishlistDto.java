package com.alodra.dto;

import com.alodra.dto.ProductDto;

import java.util.List;

public class WishlistDto {

    public record Response(
            List<ProductDto.Response> products
    ) {}
}
