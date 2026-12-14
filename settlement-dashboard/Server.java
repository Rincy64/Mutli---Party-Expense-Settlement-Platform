import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

public class Server {

    record Expense(String payer, long paise, List<String> participants) {}
    record Payment(String from, String to, long paise) {}

    /*
     * Money is stored as long PAISE, never double. double is binary floating point and cannot
     * represent values like 0.10 exactly (0.1 + 0.2 != 0.3), so errors build up and balances
     * may never reach exactly zero. Integer paise arithmetic is exact.
     */
    static class Ledger {
        private final List<String> members = new ArrayList<>();
        private final List<Expense> expenses = new ArrayList<>();

        // synchronized: only one request thread at a time can read or change the shared lists
        synchronized String addMember(String name) {
            name = name.trim();
            if (name.isEmpty()) throw new IllegalArgumentException("Name cannot be empty");
            if (name.contains(",")) throw new IllegalArgumentException("Name cannot contain a comma");
            if (find(name) != null) throw new IllegalArgumentException("Member already exists");
            members.add(name);
            return toJson();
        }

        synchronized String addExpense(String payer, String amount, String participants) {
            String who = find(payer.trim());
            if (who == null) throw new IllegalArgumentException("Payer must be a member");
            long paise = toPaise(amount);
            Set<String> shared = new LinkedHashSet<>(); // ignores repeated names
            for (String p : participants.split(",")) {
                if (p.isBlank()) continue;
                String m = find(p.trim());
                if (m == null) throw new IllegalArgumentException("Not a member: " + p.trim());
                shared.add(m);
            }
            if (shared.isEmpty()) throw new IllegalArgumentException("Select at least one participant");
            expenses.add(new Expense(who, paise, List.copyOf(shared)));
            return toJson();
        }

        synchronized String reset() {
            members.clear();
            expenses.clear();
            return toJson();
        }

        private String find(String name) {
            return members.stream().filter(m -> m.equalsIgnoreCase(name)).findFirst().orElse(null);
        }

        private static long toPaise(String rupees) {
            String s = rupees.trim();
            // up to 9 digits and 2 decimals: rejects negatives, text, 1e9 and overflow
            if (!s.matches("\\d{1,9}(\\.\\d{1,2})?"))
                throw new IllegalArgumentException("Amount must be a positive number with at most 2 decimals");
            long paise = new BigDecimal(s).movePointRight(2).longValueExact();
            if (paise <= 0) throw new IllegalArgumentException("Amount must be positive");
            return paise;
        }

        /* Positive = is owed money. Negative = owes money. All balances add up to zero. */
        private Map<String, Long> balances() {
            Map<String, Long> bal = new LinkedHashMap<>();
            members.forEach(m -> bal.put(m, 0L));
            for (Expense e : expenses) {
                bal.merge(e.payer(), e.paise(), Long::sum);
                int n = e.participants().size();
                long share = e.paise() / n, extra = e.paise() % n;
                // the first 'extra' people pay 1 paisa more, so shares sum exactly to the total
                for (int i = 0; i < n; i++)
                    bal.merge(e.participants().get(i), -(share + (i < extra ? 1 : 0)), Long::sum);
            }
            return bal;
        }

        /* Greedy minimum cash flow: match the largest creditor with the largest debtor. */
        private List<Payment> plan(Map<String, Long> bal) {
            record Party(String name, long amount) {}
            Comparator<Party> largestFirst = Comparator.comparingLong(Party::amount).reversed()
                    .thenComparing(Party::name);
            PriorityQueue<Party> creditors = new PriorityQueue<>(largestFirst);
            PriorityQueue<Party> debtors = new PriorityQueue<>(largestFirst);
            bal.forEach((name, b) -> {
                if (b > 0) creditors.add(new Party(name, b));
                if (b < 0) debtors.add(new Party(name, -b));
            });

            List<Payment> plan = new ArrayList<>();
            while (!creditors.isEmpty() && !debtors.isEmpty()) {
                Party c = creditors.poll(), d = debtors.poll();
                long paid = Math.min(c.amount(), d.amount());
                plan.add(new Payment(d.name(), c.name(), paid));
                if (c.amount() > paid) creditors.add(new Party(c.name(), c.amount() - paid));
                if (d.amount() > paid) debtors.add(new Party(d.name(), d.amount() - paid));
            }
            return plan;
        }

        synchronized String toJson() {
            Map<String, Long> bal = balances();
            long total = expenses.stream().mapToLong(Expense::paise).sum();
            return "{\"totalPaise\":" + total
                + ",\"members\":" + array(members.stream().map(Server::quote).toList())
                + ",\"balances\":" + array(bal.entrySet().stream()
                    .map(e -> "{\"name\":" + quote(e.getKey()) + ",\"paise\":" + e.getValue() + "}").toList())
                + ",\"plan\":" + array(plan(bal).stream()
                    .map(p -> "{\"from\":" + quote(p.from()) + ",\"to\":" + quote(p.to())
                        + ",\"paise\":" + p.paise() + "}").toList())
                + ",\"expenses\":" + array(expenses.stream()
                    .map(e -> "{\"payer\":" + quote(e.payer()) + ",\"paise\":" + e.paise()
                        + ",\"participants\":" + array(e.participants().stream().map(Server::quote).toList()) + "}")
                    .toList())
                + "}";
        }
    }

    static String array(List<String> items) {
        return "[" + String.join(",", items) + "]";
    }

    /* Escapes quotes, backslashes and control characters so the JSON stays valid. */
    static String quote(String s) {
        return "\"" + s.chars().mapToObj(c ->
                c == '"' || c == '\\' ? "\\" + (char) c
                : c < 32 ? String.format("\\u%04x", c)
                : String.valueOf((char) c))
            .collect(Collectors.joining()) + "\"";
    }

    static final Ledger ledger = new Ledger();

    public static void main(String[] args) throws IOException {
        // localhost only: there is no login, so do not expose this to the network
       HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 8081), 0);
        server.createContext("/", Server::handle);
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.start();
        System.out.println("Running at http://localhost:8081  (Ctrl+C to stop)");
    }

    static void handle(HttpExchange ex) throws IOException {
        try (ex) {
            String route = ex.getRequestMethod() + " " + ex.getRequestURI().getPath();
            try {
                switch (route) {
                    case "GET /" -> send(ex, 200, "text/html", Files.readString(Path.of("web", "index.html")));
                    case "GET /api/state" -> json(ex, 200, ledger.toJson());
                    case "POST /api/members" -> json(ex, 200, ledger.addMember(form(ex).getOrDefault("name", "")));
                    case "POST /api/expenses" -> {
                        Map<String, String> f = form(ex);
                        json(ex, 200, ledger.addExpense(f.getOrDefault("payer", ""),
                                f.getOrDefault("amount", ""), f.getOrDefault("participants", "")));
                    }
                    case "POST /api/reset" -> json(ex, 200, ledger.reset());
                    default -> json(ex, 404, "{\"error\":\"Not found\"}");
                }
            } catch (IllegalArgumentException e) {
                json(ex, 400, "{\"error\":" + quote(e.getMessage()) + "}");
            } catch (IOException e) {
                json(ex, 500, "{\"error\":\"Server error. Run it from the project folder.\"}");
            }
        }
    }

    /* Parses a body like: name=Asha&amount=900 */
    static Map<String, String> form(HttpExchange ex) throws IOException {
        String body = new String(ex.getRequestBody().readNBytes(10_000), StandardCharsets.UTF_8);
        Map<String, String> map = new HashMap<>();
        for (String pair : body.split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2)
                map.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
                        URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
        }
        return map;
    }

    static void json(HttpExchange ex, int status, String body) throws IOException {
        send(ex, status, "application/json", body);
    }

    static void send(HttpExchange ex, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
    }
}
