package com.igot.cb.playlist.controller;

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.igot.cb.playlist.service.PlayListSerive;
import com.igot.cb.playlist.util.ProjectUtil;
import com.igot.cb.pores.util.ApiResponse;
import com.igot.cb.pores.util.Constants;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** The v3 read route: path variable order, status mapping and the JSON that reaches the caller. */
@ExtendWith(MockitoExtension.class)
class PlayListControllerV3RouteTest {

  private static final String ORG = "0137617";
  private static final String TYPE = "MDO_FEATURED_COURSES";

  @Mock
  private PlayListSerive playListSerive;

  @InjectMocks
  private PlayListController playListController;

  private MockMvc mockMvc;

  @BeforeEach
  void setUp() {
    mockMvc = MockMvcBuilders.standaloneSetup(playListController).build();
  }

  @Test
  void get_passesTheFirstPathValueAsIdAndTheSecondAsOrgId_andReturnsTheEnvelope() throws Exception {
    ApiResponse ok = ProjectUtil.createDefaultResponse(Constants.API_PLAYLIST_READ_V3);
    ok.getResult().put("playlistId", "p1");
    ok.getResult().put("orgId", ORG);
    ok.getResult().put("requestType", TYPE);
    ok.getResult().put("identifiers", List.of("do_A", "do_B"));
    ok.getResult().put("count", 2);
    when(playListSerive.readPlaylistV3(ORG + TYPE, ORG)).thenReturn(ok);

    mockMvc.perform(get("/playList/v3/read/{id}/{orgId}", ORG + TYPE, ORG))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value("api.playlist.v3.read"))
        .andExpect(jsonPath("$.params.status").value("success"))
        .andExpect(jsonPath("$.responseCode").value("OK"))
        .andExpect(jsonPath("$.result.playlistId").value("p1"))
        .andExpect(jsonPath("$.result.identifiers[0]").value("do_A"))
        .andExpect(jsonPath("$.result.identifiers[1]").value("do_B"))
        .andExpect(jsonPath("$.result.count").value(2));
    verify(playListSerive).readPlaylistV3(ORG + TYPE, ORG);
  }

  @Test
  void get_answersWithTheStatusAndErrorEnvelopeTheServiceSets() throws Exception {
    ApiResponse notFound = ProjectUtil.createDefaultResponse(Constants.API_PLAYLIST_READ_V3);
    ProjectUtil.errorResponse(notFound, Constants.PLAYLIST_V3_NOT_FOUND, HttpStatus.NOT_FOUND);
    when(playListSerive.readPlaylistV3("x" + TYPE, "x")).thenReturn(notFound);

    mockMvc.perform(get("/playList/v3/read/{id}/{orgId}", "x" + TYPE, "x"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.params.status").value("Failed"))
        .andExpect(jsonPath("$.params.errMsg").value("Playlist not found"))
        .andExpect(jsonPath("$.responseCode").value("NOT_FOUND"))
        .andExpect(jsonPath("$.result").isEmpty());
  }

  @Test
  void post_isNotAllowed() throws Exception {
    mockMvc.perform(post("/playList/v3/read/{id}/{orgId}", ORG + TYPE, ORG))
        .andExpect(status().isMethodNotAllowed());
    verify(playListSerive, never()).readPlaylistV3(org.mockito.ArgumentMatchers.anyString(),
        org.mockito.ArgumentMatchers.anyString());
  }
}
