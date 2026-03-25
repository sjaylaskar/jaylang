/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package network

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import jaylang.lang.Jay
import jaylang.lang.JayHttp
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch

object RestClient {
    fn main(args: String[]): void {
        if args.length == 0 {
            runDemo()
            return
        }
        let url = Jay.arg(args, 0, "http://127.0.0.1:8092/rest?name=JayLang")
        showResponse(url)
    }

    fn runDemo(): void {
        let server = HttpServer.create(InetSocketAddress(0), 0)
        let latch = CountDownLatch(1)
        server.createContext("/rest", (exchange: HttpExchange) -> {
            let body = "{\"message\":\"Hello from JayLang REST\"}"
            let bytes = body.getBytes(StandardCharsets.UTF_8)
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8")
            exchange.sendResponseHeaders(200, bytes.length)
            let output = exchange.getResponseBody()
            output.write(bytes)
            output.close()
            latch.countDown()
        })
        server.start()
        let url = "http://127.0.0.1:${server.getAddress().getPort()}/rest?name=JayLang"
        showResponse(url)
        latch.await()
        server.stop(0)
    }

    fn showResponse(url: String): void {
        let response = JayHttp.get(url)
        println(response.status())
        println(response.body())
    }
}
