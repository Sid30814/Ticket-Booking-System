package com.tbs.ticketbooking.dto;

import lombok.Data;

@Data
public class TmdbMovieDetailsResponse {
    private Long id;
    private Integer runtime;
    private TmdbCreditsResponse credits;
}
