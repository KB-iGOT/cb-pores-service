package com.igot.cb.playlist.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.igot.cb.playlist.entity.PlayListEntity;
import com.igot.cb.playlist.repository.PlayListRepository;
import com.igot.cb.playlist.util.PlaylistIdsCache;
import com.igot.cb.playlist.util.RedisCacheMngr;
import com.igot.cb.pores.Service.OutboundRequestHandlerServiceImpl;
import com.igot.cb.pores.elasticsearch.service.EsUtilService;
import com.igot.cb.pores.util.ApiResponse;
import com.igot.cb.pores.util.CbServerProperties;
import com.igot.cb.pores.util.PayloadValidation;
import java.sql.Timestamp;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;

/**
 * The playlist v3 cache is cleared by create, update, v2 create, v2 update and delete: right after
 * the row is saved, before anything that can fail later (here: the search-service call).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PlayListServiceCacheEvictionTest {

  private static final String ORG = "0137617";
  private static final String TYPE = "MDO_FEATURED_COURSES";

  @Mock
  private PlayListRepository playListRepository;
  @Mock
  private PlaylistIdsCache playlistIdsCache;
  @Mock
  private PayloadValidation payloadValidation;
  @Mock
  private OutboundRequestHandlerServiceImpl outboundRequestHandlerService;
  @Mock
  private CbServerProperties cbServerProperties;
  @Mock
  private EsUtilService esUtilService;
  @Mock
  private RedisCacheMngr redisCacheMngr;
  @Spy
  private ObjectMapper objectMapper = new ObjectMapper();

  // test data only: calling the @Spy inside thenReturn(...) breaks Mockito stubbing
  private final ObjectMapper fixtures = new ObjectMapper();

  @InjectMocks
  private PlayListServiceImpl service;

  // ---- helpers

  private PlayListEntity existingPlaylist() {
    PlayListEntity entity = new PlayListEntity();
    entity.setId("p1");
    entity.setOrgId(ORG);
    entity.setRequestType(TYPE);
    entity.setIsActive(true);
    entity.setUpdatedOn(new Timestamp(1));
    ObjectNode data = fixtures.createObjectNode();
    data.putArray("children").add("do_OLD");
    entity.setData(data);
    return entity;
  }

  private void searchServiceIsDown() {
    when(cbServerProperties.getCourseCategoryFacet()).thenReturn(new String[] {"courseCategory"});
    when(outboundRequestHandlerService.fetchResultUsingPost(anyString(), any(), any()))
        .thenThrow(new RuntimeException("search-service down"));
  }

  private ObjectNode playlistBody() {
    ObjectNode body = fixtures.createObjectNode();
    body.put("type", TYPE);
    body.put("orgId", ORG);
    body.put("ownerId", "owner1");
    body.putArray("children").add("do_A");
    return body;
  }

  private ObjectNode updateV2Body(String id) {
    ObjectNode body = fixtures.createObjectNode();
    if (id != null) {
      body.put("id", id);
    }
    body.putArray("children").add("do_A");
    return body;
  }

  /** The row is saved, then the cache is cleared, then (and only then) search-service is called. */
  private void assertSavedThenEvictedThenSearched(PlayListEntity expectedSaved, String playlistId) {
    InOrder order = inOrder(playListRepository, playlistIdsCache, outboundRequestHandlerService);
    order.verify(playListRepository).save(expectedSaved);
    order.verify(playlistIdsCache).evict(ORG, TYPE, playlistId);
    order.verify(outboundRequestHandlerService).fetchResultUsingPost(anyString(), any(), any());
  }

  private String savedIdOfACreate() {
    ArgumentCaptor<PlayListEntity> saved = ArgumentCaptor.forClass(PlayListEntity.class);
    verify(playListRepository).save(saved.capture());
    String id = saved.getValue().getId();
    assertEquals(ORG, saved.getValue().getOrgId());
    assertEquals(TYPE, saved.getValue().getRequestType());
    return id;
  }

  // ---- create

  @Test
  void createPlayList_evictsTheNewPlaylistRightAfterTheSave() {
    when(playListRepository.findByOrgIdAndRequestTypeAndIsActive(ORG, TYPE, true))
        .thenReturn(List.of());
    searchServiceIsDown();

    ApiResponse response = service.createPlayList(playlistBody());

    assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getResponseCode());
    String savedId = savedIdOfACreate();
    InOrder order = inOrder(playListRepository, playlistIdsCache, outboundRequestHandlerService);
    order.verify(playListRepository).save(any(PlayListEntity.class));
    order.verify(playlistIdsCache).evict(ORG, TYPE, savedId);
    order.verify(outboundRequestHandlerService).fetchResultUsingPost(anyString(), any(), any());
  }

  @Test
  void createPlayList_doesNotEvictWhenThePlaylistAlreadyExists() {
    when(playListRepository.findByOrgIdAndRequestTypeAndIsActive(ORG, TYPE, true))
        .thenReturn(List.of(existingPlaylist()));

    ApiResponse response = service.createPlayList(playlistBody());

    assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getResponseCode());
    verify(playListRepository, never()).save(any());
    verifyNoInteractions(playlistIdsCache);
  }

  @Test
  void createPlayList_doesNotEvictWhenTheSaveFails() {
    when(playListRepository.findByOrgIdAndRequestTypeAndIsActive(ORG, TYPE, true))
        .thenReturn(List.of());
    when(playListRepository.save(any(PlayListEntity.class)))
        .thenThrow(new RuntimeException("db down"));

    ApiResponse response = service.createPlayList(playlistBody());

    assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getResponseCode());
    verifyNoInteractions(playlistIdsCache);
  }

  @Test
  void createV2PlayList_evictsTheNewPlaylistRightAfterTheSave() {
    searchServiceIsDown();

    ApiResponse response = service.createV2PlayList(playlistBody());

    assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getResponseCode());
    String savedId = savedIdOfACreate();
    InOrder order = inOrder(playListRepository, playlistIdsCache, outboundRequestHandlerService);
    order.verify(playListRepository).save(any(PlayListEntity.class));
    order.verify(playlistIdsCache).evict(ORG, TYPE, savedId);
    order.verify(outboundRequestHandlerService).fetchResultUsingPost(anyString(), any(), any());
  }

  @Test
  void createV2PlayList_doesNotEvictWhenTheSaveFails() {
    when(playListRepository.save(any(PlayListEntity.class)))
        .thenThrow(new RuntimeException("db down"));

    service.createV2PlayList(playlistBody());

    verifyNoInteractions(playlistIdsCache);
  }

  // ---- update

  @Test
  void updatePlayList_evictsRightAfterTheSave() {
    PlayListEntity existing = existingPlaylist();
    when(playListRepository.findByOrgIdAndRequestTypeAndIsActive(ORG, TYPE, true))
        .thenReturn(List.of(existing));
    when(playListRepository.save(any(PlayListEntity.class))).thenReturn(existing);
    searchServiceIsDown();

    service.updatePlayList(playlistBody());

    assertSavedThenEvictedThenSearched(existing, "p1");
  }

  @Test
  void updatePlayList_doesNotEvictWhenThereIsNothingToUpdate() {
    when(playListRepository.findByOrgIdAndRequestTypeAndIsActive(ORG, TYPE, true))
        .thenReturn(List.of());

    service.updatePlayList(playlistBody());

    verify(playListRepository, never()).save(any());
    verifyNoInteractions(playlistIdsCache);
  }

  @Test
  void updateV2PlayList_evictsRightAfterTheSave() {
    PlayListEntity existing = existingPlaylist();
    when(playListRepository.findByIdAndIsActive("p1", true)).thenReturn(existing);
    when(playListRepository.save(any(PlayListEntity.class))).thenReturn(existing);
    searchServiceIsDown();

    service.updateV2PlayList(updateV2Body("p1"));

    assertSavedThenEvictedThenSearched(existing, "p1");
  }

  @Test
  void updateV2PlayList_evictsEvenWhenTheBodyHasNoChildren() {
    when(playListRepository.findByIdAndIsActive("p1", true)).thenReturn(existingPlaylist());
    ObjectNode body = fixtures.createObjectNode();
    body.put("id", "p1");
    body.put("description", "changed");

    service.updateV2PlayList(body);

    verify(playlistIdsCache).evict(ORG, TYPE, "p1");
  }

  @Test
  void updateV2PlayList_doesNotEvictForAnUnknownPlaylist() {
    when(playListRepository.findByIdAndIsActive("nope", true)).thenReturn(null);

    service.updateV2PlayList(updateV2Body("nope"));

    verify(playListRepository, never()).save(any());
    verifyNoInteractions(playlistIdsCache);
  }

  @Test
  void updateV2PlayList_doesNotEvictWithoutAnId() {
    service.updateV2PlayList(updateV2Body(null));

    verifyNoInteractions(playListRepository, playlistIdsCache);
  }

  // ---- delete

  @Test
  void delete_evictsRightAfterTheSave_evenWhenThePlaylistHasNoRedisKey() {
    PlayListEntity existing = existingPlaylist();
    when(playListRepository.findByIdAndIsActive("p1", true)).thenReturn(existing);

    ApiResponse response = service.delete("p1");

    assertEquals(HttpStatus.OK, response.getResponseCode());
    assertFalse(existing.getIsActive());
    InOrder order = inOrder(playListRepository, playlistIdsCache);
    order.verify(playListRepository).save(existing);
    order.verify(playlistIdsCache).evict(ORG, TYPE, "p1");
    verify(redisCacheMngr, never()).hdel(anyString(), anyString(), anyInt());
  }

  @Test
  void delete_evictsAndAlsoRemovesTheV1V2RedisEntryWhenThePlaylistHasAKey() {
    PlayListEntity existing = existingPlaylist();
    ((ObjectNode) existing.getData()).put("playListKey", ORG + TYPE);
    when(playListRepository.findByIdAndIsActive("p1", true)).thenReturn(existing);

    service.delete("p1");

    verify(playlistIdsCache).evict(ORG, TYPE, "p1");
    verify(redisCacheMngr).hdel(eq(ORG + TYPE), eq(ORG), anyInt());
  }

  @Test
  void delete_ofAMissingPlaylist_doesNotEvict() {
    when(playListRepository.findByIdAndIsActive("nope", true)).thenReturn(null);

    ApiResponse response = service.delete("nope");

    assertEquals(HttpStatus.NOT_FOUND, response.getResponseCode());
    assertTrue(response.getResult().isEmpty());
    verifyNoInteractions(playlistIdsCache);
  }
}
