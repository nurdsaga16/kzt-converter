import com.sun.net.httpserver.HttpServer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

/**
 * Plain test runner, no JUnit. Starts the real server on a free port (0)
 * and calls it over HTTP. Each check can fail on its own.
 */
public class ServerTests {
    static int total = 0, passed = 0;
    static HttpClient client = HttpClient.newHttpClient();
    static int port;

    static void check(String name, boolean ok) {
        total++;
        if (ok) { passed++; System.out.println("PASS " + name); }
        else System.out.println("FAIL " + name);
    }

    static HttpResponse<String> get(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build();
        return client.send(req, HttpResponse.BodyHandlers.ofString());
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = Server.makeServer(0);
        server.start();
        port = server.getAddress().getPort();

        try {
            HttpResponse<String> root = get("/");
            check("root answers 200", root.statusCode() == 200);

            HttpResponse<String> health = get("/healthz");
            check("healthz is 200 and non-empty", health.statusCode() == 200 && !health.body().isBlank());

            HttpResponse<String> rates = get("/rates");
            check("rates lists USD", rates.statusCode() == 200 && rates.body().contains("USD 500"));

            HttpResponse<String> usdToKzt = get("/convert?from=USD&to=KZT&amount=10");
            check("10 USD is 5000.00 KZT", usdToKzt.statusCode() == 200 && usdToKzt.body().equals("5000.00"));

            HttpResponse<String> kztToEur = get("/convert?from=KZT&to=EUR&amount=1100");
            check("1100 KZT is 2.00 EUR", kztToEur.body().equals("2.00"));

            HttpResponse<String> bad = get("/convert?from=XYZ&to=KZT&amount=1");
            check("unknown currency is 400", bad.statusCode() == 400);

            // Metrics: the counter and the histogram count real requests, labelled by route template.
            get("/nope-1");
            get("/nope-2");
            HttpResponse<String> metrics = get("/metrics");
            String text = metrics.body();
            check("metrics answers 200 in the Prometheus text format",
                    metrics.statusCode() == 200
                    && metrics.headers().firstValue("Content-Type").orElse("").startsWith("text/plain; version=0.0.4"));
            check("metrics has a counter and a histogram",
                    text.contains("# TYPE http_requests_total counter")
                    && text.contains("# TYPE http_request_duration_seconds histogram"));
            check("healthz request was counted",
                    text.contains("http_requests_total{method=\"GET\",route=\"/healthz\",code=\"200\"} 1"));
            check("histogram has buckets, a sum and a count",
                    text.contains("http_request_duration_seconds_bucket{method=\"GET\",route=\"/healthz\",le=\"+Inf\"} 1")
                    && text.contains("http_request_duration_seconds_count{method=\"GET\",route=\"/healthz\"} 1")
                    && text.contains("http_request_duration_seconds_sum{method=\"GET\",route=\"/healthz\"}"));
            check("unknown paths share one route label, not one series per URL",
                    text.contains("route=\"unmatched\",code=\"404\"} 2")
                    && !text.contains("nope-1"));
        } finally {
            server.stop(0);
        }

        System.out.println("TESTS: " + passed + "/" + total);
        System.exit(passed == total ? 0 : 1);
    }
}
