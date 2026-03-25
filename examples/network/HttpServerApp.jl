/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package network

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import jaylang.lang.Jay
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch

object HttpServerApp {
    fn main(args: String[]): void {
        let port = Jay.intArg(args, 0, 8091)
        let body = Jay.arg(args, 1, "Hello from JayLang HttpServer")

        let server = HttpServer.create(InetSocketAddress(port), 0)
        let latch = CountDownLatch(1)
        server.createContext("/", (exchange: HttpExchange) -> {
            let bytes = body.getBytes(StandardCharsets.UTF_8)
            exchange.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8")
            exchange.sendResponseHeaders(200, bytes.length)
            let output = exchange.getResponseBody()
            output.write(bytes)
            output.close()
            latch.countDown()
        })
        server.start()
        println("listening=${port}")
        latch.await()
        server.stop(0)
    }
}
