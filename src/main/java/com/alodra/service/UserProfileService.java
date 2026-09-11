package com.alodra.service;

import com.alodra.dto.UserDto;
import com.alodra.entity.User;
import com.alodra.exception.ResourceNotFoundException;
import com.alodra.repository.UserRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class UserProfileService {

    private final UserRepository userRepository;

    @Transactional(readOnly = true)
    public UserDto.ProfileResponse getMyProfile(
            UUID userId
    ) {
        User user =
                userRepository.findById(userId)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "User not found"
                                        )
                        );

        return UserDto.ProfileResponse.from(user);
    }

    @Transactional
    public UserDto.ProfileResponse updateMyProfile(
            UUID userId,
            UserDto.UpdateProfileRequest request
    ) {
        User user =
                userRepository.findById(userId)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "User not found"
                                        )
                        );

        if (request.firstName() != null) {
            user.setFirstName(
                    request.firstName().trim()
            );
        }

        if (request.lastName() != null) {
            user.setLastName(
                    request.lastName().trim()
            );
        }

        /*
         * Phone is optional.
         *
         * An email-only or Google-only account may not
         * have a phone number.
         */
        if (request.phone() != null) {
            String phone = request.phone().trim();

            user.setPhone(
                    phone.isBlank() ? null : phone
            );
        }

        userRepository.save(user);

        return UserDto.ProfileResponse.from(user);
    }
}