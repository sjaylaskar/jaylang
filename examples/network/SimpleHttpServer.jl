/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package network

import jaylang.lang.Jay
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.ServerSocket

object SimpleHttpServer {
    fn main(args: String[]): void {
        let port = Jay.intArg(args, 0, 8088)
        let body = Jay.arg(args, 1, "Hello from JayLang HTTP")

        let server = ServerSocket(port)
        println("listening=${port}")
        let socket = server.accept()
        let input = BufferedReader(InputStreamReader(socket.getInputStream()))
        let output = PrintWriter(socket.getOutputStream(), false)

        var line = input.readLine()
        while line != nil and line.length() > 0 {
            line = input.readLine()
        }

        output.print("HTTP/1.1 200 OK\r\n")
        output.print("Content-Type: text/plain; charset=utf-8\r\n")
        output.print("Content-Length: ${body.length()}\r\n")
        output.print("Connection: close\r\n")
        output.print("\r\n")
        output.print(body)
        output.flush()

        input.close()
        output.close()
        socket.close()
        server.close()
    }
}
