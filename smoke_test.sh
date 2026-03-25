#!/usr/bin/env sh
# Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
set -eu
ROOT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
cd "$ROOT_DIR"
./build.sh
./bin/jl -v
./bin/jl doctor
java -jar "$ROOT_DIR/lib/jaylang.jar" -v
java -jar "$ROOT_DIR/lib/jaylang-all.jar" -v
./bin/jlr examples/hello/Hello.jl
./bin/jlr examples/native/ControlFlow.jl
./bin/jlr examples/native/Closures.jl
./bin/jlr examples/native/BlockLambdas.jl
./bin/jlr examples/native/GenericPipelines.jl
./bin/jlr examples/native/StreamCollections.jl
./bin/jlr examples/native/StaticFactories.jl
./bin/jlr examples/native/AdvancedCollections.jl
./bin/jlr examples/functional/Numbers.jl
./bin/jlr examples/data/Shapes.jl
./bin/jlr examples/concurrent/ConcurrentApp.jl
./bin/jlr examples/private/PrivateMath.jl
./bin/jlr --backend java examples/functional/Numbers.jl
./bin/jlr --main interop.JayApp examples/interop/JayGreeter.jl examples/interop/JavaTools.java examples/interop/JavaCaller.java
./bin/jlr --main interop.JavaCaller examples/interop/JayGreeter.jl examples/interop/JavaTools.java examples/interop/JavaCaller.java

TMP_ROOT=$(mktemp -d)
cleanup() {
  rm -rf "$TMP_ROOT"
}
trap cleanup EXIT INT TERM

TMP_GEN="$TMP_ROOT/gen"
TMP_OUT="$TMP_ROOT/out"
mkdir -p "$TMP_GEN" "$TMP_OUT"
(
  cd "$ROOT_DIR/bin"
  ./jlr examples/hello/Hello.jl >/dev/null
)
MISSING_ERR="$TMP_ROOT/missing.err"
if ./bin/jlr does/not/exist.jl > /dev/null 2>"$MISSING_ERR"; then
  echo "Expected missing source diagnostic" >&2
  exit 1
fi
if ! grep -q "Source file not found:" "$MISSING_ERR"; then
  echo "Expected clear missing source diagnostic" >&2
  cat "$MISSING_ERR" >&2
  exit 1
fi
./bin/jlc -d "$TMP_OUT" --emit-java "$TMP_GEN" examples/native/ControlFlow.jl examples/private/PrivateMath.jl
if find "$TMP_GEN" -type f | grep -q .; then
  echo "Expected no helper Java for native ControlFlow and PrivateMath examples" >&2
  exit 1
fi
java -Xverify:all -cp "$TMP_OUT:$ROOT_DIR/lib/jaylang-all.jar" nativeflow.NativeApp
java -Xverify:all -cp "$TMP_OUT:$ROOT_DIR/lib/jaylang-all.jar" demo.privatecheck.PrivateMath

LAMBDA_GEN="$TMP_ROOT/lambda-gen"
LAMBDA_OUT="$TMP_ROOT/lambda-out"
mkdir -p "$LAMBDA_GEN" "$LAMBDA_OUT"
./bin/jlc -d "$LAMBDA_OUT" --emit-java "$LAMBDA_GEN" examples/functional/Numbers.jl examples/native/Closures.jl examples/native/BlockLambdas.jl examples/native/GenericPipelines.jl examples/native/StreamCollections.jl examples/native/StaticFactories.jl examples/native/AdvancedCollections.jl examples/concurrent/ConcurrentApp.jl
if find "$LAMBDA_GEN" -type f | grep -q .; then
  echo "Expected no helper Java for native lambda, stream, collector, and static-factory examples" >&2
  find "$LAMBDA_GEN" -type f >&2 || true
  exit 1
fi
java -Xverify:all -cp "$LAMBDA_OUT:$ROOT_DIR/lib/jaylang-all.jar" functional.NumbersApp > "$TMP_ROOT/lambda_numbers.out"
if [ "$(head -n 1 "$TMP_ROOT/lambda_numbers.out")" != "6, 8, 10" ]; then
  echo "Unexpected functional lambda output" >&2
  cat "$TMP_ROOT/lambda_numbers.out" >&2
  exit 1
fi
CLOSURE_RESULT=$(java -Xverify:all -cp "$LAMBDA_OUT:$ROOT_DIR/lib/jaylang-all.jar" nativeclosures.ClosureApp)
if [ "$CLOSURE_RESULT" != "3, 6, 9, 12" ]; then
  echo "Unexpected closure lambda output: $CLOSURE_RESULT" >&2
  exit 1
fi
BLOCK_RESULT=$(java -Xverify:all -cp "$LAMBDA_OUT:$ROOT_DIR/lib/jaylang-all.jar" nativeblock.BlockLambdaApp)
if [ "$(printf '%s' "$BLOCK_RESULT" | head -n 1)" != "5, 7, 9" ]; then
  echo "Unexpected block lambda mapped output" >&2
  printf '%s\n' "$BLOCK_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$BLOCK_RESULT" | tail -n 1)" != "total=21" ]; then
  echo "Unexpected block lambda fold output" >&2
  printf '%s\n' "$BLOCK_RESULT" >&2
  exit 1
fi
GENERIC_RESULT=$(java -Xverify:all -cp "$LAMBDA_OUT:$ROOT_DIR/lib/jaylang-all.jar" nativegeneric.GenericPipelinesApp)
if [ "$(printf '%s' "$GENERIC_RESULT" | head -n 1)" != "n=1" ]; then
  echo "Unexpected generic pipeline first output" >&2
  printf '%s\n' "$GENERIC_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$GENERIC_RESULT" | sed -n '2p')" != "len=3" ]; then
  echo "Unexpected generic pipeline length output" >&2
  printf '%s\n' "$GENERIC_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$GENERIC_RESULT" | tail -n 1)" != "total=6" ]; then
  echo "Unexpected generic pipeline fold output" >&2
  printf '%s\n' "$GENERIC_RESULT" >&2
  exit 1
fi

STREAM_RESULT=$(java -Xverify:all -cp "$LAMBDA_OUT:$ROOT_DIR/lib/jaylang-all.jar" nativestreams.StreamCollectionsApp)
if [ "$(printf '%s' "$STREAM_RESULT" | head -n 1)" != "count=2" ]; then
  echo "Unexpected stream collection count output" >&2
  printf '%s\n' "$STREAM_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$STREAM_RESULT" | sed -n '2p')" != "sum=12" ]; then
  echo "Unexpected stream collection sum output" >&2
  printf '%s\n' "$STREAM_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$STREAM_RESULT" | sed -n '3p')" != "maybe=3" ]; then
  echo "Unexpected optional map output" >&2
  printf '%s\n' "$STREAM_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$STREAM_RESULT" | sed -n '4p')" != "alpha" ]; then
  echo "Unexpected map entry stream output" >&2
  printf '%s\n' "$STREAM_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$STREAM_RESULT" | tail -n 1)" != "4" ]; then
  echo "Unexpected collector toList output" >&2
  printf '%s\n' "$STREAM_RESULT" >&2
  exit 1
fi

STATIC_RESULT=$(java -Xverify:all -cp "$LAMBDA_OUT:$ROOT_DIR/lib/jaylang-all.jar" nativestatic.StaticFactoriesApp)
if [ "$(printf '%s' "$STATIC_RESULT" | head -n 1)" != "3" ]; then
  echo "Unexpected singleton stream output" >&2
  printf '%s\n' "$STATIC_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$STATIC_RESULT" | sed -n '2p')" != "alpha" ]; then
  echo "Unexpected Map.entry output" >&2
  printf '%s\n' "$STATIC_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$STATIC_RESULT" | sed -n '3p')" != "a!" ]; then
  echo "Unexpected Collectors.joining output" >&2
  printf '%s\n' "$STATIC_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$STATIC_RESULT" | tail -n 1)" != "done" ]; then
  echo "Unexpected Optional.empty fallback output" >&2
  printf '%s\n' "$STATIC_RESULT" >&2
  exit 1
fi


ADVANCED_RESULT=$(java -Xverify:all -cp "$LAMBDA_OUT:$ROOT_DIR/lib/jaylang-all.jar" nativeadvanced.AdvancedCollectionsApp)
if [ "$(printf '%s' "$ADVANCED_RESULT" | sed -n '1p')" != "ADA" ]; then
  echo "Unexpected advanced groupingBy output" >&2
  printf '%s\n' "$ADVANCED_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$ADVANCED_RESULT" | sed -n '2p')" != "2" ]; then
  echo "Unexpected advanced partitioningBy output" >&2
  printf '%s\n' "$ADVANCED_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$ADVANCED_RESULT" | sed -n '3p')" != "2" ]; then
  echo "Unexpected advanced toMap output" >&2
  printf '%s\n' "$ADVANCED_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$ADVANCED_RESULT" | sed -n '4p')" != "kkkkkkkkkkk" ]; then
  echo "Unexpected List.of varargs output" >&2
  printf '%s\n' "$ADVANCED_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$ADVANCED_RESULT" | sed -n '5p')" != "2" ]; then
  echo "Unexpected Map.of output" >&2
  printf '%s\n' "$ADVANCED_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$ADVANCED_RESULT" | sed -n '6p')" != "11" ]; then
  echo "Unexpected Map.ofEntries output" >&2
  printf '%s\n' "$ADVANCED_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$ADVANCED_RESULT" | sed -n '7p')" != "true" ]; then
  echo "Unexpected Set.of output" >&2
  printf '%s\n' "$ADVANCED_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$ADVANCED_RESULT" | tail -n 1)" != "66" ]; then
  echo "Unexpected Stream.of varargs output" >&2
  printf '%s\n' "$ADVANCED_RESULT" >&2
  exit 1
fi

CONCURRENT_RESULT=$(java -Xverify:all -cp "$LAMBDA_OUT:$ROOT_DIR/lib/jaylang-all.jar" concurrent.ConcurrentApp)
if [ "$(printf '%s' "$CONCURRENT_RESULT" | tail -n 1)" != "hits=2" ]; then
  echo "Unexpected concurrent lambda output" >&2
  printf '%s\n' "$CONCURRENT_RESULT" >&2
  exit 1
fi

CLASSPATH_SRC="$TMP_ROOT/classpath-src"
CLASSPATH_CLASSES="$TMP_ROOT/classpath-classes"
CLASSPATH_JAR="$TMP_ROOT/classlib.jar"
mkdir -p "$CLASSPATH_SRC/demo/classlib" "$CLASSPATH_CLASSES"
cat > "$CLASSPATH_SRC/demo/classlib/LibraryUtil.java" <<'JEOF'
package demo.classlib;
public final class LibraryUtil {
    private LibraryUtil() {}
    public static String message(String name) {
        return "Hello from classpath " + name + "!";
    }
}
JEOF
javac -d "$CLASSPATH_CLASSES" "$CLASSPATH_SRC/demo/classlib/LibraryUtil.java"
jar --create --file "$CLASSPATH_JAR" -C "$CLASSPATH_CLASSES" .
./bin/jlr --cp "$CLASSPATH_JAR" examples/classpath/UseLibrary.jl
PACKAGED_CLASSPATH_RESULT=$(./bin/jlr --cp "$ROOT_DIR/lib/demo-classlib.jar" examples/classpath/UseLibrary.jl)
if [ "$PACKAGED_CLASSPATH_RESULT" != "Hello from classpath JayLang!" ]; then
  echo "Unexpected packaged classpath demo output: $PACKAGED_CLASSPATH_RESULT" >&2
  exit 1
fi

MODULES_OUT="$ROOT_DIR/mods"
if [ ! -d "$MODULES_OUT/demo.lib" ]; then
  echo "Expected bundled demo module in $MODULES_OUT/demo.lib" >&2
  exit 1
fi
./bin/jlr --module-path "$MODULES_OUT" --add-modules demo.lib examples/modules/UseModule.jl
(
  cd "$ROOT_DIR/bin"
  ./jlr --module-path mods --add-modules demo.lib examples/modules/UseModule.jl >/dev/null
)

HIDDEN_SRC="$TMP_ROOT/HiddenUse.jl"
cat > "$HIDDEN_SRC" <<'JEOF'
/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package demo.modules

import demo.hidden.HiddenApi

class HiddenUse {
    static fn main(args: String[]): void {
        println(HiddenApi.secret())
    }
}
JEOF
if ./bin/jlc --module-path "$MODULES_OUT" --add-modules demo.lib "$HIDDEN_SRC" >/dev/null 2>&1; then
  echo "Expected module export check failure for non-exported package" >&2
  exit 1
fi

PRIVATE_FALLBACK="$TMP_ROOT/PrivateNest.jl"
cat > "$PRIVATE_FALLBACK" <<'JEOF'
/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package privdemo

class SecretBox(seed: int) {
    private fn step(): int = seed

    fn reveal(): int {
        var total = 0
        for (int i = 0; i < 3; i = i + 1) {
            total = total + step()
        }
        return total
    }
}

object App {
    fn main(args: String[]): void {
        println(SecretBox(7).reveal())
    }
}
JEOF
PRIVATE_OUT="$TMP_ROOT/private-out"
PRIVATE_GEN="$TMP_ROOT/private-gen"
mkdir -p "$PRIVATE_OUT" "$PRIVATE_GEN"
./bin/jlc -d "$PRIVATE_OUT" --backend direct --emit-java "$PRIVATE_GEN" "$PRIVATE_FALLBACK"
if find "$PRIVATE_GEN" -type f | grep -q .; then
  echo "Expected fully native private-member compilation with no helper Java" >&2
  find "$PRIVATE_GEN" -type f >&2 || true
  exit 1
fi
PRIVATE_RESULT=$(java -Xverify:all -cp "$PRIVATE_OUT:$ROOT_DIR/lib/jaylang-all.jar" privdemo.App)
if [ "$PRIVATE_RESULT" != "21" ]; then
  echo "Unexpected private native output: $PRIVATE_RESULT" >&2
  exit 1
fi

CACHE_A="$TMP_ROOT/CacheA.jl"
CACHE_B="$TMP_ROOT/CacheB.jl"
cat > "$CACHE_A" <<'JEOF'
/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package cachetest
class A() {
    fn value(): int = 40
}
JEOF
cat > "$CACHE_B" <<'JEOF'
/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package cachetest
object App {
    fn main(args: String[]): void {
        println(A().value() + 2)
    }
}
JEOF
CACHE_OUT="$TMP_ROOT/cache-out"
mkdir -p "$CACHE_OUT"
./bin/jlc -d "$CACHE_OUT" --incremental --verbose "$CACHE_A" "$CACHE_B" > "$TMP_ROOT/cache1.out" 2>&1
./bin/jlc -d "$CACHE_OUT" --incremental --verbose "$CACHE_A" "$CACHE_B" > "$TMP_ROOT/cache2.out" 2>&1
if [ "$(grep -c 'incremental cache hit' "$TMP_ROOT/cache2.out")" -lt 2 ]; then
  echo "Expected incremental cache hits on unchanged recompile" >&2
  cat "$TMP_ROOT/cache2.out" >&2
  exit 1
fi
cat > "$CACHE_A" <<'JEOF'
/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package cachetest
class A() {
    fn value(): int = 41
}
JEOF
./bin/jlc -d "$CACHE_OUT" --incremental --verbose "$CACHE_A" "$CACHE_B" > "$TMP_ROOT/cache3.out" 2>&1
if ! grep -q 'incremental cache miss: .*CacheA.jl' "$TMP_ROOT/cache3.out"; then
  echo "Expected incremental cache miss for changed file" >&2
  cat "$TMP_ROOT/cache3.out" >&2
  exit 1
fi
if ! grep -q 'incremental cache hit: .*CacheB.jl' "$TMP_ROOT/cache3.out"; then
  echo "Expected incremental cache hit for unchanged ABI-compatible file" >&2
  cat "$TMP_ROOT/cache3.out" >&2
  exit 1
fi
CACHE_RESULT=$(java -cp "$CACHE_OUT:$ROOT_DIR/lib/jaylang-all.jar" cachetest.App)
if [ "$CACHE_RESULT" != "43" ]; then
  echo "Unexpected incremental cache output: $CACHE_RESULT" >&2
  exit 1
fi

SOCKET_DEMO_RESULT=$(./bin/jlr examples/network/SocketClient.jl)
if [ "$SOCKET_DEMO_RESULT" != "echo:ping" ]; then
  echo "Unexpected socket demo output: $SOCKET_DEMO_RESULT" >&2
  exit 1
fi

REST_DEMO_RESULT=$(./bin/jlr examples/network/RestClient.jl)
if [ "$(printf '%s' "$REST_DEMO_RESULT" | head -n 1)" != "200" ]; then
  echo "Unexpected REST demo status" >&2
  printf '%s\n' "$REST_DEMO_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$REST_DEMO_RESULT" | tail -n 1)" != '{"message":"Hello from JayLang REST"}' ]; then
  echo "Unexpected REST demo body" >&2
  printf '%s\n' "$REST_DEMO_RESULT" >&2
  exit 1
fi

SOAP_DEMO_RESULT=$(./bin/jlr examples/network/SoapClient.jl)
if [ "$(printf '%s' "$SOAP_DEMO_RESULT" | head -n 1)" != "200" ]; then
  echo "Unexpected SOAP demo status" >&2
  printf '%s\n' "$SOAP_DEMO_RESULT" >&2
  exit 1
fi
if ! printf '%s\n' "$SOAP_DEMO_RESULT" | tail -n 1 | grep -q 'Hello from JayLang SOAP'; then
  echo "Unexpected SOAP demo body" >&2
  printf '%s\n' "$SOAP_DEMO_RESULT" >&2
  exit 1
fi

DB_TEMPLATE_RESULT=$(./bin/jlr examples/database/ExternalJdbcTemplate.jl)
if [ "$(printf '%s' "$DB_TEMPLATE_RESULT" | head -n 1)" != 'Demo mode: using built-in jdbc:jaymem:external-template' ]; then
  echo "Unexpected ExternalJdbcTemplate demo banner" >&2
  printf '%s\n' "$DB_TEMPLATE_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$DB_TEMPLATE_RESULT" | sed -n '2p')" != 'JayLang external JDBC template demo' ]; then
  echo "Unexpected ExternalJdbcTemplate demo body" >&2
  printf '%s\n' "$DB_TEMPLATE_RESULT" >&2
  exit 1
fi

NET_SRC="$TMP_ROOT/net-src"
NET_CLASSES="$TMP_ROOT/net-classes"
mkdir -p "$NET_SRC" "$NET_CLASSES"
cat > "$NET_SRC/EchoServer.java" <<'JEOF'
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;

public final class EchoServer {
    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        try (ServerSocket server = new ServerSocket(port)) {
            System.out.println("ready");
            System.out.flush();
            try (Socket socket = server.accept();
                 BufferedReader input = new BufferedReader(new InputStreamReader(socket.getInputStream()));
                 PrintWriter output = new PrintWriter(socket.getOutputStream(), true)) {
                String line = input.readLine();
                output.println(line == null ? "" : line.toUpperCase());
            }
        }
    }
}
JEOF
cat > "$NET_SRC/TextFetcher.java" <<'JEOF'
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

public final class TextFetcher {
    public static void main(String[] args) throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(args[0])).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        System.out.println(response.statusCode());
        System.out.print(response.body());
    }
}
JEOF
cat > "$NET_SRC/RestSoapServer.java" <<'JEOF'
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

public final class RestSoapServer {
    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        CountDownLatch latch = new CountDownLatch(2);
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/rest", exchange -> handleRest(exchange, latch));
        server.createContext("/soap", exchange -> handleSoap(exchange, latch));
        server.start();
        System.out.println("ready");
        System.out.flush();
        latch.await();
        server.stop(0);
    }

    private static void handleRest(HttpExchange exchange, CountDownLatch latch) throws IOException {
        URI uri = exchange.getRequestURI();
        Map<String, String> query = parseQuery(uri.getRawQuery());
        String name = query.getOrDefault("name", "JayLang");
        String body = "{\"message\":\"Hello " + name + "\"}";
        respond(exchange, 200, "application/json; charset=utf-8", body);
        latch.countDown();
    }

    private static void handleSoap(HttpExchange exchange, CountDownLatch latch) throws IOException {
        String body = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\">"
                + "<soap:Body><sayHelloResponse xmlns=\"urn:jaylang:soap\">"
                + "<message>Hello JayLang SOAP</message></sayHelloResponse></soap:Body></soap:Envelope>";
        respond(exchange, 200, "text/xml; charset=utf-8", body);
        latch.countDown();
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        byte[] data = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, data.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(data);
        }
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> values = new HashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return values;
        }
        for (String entry : rawQuery.split("&")) {
            String[] parts = entry.split("=", 2);
            String key = decode(parts[0]);
            String value = parts.length > 1 ? decode(parts[1]) : "";
            values.put(key, value);
        }
        return values;
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }
}
JEOF
javac -d "$NET_CLASSES" "$NET_SRC/EchoServer.java" "$NET_SRC/TextFetcher.java" "$NET_SRC/RestSoapServer.java"

SOCKET_PORT=19099
java -cp "$NET_CLASSES" EchoServer "$SOCKET_PORT" > "$TMP_ROOT/echo-server.out" 2>&1 &
SOCKET_PID=$!
for i in $(seq 1 50); do
  if grep -q 'ready' "$TMP_ROOT/echo-server.out" 2>/dev/null; then
    break
  fi
  sleep 0.1
 done
SOCKET_RESULT=$(./bin/jlr examples/network/SocketClient.jl -- 127.0.0.1 "$SOCKET_PORT" ping)
if [ "$SOCKET_RESULT" != "PING" ]; then
  echo "Unexpected socket client output: $SOCKET_RESULT" >&2
  exit 1
fi
wait "$SOCKET_PID"

HTTP_PORT=18088
./bin/jlr examples/network/SimpleHttpServer.jl -- "$HTTP_PORT" "Hello from JayLang HTTP" > "$TMP_ROOT/simple-http.out" 2>&1 &
HTTP_PID=$!
for i in $(seq 1 50); do
  if grep -q 'listening=' "$TMP_ROOT/simple-http.out" 2>/dev/null; then
    break
  fi
  sleep 0.1
 done
SIMPLE_HTTP_RESULT=$(java -cp "$NET_CLASSES" TextFetcher "http://127.0.0.1:$HTTP_PORT/")
if [ "$(printf '%s' "$SIMPLE_HTTP_RESULT" | head -n 1)" != "200" ]; then
  echo "Unexpected simple HTTP status" >&2
  printf '%s\n' "$SIMPLE_HTTP_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$SIMPLE_HTTP_RESULT" | tail -n 1)" != "Hello from JayLang HTTP" ]; then
  echo "Unexpected simple HTTP body" >&2
  printf '%s\n' "$SIMPLE_HTTP_RESULT" >&2
  exit 1
fi
wait "$HTTP_PID"

JDK_HTTP_PORT=18091
./bin/jlr examples/network/HttpServerApp.jl -- "$JDK_HTTP_PORT" "Hello from JayLang HttpServer" > "$TMP_ROOT/jdk-http.out" 2>&1 &
JDK_HTTP_PID=$!
for i in $(seq 1 50); do
  if grep -q 'listening=' "$TMP_ROOT/jdk-http.out" 2>/dev/null; then
    break
  fi
  sleep 0.1
 done
JDK_HTTP_RESULT=$(java -cp "$NET_CLASSES" TextFetcher "http://127.0.0.1:$JDK_HTTP_PORT/")
if [ "$(printf '%s' "$JDK_HTTP_RESULT" | head -n 1)" != "200" ]; then
  echo "Unexpected JDK HttpServer status" >&2
  printf '%s\n' "$JDK_HTTP_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$JDK_HTTP_RESULT" | tail -n 1)" != "Hello from JayLang HttpServer" ]; then
  echo "Unexpected JDK HttpServer body" >&2
  printf '%s\n' "$JDK_HTTP_RESULT" >&2
  exit 1
fi
wait "$JDK_HTTP_PID"

REST_PORT=18092
java -cp "$NET_CLASSES" RestSoapServer "$REST_PORT" > "$TMP_ROOT/rest-soap-server.out" 2>&1 &
REST_PID=$!
for i in $(seq 1 50); do
  if grep -q 'ready' "$TMP_ROOT/rest-soap-server.out" 2>/dev/null; then
    break
  fi
  sleep 0.1
 done
REST_RESULT=$(./bin/jlr examples/network/RestClient.jl -- "http://127.0.0.1:$REST_PORT/rest?name=JayLang")
if [ "$(printf '%s' "$REST_RESULT" | head -n 1)" != "200" ]; then
  echo "Unexpected REST status" >&2
  printf '%s\n' "$REST_RESULT" >&2
  exit 1
fi
if ! printf '%s' "$REST_RESULT" | tail -n 1 | grep -q 'Hello JayLang'; then
  echo "Unexpected REST body" >&2
  printf '%s\n' "$REST_RESULT" >&2
  exit 1
fi
SOAP_RESULT=$(./bin/jlr examples/network/SoapClient.jl -- "http://127.0.0.1:$REST_PORT/soap")
if [ "$(printf '%s' "$SOAP_RESULT" | head -n 1)" != "200" ]; then
  echo "Unexpected SOAP status" >&2
  printf '%s\n' "$SOAP_RESULT" >&2
  exit 1
fi
if ! printf '%s' "$SOAP_RESULT" | grep -q 'Hello JayLang SOAP'; then
  echo "Unexpected SOAP body" >&2
  printf '%s\n' "$SOAP_RESULT" >&2
  exit 1
fi
wait "$REST_PID"

DB_RESULT=$(./bin/jlr examples/database/DatabaseApp.jl)
if [ "$(printf '%s' "$DB_RESULT" | head -n 1)" != "Ada" ]; then
  echo "Unexpected database first row" >&2
  printf '%s\n' "$DB_RESULT" >&2
  exit 1
fi
if [ "$(printf '%s' "$DB_RESULT" | tail -n 1)" != "Grace" ]; then
  echo "Unexpected database second row" >&2
  printf '%s\n' "$DB_RESULT" >&2
  exit 1
fi

GUI_RESULT=$(JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./bin/jlr examples/gui/SwingHello.jl)
if [ "$GUI_RESULT" != "Headless environment - GUI example compiled successfully" ]; then
  echo "Unexpected GUI example output" >&2
  printf '%s\n' "$GUI_RESULT" >&2
  exit 1
fi
GUI_OUT="$TMP_ROOT/gui-out"
mkdir -p "$GUI_OUT"
./bin/jlc -d "$GUI_OUT" examples/gui/SwingHello.jl >/dev/null
GUI_JAVAP=$(javap -classpath "$GUI_OUT:$ROOT_DIR/lib/jaylang-all.jar" -p gui.SwingHello)
if ! printf '%s\n' "$GUI_JAVAP" | grep -q 'jl\$lambda\$1'; then
  echo "Expected nested GUI lambda body to be emitted" >&2
  printf '%s\n' "$GUI_JAVAP" >&2
  exit 1
fi

NET_NATIVE_OUT="$TMP_ROOT/net-native-out"
NET_NATIVE_GEN="$TMP_ROOT/net-native-gen"
mkdir -p "$NET_NATIVE_OUT" "$NET_NATIVE_GEN"
./bin/jlc -d "$NET_NATIVE_OUT" --emit-java "$NET_NATIVE_GEN" \
  examples/network/SocketClient.jl \
  examples/network/SimpleHttpServer.jl \
  examples/network/HttpServerApp.jl \
  examples/network/RestClient.jl \
  examples/network/SoapClient.jl \
  examples/database/DatabaseApp.jl \
  examples/database/ExternalJdbcTemplate.jl \
  examples/gui/SwingHello.jl
if find "$NET_NATIVE_GEN" -type f | grep -q .; then
  echo "Expected no helper Java for networking, database, and GUI examples" >&2
  find "$NET_NATIVE_GEN" -type f >&2 || true
  exit 1
fi

