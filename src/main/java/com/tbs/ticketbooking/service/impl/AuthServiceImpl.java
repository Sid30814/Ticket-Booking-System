package com.tbs.ticketbooking.service.impl;

import com.tbs.ticketbooking.config.JwtTokenProvider;
import com.tbs.ticketbooking.dto.AuthDto;
import com.tbs.ticketbooking.entity.User;
import com.tbs.ticketbooking.exception.BookingException;
import com.tbs.ticketbooking.repository.UserRepository;
import com.tbs.ticketbooking.service.AuthService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class AuthServiceImpl implements AuthService {

    private final UserRepository       userRepository;
    private final PasswordEncoder      passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final JwtTokenProvider     jwtTokenProvider;

    @Override
    @Transactional
    public AuthDto.AuthResponse register(AuthDto.RegisterRequest request) {
        if (userRepository.existsByUsername(request.getUsername())) {
            throw new BookingException("Username already taken: " + request.getUsername(),
                HttpStatus.CONFLICT);
        }
        if (userRepository.existsByEmail(request.getEmail())) {
            throw new BookingException("Email already registered: " + request.getEmail(),
                HttpStatus.CONFLICT);
        }

        User user = User.builder()
            .username(request.getUsername())
            .email(request.getEmail())
            .password(passwordEncoder.encode(request.getPassword()))
            .role(User.Role.USER)
            .enabled(true)
            .build();

        userRepository.save(user);
        log.info("New user registered: {}", user.getUsername());

        // Auto-login after registration
        Authentication auth = authenticationManager.authenticate(
            new UsernamePasswordAuthenticationToken(request.getUsername(), request.getPassword()));

        String token = jwtTokenProvider.generateToken((UserDetails) auth.getPrincipal());
        return new AuthDto.AuthResponse(token, user.getUsername(), user.getRole().name());
    }

    @Override
    public AuthDto.AuthResponse login(AuthDto.LoginRequest request) {
        Authentication auth = authenticationManager.authenticate(
            new UsernamePasswordAuthenticationToken(request.getUsername(), request.getPassword()));

        UserDetails userDetails = (UserDetails) auth.getPrincipal();
        String token = jwtTokenProvider.generateToken(userDetails);

        User user = userRepository.findByUsername(request.getUsername())
            .orElseThrow(() -> BookingException.notFound("User", request.getUsername()));

        log.info("User logged in: {}", user.getUsername());
        return new AuthDto.AuthResponse(token, user.getUsername(), user.getRole().name());
    }
}
