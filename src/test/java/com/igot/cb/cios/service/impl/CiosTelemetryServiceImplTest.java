package com.igot.cb.cios.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.igot.cb.authentication.util.AccessTokenValidator;
import com.igot.cb.pores.elasticsearch.dto.SearchCriteria;
import com.igot.cb.pores.elasticsearch.dto.SearchResult;
import com.igot.cb.pores.util.CbServerProperties;
import com.igot.cb.pores.util.Constants;
import com.igot.cb.producer.Producer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class CiosTelemetryServiceImplTest {

  @Mock
  private Producer producer;

  @Mock
  private CbServerProperties cbServerProperties;

  @Mock
  private AccessTokenValidator accessTokenValidator;

  private CiosTelemetryServiceImpl telemetryService;

  private final ObjectMapper mapper = new ObjectMapper();

  @BeforeEach
  void setUp() {
    telemetryService = new CiosTelemetryServiceImpl(producer, cbServerProperties, accessTokenValidator);
    lenient().when(cbServerProperties.getTelemetryRawTopic()).thenReturn("dev.telemetry.raw");
    lenient().when(cbServerProperties.getTelemetryEnv()).thenReturn("cios");
    lenient().when(cbServerProperties.getTelemetryDefaultChannel()).thenReturn("default-channel");
    lenient().when(cbServerProperties.getTelemetryPdataId()).thenReturn("dev.pores.service");
    lenient().when(cbServerProperties.getTelemetryPdataPid()).thenReturn("cb-pores-service");
    lenient().when(cbServerProperties.getTelemetryPdataVer()).thenReturn("1.0");
  }

  private Map<String, Object> cdataEntry(Object id, Object type) {
    Map<String, Object> entry = new HashMap<>();
    entry.put("id", id);
    entry.put("type", type);
    return entry;
  }

  private SearchCriteria criteria() {
    SearchCriteria criteria = new SearchCriteria();
    criteria.setSearchString("ai");
    HashMap<String, Object> filters = new HashMap<>();
    filters.put("status", "Live");
    criteria.setFilterCriteriaMap(filters);
    criteria.setOrderBy("createdOn");
    criteria.setOrderDirection("desc");
    criteria.setCdata(cdataEntry("session-1", "global-search-marketplace"));
    return criteria;
  }

  private SearchResult searchResult() {
    SearchResult searchResult = new SearchResult();
    searchResult.setTotalCount(7);
    searchResult.setData(mapper.valueToTree(Arrays.asList(
        Map.of(Constants.CONTENT_ID, "do_1"), Map.of("name", "no id"), Map.of(Constants.CONTENT_ID, "do_2"))));
    return searchResult;
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> capturedEvent() {
    ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
    verify(producer).push(eq("dev.telemetry.raw"), eventCaptor.capture());
    return (Map<String, Object>) eventCaptor.getValue();
  }

  @Test
  @SuppressWarnings("unchecked")
  void pushSearchEventSendsSearchEventWithCdataInContext() {
    when(accessTokenValidator.verifyUserToken("token")).thenReturn("user-1");

    telemetryService.pushSearchEvent(criteria(), searchResult(), "token", "org-1");

    Map<String, Object> event = capturedEvent();
    assertEquals("SEARCH", event.get("eid"));
    assertEquals("3.0", event.get("ver"));
    assertEquals(Map.of("id", "user-1", "type", "User"), event.get("actor"));

    Map<String, Object> context = (Map<String, Object>) event.get("context");
    assertEquals("org-1", context.get("channel"));
    assertEquals("cios", context.get("env"));
    assertEquals(Map.of("id", "dev.pores.service", "pid", "cb-pores-service", "ver", "1.0"), context.get("pdata"));
    assertEquals(List.of(cdataEntry("session-1", "global-search-marketplace")), context.get("cdata"));

    Map<String, Object> edata = (Map<String, Object>) event.get("edata");
    assertEquals("content", edata.get("type"));
    assertEquals("ai", edata.get("query"));
    assertEquals(Map.of(), edata.get("filters"));
    assertEquals(Map.of("createdOn", "desc"), edata.get("sort"));
    assertEquals(7L, edata.get("size"));
    assertEquals(List.of(Map.of("identifier", "do_1"), Map.of("identifier", "do_2")), edata.get("topn"));
  }

  @Test
  @SuppressWarnings("unchecked")
  void pushSearchEventUsesSystemActorAndDefaultChannelWithoutUser() {
    SearchCriteria criteria = criteria();
    criteria.setCdata(null);
    criteria.setOrderBy(null);
    criteria.setSearchString(null);

    telemetryService.pushSearchEvent(criteria, searchResult(), null, null);

    verify(accessTokenValidator, never()).verifyUserToken(anyString());
    Map<String, Object> event = capturedEvent();
    assertEquals(Map.of("id", "dev.pores.service", "type", "System"), event.get("actor"));
    Map<String, Object> context = (Map<String, Object>) event.get("context");
    assertEquals("default-channel", context.get("channel"));
    assertFalse(context.containsKey("cdata"));
    Map<String, Object> edata = (Map<String, Object>) event.get("edata");
    assertEquals("", edata.get("query"));
    assertEquals(Map.of(), edata.get("sort"));
  }

  @Test
  @SuppressWarnings("unchecked")
  void pushSearchEventUsesSystemActorForUnauthorizedToken() {
    when(accessTokenValidator.verifyUserToken("bad")).thenReturn(Constants.UNAUTHORIZED);

    telemetryService.pushSearchEvent(criteria(), searchResult(), "bad", "org-1");

    assertEquals("System", ((Map<String, Object>) capturedEvent().get("actor")).get("type"));
  }

  @Test
  @SuppressWarnings("unchecked")
  void pushSearchEventListsEveryReturnedContentInTopn() {
    SearchResult result = searchResult();
    result.setData(mapper.valueToTree(IntStream.range(0, 7)
        .mapToObj(i -> Map.of(Constants.CONTENT_ID, "do_" + i)).toList()));

    telemetryService.pushSearchEvent(criteria(), result, null, "org-1");

    Map<String, Object> edata = (Map<String, Object>) capturedEvent().get("edata");
    assertEquals(7, ((List<?>) edata.get("topn")).size());
  }

  @Test
  @SuppressWarnings("unchecked")
  void pushSearchEventSendsEmptyTopnWhenNoResultData() {
    SearchResult result = searchResult();
    result.setData(null);

    telemetryService.pushSearchEvent(criteria(), result, null, "org-1");

    Map<String, Object> edata = (Map<String, Object>) capturedEvent().get("edata");
    assertEquals(List.of(), edata.get("topn"));
  }

  @Test
  void pushSearchEventSkipsMissingTopicOrInput() {
    telemetryService.pushSearchEvent(criteria(), null, "token", "org-1");
    telemetryService.pushSearchEvent(null, searchResult(), "token", "org-1");

    when(cbServerProperties.getTelemetryRawTopic()).thenReturn("");
    telemetryService.pushSearchEvent(criteria(), searchResult(), "token", "org-1");

    verify(producer, never()).push(anyString(), any());
  }

  @Test
  void pushSearchEventNeverThrows() {
    when(accessTokenValidator.verifyUserToken("token")).thenReturn("user-1");
    doThrow(new RuntimeException("kafka down")).when(producer).push(anyString(), any());

    telemetryService.pushSearchEvent(criteria(), searchResult(), "token", "org-1");

    verify(producer).push(anyString(), any());
  }

  @Test
  void getCdataAcceptsObjectOrListAndDropsInvalidEntries() {
    Map<String, Object> valid = cdataEntry("session-1", "global-search-marketplace");
    assertEquals(List.of(valid), CiosTelemetryServiceImpl.getCdata(valid));
    assertEquals(List.of(valid), CiosTelemetryServiceImpl.getCdata(Arrays.asList(
        valid, cdataEntry("", "global-search"), cdataEntry("session-2", null), "invalid")));
    assertTrue(CiosTelemetryServiceImpl.getCdata(null).isEmpty());
    assertTrue(CiosTelemetryServiceImpl.getCdata("invalid").isEmpty());
  }

  @Test
  void cdataIsNotSerializedIntoTheSearchCacheKey() throws Exception {
    String json = mapper.writeValueAsString(criteria());
    assertFalse(json.contains("cdata"));
    SearchCriteria read = mapper.readValue(
        "{\"searchString\":\"ai\",\"cdata\":[{\"id\":\"s\",\"type\":\"t\"}]}", SearchCriteria.class);
    assertEquals(List.of(Map.of("id", "s", "type", "t")), read.getCdata());
  }
}
