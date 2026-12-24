package io.browserservice.api.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.looksee.browser.enums.Action;
import com.looksee.browser.enums.AlertChoice;
import com.looksee.browser.enums.BrowserType;
import com.looksee.browser.enums.MobileAction;
import io.browserservice.api.dto.AlertRespondRequest;
import io.browserservice.api.dto.AlertStateResponse;
import io.browserservice.api.dto.CaptureRequest;
import io.browserservice.api.dto.CaptureResponse;
import io.browserservice.api.dto.CaptureScreenshotRef;
import io.browserservice.api.dto.ElementActionRequest;
import io.browserservice.api.dto.ElementScreenshotRequest;
import io.browserservice.api.dto.ElementStateResponse;
import io.browserservice.api.dto.ElementTouchRequest;
import io.browserservice.api.dto.FindElementRequest;
import io.browserservice.api.dto.HubStatus;
import io.browserservice.api.dto.PngEncoding;
import io.browserservice.api.dto.ReadinessResponse;
import io.browserservice.api.dto.Rect;
import io.browserservice.api.dto.ScreenshotRequest;
import io.browserservice.api.dto.ScreenshotStrategy;
import io.browserservice.api.error.CaptureExpiredException;
import io.browserservice.api.error.CaptureNotFoundException;
import io.browserservice.api.error.DesktopSessionRequiredException;
import io.browserservice.api.error.ElementHandleNotFoundException;
import io.browserservice.api.error.MobileSessionRequiredException;
import io.browserservice.api.service.AlertService;
import io.browserservice.api.service.BrowserOperationsService;
import io.browserservice.api.service.CaptureService;
import io.browserservice.api.service.ElementOperationsService;
import io.browserservice.api.service.ReadinessService;
import io.browserservice.api.session.CaptureScreenshotCache;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@org.springframework.test.context.ActiveProfiles("test")
@TestPropertySource(
    properties = {
      "browserservice.selenium.urls=http://localhost:4444/wd/hub",
      "browserservice.appium.urls=",
      "browserservice.browserstack.enabled=false"
    })
class ControllerHttpTest {

  @Autowired private MockMvc mvc;
  @Autowired private ObjectMapper json;

  @MockBean private BrowserOperationsService browserOps;
  @MockBean private ElementOperationsService elementOps;
  @MockBean private AlertService alertService;
  @MockBean private CaptureService captureService;
  @MockBean private ReadinessService readinessService;

  // ---------- Ops ----------

  @Test
  void healthzReturnsOk() throws Exception {
    mvc.perform(get("/healthz"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("ok"))
        .andExpect(header().exists("X-Request-Id"));
  }

  @Test
  void readyzReturns200WhenReady() throws Exception {
    when(readinessService.probe())
        .thenReturn(
            new ReadinessResponse(
                "ready", List.of(new HubStatus("http://x/wd/hub", true)), List.of()));

    mvc.perform(get("/readyz"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("ready"));
  }

  @Test
  void readyzReturns503WhenDegraded() throws Exception {
    when(readinessService.probe())
        .thenReturn(
            new ReadinessResponse(
                "degraded", List.of(new HubStatus("http://x/wd/hub", false)), List.of()));

    mvc.perform(get("/readyz"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.status").value("degraded"));
  }

  @Test
  void echoesIncomingRequestIdHeader() throws Exception {
    mvc.perform(get("/healthz").header("X-Request-Id", "abc-123"))
        .andExpect(header().string("X-Request-Id", "abc-123"));
  }

  // ---------- Screenshots ----------

  @Test
  void screenshotBinaryResponse() throws Exception {
    UUID id = UUID.randomUUID();
    when(browserOps.pageScreenshot(eq(id), any(), eq(ScreenshotStrategy.VIEWPORT)))
        .thenReturn(samplePng());

    mvc.perform(
            post("/v1/sessions/" + id + "/screenshot")
                .header("X-Caller-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.IMAGE_PNG)
                .content(
                    json.writeValueAsString(
                        new ScreenshotRequest(ScreenshotStrategy.VIEWPORT, null))))
        .andExpect(status().isOk())
        .andExpect(content().contentType(MediaType.IMAGE_PNG));
  }

  @Test
  void screenshotBase64Response() throws Exception {
    UUID id = UUID.randomUUID();
    when(browserOps.pageScreenshot(eq(id), any(), eq(ScreenshotStrategy.VIEWPORT)))
        .thenReturn(samplePng());

    mvc.perform(
            post("/v1/sessions/" + id + "/screenshot")
                .header("X-Caller-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(
                        new ScreenshotRequest(ScreenshotStrategy.VIEWPORT, PngEncoding.BASE64))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.image_base64").exists())
        .andExpect(jsonPath("$.width").value(2))
        .andExpect(jsonPath("$.height").value(2));
  }

  @Test
  void screenshotBase64HandlesUnparseableBytesGracefully() throws Exception {
    UUID id = UUID.randomUUID();
    when(browserOps.pageScreenshot(eq(id), any(), eq(ScreenshotStrategy.VIEWPORT)))
        .thenReturn(new com.looksee.browser.ScreenshotPng(new byte[] {1, 2, 3}, 0, 0));

    mvc.perform(
            post("/v1/sessions/" + id + "/screenshot")
                .header("X-Caller-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(
                        new ScreenshotRequest(ScreenshotStrategy.VIEWPORT, PngEncoding.BASE64))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.width").value(0));
  }

  @Test
  void elementScreenshotBinary() throws Exception {
    UUID id = UUID.randomUUID();
    when(elementOps.elementScreenshot(eq(id), any(), any())).thenReturn(samplePng());

    mvc.perform(
            post("/v1/sessions/" + id + "/element/screenshot")
                .header("X-Caller-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.IMAGE_PNG)
                .content(json.writeValueAsString(new ElementScreenshotRequest("el_1", null))))
        .andExpect(status().isOk())
        .andExpect(content().contentType(MediaType.IMAGE_PNG));
  }

  // ---------- Elements / Touch ----------

  @Test
  void findElement() throws Exception {
    UUID id = UUID.randomUUID();
    when(elementOps.find(eq(id), any(), any()))
        .thenReturn(new ElementStateResponse("el_1", true, true, Map.of(), new Rect(0, 0, 1, 1)));

    mvc.perform(
            post("/v1/sessions/" + id + "/element/find")
                .header("X-Caller-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new FindElementRequest("//h1"))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.element_handle").value("el_1"));
  }

  @Test
  void elementAction204() throws Exception {
    UUID id = UUID.randomUUID();
    doNothing().when(elementOps).action(eq(id), any(), any());

    mvc.perform(
            post("/v1/sessions/" + id + "/element/action")
                .header("X-Caller-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(new ElementActionRequest("el_1", Action.CLICK, null))))
        .andExpect(status().isNoContent());
  }

  @Test
  void elementActionOnMobileReturns409() throws Exception {
    UUID id = UUID.randomUUID();
    doThrow(new DesktopSessionRequiredException()).when(elementOps).action(eq(id), any(), any());

    mvc.perform(
            post("/v1/sessions/" + id + "/element/action")
                .header("X-Caller-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(new ElementActionRequest("el_1", Action.CLICK, null))))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("desktop_session_required"));
  }

  @Test
  void elementActionElementMissingReturns404() throws Exception {
    UUID id = UUID.randomUUID();
    doThrow(new ElementHandleNotFoundException("el_1"))
        .when(elementOps)
        .action(eq(id), any(), any());

    mvc.perform(
            post("/v1/sessions/" + id + "/element/action")
                .header("X-Caller-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(new ElementActionRequest("el_1", Action.CLICK, null))))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.error.code").value("element_handle_not_found"));
  }

  @Test
  void elementTouch204() throws Exception {
    UUID id = UUID.randomUUID();
    doNothing().when(elementOps).touch(eq(id), any(), any());

    mvc.perform(
            post("/v1/sessions/" + id + "/element/touch")
                .header("X-Caller-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(
                        new ElementTouchRequest("el_1", MobileAction.TAP, null))))
        .andExpect(status().isNoContent());
  }

  @Test
  void elementTouchOnDesktopReturns409() throws Exception {
    UUID id = UUID.randomUUID();
    doThrow(new MobileSessionRequiredException()).when(elementOps).touch(eq(id), any(), any());

    mvc.perform(
            post("/v1/sessions/" + id + "/element/touch")
                .header("X-Caller-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(
                        new ElementTouchRequest("el_1", MobileAction.TAP, null))))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("mobile_session_required"));
  }

  // ---------- Alerts ----------

  @Test
  void getAlertOk() throws Exception {
    UUID id = UUID.randomUUID();
    when(alertService.getAlert(eq(id), any())).thenReturn(new AlertStateResponse(true, "hi"));

    mvc.perform(get("/v1/sessions/" + id + "/alert").header("X-Caller-Id", "alice"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.present").value(true))
        .andExpect(jsonPath("$.text").value("hi"));
  }

  @Test
  void respondAlert204() throws Exception {
    UUID id = UUID.randomUUID();
    doNothing().when(alertService).respond(eq(id), any(), any(AlertRespondRequest.class));

    mvc.perform(
            post("/v1/sessions/" + id + "/alert/respond")
                .header("X-Caller-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(new AlertRespondRequest(AlertChoice.ACCEPT, null))))
        .andExpect(status().isNoContent());
  }

  // ---------- Capture ----------

  @Test
  void captureOk() throws Exception {
    UUID capId = UUID.randomUUID();
    when(captureService.capture(any(), any()))
        .thenReturn(
            new CaptureResponse(
                capId,
                "https://x",
                new CaptureScreenshotRef(null, "/v1/capture/" + capId + "/screenshot", 10, 5),
                null,
                null));

    mvc.perform(
            post("/v1/capture")
                .header("X-Caller-Id", "alice")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    json.writeValueAsString(
                        new CaptureRequest(
                            "https://x", BrowserType.CHROME, null, null, null, null))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.capture_id").value(capId.toString()));
  }

  @Test
  void captureScreenshotReturnsPng() throws Exception {
    UUID capId = UUID.randomUUID();
    CaptureScreenshotCache.CaptureEntry entry =
        new CaptureScreenshotCache.CaptureEntry(samplePng(), 2, 2, Instant.now().plusSeconds(60));
    when(captureService.fetchScreenshot(eq(capId), any())).thenReturn(entry);

    mvc.perform(get("/v1/capture/" + capId + "/screenshot").header("X-Caller-Id", "alice"))
        .andExpect(status().isOk())
        .andExpect(content().contentType(MediaType.IMAGE_PNG));
  }

  @Test
  void captureScreenshotNotFound() throws Exception {
    UUID capId = UUID.randomUUID();
    when(captureService.fetchScreenshot(eq(capId), any()))
        .thenThrow(new CaptureNotFoundException(capId));

    mvc.perform(get("/v1/capture/" + capId + "/screenshot").header("X-Caller-Id", "alice"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.error.code").value("capture_not_found"));
  }

  @Test
  void captureScreenshotExpired() throws Exception {
    UUID capId = UUID.randomUUID();
    when(captureService.fetchScreenshot(eq(capId), any()))
        .thenThrow(new CaptureExpiredException(capId));

    mvc.perform(get("/v1/capture/" + capId + "/screenshot").header("X-Caller-Id", "alice"))
        .andExpect(status().isGone())
        .andExpect(jsonPath("$.error.code").value("capture_expired"));
  }

  // ---------- helpers ----------

  private static com.looksee.browser.ScreenshotPng samplePng() throws Exception {
    java.awt.image.BufferedImage img =
        new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB);
    java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
    javax.imageio.ImageIO.write(img, "png", baos);
    return com.looksee.browser.ScreenshotPng.from(baos.toByteArray());
  }
}
