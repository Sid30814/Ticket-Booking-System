package com.tbs.ticketbooking.dto;

import java.util.List;
import lombok.Data;

@Data
public class TmdbPageResponse {
    private List<TmdbMovieResponse> results;
}
