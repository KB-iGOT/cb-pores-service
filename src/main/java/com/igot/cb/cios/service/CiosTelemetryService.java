package com.igot.cb.cios.service;

import com.igot.cb.pores.elasticsearch.dto.SearchCriteria;
import com.igot.cb.pores.elasticsearch.dto.SearchResult;

public interface CiosTelemetryService {

  void pushSearchEvent(SearchCriteria searchCriteria, SearchResult searchResult, String authToken,
      String channel);

}
