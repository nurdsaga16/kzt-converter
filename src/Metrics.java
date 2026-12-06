import com.sun.net.httpserver.Filter;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;

/**
 * Request metrics in the Prometheus text format, with no libraries.
 *
 * It is a Filter: the server runs it around every handler, so every request is counted
 * in one place, not in each handler.
 *
 *   http_requests_total{method, route, code}          a COUNTER: it only ever goes up
 *   http_request_duration_seconds{method, route}      a HISTOGRAM: how long requests took,
 *                                                     in buckets, so a percentile can be
 *                                                     computed later (histogram_quantile)
 *
 * The "route" label is the route TEMPLATE (/convert), never the raw URL: every different
 * label value is a new time series for ever. Any path no handler owns becomes "unmatched".
 */
public class Metrics extends Filter {

    /** Upper bounds ("le" = less or equal), in seconds. A request counts in every bucket it fits. */
    private static final double[] BOUNDS = {0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10};
    private static final String[] LE = {"0.005", "0.01", "0.025", "0.05", "0.1", "0.25", "0.5", "1", "2.5", "5", "10", "+Inf"};

    /** A client may send any method string: unknown ones share one label value. */
    private static final Set<String> METHODS = Set.of("GET", "HEAD", "POST", "PUT", "DELETE", "PATCH", "OPTIONS");

    private record RequestKey(String method, String route, int code) {
        String labels() {
            return "method=\"" + method + "\",route=\"" + route + "\",code=\"" + code + "\"";
        }
    }

    private record DurationKey(String method, String route) {
        String labels() {
            return "method=\"" + method + "\",route=\"" + route + "\"";
        }
    }

    private static final class Histogram {
        final LongAdder[] buckets = new LongAdder[LE.length]; // one counter per bucket, made cumulative on output
        final DoubleAdder sum = new DoubleAdder();

        Histogram() {
            for (int i = 0; i < buckets.length; i++) buckets[i] = new LongAdder();
        }

        void observe(double seconds) {
            int i = 0;
            while (i < BOUNDS.length && seconds > BOUNDS[i]) i++; // i == BOUNDS.length is the +Inf bucket
            buckets[i].increment();
            sum.add(seconds);
        }
    }

    private final ConcurrentHashMap<RequestKey, LongAdder> requests = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<DurationKey, Histogram> durations = new ConcurrentHashMap<>();

    @Override
    public void doFilter(HttpExchange ex, Chain chain) throws IOException {
        long start = System.nanoTime();
        try {
            chain.doFilter(ex);
        } finally {
            double seconds = (System.nanoTime() - start) / 1e9;
            String method = METHODS.contains(ex.getRequestMethod()) ? ex.getRequestMethod() : "OTHER";
            int code = ex.getResponseCode() < 0 ? 500 : ex.getResponseCode(); // -1: no answer was sent
            observe(method, route(ex), code, seconds);
        }
    }

    @Override
    public String description() {
        return "records request counts and durations";
    }

    /** The route template: the path the handler was registered under, not the URL that was called. */
    static String route(HttpExchange ex) {
        String registered = ex.getHttpContext().getPath();
        if (registered.equals("/") && !ex.getRequestURI().getPath().equals("/")) return "unmatched";
        return registered;
    }

    void observe(String method, String route, int code, double seconds) {
        requests.computeIfAbsent(new RequestKey(method, route, code), k -> new LongAdder()).increment();
        durations.computeIfAbsent(new DurationKey(method, route), k -> new Histogram()).observe(seconds);
    }

    /** The text a Prometheus server scrapes. Lines end with \n, as the format requires. */
    String render() {
        StringBuilder out = new StringBuilder();

        out.append("# HELP http_requests_total Requests served, by method, route template and status code.\n");
        out.append("# TYPE http_requests_total counter\n");
        List<RequestKey> requestKeys = requests.keySet().stream()
                .sorted(Comparator.comparing(RequestKey::labels)).toList();
        for (RequestKey key : requestKeys) {
            out.append("http_requests_total{").append(key.labels()).append("} ")
               .append(requests.get(key).sum()).append('\n');
        }

        out.append("# HELP http_request_duration_seconds How long requests took, in seconds.\n");
        out.append("# TYPE http_request_duration_seconds histogram\n");
        List<DurationKey> durationKeys = durations.keySet().stream()
                .sorted(Comparator.comparing(DurationKey::labels)).toList();
        for (DurationKey key : durationKeys) {
            Histogram h = durations.get(key);
            long cumulative = 0;
            for (int i = 0; i < LE.length; i++) {
                cumulative += h.buckets[i].sum();
                out.append("http_request_duration_seconds_bucket{").append(key.labels())
                   .append(",le=\"").append(LE[i]).append("\"} ").append(cumulative).append('\n');
            }
            out.append("http_request_duration_seconds_sum{").append(key.labels()).append("} ")
               .append(String.format(Locale.ROOT, "%.9f", h.sum.sum())).append('\n');
            out.append("http_request_duration_seconds_count{").append(key.labels()).append("} ")
               .append(cumulative).append('\n'); // the +Inf bucket is the total
        }
        return out.toString();
    }
}
