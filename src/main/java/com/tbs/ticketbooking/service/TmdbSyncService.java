package com.tbs.ticketbooking.service;

import com.tbs.ticketbooking.dto.TmdbMovieDetailsResponse;
import com.tbs.ticketbooking.dto.TmdbMovieResponse;
import com.tbs.ticketbooking.dto.TmdbPageResponse;
import com.tbs.ticketbooking.dto.TmdbCastMember;
import com.tbs.ticketbooking.entity.Event;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

@Service
@Slf4j
public class TmdbSyncService {

    private final RestTemplate restTemplate = new RestTemplate();

    @Value("${tmdb.api.key}")
    private String apiKey;

    public List<Event> fetchNowPlaying() {
        log.info("Fetching Now Playing movies from TMDB...");
        String url = "https://api.themoviedb.org/3/movie/now_playing?api_key=" + apiKey + "&region=IN";

        try {
            TmdbPageResponse response = restTemplate.getForObject(url, TmdbPageResponse.class);
            if (response != null && response.getResults() != null) {
                log.info("Successfully fetched {} movies from TMDB", response.getResults().size());
                return response.getResults().stream()
                        .limit(5)
                        .map(this::mapToEvent)
                        .collect(Collectors.toList());
            }
        } catch (Exception e) {
            log.error("Failed to fetch movies from TMDB", e);
        }
        return new ArrayList<>();
    }

    private Event mapToEvent(TmdbMovieResponse movie) {
        // Schedule showtimes for tomorrow so they are bookable in the future
        Instant showTime = Instant.now().plus(1, ChronoUnit.DAYS);

        // TMDB base URL for images
        String fullImageUrl = null;
        if (movie.getPosterPath() != null) {
            fullImageUrl = "https://image.tmdb.org/t/p/w500" + movie.getPosterPath();
        }

        // Fetch detailed info (runtime and cast)
        Integer runtime = null;
        String castMembers = null;
        try {
            String detailsUrl = "https://api.themoviedb.org/3/movie/" + movie.getId() + "?api_key=" + apiKey + "&append_to_response=credits";
            TmdbMovieDetailsResponse details = restTemplate.getForObject(detailsUrl, TmdbMovieDetailsResponse.class);
            if (details != null) {
                runtime = details.getRuntime();
                if (details.getCredits() != null && details.getCredits().getCast() != null) {
                    castMembers = details.getCredits().getCast().stream()
                            .limit(4) // Get top 4 cast members
                            .map(TmdbCastMember::getName)
                            .collect(Collectors.joining(", "));
                }
            }
        } catch (Exception e) {
            log.error("Failed to fetch detailed info for movie: {}", movie.getTitle(), e);
        }

        return Event.builder()
                .name(movie.getTitle())
                .description(movie.getOverview())
                // Use a default venue for the simulation
                .venue("PVR Cinemas, Andheri") 
                .eventDate(showTime)
                .totalSeats(100)
                .availableSeats(100)
                .price(new BigDecimal("350.00")) // INR pricing
                .status(Event.EventStatus.ACTIVE)
                .imageUrl(fullImageUrl)
                .rating(movie.getVoteAverage())
                .runtime(runtime)
                .castMembers(castMembers)
                .build();
    }
}
