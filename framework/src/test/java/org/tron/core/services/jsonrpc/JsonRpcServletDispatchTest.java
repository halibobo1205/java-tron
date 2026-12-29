package org.tron.core.services.jsonrpc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.googlecode.jsonrpc4j.JsonRpcBasicServer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletConfig;
import org.springframework.test.util.ReflectionTestUtils;
import org.tron.common.parameter.CommonParameter;
import org.tron.core.Constant;
import org.tron.core.services.jsonrpc.TronJsonRpc.LogFilterElement;

public class JsonRpcServletDispatchTest {

  private static final int LOG_COUNT = Constant.MAX_TOKEN_COUNT / 10;
  private static final String REQUEST =
      "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"eth_getLogs\",\"params\":[{}]}";

  private final TronJsonRpc rpc = mock(TronJsonRpc.class);
  private final JsonRpcServlet servlet = new JsonRpcServlet();
  private int savedMaxResponseSize;

  @Before
  public void setUp() throws Exception {
    savedMaxResponseSize = CommonParameter.getInstance().jsonRpcMaxResponseSize;
    CommonParameter.getInstance().jsonRpcMaxResponseSize = 0;
    ReflectionTestUtils.setField(servlet, "tronJsonRpc", rpc);
    servlet.init(new MockServletConfig());
  }

  @After
  public void tearDown() {
    CommonParameter.getInstance().jsonRpcMaxResponseSize = savedMaxResponseSize;
  }

  @Test
  public void dispatchMapperDoesNotCanonicalizeFieldNames() {
    JsonRpcBasicServer server =
        (JsonRpcBasicServer) ReflectionTestUtils.getField(servlet, "rpcServer");
    ObjectMapper mapper = (ObjectMapper) ReflectionTestUtils.getField(server, "mapper");
    assertFalse(mapper.getFactory().isEnabled(JsonFactory.Feature.CANONICALIZE_FIELD_NAMES));
  }

  @Test
  public void inboundTokenLimitDoesNotApplyToSingleResponse() throws Exception {
    assertEquals(LOG_COUNT, post(REQUEST).get("result").size());
  }

  @Test
  public void inboundTokenLimitDoesNotApplyToBatchResponse() throws Exception {
    assertEquals(LOG_COUNT, post("[" + REQUEST + "]").get(0).get("result").size());
  }

  private JsonNode post(String body) throws Exception {
    LogFilterElement[] logs = new LogFilterElement[LOG_COUNT];
    Arrays.fill(logs, new LogFilterElement("01", 1L, "02", 0, "03", Collections.emptyList(), null,
        0, false, 0));
    when(rpc.getLogs(any())).thenReturn(logs);
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/jsonrpc");
    request.setContent(body.getBytes(StandardCharsets.UTF_8));
    MockHttpServletResponse response = new MockHttpServletResponse();
    servlet.doPost(request, response);
    return new ObjectMapper().readTree(response.getContentAsByteArray());
  }
}
