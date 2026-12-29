package com.igot.cb.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.igot.cb.cios.service.CiosContentService;
import com.igot.cb.pores.elasticsearch.dto.SearchCriteria;
import com.igot.cb.pores.elasticsearch.dto.SearchResult;
import com.igot.cb.pores.elasticsearch.service.EsUtilService;
import com.igot.cb.pores.util.Constants;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ContentPartnerConsumerTest {

    @Mock
    private CiosContentService ciosContentService;

    @Mock
    private EsUtilService esUtilService;

    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    @InjectMocks
    private ContentPartnerConsumer consumer;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void consumePartnerEvent_updatesContentsFromUncachedSearch(boolean activate) throws Exception {
        ArrayNode contents = objectMapper.createArrayNode();
        contents.addObject().put(Constants.CONTENT_ID, "content-1");
        when(esUtilService.searchDocuments(eq(Constants.CIOS_INDEX_NAME), any()))
                .thenReturn(new SearchResult(contents, new HashMap<>(), 1L));

        consumePartnerEvent(activate);

        ArgumentCaptor<SearchCriteria> criteria = ArgumentCaptor.forClass(SearchCriteria.class);
        verify(esUtilService).searchDocuments(eq(Constants.CIOS_INDEX_NAME), criteria.capture());
        assertEquals(true, criteria.getValue().getFilterCriteriaMap().get(Constants.IS_ACTIVE));
        assertEquals("partner-1", criteria.getValue().getFilterCriteriaMap().get(Constants.FILTER_CONTENT_PARTNER_ID));
        verify(ciosContentService).updatePartnerIsActiveInEs(contents, "partner-1", activate);
        verify(ciosContentService, never()).searchCotent(any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void consumePartnerEvent_doesNotUpdateContentsOrThrow_whenElasticsearchFails(boolean activate) throws Exception {
        when(esUtilService.searchDocuments(eq(Constants.CIOS_INDEX_NAME), any())).thenThrow(new IOException("ES failed"));

        assertDoesNotThrow(() -> consumePartnerEvent(activate));

        verify(esUtilService).searchDocuments(eq(Constants.CIOS_INDEX_NAME), any());
        verifyNoInteractions(ciosContentService);
    }

    private void consumePartnerEvent(boolean activate) {
        String event = objectMapper.createObjectNode().put(Constants.PARTNER_ID, "partner-1").toString();
        ConsumerRecord<String, String> message = new ConsumerRecord<>("topic", 0, 0L, null, event);
        if (activate) {
            consumer.consumePartnerActivate(message);
        } else {
            consumer.consumePartnerDeactivate(message);
        }
    }
}
