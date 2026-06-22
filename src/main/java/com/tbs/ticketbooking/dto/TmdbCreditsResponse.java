package com.tbs.ticketbooking.dto;

import java.util.List;
import lombok.Data;

@Data
public class TmdbCreditsResponse {
    private List<TmdbCastMember> cast;
}
