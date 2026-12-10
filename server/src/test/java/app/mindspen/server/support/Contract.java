package app.mindspen.server.support;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.SimpleRequest;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.atlassian.oai.validator.report.ValidationReport;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Sprawdza każdą odpowiedź z testów HTTP względem api/openapi.yaml: status, typ treści, schemat JSON.
 * Błędy żądań są pomijane — testy celowo wysyłają też niepoprawne dane.
 */
public final class Contract {

    private static final OpenApiInteractionValidator VALIDATOR = new OpenApiInteractionValidator.Builder()
            .withApiSpecificationUrl(Path.of(System.getProperty("openapi.spec")).toUri().toString())
            .withBasePathOverride("/api/v1")
            .build();

    private Contract() {
    }

    /** @return lista niezgodności odpowiedzi z kontraktem (pusta = OK) */
    public static List<String> responseErrors(MvcResult result) throws Exception {
        MockHttpServletRequest rq = result.getRequest();
        MockHttpServletResponse rs = result.getResponse();

        SimpleRequest.Builder req = new SimpleRequest.Builder(rq.getMethod(), rq.getRequestURI());
        for (Map.Entry<String, String[]> p : rq.getParameterMap().entrySet()) req.withQueryParam(p.getKey(), p.getValue());
        for (String h : Collections.list(rq.getHeaderNames())) req.withHeader(h, Collections.list(rq.getHeaders(h)));
        if (rq.getContentAsByteArray() != null) req.withBody(rq.getContentAsByteArray());

        SimpleResponse.Builder res = SimpleResponse.Builder.status(rs.getStatus());
        for (String h : rs.getHeaderNames()) res.withHeader(h, rs.getHeaders(h));
        String type = rs.getContentType();
        if (type != null) {
            res.withContentType(type);
            if (type.contains("json")) res.withBody(rs.getContentAsString());
            else if (rs.getContentAsByteArray().length > 0) res.withBody(rs.getContentAsByteArray());
        }

        ValidationReport report = VALIDATOR.validate(req.build(), res.build());
        return report.getMessages().stream()
                .filter(m -> m.getLevel() == ValidationReport.Level.ERROR)
                .filter(m -> m.getKey().startsWith("validation.response"))
                .map(m -> m.getKey() + ": " + m.getMessage())
                .toList();
    }
}
