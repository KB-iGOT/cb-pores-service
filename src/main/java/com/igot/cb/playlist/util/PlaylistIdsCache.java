package com.igot.cb.playlist.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Cache for the playlist v3 read: the content identifiers of a playlist, as a plain Redis string
 * under {@code playlist:v3:ids:{orgId}:{requestType}}. Redis errors are logged and never thrown.
 */
@Component
@Slf4j
public class PlaylistIdsCache {

  private static final SecureRandom RANDOM = new SecureRandom();

  static final String KEY_PREFIX = "playlist:v3:ids:";
  static final int SCHEMA_VERSION = 1;
  private static final String F_VERSION = "v";
  private static final String F_NOT_FOUND = "notFound";
  private static final String F_PLAYLIST_ID = "playlistId";
  private static final String F_REQUEST_TYPE = "requestType";
  private static final String F_IDENTIFIERS = "identifiers";

  /** What the cache holds for one key: either a playlist's identifiers or a "not found" marker. */
  public record Entry(boolean notFound, String playlistId, String requestType,
                      List<String> identifiers) {

    static Entry missing() {
      return new Entry(true, null, null, List.of());
    }
  }

  private final RedisTemplate<String, String> redisTemplate;

  private final ObjectMapper objectMapper;

  @Value("${playlist.redis.ttl:86400}")
  private long ttlSeconds;

  @Value("${playlist.v3.redis.negative.ttl:60}")
  private long negativeTtlSeconds;

  @Value("${playlist.v3.redis.evict.delay.ms:2000}")
  private long evictDelayMs;

  public PlaylistIdsCache(RedisTemplate<String, String> redisTemplate, ObjectMapper objectMapper) {
    this.redisTemplate = redisTemplate;
    this.objectMapper = objectMapper;
  }

  public static String key(String orgId, String requestType) {
    return KEY_PREFIX + orgId + ":" + requestType;
  }

  /**
   * Returns the cached entry, or null when there is none, Redis fails, or the stored value cannot
   * be read (an unreadable value is deleted so the next read refills it).
   */
  public Entry get(String orgId, String requestType) {
    String key = key(orgId, requestType);
    String raw;
    try {
      raw = redisTemplate.opsForValue().get(key);
    } catch (Exception e) {
      log.error("PlaylistIdsCache::get: Redis read failed for key {}: {}", key, e.getMessage());
      return null;
    }
    if (raw == null || raw.isEmpty()) {
      return null;
    }
    try {
      JsonNode node = objectMapper.readTree(raw);
      if (node == null || node.path(F_VERSION).asInt(-1) != SCHEMA_VERSION) {
        throw new IllegalStateException("unknown cache version");
      }
      if (node.path(F_NOT_FOUND).asBoolean(false)) {
        return Entry.missing();
      }
      JsonNode ids = node.get(F_IDENTIFIERS);
      if (ids == null || !ids.isArray() || !node.hasNonNull(F_PLAYLIST_ID)
          || !node.hasNonNull(F_REQUEST_TYPE)) {
        throw new IllegalStateException("incomplete cache value");
      }
      List<String> identifiers = new ArrayList<>(ids.size());
      for (JsonNode id : ids) {
        if (!id.isTextual()) {
          throw new IllegalStateException("non-text identifier");
        }
        identifiers.add(id.asText());
      }
      return new Entry(false, node.get(F_PLAYLIST_ID).asText(),
          node.get(F_REQUEST_TYPE).asText(), identifiers);
    } catch (Exception e) {
      log.warn("PlaylistIdsCache::get: discarding unreadable value for key {}: {}", key,
          e.getMessage());
      deleteKeys(List.of(key));
      return null;
    }
  }

  /**
   * Caches a playlist's identifiers under the key built from {@code keyRequestType}.
   * {@code playlistRequestType} is the request type stored on the playlist row, which can differ
   * from the key part when the playlist was found through its playlist id.
   */
  public void put(String orgId, String keyRequestType, String playlistId,
      String playlistRequestType, List<String> identifiers) {
    if (ttlSeconds <= 0) {
      return;
    }
    try {
      ObjectNode node = objectMapper.createObjectNode();
      node.put(F_VERSION, SCHEMA_VERSION);
      node.put(F_PLAYLIST_ID, playlistId);
      node.put(F_REQUEST_TYPE, playlistRequestType);
      ArrayNode ids = node.putArray(F_IDENTIFIERS);
      identifiers.forEach(ids::add);
      write(key(orgId, keyRequestType), objectMapper.writeValueAsString(node),
          withJitter(ttlSeconds));
    } catch (Exception e) {
      log.error("PlaylistIdsCache::put: failed for org {}: {}", orgId, e.getMessage());
    }
  }

  /** Caches that no active playlist exists for the key, for a short time. */
  public void putNotFound(String orgId, String requestType) {
    if (negativeTtlSeconds <= 0) {
      return;
    }
    try {
      ObjectNode node = objectMapper.createObjectNode();
      node.put(F_VERSION, SCHEMA_VERSION);
      node.put(F_NOT_FOUND, true);
      write(key(orgId, requestType), objectMapper.writeValueAsString(node), negativeTtlSeconds);
    } catch (Exception e) {
      log.error("PlaylistIdsCache::putNotFound: failed for org {}: {}", orgId, e.getMessage());
    }
  }

  /**
   * Deletes both v3 keys of a playlist (the {@code orgId + requestType} form and the
   * {@code orgId + requestType + id} form used by v2 playlists), then repeats the delete after
   * {@code playlist.v3.redis.evict.delay.ms}. Call it right after the playlist row is saved. It
   * never throws, so a Redis failure cannot fail the write; the TTL then bounds the stale time.
   */
  public void evict(String orgId, String requestType, String playlistId) {
    if (orgId == null || requestType == null) {
      return;
    }
    List<String> keys = new ArrayList<>(2);
    keys.add(key(orgId, requestType));
    if (playlistId != null) {
      keys.add(key(orgId, requestType + playlistId));
    }
    deleteKeys(keys);
    if (evictDelayMs > 0) {
      CompletableFuture.runAsync(() -> deleteKeys(keys),
          CompletableFuture.delayedExecutor(evictDelayMs, TimeUnit.MILLISECONDS));
    }
  }

  private void write(String key, String value, long ttl) {
    try {
      redisTemplate.opsForValue().set(key, value, ttl, TimeUnit.SECONDS);
    } catch (Exception e) {
      log.error("PlaylistIdsCache: Redis write failed for key {}: {}", key, e.getMessage());
    }
  }

  private void deleteKeys(List<String> keys) {
    try {
      redisTemplate.delete(keys);
    } catch (Exception e) {
      log.error("PlaylistIdsCache: Redis delete failed for keys {}: {}. The entry stays until its "
          + "TTL expires.", keys, e.getMessage());
    }
  }

  /** Spreads expiry by up to 10% either way so keys written together do not expire together. */
  private static long withJitter(long seconds) {
    double factor = 0.9 + RANDOM.nextDouble() * 0.2;
    return Math.max(1L, Math.round(seconds * factor));
  }
}
