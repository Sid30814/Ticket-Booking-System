package com.tbs.ticketbooking;

import com.tbs.ticketbooking.config.JwtTokenProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class JwtTokenProviderTest {

    @Autowired
    JwtTokenProvider jwtTokenProvider;

    @Test
    void generateAndValidateToken() {
        UserDetails user = User.withUsername("alice")
            .password("pass")
            .authorities(List.of(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_USER")))
            .build();

        String token = jwtTokenProvider.generateToken(user);
        assertThat(token).isNotBlank();
        assertThat(jwtTokenProvider.extractUsername(token)).isEqualTo("alice");
        assertThat(jwtTokenProvider.validateToken(token, user)).isTrue();
    }

    @Test
    void invalidToken_returnsFalse() {
        UserDetails user = User.withUsername("bob")
            .password("pass")
            .authorities(List.of())
            .build();
        assertThat(jwtTokenProvider.validateToken("invalid.token.here", user)).isFalse();
    }
}
