package com.igot.cb.playlist.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.igot.cb.playlist.entity.PlayListEntity;
import com.igot.cb.playlist.repository.PlayListRepository;
import com.igot.cb.playlist.util.PlaylistIdsCache;
import com.igot.cb.playlist.util.RedisCacheMngr;
import com.igot.cb.pores.Service.OutboundRequestHandlerServiceImpl;
import com.igot.cb.pores.util.ApiResponse;
import com.igot.cb.pores.util.Constants;
import java.sql.Timestamp;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

/** Playlist v3 read. The cache eviction in the writers is in {@link PlayListServiceCacheEvictionTest}. */
@ExtendWith(MockitoExtension.class)
class PlayListServiceV3Test {

  private static final String ORG = "0137617";
  private static final String TYPE = "MDO_FEATURED_COURSES";
  private static final String PLAYLIST_ID = "1f0c9d10-7a55-11ef-9b6c-4f2a7c1d3e21";
  private static final ObjectMapper FIXTURES = new ObjectMapper();

  @Mock
  private PlayListRepository playListRepository;
  @Mock
  private PlaylistIdsCache playlistIdsCache;
  @Mock
  private OutboundRequestHandlerServiceImpl outboundRequestHandlerService;
  @Mock
  private RedisCacheMngr redisCacheMngr;

  @InjectMocks
  private PlayListServiceImpl service;

  // ---- helpers

  private static PlayListEntity entity(String id, String org, String type, Timestamp updatedOn,
      Object... children) {
    PlayListEntity entity = new PlayListEntity();
    entity.setId(id);
    entity.setOrgId(org);
    entity.setRequestType(type);
    entity.setIsActive(true);
    entity.setUpdatedOn(updatedOn);
    ObjectNode data = FIXTURES.createObjectNode();
    ArrayNode array = data.putArray("children");
    for (Object child : children) {
      if (child == null) {
        array.addNull();
      } else if (child instanceof Integer) {
        array.add((Integer) child);
      } else {
        array.add(child.toString());
      }
    }
    entity.setData(data);
    return entity;
  }

  @SuppressWarnings("unchecked")
  private static List<String> identifiers(ApiResponse response) {
    return (List<String>) response.getResult().get("identifiers");
  }

  private static void assertSuccess(ApiResponse response) {
    assertEquals(HttpStatus.OK, response.getResponseCode());
    assertEquals(Constants.API_PLAYLIST_READ_V3, response.getId());
    assertEquals("1.0", response.getVer());
    assertNotNull(response.getTs());
    assertEquals(Constants.SUCCESS, response.getParams().getStatus());
    assertNull(response.getParams().getErrMsg());
    assertFalse(response.getResult().containsKey("content"));
    assertFalse(response.getResult().containsKey("facets"));
  }

  private static void assertError(ApiResponse response, HttpStatus status, String message) {
    assertEquals(status, response.getResponseCode());
    assertEquals(Constants.API_PLAYLIST_READ_V3, response.getId());
    assertEquals(Constants.FAILED, response.getParams().getStatus());
    assertEquals(message, response.getParams().getErrMsg());
    assertTrue(response.getResult().isEmpty());
  }

  private void activeRows(String requestType, PlayListEntity... rows) {
    when(playListRepository.findByOrgIdAndRequestTypeAndIsActive(ORG, requestType, true))
        .thenReturn(List.of(rows));
  }

  // ---- validation

  static Stream<Arguments> invalidKeys() {
    String longOrg = "a".repeat(257);
    return Stream.of(
        Arguments.of("null id", null, ORG),
        Arguments.of("null orgId", ORG + TYPE, null),
        Arguments.of("empty id", "", ORG),
        Arguments.of("empty orgId", ORG + TYPE, ""),
        Arguments.of("blank id and orgId", "   ", "  "),
        Arguments.of("blank orgId only", "x", "  "),
        Arguments.of("nothing after the orgId", ORG, ORG),
        Arguments.of("id does not start with the orgId", "other" + TYPE, ORG),
        Arguments.of("orgId prefix differs in case", "ABC" + TYPE, "abc"),
        Arguments.of("control character in id", ORG + "T\nYPE", ORG),
        Arguments.of("DEL character in id", ORG + "T\u007fYPE", ORG),
        Arguments.of("control character in orgId only", "abc", "a\nb"),
        Arguments.of("':' in orgId would collide with another org's cache key", "a:bc", "a:b"),
        Arguments.of("id too long, orgId short", ORG + "a".repeat(257), ORG),
        Arguments.of("orgId too long, id short", "short", longOrg),
        Arguments.of("id and orgId too long", longOrg + TYPE, longOrg));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalidKeys")
  void invalidKey_returns400WithoutAnyLookup(String label, String id, String orgId) {
    ApiResponse response = service.readPlaylistV3(id, orgId);

    assertError(response, HttpStatus.BAD_REQUEST, Constants.PLAYLIST_V3_INVALID_ID);
    verifyNoInteractions(playlistIdsCache, playListRepository);
  }

  @Test
  void idOfExactlyTheMaximumLength_isAccepted() {
    String org = "a".repeat(250);
    String type = "b".repeat(6);
    when(playListRepository.findByOrgIdAndRequestTypeAndIsActive(org, type, true))
        .thenReturn(List.of());

    ApiResponse response = service.readPlaylistV3(org + type, org);

    assertError(response, HttpStatus.NOT_FOUND, Constants.PLAYLIST_V3_NOT_FOUND);
  }

  @Test
  void requestTypeIsTheExactRemainder_notTrimmed() {
    String type = TYPE + " ";
    when(playListRepository.findByOrgIdAndRequestTypeAndIsActive(ORG, type, true))
        .thenReturn(List.of());

    ApiResponse response = service.readPlaylistV3(ORG + type, ORG);

    assertError(response, HttpStatus.NOT_FOUND, Constants.PLAYLIST_V3_NOT_FOUND);
    verify(playlistIdsCache).get(ORG, type);
    verify(playListRepository, never()).findByOrgIdAndRequestTypeAndIsActive(ORG, TYPE, true);
  }

  // ---- cache

  @Test
  void cacheHit_returnsIdentifiersWithoutTouchingPostgresOrWritingBack() {
    when(playlistIdsCache.get(ORG, TYPE)).thenReturn(
        new PlaylistIdsCache.Entry(false, "p1", TYPE, List.of("do_A", "do_B")));

    ApiResponse response = service.readPlaylistV3(ORG + TYPE, ORG);

    assertSuccess(response);
    assertEquals(List.of("do_A", "do_B"), identifiers(response));
    assertEquals(2, response.getResult().get("count"));
    assertEquals("p1", response.getResult().get("playlistId"));
    assertEquals(ORG, response.getResult().get("orgId"));
    assertEquals(TYPE, response.getResult().get("requestType"));
    verifyNoInteractions(playListRepository);
    verify(playlistIdsCache, never()).put(anyString(), anyString(), anyString(), anyString(), any());
    verify(playlistIdsCache, never()).putNotFound(anyString(), anyString());
  }

  @Test
  void cacheHit_returnsTheRequestTypeStoredWithTheEntry_notThePathRemainder() {
    String keyType = TYPE + PLAYLIST_ID;
    when(playlistIdsCache.get(ORG, keyType)).thenReturn(
        new PlaylistIdsCache.Entry(false, PLAYLIST_ID, TYPE, List.of("do_A")));

    ApiResponse response = service.readPlaylistV3(ORG + keyType, ORG);

    assertSuccess(response);
    assertEquals(TYPE, response.getResult().get("requestType"));
    assertEquals(PLAYLIST_ID, response.getResult().get("playlistId"));
  }

  @Test
  void cachedEmptyPlaylist_isStillASuccess() {
    when(playlistIdsCache.get(ORG, TYPE)).thenReturn(
        new PlaylistIdsCache.Entry(false, "p1", TYPE, List.of()));

    ApiResponse response = service.readPlaylistV3(ORG + TYPE, ORG);

    assertSuccess(response);
    assertEquals(List.of(), identifiers(response));
    assertEquals(0, response.getResult().get("count"));
    verifyNoInteractions(playListRepository);
  }

  @Test
  void negativeCacheHit_returns404WithoutTouchingPostgresOrWritingBack() {
    when(playlistIdsCache.get(ORG, TYPE)).thenReturn(
        new PlaylistIdsCache.Entry(true, null, null, List.of()));

    ApiResponse response = service.readPlaylistV3(ORG + TYPE, ORG);

    assertError(response, HttpStatus.NOT_FOUND, Constants.PLAYLIST_V3_NOT_FOUND);
    verifyNoInteractions(playListRepository);
    verify(playlistIdsCache, never()).put(anyString(), anyString(), anyString(), anyString(), any());
    verify(playlistIdsCache, never()).putNotFound(anyString(), anyString());
  }

  @Test
  void cacheMiss_readsPostgresAndCachesTheIdentifiers() {
    when(playlistIdsCache.get(ORG, TYPE)).thenReturn(null);
    activeRows(TYPE, entity("p1", ORG, TYPE, new Timestamp(1), "do_A", "do_B", "do_C"));

    ApiResponse response = service.readPlaylistV3(ORG + TYPE, ORG);

    assertSuccess(response);
    assertEquals(List.of("do_A", "do_B", "do_C"), identifiers(response));
    assertEquals("p1", response.getResult().get("playlistId"));
    verify(playlistIdsCache).put(ORG, TYPE, "p1", TYPE, List.of("do_A", "do_B", "do_C"));
    verify(playlistIdsCache, never()).putNotFound(anyString(), anyString());
    verifyNoInteractions(outboundRequestHandlerService, redisCacheMngr);
  }

  @Test
  void notFound_returns404AndCachesTheMiss() {
    activeRows(TYPE);

    ApiResponse response = service.readPlaylistV3(ORG + TYPE, ORG);

    assertError(response, HttpStatus.NOT_FOUND, Constants.PLAYLIST_V3_NOT_FOUND);
    verify(playlistIdsCache).putNotFound(ORG, TYPE);
    verify(playlistIdsCache, never()).put(anyString(), anyString(), anyString(), anyString(), any());
    verify(playListRepository, never()).findByIdAndIsActive(anyString(), any());
  }

  @Test
  void repositoryReturningNull_isTreatedAsNotFound() {
    when(playListRepository.findByOrgIdAndRequestTypeAndIsActive(ORG, TYPE, true))
        .thenReturn(null);

    ApiResponse response = service.readPlaylistV3(ORG + TYPE, ORG);

    assertError(response, HttpStatus.NOT_FOUND, Constants.PLAYLIST_V3_NOT_FOUND);
    verify(playlistIdsCache).putNotFound(ORG, TYPE);
  }

  @Test
  void postgresFailureOnTheExactLookup_returns500AndCachesNothing() {
    when(playListRepository.findByOrgIdAndRequestTypeAndIsActive(ORG, TYPE, true))
        .thenThrow(new RuntimeException("db down"));

    ApiResponse response = service.readPlaylistV3(ORG + TYPE, ORG);

    assertError(response, HttpStatus.INTERNAL_SERVER_ERROR, Constants.PLAYLIST_V3_READ_FAILED);
    verify(playlistIdsCache, never()).put(anyString(), anyString(), anyString(), anyString(), any());
    verify(playlistIdsCache, never()).putNotFound(anyString(), anyString());
  }

  @Test
  void postgresFailureOnTheUuidLookup_returns500AndCachesNothing() {
    String keyType = TYPE + PLAYLIST_ID;
    activeRows(keyType);
    when(playListRepository.findByIdAndIsActive(PLAYLIST_ID, true))
        .thenThrow(new RuntimeException("db down"));

    ApiResponse response = service.readPlaylistV3(ORG + keyType, ORG);

    assertError(response, HttpStatus.INTERNAL_SERVER_ERROR, Constants.PLAYLIST_V3_READ_FAILED);
    verify(playlistIdsCache, never()).put(anyString(), anyString(), anyString(), anyString(), any());
    verify(playlistIdsCache, never()).putNotFound(anyString(), anyString());
  }

  // ---- requestType matching

  @Test
  void typeContainingAUuidInTheMiddle_matchesExactly() {
    String type = "MDO_sectionOne_f72d2057-a967-4ff4-98cf-51f7f5ee6819_ALLCONTENT_TRUE";
    activeRows(type, entity("p9", ORG, type, new Timestamp(1), "do_A"));

    ApiResponse response = service.readPlaylistV3(ORG + type, ORG);

    assertSuccess(response);
    assertEquals(List.of("do_A"), identifiers(response));
    verify(playListRepository, never()).findByIdAndIsActive(anyString(), any());
  }

  @Test
  void typeContainingAUuidInTheMiddle_isNotLookedUpByIdWhenThereIsNoExactRow() {
    String type = "MDO_sectionOne_f72d2057-a967-4ff4-98cf-51f7f5ee6819_ALLCONTENT_TRUE";
    activeRows(type);

    ApiResponse response = service.readPlaylistV3(ORG + type, ORG);

    assertError(response, HttpStatus.NOT_FOUND, Constants.PLAYLIST_V3_NOT_FOUND);
    verify(playListRepository, never()).findByIdAndIsActive(anyString(), any());
  }

  @Test
  void keyEndingInAUuid_prefersAnExactRowOverTheUuidFallback() {
    String keyType = TYPE + PLAYLIST_ID;
    activeRows(keyType, entity("exact", ORG, keyType, new Timestamp(1), "do_EXACT"));

    ApiResponse response = service.readPlaylistV3(ORG + keyType, ORG);

    assertSuccess(response);
    assertEquals("exact", response.getResult().get("playlistId"));
    assertEquals(List.of("do_EXACT"), identifiers(response));
    verify(playListRepository, never()).findByIdAndIsActive(anyString(), any());
  }

  @Test
  void v2Key_resolvesTheExactPlaylistById() {
    String keyType = TYPE + PLAYLIST_ID;
    activeRows(keyType);
    when(playListRepository.findByIdAndIsActive(PLAYLIST_ID, true))
        .thenReturn(entity(PLAYLIST_ID, ORG, TYPE, new Timestamp(1), "do_A"));

    ApiResponse response = service.readPlaylistV3(ORG + keyType, ORG);

    assertSuccess(response);
    assertEquals(PLAYLIST_ID, response.getResult().get("playlistId"));
    assertEquals(TYPE, response.getResult().get("requestType"));
    verify(playlistIdsCache).put(ORG, keyType, PLAYLIST_ID, TYPE, List.of("do_A"));
  }

  @Test
  void v2Key_withAnUppercaseUuid_isResolvedToo() {
    String upper = PLAYLIST_ID.toUpperCase();
    String keyType = TYPE + upper;
    activeRows(keyType);
    when(playListRepository.findByIdAndIsActive(upper, true))
        .thenReturn(entity(upper, ORG, TYPE, new Timestamp(1), "do_A"));

    ApiResponse response = service.readPlaylistV3(ORG + keyType, ORG);

    assertSuccess(response);
    assertEquals(upper, response.getResult().get("playlistId"));
  }

  static Stream<Arguments> rejectedV2Playlists() {
    return Stream.of(
        Arguments.of("playlist belongs to another org",
            entity(PLAYLIST_ID, "otherOrg", TYPE, new Timestamp(1), "do_A")),
        Arguments.of("type and id do not rebuild the key",
            entity(PLAYLIST_ID, ORG, "SOME_OTHER_TYPE", new Timestamp(1), "do_A")),
        Arguments.of("playlist has no request type",
            entity(PLAYLIST_ID, ORG, null, new Timestamp(1), "do_A")),
        Arguments.of("playlist is not active (or does not exist)", null));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("rejectedV2Playlists")
  void v2Key_isRejectedAndNeverFallsBackToASiblingPlaylist(String label, PlayListEntity byId) {
    // v1 would cut the UUID off and return the first row of the same org and type; v3 must not
    String keyType = TYPE + PLAYLIST_ID;
    activeRows(keyType);
    when(playListRepository.findByIdAndIsActive(PLAYLIST_ID, true)).thenReturn(byId);

    ApiResponse response = service.readPlaylistV3(ORG + keyType, ORG);

    assertError(response, HttpStatus.NOT_FOUND, Constants.PLAYLIST_V3_NOT_FOUND);
    verify(playlistIdsCache).putNotFound(ORG, keyType);
    verify(playListRepository, never()).findByOrgIdAndRequestTypeAndIsActive(ORG, TYPE, true);
  }

  // ---- several active rows

  @Test
  void duplicateActiveRows_useTheMostRecentlyUpdated() {
    PlayListEntity older = entity("p1", ORG, TYPE, new Timestamp(1000), "do_OLD");
    PlayListEntity newer = entity("p2", ORG, TYPE, new Timestamp(2000), "do_NEW");
    PlayListEntity neverUpdated = entity("p0", ORG, TYPE, null, "do_NULL");
    activeRows(TYPE, older, neverUpdated, newer);

    ApiResponse response = service.readPlaylistV3(ORG + TYPE, ORG);

    assertEquals(List.of("do_NEW"), identifiers(response));
    assertEquals("p2", response.getResult().get("playlistId"));
  }

  @Test
  void duplicateActiveRows_withTheSameUpdatedOn_useTheGreatestId() {
    Timestamp same = new Timestamp(1000);
    activeRows(TYPE,
        entity("b", ORG, TYPE, same, "do_B"),
        entity("c", ORG, TYPE, same, "do_C"),
        entity("a", ORG, TYPE, same, "do_A"));

    ApiResponse response = service.readPlaylistV3(ORG + TYPE, ORG);

    assertEquals("c", response.getResult().get("playlistId"));
    assertEquals(List.of("do_C"), identifiers(response));
  }

  @Test
  void duplicateActiveRows_withoutAnyUpdatedOn_useTheGreatestId() {
    activeRows(TYPE,
        entity("a", ORG, TYPE, null, "do_A"),
        entity("b", ORG, TYPE, null, "do_B"));

    ApiResponse response = service.readPlaylistV3(ORG + TYPE, ORG);

    assertEquals("b", response.getResult().get("playlistId"));
  }

  // ---- children handling

  @Test
  void children_areTrimmedDeduplicatedAndKeepTheirOrder() {
    activeRows(TYPE, entity("p1", ORG, TYPE, new Timestamp(1),
        " do_C ", "do_A", "do_C", "", "   ", 5, null, "do_B", "do_A"));

    ApiResponse response = service.readPlaylistV3(ORG + TYPE, ORG);

    assertEquals(List.of("do_C", "do_A", "do_B"), identifiers(response));
    assertEquals(3, response.getResult().get("count"));
  }

  @Test
  void nonTextChildren_areSkipped() throws Exception {
    PlayListEntity entity = entity("p1", ORG, TYPE, new Timestamp(1), "do_A");
    ((ArrayNode) entity.getData().get("children"))
        .add(FIXTURES.readTree("{\"identifier\":\"do_X\"}"))
        .add(FIXTURES.readTree("[\"do_Y\"]"))
        .add(true)
        .add("do_B");
    activeRows(TYPE, entity);

    ApiResponse response = service.readPlaylistV3(ORG + TYPE, ORG);

    assertEquals(List.of("do_A", "do_B"), identifiers(response));
  }

  static Stream<Arguments> playlistsWithoutUsableChildren() {
    PlayListEntity empty = entity("p1", ORG, TYPE, new Timestamp(1));
    PlayListEntity noChildren = entity("p2", ORG, TYPE, new Timestamp(2));
    ((ObjectNode) noChildren.getData()).remove("children");
    PlayListEntity nullChildren = entity("p3", ORG, TYPE, new Timestamp(3));
    ((ObjectNode) nullChildren.getData()).putNull("children");
    PlayListEntity notArray = entity("p4", ORG, TYPE, new Timestamp(4));
    ((ObjectNode) notArray.getData()).put("children", "do_A");
    PlayListEntity noData = entity("p5", ORG, TYPE, new Timestamp(5));
    noData.setData(null);
    return Stream.of(
        Arguments.of("empty children", empty),
        Arguments.of("children missing", noChildren),
        Arguments.of("children is null", nullChildren),
        Arguments.of("children is not an array", notArray),
        Arguments.of("data is null", noData));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("playlistsWithoutUsableChildren")
  void playlistWithoutUsableChildren_returnsAnEmpty200_andIsCached(String label,
      PlayListEntity entity) {
    activeRows(TYPE, entity);

    ApiResponse response = service.readPlaylistV3(ORG + TYPE, ORG);

    assertSuccess(response);
    assertEquals(List.of(), identifiers(response));
    assertEquals(0, response.getResult().get("count"));
    verify(playlistIdsCache).put(ORG, TYPE, entity.getId(), TYPE, List.of());
  }

  @Test
  void largePlaylist_isReturnedUncapped() {
    Object[] children = new Object[150];
    for (int i = 0; i < children.length; i++) {
      children[i] = "do_" + i;
    }
    activeRows(TYPE, entity("p1", ORG, TYPE, new Timestamp(1), children));

    ApiResponse response = service.readPlaylistV3(ORG + TYPE, ORG);

    assertEquals(150, identifiers(response).size());
    assertEquals("do_0", identifiers(response).get(0));
    assertEquals("do_149", identifiers(response).get(149));
  }
}
