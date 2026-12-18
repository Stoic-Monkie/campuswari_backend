package io.github.stoicmonkie.campuswari.web;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.util.unit.DataSize;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BodySizeLimitFilterTest {

    private static final int MAX = 100;
    private final BodySizeLimitFilter filter = new BodySizeLimitFilter(MAX);

    private static MockHttpServletRequest request(String method, String path, int bodyBytes) {
        MockHttpServletRequest req = new MockHttpServletRequest(method, path);
        req.setContent(new byte[bodyBytes]);
        return req;
    }

    /** A request that does not say how long its body is (like a chunked upload). */
    private static MockHttpServletRequest chunked(String path, int bodyBytes) {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", path) {
            @Override
            public long getContentLengthLong() {
                return -1;
            }

            @Override
            public int getContentLength() {
                return -1;
            }
        };
        req.setContent(new byte[bodyBytes]);
        return req;
    }

    @Test
    void aDeclaredBodyOverTheLimitGets413WithoutBeingRead() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean reached = new AtomicBoolean();

        filter.doFilter(request("POST", "/api/posts", MAX + 1), response, (rq, rs) -> reached.set(true));

        assertThat(reached).isFalse();
        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getContentAsString())
                .contains("\"status\":413")
                .contains("\"code\":\"PAYLOAD_TOO_LARGE\"");
    }

    @Test
    void aBodyAtOrUnderTheLimitPasses() throws Exception {
        for (int size : new int[]{0, 1, MAX - 1, MAX}) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            AtomicBoolean reached = new AtomicBoolean();
            FilterChain chain = (rq, rs) -> {
                reached.set(true);
                assertThat(rq.getInputStream().readAllBytes()).hasSize(size);
            };

            filter.doFilter(request("POST", "/api/posts", size), response, chain);

            assertThat(reached).as("size " + size).isTrue();
            assertThat(response.getStatus()).isEqualTo(200);
        }
    }

    @Test
    void putAndPatchAreCheckedToo() throws Exception {
        for (String method : new String[]{"PUT", "PATCH"}) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(request(method, "/api/users/me", MAX + 1), response, (rq, rs) -> { });
            assertThat(response.getStatus()).as(method).isEqualTo(413);
        }
    }

    @Test
    void getRequestsAndNonApiPathsAreNotChecked() throws Exception {
        AtomicBoolean getReached = new AtomicBoolean();
        MockHttpServletResponse r1 = new MockHttpServletResponse();
        filter.doFilter(request("GET", "/api/posts", MAX * 10), r1, (rq, rs) -> getReached.set(true));
        assertThat(getReached).isTrue();
        assertThat(r1.getStatus()).isEqualTo(200);

        AtomicBoolean otherReached = new AtomicBoolean();
        MockHttpServletResponse r2 = new MockHttpServletResponse();
        filter.doFilter(request("POST", "/actuator/anything", MAX * 10), r2, (rq, rs) -> otherReached.set(true));
        assertThat(otherReached).isTrue();
    }

    @Test
    void aBodyWithNoDeclaredLengthIsCutOffOnceItPassesTheLimit() {
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (rq, rs) -> rq.getInputStream().readAllBytes();

        assertThatThrownBy(() -> filter.doFilter(chunked("/api/posts", MAX + 50), response, chain))
                .isInstanceOf(BodySizeLimitFilter.PayloadTooLargeException.class);
    }

    @Test
    void anUndeclaredBodyWithinTheLimitIsReadNormallyByStreamAndReader() throws Exception {
        byte[] body = "{\"content\":\"hello\"}".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest viaStream = chunked("/api/posts", 0);
        viaStream.setContent(body);
        MockHttpServletRequest viaReader = chunked("/api/posts", 0);
        viaReader.setContent(body);
        StringBuilder fromStream = new StringBuilder();
        StringBuilder fromReader = new StringBuilder();

        filter.doFilter(viaStream, new MockHttpServletResponse(),
                (rq, rs) -> fromStream.append(new String(rq.getInputStream().readAllBytes(), StandardCharsets.UTF_8)));
        filter.doFilter(viaReader, new MockHttpServletResponse(), (rq, rs) -> {
            try (BufferedReader reader = rq.getReader()) {
                fromReader.append(reader.readLine());
            }
        });

        assertThat(fromStream).hasToString("{\"content\":\"hello\"}");
        assertThat(fromReader).hasToString("{\"content\":\"hello\"}");
    }

    @Test
    void countingWorksAcrossManySmallReads() {
        FilterChain chain = (rq, rs) -> {
            int read = 0;
            while (rq.getInputStream().read() >= 0) {
                read++;
            }
        };

        assertThatThrownBy(() -> filter.doFilter(chunked("/api/posts", MAX + 1), new MockHttpServletResponse(), chain))
                .isInstanceOf(IOException.class);
    }

    @Test
    void thePropertiesRecordFeedsTheLimit() {
        BodySizeLimitFilter fromProps = new BodySizeLimitFilter(new RequestLimitProperties(DataSize.ofKilobytes(2)));
        MockHttpServletResponse response = new MockHttpServletResponse();

        try {
            fromProps.doFilter(request("POST", "/api/posts", 2049), response, (rq, rs) -> { });
        } catch (Exception e) {
            throw new AssertionError(e);
        }

        assertThat(response.getStatus()).isEqualTo(413);
    }
}
