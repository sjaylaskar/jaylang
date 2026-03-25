/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package network

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import jaylang.lang.Jay
import jaylang.lang.JaySoap
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch

object SoapClient {
    fn main(args: String[]): void {
        if args.length == 0 {
            runDemo()
            return
        }
        let endpoint = Jay.arg(args, 0, "http://127.0.0.1:8093/soap")
        invoke(endpoint)
    }

    fn runDemo(): void {
        let server = HttpServer.create(InetSocketAddress(0), 0)
        let latch = CountDownLatch(1)
        server.createContext("/soap", (exchange: HttpExchange) -> {
            let responseBody = JaySoap.envelope(
                "urn:jaylang:soap",
                "<tns:sayHelloResponse><tns:message>Hello from JayLang SOAP</tns:message></tns:sayHelloResponse>"
            )
            let bytes = responseBody.getBytes(StandardCharsets.UTF_8)
            exchange.getResponseHeaders().add("Content-Type", "text/xml; charset=utf-8")
            exchange.sendResponseHeaders(200, bytes.length)
            let output = exchange.getResponseBody()
            output.write(bytes)
            output.close()
            latch.countDown()
        })
        server.start()
        let endpoint = "http://127.0.0.1:${server.getAddress().getPort()}/soap"
        invoke(endpoint)
        latch.await()
        server.stop(0)
    }

    fn invoke(endpoint: String): void {
        let body = JaySoap.envelope(
            "urn:jaylang:soap",
            "<tns:sayHello><tns:name>JayLang</tns:name></tns:sayHello>"
        )
        let response = JaySoap.call(endpoint, "urn:jaylang:soap#sayHello", body)
        println(response.status())
        println(response.body())
    }
}
