package com.alodra.service;

import com.alodra.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import com.alodra.entity.Address;
import com.alodra.dto.AddressDto;
import com.alodra.repository.AddressRepository;

@Service
@RequiredArgsConstructor
public class AddressService {

    private final AddressRepository addressRepository;

    @Transactional(readOnly = true)
    public List<AddressDto.Response> list(UUID userId) {
        return addressRepository.findByUserIdOrderByIsDefaultDescCreatedAtDesc(userId).stream()
                .map(AddressDto.Response::from).toList();
    }

    @Transactional
    public AddressDto.Response create(UUID userId, AddressDto.Request req) {
        if (req.isDefault()) {
            clearExistingDefault(userId);
        }
        Address address = new Address();
        address.setUserId(userId);
        applyFields(address, req);
        return AddressDto.Response.from(addressRepository.save(address));
    }

    @Transactional
    public AddressDto.Response update(UUID userId, UUID addressId, AddressDto.Request req) {
        Address address = addressRepository.findByIdAndUserId(addressId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Address not found: " + addressId));
        if (req.isDefault() && !address.isDefault()) {
            clearExistingDefault(userId);
        }
        applyFields(address, req);
        return AddressDto.Response.from(addressRepository.save(address));
    }

    @Transactional
    public void delete(UUID userId, UUID addressId) {
        Address address = addressRepository.findByIdAndUserId(addressId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Address not found: " + addressId));
        addressRepository.delete(address);
    }

    private void applyFields(Address address, AddressDto.Request req) {
        address.setLabel(req.label());
        address.setRecipientName(req.recipientName());
        address.setPhone(req.phone());
        address.setLine1(req.line1());
        address.setLine2(req.line2());
        address.setCity(req.city());
        address.setState(req.state());
        address.setPostalCode(req.postalCode());
        address.setCountry(req.country().toUpperCase());
        address.setDefault(req.isDefault());
    }

    /** At most one default address per user — flipping a new one on turns the old one off. */
    private void clearExistingDefault(UUID userId) {
        addressRepository.findByUserIdOrderByIsDefaultDescCreatedAtDesc(userId).stream()
                .filter(Address::isDefault)
                .forEach(a -> {
                    a.setDefault(false);
                    addressRepository.save(a);
                });
    }
}
