package com.igot.cb.playlist.util;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PlaylistIdsCacheTest {

  private static final String ORG = "0137617";
  private static final String TYPE = "MDO_FEATURED_COURSES";
  private static final String KEY = "playlist:v3:ids:0137617:MDO_FEATURED_COURSES";

  @Mock
  private RedisTemplate<String, String> redisTemplate;

  @Mock
  private ValueOperations<String, String> valueOps;

  @Spy
  private ObjectMapper objectMapper = new ObjectMapper();

  @InjectMocks
  private PlaylistIdsCache cache;

  @BeforeEach
  void setUp() {
    when(redisTemplate.opsForValue()).thenReturn(valueOps);
    ReflectionTestUtils.setField(cache, "ttlSeconds", 86400L);
    ReflectionTestUtils.setField(cache, "negativeTtlSeconds", 60L);
    ReflectionTestUtils.setField(cache, "evictDelayMs", 0L);
  }

  @Test
  void key_isPrefixedAndSeparatesOrgFromType() {
    assertEquals(KEY, PlaylistIdsCache.key(ORG, TYPE));
  }

  // ---- get

  @Test
  void get_returnsIdentifiersForAValidValue() {
    when(valueOps.get(KEY)).thenReturn(
        "{\"v\":1,\"playlistId\":\"p1\",\"requestType\":\"" + TYPE
            + "\",\"identifiers\":[\"do_A\",\"do_B\"]}");

    PlaylistIdsCache.Entry entry = cache.get(ORG, TYPE);

    assertNotNull(entry);
    assertFalse(entry.notFound());
    assertEquals("p1", entry.playlistId());
    assertEquals(TYPE, entry.requestType());
    assertEquals(List.of("do_A", "do_B"), entry.identifiers());
  }

  @Test
  void get_returnsNotFoundMarker() {
    when(valueOps.get(KEY)).thenReturn("{\"v\":1,\"notFound\":true}");

    PlaylistIdsCache.Entry entry = cache.get(ORG, TYPE);

    assertNotNull(entry);
    assertTrue(entry.notFound());
  }

  @Test
  void get_returnsAnEmptyEntryForAPlaylistWithoutIdentifiers() {
    when(valueOps.get(KEY)).thenReturn(
        "{\"v\":1,\"playlistId\":\"p1\",\"requestType\":\"" + TYPE + "\",\"identifiers\":[]}");

    PlaylistIdsCache.Entry entry = cache.get(ORG, TYPE);

    assertNotNull(entry);
    assertFalse(entry.notFound());
    assertEquals(List.of(), entry.identifiers());
  }

  @ParameterizedTest
  @NullAndEmptySource
  void get_returnsNullOnMissAndOnEmptyValue(String stored) {
    when(valueOps.get(KEY)).thenReturn(stored);

    assertNull(cache.get(ORG, TYPE));
    verify(redisTemplate, never()).delete(anyCollection());
  }

  @Test
  void get_returnsNullWhenRedisFails_andDoesNotThrow() {
    when(valueOps.get(KEY)).thenThrow(new RuntimeException("redis down"));

    assertNull(assertDoesNotThrow(() -> cache.get(ORG, TYPE)));
    verify(redisTemplate, never()).delete(anyCollection());
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {
      "not json",
      "[]",
      "{\"v\":2,\"playlistId\":\"p1\",\"requestType\":\"T\",\"identifiers\":[]}",
      "{\"v\":2,\"notFound\":true}",
      "{\"playlistId\":\"p1\",\"requestType\":\"T\",\"identifiers\":[]}",
      "{\"v\":1,\"playlistId\":\"p1\",\"requestType\":\"T\"}",
      "{\"v\":1,\"playlistId\":\"p1\",\"requestType\":\"T\",\"identifiers\":null}",
      "{\"v\":1,\"playlistId\":\"p1\",\"requestType\":\"T\",\"identifiers\":\"do_A\"}",
      "{\"v\":1,\"requestType\":\"T\",\"identifiers\":[]}",
      "{\"v\":1,\"playlistId\":\"p1\",\"identifiers\":[]}",
      "{\"v\":1,\"playlistId\":\"p1\",\"requestType\":\"T\",\"identifiers\":[\"do_A\",5]}"
  })
  void get_deletesAndReturnsNullForUnreadableValues(String stored) {
    when(valueOps.get(KEY)).thenReturn(stored);

    assertNull(cache.get(ORG, TYPE));
    verify(redisTemplate).delete(List.of(KEY));
  }

  @Test
  void get_stillReturnsNullWhenCleaningAnUnreadableValueFails() {
    when(valueOps.get(KEY)).thenReturn("not json");
    when(redisTemplate.delete(anyCollection())).thenThrow(new RuntimeException("redis down"));

    assertNull(assertDoesNotThrow(() -> cache.get(ORG, TYPE)));
  }

  // ---- put / putNotFound

  @Test
  void put_storesVersionedJsonWithJitteredTtl() throws Exception {
    cache.put(ORG, TYPE, "p1", TYPE, List.of("do_A", "do_B"));

    ArgumentCaptor<String> value = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<Long> ttl = ArgumentCaptor.forClass(Long.class);
    verify(valueOps).set(eq(KEY), value.capture(), ttl.capture(), eq(TimeUnit.SECONDS));

    JsonNode json = objectMapper.readTree(value.getValue());
    assertEquals(1, json.get("v").asInt());
    assertEquals("p1", json.get("playlistId").asText());
    assertEquals(TYPE, json.get("requestType").asText());
    assertEquals("do_A", json.get("identifiers").get(0).asText());
    assertEquals(2, json.get("identifiers").size());
    assertTrue(ttl.getValue() >= Math.round(86400 * 0.9) && ttl.getValue() <= Math.round(86400 * 1.1),
        "ttl within 10% of the configured value: " + ttl.getValue());
  }

  @Test
  void put_storesUnderTheKeyPartEvenWhenThePlaylistTypeDiffers() {
    String keyType = TYPE + "3f2b8c1e-aaaa-bbbb-cccc-1234567890ab";
    cache.put(ORG, keyType, "p1", TYPE, List.of("do_A"));

    verify(valueOps).set(eq(PlaylistIdsCache.key(ORG, keyType)), anyString(), anyLong(),
        eq(TimeUnit.SECONDS));
  }

  @Test
  void put_spreadsExpiryWithinTenPercentOfTheConfiguredTtl() {
    for (int i = 0; i < 200; i++) {
      cache.put(ORG, TYPE, "p1", TYPE, List.of("do_A"));
    }

    ArgumentCaptor<Long> ttl = ArgumentCaptor.forClass(Long.class);
    verify(valueOps, times(200)).set(eq(KEY), anyString(), ttl.capture(), eq(TimeUnit.SECONDS));
    assertTrue(ttl.getAllValues().stream()
        .allMatch(t -> t >= Math.round(86400 * 0.9) && t <= Math.round(86400 * 1.1)));
    assertTrue(new HashSet<>(ttl.getAllValues()).size() > 1, "the ttl must vary between writes");
  }

  @ParameterizedTest
  @ValueSource(longs = {0, -1})
  void put_isSkippedWhenTtlIsNotPositive(long ttlSeconds) {
    ReflectionTestUtils.setField(cache, "ttlSeconds", ttlSeconds);

    cache.put(ORG, TYPE, "p1", TYPE, List.of("do_A"));

    verifyNoInteractions(valueOps);
  }

  @Test
  void put_swallowsRedisFailure() {
    when(redisTemplate.opsForValue()).thenThrow(new RuntimeException("redis down"));

    assertDoesNotThrow(() -> cache.put(ORG, TYPE, "p1", TYPE, List.of("do_A")));
  }

  @Test
  void put_swallowsSerializationFailureAndWritesNothing() throws Exception {
    doThrow(new RuntimeException("cannot serialize")).when(objectMapper).writeValueAsString(any());

    assertDoesNotThrow(() -> cache.put(ORG, TYPE, "p1", TYPE, List.of("do_A")));
    verifyNoInteractions(valueOps);
  }

  @Test
  void putNotFound_usesTheShortNegativeTtl() {
    cache.putNotFound(ORG, TYPE);

    verify(valueOps).set(eq(KEY), eq("{\"v\":1,\"notFound\":true}"), eq(60L),
        eq(TimeUnit.SECONDS));
  }

  @ParameterizedTest
  @ValueSource(longs = {0, -1})
  void putNotFound_isSkippedWhenTheNegativeTtlIsNotPositive(long negativeTtlSeconds) {
    ReflectionTestUtils.setField(cache, "negativeTtlSeconds", negativeTtlSeconds);

    cache.putNotFound(ORG, TYPE);

    verifyNoInteractions(valueOps);
  }

  @Test
  void putNotFound_swallowsRedisAndSerializationFailures() throws Exception {
    when(redisTemplate.opsForValue()).thenThrow(new RuntimeException("redis down"));
    assertDoesNotThrow(() -> cache.putNotFound(ORG, TYPE));

    doThrow(new RuntimeException("cannot serialize")).when(objectMapper).writeValueAsString(any());
    assertDoesNotThrow(() -> cache.putNotFound(ORG, TYPE));
  }

  // ---- evict

  @Test
  void evict_deletesBothKeyFormsImmediately() {
    cache.evict(ORG, TYPE, "p1");

    verify(redisTemplate).delete(List.of(KEY, PlaylistIdsCache.key(ORG, TYPE + "p1")));
  }

  @Test
  void evict_withoutPlaylistIdDeletesOnlyTheTypeKey() {
    cache.evict(ORG, TYPE, null);

    verify(redisTemplate).delete(List.of(KEY));
  }

  @Test
  void evict_repeatsTheDeleteAfterTheConfiguredDelay() {
    ReflectionTestUtils.setField(cache, "evictDelayMs", 1000L);
    List<String> keys = List.of(KEY, PlaylistIdsCache.key(ORG, TYPE + "p1"));

    cache.evict(ORG, TYPE, "p1");

    verify(redisTemplate, times(1)).delete(keys);
    verify(redisTemplate, timeout(5000).times(2)).delete(keys);
  }

  @Test
  void evict_neverThrowsWhenRedisFails() {
    when(redisTemplate.delete(anyCollection())).thenThrow(new RuntimeException("redis down"));

    assertDoesNotThrow(() -> cache.evict(ORG, TYPE, "p1"));
  }

  @Test
  void evict_ignoresMissingOrgOrType() {
    cache.evict(null, TYPE, "p1");
    cache.evict(ORG, null, "p1");

    verifyNoInteractions(redisTemplate);
  }
}
